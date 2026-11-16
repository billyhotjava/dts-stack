// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import type {
	ModelFieldExpressionNode,
	ModelImplementationCapabilities,
} from "@/features/modeling/contracts/modelImplementationContract";
import { ModelFieldCleaning } from "./ModelFieldCleaning";
import {
	expressionFromSteps,
	expressionSteps,
	fieldExpressionIssue,
	fieldExpressionsFromSettings,
} from "./services/modelFieldExpressions";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

const caps = {
	settingKeys: ["fieldExpressions"],
	fieldExpressionFunctions: [
		{ code: "TRIM", label: "去除两端空格", argumentCount: 1 },
		{ code: "COALESCE", label: "指定默认文本", argumentCount: 2 },
		{
			code: "PARSE_DATE",
			label: "日期文本解析",
			argumentCount: 2,
			formatOptions: ["AUTO_YMD", "YYYY-MM-DD", "YYYY/MM/DD", "YYYYMMDD"],
		},
	],
} as ModelImplementationCapabilities;
const date = (format = "AUTO_YMD"): ModelFieldExpressionNode => ({
	kind: "CALL",
	function: "PARSE_DATE",
	arguments: [{ kind: "INPUT" }, { kind: "LITERAL", value: format }],
});
const draft = (expression?: ModelFieldExpressionNode) =>
	({
		fields: [{ name: "code", dataType: "varchar(32)", nullable: true, role: "ATTRIBUTE" }],
		aggregations: [],
		implementationInputMode: "PHYSICAL_ASSET",
		casts: {},
		fieldMappings: [{ sourceField: "src_0.original_code", targetField: "code" }],
		fieldExpressions: expression ? { version: 1, fields: [{ targetField: "code", expression }] } : null,
	}) as ModelSpecDraft;
let host: HTMLDivElement, root: Root, current: ModelSpecDraft;
let capabilities: ModelImplementationCapabilities;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	host = document.createElement("div");
	document.body.appendChild(host);
	root = createRoot(host);
	current = draft();
	capabilities = caps;
});
afterEach(() => {
	act(() => root.unmount());
	host.remove();
});
const draw = () =>
	act(() =>
		root.render(
			<ModelFieldCleaning
				draft={current}
				fieldName="code"
				capabilities={capabilities}
				onChange={(next) => {
					current = next;
					draw();
				}}
			/>,
		),
	);
const click = (label: string) =>
	act(() => {
		const button = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === label);
		if (!button) throw new Error(`Missing button ${label}`);
		button.click();
	});
const select = (label: string, value: string) =>
	act(() => {
		const control = host.querySelector(`[aria-label="${label}"]`) as HTMLSelectElement | null;
		if (!control) throw new Error(`Missing control ${label}`);
		control.value = value;
		control.dispatchEvent(new Event("change", { bubbles: true }));
	});
const firstDate = () => {
	draw();
	click("添加清洗步骤");
	select("清洗函数 code 1", "PARSE_DATE");
};

