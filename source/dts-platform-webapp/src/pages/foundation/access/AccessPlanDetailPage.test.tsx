// @vitest-environment jsdom

import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import AccessPlanDetailPage from "./AccessPlanDetailPage";

const fixture = vi.hoisted(() => ({
	taskId: 66,
	latest: vi.fn(),
	facts: vi.fn(),
	getTask: vi.fn(),
	getRevisions: vi.fn(),
	router: { push: vi.fn(), replace: vi.fn() },
}));

vi.mock("@/api/ingestion", () => ({
	ingestionTaskAPI: {
		getTask: fixture.getTask,
		getLatestExecution: fixture.latest,
		getTaskRevisions: fixture.getRevisions,
	},
}));
vi.mock("@/api/ingestionFacts", () => ({ getIngestionFacts: fixture.facts }));
vi.mock("@/routes/hooks", () => ({
	useParams: () => ({ taskId: String(fixture.taskId) }),
	useRouter: () => fixture.router,
}));
vi.mock("@/components/page-header", () => ({
	PageHeader: ({ title, actions }: { title: string; actions: ReactNode }) => (
		<header>
			{title}
			{actions}
		</header>
	),
}));
vi.mock("./shared/ExecutionHistoryTable", () => ({ default: () => null }));
vi.mock("./AccessGovernancePanels", () => ({ AccessQualityPanel: () => null }));
vi.mock("./OdsTemplateAlignmentBanner", () => ({ OdsTemplateAlignmentBanner: () => null }));
vi.mock("./useAccessPlanWizard", () => ({ safeAccessPlanErrorMessage: () => "任务执行失败" }));

const preparing = { id: 233, taskId: 66, executionId: "preparing-7b8bd18b", status: "PREPARING" };
const failed = {
	...preparing,
	status: "FAILED",
	errorMessage: "MODEL_REFRESH_TARGET_CHANGED：目标表版本已变化，请重新核对接入配置。",
};
const failedExplanation = "目标表版本已变化，请重新核对接入配置。";

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	window.matchMedia ??= (media: string) => ({
		matches: false,
		media,
		onchange: null,
		addListener() {},
		removeListener() {},
		addEventListener() {},
		removeEventListener() {},
		dispatchEvent: () => false,
	});
	vi.useFakeTimers();
	fixture.taskId = 66;
	fixture.latest.mockReset().mockResolvedValue(preparing);
	fixture.getTask
		.mockReset()
		.mockImplementation(async (id: number) => ({ id, name: `接入任务 ${id}`, status: "active" }));
	fixture.getRevisions.mockReset().mockResolvedValue([]);
	fixture.facts.mockReset().mockImplementation(async (taskId: number) => ({
		taskId,
		configuredTarget: { ownership: "SOURCE_MANAGED" },
		latestAttempt: taskId === 66 ? preparing : null,
		lastCommittedBatch: null,
	}));
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});

afterEach(async () => {
	await act(async () => root.unmount());
	host.remove();
	vi.useRealTimers();
});

const renderDetail = () =>
	act(async () =>
		root.render(
			<MemoryRouter>
				<AccessPlanDetailPage />
			</MemoryRouter>,
		),
	);
const runCard = () =>
	[...host.querySelectorAll("section")].find((section) => section.querySelector("h2")?.textContent === "最近运行");
const dataCard = () => host.querySelector(".ant-card");

it("refreshes an active run to its terminal status and shows the backend failure explanation", async () => {
	fixture.latest.mockResolvedValueOnce(preparing).mockResolvedValue(failed);
	await renderDetail();
	expect(runCard()?.textContent).toContain("准备中");

	await act(async () => vi.advanceTimersByTimeAsync(15_000));
	expect(runCard()?.textContent).toContain("失败");
	expect(runCard()?.textContent).toContain(preparing.executionId);
	expect(runCard()?.textContent).toContain(failedExplanation);
	expect(runCard()?.textContent).not.toContain("MODEL_REFRESH_TARGET_CHANGED");
	expect(fixture.latest).toHaveBeenCalledTimes(2);

	await act(async () => vi.advanceTimersByTimeAsync(60_000));
	expect(fixture.latest).toHaveBeenCalledTimes(2);
});

it("refreshes the latest execution when data status is refreshed without mixing environment-scoped attempts", async () => {
	fixture.latest
		.mockResolvedValueOnce({ ...preparing, id: 232, executionId: "real-run-232", status: "SUCCESS" })
		.mockResolvedValue(failed);
	fixture.facts.mockImplementation(async (taskId: number) => ({
		taskId,
		configuredTarget: { ownership: "SOURCE_MANAGED" },
		latestAttempt: { id: 220, executionId: "environment-run-220", status: "SUCCESS" },
		lastCommittedBatch: null,
	}));
	await renderDetail();
	expect(runCard()?.textContent).toContain("real-run-232");
	const refresh = dataCard()?.querySelector("button");
	expect(refresh?.textContent?.replace(/\s/g, "")).toBe("刷新");

	await act(async () => refresh?.click());
	expect(fixture.latest).toHaveBeenLastCalledWith(66);
	expect(fixture.latest).toHaveBeenCalledTimes(2);
	expect(runCard()?.textContent).toContain(failedExplanation);
	expect(dataCard()?.textContent).toContain("environment-run-220");
});

it("discards a pending latest-execution response after navigation", async () => {
	let resolveOldRun: (value: typeof failed) => void = () => {};
	fixture.latest.mockImplementation(async (taskId: number) => ({
		id: 234,
		taskId,
		executionId: "next-task-run",
		status: "SUCCESS",
	}));
	fixture.latest.mockResolvedValueOnce(preparing).mockImplementationOnce(
		() =>
			new Promise((resolve) => {
				resolveOldRun = resolve;
			}),
	);
	await renderDetail();
	await act(async () => vi.advanceTimersByTimeAsync(15_000));
	expect(fixture.latest).toHaveBeenCalledTimes(2);

	fixture.taskId = 67;
	await renderDetail();
	expect(runCard()?.textContent).toContain("next-task-run");
	await act(async () => resolveOldRun(failed));
	expect(runCard()?.textContent).toContain("next-task-run");
	expect(runCard()?.textContent).not.toContain(failedExplanation);
});
