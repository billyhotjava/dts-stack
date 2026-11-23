// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import type { ModelCurrentProgress } from "@/api/modelCurrentProgress";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import { deployedRevisionHint, ModelBuildSummaryCell, ModelPublishedSummaryCell } from "./ModelWorkbenchSummaryCells";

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
	modelRevision: 2,
	modelChecksum: "checksum",
	readState: "OK",
	reasonCode: null,
	build: {
		state: "SUCCEEDED",
		reasonCode: null,
		modelSpecId: "model-1",
		modelRevision: 2,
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
	deployedRevision: number | null = null,
): ModelCurrentProgress => ({
	state,
	message,
	taskId: null,
	reasonCode: "TEST_CASE",
	executionId: null,
	upstreams: [],
	observedAt: null,
	deployedRevision,
});
const render = async (value: ModelWorkbenchSummary) => {
	await act(async () => root.render(<ModelBuildSummaryCell loading={false} summary={value} />));
};
it.each([
	["NOT_READY", "草稿", "V2 待构建（线上表 V1 生效中）"],
	["PROCESSING", "构建中", "正在构建表结构"],
	["READY", "构建完成", "构建完成"],
	["NEEDS_ATTENTION", "构建失败", "请查看原因（线上表 V1 仍可用）"],
] as const)("renders pure build four-state badge %s with label %s", async (state, label, message) => {
	await render(summary(fact(state, message, 1)));
	expect(container.textContent).toContain(label);
	if (message !== label) {
		expect(container.textContent).toContain(message);
	}
	expect(container.querySelector("a")).toBeNull();
	expect(container.querySelector("[title]")?.getAttribute("title")).toContain("public.ods_budget");
});
it("does not turn missing progress into a successful schema label", async () => {
	await render(summary());
	expect(container.textContent).toContain("构建失败");
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("构建完成");
});
it("keeps read failures explicit even when old progress was ready", async () => {
	const value = summary(fact("READY", "构建完成", 1));
	value.readState = "FAILED";
	await render(value);
	expect(container.textContent).toContain("状态读取失败");
	expect(container.textContent).not.toContain("构建完成");
});
it("exposes deployedRevisionHint only when current model is not READY", () => {
	expect(deployedRevisionHint(summary(fact("NOT_READY", "V2 待构建（线上表 V1 生效中）", 1)))).toBe("线上表 V1 生效中");
	expect(deployedRevisionHint(summary(fact("NEEDS_ATTENTION", "请查看原因（线上表 V1 仍可用）", 1)))).toBe("线上表 V1 生效中");
	expect(deployedRevisionHint(summary(fact("READY", "构建完成", 1)))).toBeNull();
	expect(deployedRevisionHint(summary(fact("NOT_READY", "待构建", null)))).toBeNull();
});
it("preserves legacy published summary helper independently of progress", async () => {
	const value = summary(fact("NEEDS_ATTENTION", "请查看原因"));
	value.published = {
		releaseId: "release",
		modelRevision: 2,
		environment: "prod",
		publishedAt: "2026-11-11T01:00:00Z",
	};
	await act(async () =>
		root.render(<ModelPublishedSummaryCell loading={false} summary={{ ...value, modelRevision: 3 }} />),
	);
	expect(container.textContent).toContain("当前设计 V3，已发布 V2");
});