it("creates an explicit date-format parameter in the existing field expression", () => {
	firstDate();
	expect(host.querySelector('[aria-label="日期格式 code 1"]')).toBeTruthy();
	expect(current.fieldExpressions?.fields[0].expression).toEqual(date());
	expect(JSON.stringify(current.fieldExpressions)).not.toContain("src_");
	expect(current.fieldMappings).toEqual(draft().fieldMappings);
	expect(host.textContent).toContain("空值");
});
it("changes the format and reopens the exact stored configuration", () => {
	firstDate();
	select("日期格式 code 1", "YYYY/MM/DD");
	const saved = fieldExpressionsFromSettings({ fieldExpressions: current.fieldExpressions });
	expect(saved).not.toBe(current.fieldExpressions);
	current = { ...current, fieldExpressions: saved };
	draw();
	expect((host.querySelector('[aria-label="日期格式 code 1"]') as HTMLSelectElement).value).toBe("YYYY/MM/DD");
	expect(expressionSteps(saved?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
		{ function: "PARSE_DATE", value: "YYYY/MM/DD" },
	]);
});
it("retains a future unsupported date format as read-only until explicit deletion", () => {
	current = draft(date("DD/MM/YYYY"));
	const original = JSON.stringify(current.fieldExpressions);
	draw();
	expect(host.textContent).toContain("已保留原配置");
	expect(host.querySelector("select")).toBeNull();
	expect(JSON.stringify(current.fieldExpressions)).toBe(original);
	click("清除该字段清洗");
	expect(current.fieldExpressions).toBeNull();
});
it("retains date rules when the execution target does not advertise the function", () => {
	current = draft(date());
	capabilities = {
		...caps,
		fieldExpressionFunctions: caps.fieldExpressionFunctions?.filter((x) => x.code !== "PARSE_DATE"),
	};
	const original = JSON.stringify(current.fieldExpressions);
	draw();
	expect(host.textContent).toContain("已保留原配置");
	expect(host.querySelector("select")).toBeNull();
	expect(JSON.stringify(current.fieldExpressions)).toBe(original);
});
it("flags incompatible target types and numeric casts without changing the rule", () => {
	current = draft(date());
	const original = JSON.stringify(current.fieldExpressions);
	current = { ...current, fields: current.fields.map((f) => ({ ...f, dataType: "BIGINT" })) };
	expect(fieldExpressionIssue(current)).toContain("日期解析");
	current = { ...draft(date()), casts: { code: "integer" } };
	expect(fieldExpressionIssue(current)).toContain("日期解析");
	expect(JSON.stringify(current.fieldExpressions)).toBe(original);
});
it("accepts text date and local timestamp targets for this text normalization", () => {
	for (const type of ["STRING", "VARCHAR(64)", "DATE", "TIMESTAMP", "timestamp without time zone"]) {
		const value = draft(date());
		value.fields = value.fields.map((f) => ({ ...f, dataType: type }));
		expect(fieldExpressionIssue(value)).toBeNull();
	}
	const value = draft(date());
	value.fields = value.fields.map((f) => ({ ...f, dataType: "timestamptz" }));
	expect(fieldExpressionIssue(value)).toContain("日期解析");
});
it("keeps format parameters and the original mapping while changing step order", () => {
	current = draft(expressionFromSteps([{ function: "TRIM" }, { function: "PARSE_DATE", value: "YYYYMMDD" }]));
	draw();
	const move = host.querySelector('[aria-label="上移清洗 code 2"]') as HTMLButtonElement;
	act(() => move.click());
	expect(expressionSteps(current.fieldExpressions?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
		{ function: "PARSE_DATE", value: "YYYYMMDD" },
		{ function: "TRIM" },
	]);
	expect(current.fieldMappings).toEqual(draft().fieldMappings);
});

it("uses only format choices advertised by the execution capability", () => {
	capabilities = {
		...caps,
		fieldExpressionFunctions: caps.fieldExpressionFunctions?.map((f) =>
			f.code === "PARSE_DATE" ? { ...f, formatOptions: ["YYYYMMDD"] } : f,
		),
	};
	firstDate();
	const format = host.querySelector('[aria-label="日期格式 code 1"]') as HTMLSelectElement;
	expect(Array.from(format.options).map((x) => x.value)).toEqual(["YYYYMMDD"]);
	expect(current.fieldExpressions?.fields[0].expression).toEqual(date("YYYYMMDD"));
});
it("does not offer an unknown function merely because a newer server advertises it", () => {
	capabilities = {
		...caps,
		fieldExpressionFunctions: [
			{ code: "FUTURE", label: "未来函数", argumentCount: 1 },
			...(caps.fieldExpressionFunctions || []),
		],
	};
	draw();
	click("添加清洗步骤");
	const functions = host.querySelector('[aria-label="清洗函数 code 1"]') as HTMLSelectElement;
	expect(Array.from(functions.options).map((x) => x.value)).not.toContain("FUTURE");
	expect(expressionSteps(current.fieldExpressions?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
		{ function: "TRIM" },
	]);
});
