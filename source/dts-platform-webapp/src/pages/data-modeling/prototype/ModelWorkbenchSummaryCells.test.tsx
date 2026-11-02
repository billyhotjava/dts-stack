// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it } from "vitest";
import type { ModelWorkbenchSummary } from "@/api/modelDeliveryStatusApi";
import { ModelBuildSummaryCell } from "./ModelWorkbenchSummaryCells";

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

const summary = (state: string, waitingFor?: string[]) =>
	({
		modelSpecId: "model-1",
		modelRevision: 1,
		modelChecksum: "checksum",
		readState: "OK",
		reasonCode: null,
		build: {
			state,
			reasonCode: null,
			modelSpecId: "model-1",
			modelRevision: 1,
			modelChecksum: "checksum",
			implementationRevision: 1,
			implementationChecksum: null,
			buildMode: "DATA_BUILD",
			environment: "dev",
			candidateId: "structure-1",
			runGroupId: null,
			targetRelation: null,
			matchesCurrentTarget: false,
			observedAt: null,
		},
		publishedReadState: "OK",
		published: null,
		waitingFor,
	}) as ModelWorkbenchSummary;

const render = async (value: ModelWorkbenchSummary) => {
	await act(async () => root.render(<ModelBuildSummaryCell loading={false} summary={value} />));
	return container.querySelector("span[title]");
};

it("names the ODS tables a structure-built model waits for", async () => {
	const cell = await render(summary("WAITING_DATA", ["ods_patent_register"]));

	expect(cell?.textContent).toBe("等待数据");
	expect(cell?.getAttribute("title")).toContain("表已建，等待 ods_patent_register 接入数据后自动试算");
	expect(container.textContent).not.toContain("待确认");
});

it("says the trial is next when the wait has not looked at the data yet", async () => {
	const cell = await render(summary("WAITING_DATA", []));

	expect(cell?.textContent).toBe("等待试算");
	expect(cell?.getAttribute("title")).toContain("表已建，即将自动试算");
});

it("shows a finished structure build without a wait as created tables", async () => {
	const cell = await render(summary("STRUCTURE_READY"));

	expect(cell?.textContent).toBe("结构已创建");
	expect(cell?.getAttribute("title")).toContain("表已建，还没有试算");
});

it("keeps unknown for states it cannot explain", async () => {
	const cell = await render(summary("UNKNOWN"));

	expect(cell?.textContent).toBe("待确认");
});
