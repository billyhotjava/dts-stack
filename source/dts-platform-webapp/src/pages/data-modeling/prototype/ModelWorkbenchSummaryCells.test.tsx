// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import type { ModelCurrentProgress } from "@/api/modelCurrentProgress";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import { ModelBuildSummaryCell, ModelPublishedSummaryCell } from "./ModelWorkbenchSummaryCells";

let container: HTMLDivElement;
let root: Root;
beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});
const summary = (progress?: ModelCurrentProgress | null): ModelWorkbenchSummary => ({
	modelSpecId: "model-1",
	modelRevision: 1,
	modelChecksum: "checksum",
	readState: "OK",
	reasonCode: null,
	build: {
		state: "SUCCEEDED",
		reasonCode: null,
		modelSpecId: "model-1",
		modelRevision: 1,
		modelChecksum: "checksum",
		implementationRevision: 1,
		implementationChecksum: null,
		buildMode: "SCHEMA_ONLY",
		environment: "dev",
		candidateId: "structure-1",
		runGroupId: null,
		targetRelation: "public.ods_budget",
		matchesCurrentTarget: true,
		observedAt: null,
	},
	publishedReadState: "OK",
	published: null,
	waitingFor: [],
	progress,
});
const fact = (
	state: ModelCurrentProgress["state"],
	message: string,
	taskId: number | null = null,
): ModelCurrentProgress => ({
	state,
	message,
	taskId,
	reasonCode: "TEST_CASE",
	executionId: null,
	upstreams: [],
	observedAt: null,
});
const render = async (value: ModelWorkbenchSummary) => {
	await act(async () => root.render(<ModelBuildSummaryCell loading={false} summary={value} />));
};
it.each([
	["NOT_READY", "未就绪", "尚未接入当前模型表"],
	["PROCESSING", "处理中", "正在导入数据"],
	["READY", "已就绪", "接入成功"],
	["NEEDS_ATTENTION", "需处理", "字段超长，拒绝 1 行"],
] as const)("shows ODS data progress %s independently of a successful schema build", async (state, label, message) => {
	await render(summary(fact(state, message)));
	expect(container.textContent).toContain(label);
	expect(container.textContent).toContain(message);
	expect(container.querySelector("[title]")?.getAttribute("title")).toContain("public.ods_budget");
});
it("does not turn missing progress into a successful schema label", async () => {
	await render(summary());
	expect(container.textContent).toContain("需处理");
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("结构已创建");
});
it("keeps read failures explicit even when old progress was ready", async () => {
	const value = summary(fact("READY", "接入成功"));
	value.readState = "FAILED";
	await render(value);
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("已就绪");
});
it("links to the failing ingestion task", async () => {
	await render(summary(fact("NEEDS_ATTENTION", "字段超长，拒绝 1 行", 48)));
	expect(container.querySelector("a")?.getAttribute("href")).toBe("#/foundation/data-sources/access/48");
	expect(container.querySelector("a")?.getAttribute("rel")).toBe("noopener noreferrer");
});
it("names the upstream and links to its task", async () => {
	const value = fact("NEEDS_ATTENTION", "上游 ods_quality_issue_v2：字段超长，拒绝 1 行");
	value.upstreams = [
		{
			modelSpecId: "ods",
			tableName: "ods_quality_issue_v2",
			state: "NEEDS_ATTENTION",
			reasonCode: "ODS_ROWS_REJECTED",
			message: "字段超长，拒绝 1 行",
			taskId: 48,
			executionId: 71,
		},
	];
	await render(summary(value));
	expect(container.textContent).toContain("ods_quality_issue_v2");
	expect(container.querySelector("a")?.getAttribute("href")).toBe("#/foundation/data-sources/access/48");
});
it("preserves published version independently of progress", async () => {
	const value = summary(fact("NEEDS_ATTENTION", "接入失败"));
	value.published = {
		releaseId: "release",
		modelRevision: 2,
		environment: "prod",
		publishedAt: "2026-11-11T01:00:00Z",
	};
	await act(async () =>
		root.render(<ModelPublishedSummaryCell loading={false} summary={{ ...value, modelRevision: 3 }} />),
	);
	expect(container.textContent).toBe("当前设计 r3，已发布 r2");
	await act(async () =>
		root.render(<ModelPublishedSummaryCell loading={false} summary={{ ...value, modelRevision: 2 }} />),
	);
	expect(container.textContent).toBe("已发布");
});
