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
		{ code: "PARSE_DECIMAL", label: "金额文本解析", argumentCount: 2, formatOptions: ["PLAIN", "COMMA_GROUPED"] },
	],
} as ModelImplementationCapabilities;
const decimal = (format = "PLAIN"): ModelFieldExpressionNode => ({
	kind: "CALL",
	function: "PARSE_DECIMAL",
	arguments: [{ kind: "INPUT" }, { kind: "LITERAL", value: format }],
});
const draft = (expression?: ModelFieldExpressionNode) =>
	({
		fields: [{ name: "amount", dataType: "NUMERIC(18,2)", nullable: true, role: "ATTRIBUTE" }],
		aggregations: [],
		implementationInputMode: "PHYSICAL_ASSET",
		casts: {},
		fieldMappings: [{ sourceField: "src_0.raw_amount", targetField: "amount" }],
		fieldExpressions: expression ? { version: 1, fields: [{ targetField: "amount", expression }] } : null,
	}) as ModelSpecDraft;
let host: HTMLDivElement, root: Root, current: ModelSpecDraft, capabilities: ModelImplementationCapabilities;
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
				fieldName="amount"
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
		const b = Array.from(host.querySelectorAll("button")).find((x) => x.textContent === label);
		if (!b) throw Error(`Missing ${label}`);
		b.click();
	});
const select = (label: string, value: string) =>
	act(() => {
		const e = host.querySelector(`[aria-label="${label}"]`) as HTMLSelectElement;
		if (!e) throw Error(`Missing ${label}`);
		e.value = value;
		e.dispatchEvent(new Event("change", { bubbles: true }));
	});
const first = () => {
	draw();
	click("添加清洗步骤");
	select("清洗函数 amount 1", "PARSE_DECIMAL");
};
it("creates explicit amount format in the same INPUT-based expression", () => {
	first();
	expect(current.fieldExpressions?.fields[0].expression).toEqual(decimal());
	expect(host.querySelector('[aria-label="金额格式 amount 1"]')).toBeTruthy();
	expect(current.fieldMappings).toEqual(draft().fieldMappings);
	expect(host.textContent).toContain("不自动舍入");
	expect(host.textContent).toContain("空值");
});
it("changes format and reopens the exact saved rule without remapping the source", () => {
	first();
	select("金额格式 amount 1", "COMMA_GROUPED");
	const saved = fieldExpressionsFromSettings({ fieldExpressions: current.fieldExpressions });
	current = { ...current, fieldExpressions: saved };
	draw();
	expect((host.querySelector('[aria-label="金额格式 amount 1"]') as HTMLSelectElement).value).toBe("COMMA_GROUPED");
	expect(expressionSteps(saved?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
		{ function: "PARSE_DECIMAL", value: "COMMA_GROUPED" },
	]);
});
it("offers only declared amount masks and defaults to the first supported one", () => {
	capabilities = {
		...caps,
		fieldExpressionFunctions: caps.fieldExpressionFunctions?.map((f) =>
			f.code === "PARSE_DECIMAL" ? { ...f, formatOptions: ["COMMA_GROUPED"] } : f,
		),
	};
	first();
	const e = host.querySelector('[aria-label="金额格式 amount 1"]') as HTMLSelectElement;
	expect(Array.from(e.options).map((x) => x.value)).toEqual(["COMMA_GROUPED"]);
	expect(current.fieldExpressions?.fields[0].expression).toEqual(decimal("COMMA_GROUPED"));
});
it("keeps unknown amount masks read-only until explicit clear", () => {
	current = draft(decimal("EUROPEAN"));
	const before = JSON.stringify(current.fieldExpressions);
	draw();
	expect(host.textContent).toContain("已保留原配置");
	expect(host.querySelector("select")).toBeNull();
	expect(JSON.stringify(current.fieldExpressions)).toBe(before);
	click("清除该字段清洗");
	expect(current.fieldExpressions).toBeNull();
});
it("rejects incompatible target and cast choices while preserving the expression", () => {
	for (const type of ["BIGINT", "DATE", "BOOLEAN", "TIMESTAMP", "JSONB"]) {
		const d = draft(decimal());
		d.fields = d.fields.map((f) => ({ ...f, dataType: type }));
		expect(fieldExpressionIssue(d)).toContain("金额解析");
	}
	const d = { ...draft(decimal()), casts: { amount: "integer" } };
	expect(fieldExpressionIssue(d)).toContain("金额解析");
	expect(d.fieldExpressions?.fields[0].expression).toEqual(decimal());
});
it("accepts text and decimal targets and original source-key decimal casts", () => {
	for (const type of ["STRING", "VARCHAR(64)", "DECIMAL", "NUMERIC", "NUMERIC(18,2)"]) {
		const d = draft(decimal());
		d.fields = d.fields.map((f) => ({ ...f, dataType: type }));
		expect(fieldExpressionIssue(d)).toBeNull();
	}
	expect(fieldExpressionIssue({ ...draft(decimal()), casts: { "src_0.raw_amount": "decimal" } })).toBeNull();
});
it("keeps amount format and mapping when the steps are reordered", () => {
	current = draft(expressionFromSteps([{ function: "TRIM" }, { function: "PARSE_DECIMAL", value: "COMMA_GROUPED" }]));
	draw();
	const move = host.querySelector('[aria-label="上移清洗 amount 2"]') as HTMLButtonElement;
	act(() => move.click());
	expect(expressionSteps(current.fieldExpressions?.fields[0].expression ?? { kind: "INPUT" })).toEqual([
		{ function: "PARSE_DECIMAL", value: "COMMA_GROUPED" },
		{ function: "TRIM" },
	]);
	expect(current.fieldMappings).toEqual(draft().fieldMappings);
});
