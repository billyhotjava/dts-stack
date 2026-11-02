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
		counts: { MODEL_CHANGE: 1, WAIT_DATA: 1, BEFORE_PUBLISH: 1 },
		models: [
			model("dws_patent", [
				{
					category: "BEFORE_PUBLISH",
					code: "CLASSIFICATION_INPUT_REQUIRED",
					message: "还确定不了密级",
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

	expect(container.querySelector("p")?.textContent).toBe("需要先处理：改模型 1 · 等数据 1 · 发布前补齐 1");
	expect(Array.from(container.querySelectorAll("li")).map((item) => item.textContent)).toEqual([
		"改模型：上游模型：需要先发布",
		"等数据 · dwd_patent：等待 ODS 表接入数据：ods_patent",
		"发布前补齐 · dws_patent：还确定不了密级",
	]);
});
