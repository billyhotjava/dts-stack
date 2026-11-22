// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import type { ModelCheckResult } from "@/api/modelSpecApi";
import { ModelCheckSummary } from "./ModelCheckSummary";

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

const result = (overrides: Partial<ModelCheckResult>): ModelCheckResult => ({
	checksum: "c".repeat(64),
	checkedAt: "2026-11-02T00:00:00Z",
	canBuild: true,
	waitingForData: false,
	counts: {},
	models: [],
	general: [],
	plan: {} as ModelCheckResult["plan"],
	...overrides,
});

const model = (name: string, issues: ModelCheckResult["models"][number]["issues"]) => ({
	modelSpecId: name,
	modelName: name,
	revision: 1,
	implementationRevision: 1,
	targetTable: name,
	targetAction: null,
	issues,
});

it("says the check passed when no model has a problem", async () => {
	await act(async () => root.render(<ModelCheckSummary check={result({ models: [model("dwd_patent", [])] })} />));

	expect(container.textContent).toBe("检查通过：1 个模型都可以构建。");
});

it("lists problems with what to do first, model by model", async () => {
	const check = result({
		canBuild: false,
		waitingForData: true,
		counts: { MODEL_CHANGE: 1, WAIT_DATA: 1, TARGET: 1 },
		models: [
			model("dws_patent", [
				{
					category: "TARGET",
					code: "TARGET_COLUMNS_CHANGED",
					message: "表字段有变化，构建时会重建为空表",
					blocking: false,
				},
			]),
			model("dwd_patent", [
				{
					category: "WAIT_DATA",
					code: "ODS_UPSTREAM_DATA_NOT_READY",
					message: "等待 ODS 表接入数据：ods_patent",
					blocking: false,
				},
			]),
		],
		general: [{ category: "MODEL_CHANGE", code: "X", message: "上游模型：需要先发布", blocking: true }],
	});

	await act(async () => root.render(<ModelCheckSummary check={check} />));

	expect(container.querySelector("p")?.textContent).toBe("需要先处理：改模型 1 · 处理目标表 1 · 等数据 1");
	expect(Array.from(container.querySelectorAll("li")).map((item) => item.textContent)).toEqual([
		"改模型：上游模型：需要先发布",
		"处理目标表 · dws_patent：表字段有变化，构建时会重建为空表",
		"等数据 · dwd_patent：等待 ODS 表接入数据：ods_patent",
	]);
});

it("merges identical and templated issues across multiple models with expand/collapse", async () => {
	const sevenModels = Array.from({ length: 7 }, (_, index) =>
		model(`dwd_order_${index + 1}`, [
			{
				category: "MODEL_CHANGE",
				code: "MODEL_IMPLEMENTATION_REQUIRED",
				message: "还没有保存加工配置",
				blocking: true,
			},
			{
				category: "TARGET",
				code: "TARGET_REUSE_CONFIRMATION_REQUIRED",
				message: `表 warehouse.public.dwd_order_${index + 1} 与模型字段匹配，确认后可复用现有表并保留数据`,
				blocking: true,
			},
		]),
	);
	const check = result({
		canBuild: false,
		counts: { MODEL_CHANGE: 9, TARGET: 7 },
		models: sevenModels,
		general: [
			{ category: "MODEL_CHANGE", code: "UPSTREAM_MISSING", message: "上游模型 ods_a：还没有保存加工配置", blocking: true },
			{ category: "MODEL_CHANGE", code: "UPSTREAM_MISSING", message: "上游模型 ods_b：还没有保存加工配置", blocking: true },
		],
	});

	await act(async () => root.render(<ModelCheckSummary check={check} />));

	const items = Array.from(container.querySelectorAll("li"));
	expect(items).toHaveLength(3);
	expect(items[0].textContent).toContain("改模型 · 2 个上游模型：还没有保存加工配置");
	expect(items[0].textContent).toContain("涉及上游模型：ods_a、ods_b");
	expect(items[1].textContent).toContain("改模型 · 7 个模型：还没有保存加工配置");
	expect(items[1].textContent).toContain("等 7 个");
	expect(items[1].textContent).not.toContain("dwd_order_7");
	expect(items[2].textContent).toContain("处理目标表 · 7 个模型：目标表与模型字段匹配，确认后可复用现有表并保留数据");

	const expandButton = items[1].querySelector("button") as HTMLButtonElement;
	expect(expandButton.textContent).toBe("展开全部");
	await act(async () => expandButton.click());
	expect(items[1].textContent).toContain("dwd_order_7");
	expect(expandButton.textContent).toBe("收起");
});
