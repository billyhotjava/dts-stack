// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ReleaseProgress, ReleaseProgressCandidate, ReleaseProgressModel } from "@/api/modelReleaseProgressApi";
import type { ModelCheckResult } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { currentStep, ModelReleaseProgressDialog, releaseSelectionProblem } from "./ModelReleaseProgressDialog";

const api = vi.hoisted(() => ({
	progress: vi.fn(),
	build: vi.fn(),
	check: vi.fn(),
	cancelWaits: vi.fn(),
	retry: vi.fn(),
	quality: vi.fn(),
	publicationIntent: vi.fn(),
	submitReview: vi.fn(),
	approve: vi.fn(),
	reject: vi.fn(),
	publish: vi.fn(),
	publishOrdered: vi.fn(),
	retryPublication: vi.fn(),
	rollback: vi.fn(),
	cancel: vi.fn(),
	abandon: vi.fn(),
}));

vi.mock("@/api/modelReleaseProgressApi", () => ({
	getReleaseProgress: api.progress,
	startReleaseProgressBuild: api.build,
	publishReleaseProgress: api.publishOrdered,
}));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	checkModels: api.check,
	cancelBuildWaits: api.cancelWaits,
	retryReleaseCandidate: api.retry,
	runReleaseCandidateQuality: api.quality,
	startModelPublicationIntent: api.publicationIntent,
	submitReleaseCandidateReview: api.submitReview,
	approveReleaseCandidateReview: api.approve,
	rejectReleaseCandidateReview: api.reject,
	publishReleaseCandidate: api.publish,
	retryReleaseCandidateRegistration: api.retryPublication,
	rollbackReleaseCandidate: api.rollback,
	cancelReleaseCandidate: api.cancel,
	abandonReleaseCandidateBuild: api.abandon,
}));

vi.mock("react-router", async (importOriginal) => ({
	...(await importOriginal<typeof import("react-router")>()),
	Link: ({ to, children }: { to: string; children: ReactNode }) => <a href={to}>{children}</a>,
}));

beforeAll(() => {
	if (!window.matchMedia) {
		Object.defineProperty(window, "matchMedia", {
			writable: true,
			value: (query: string) => ({
				matches: false,
				media: query,
				onchange: null,
				addListener: () => {},
				removeListener: () => {},
				addEventListener: () => {},
				removeEventListener: () => {},
				dispatchEvent: () => false,
			}),
		});
	}
});

const PLAN = "20000000-0000-0000-0000-000000000001";
const RELEASE = "30000000-0000-0000-0000-000000000001";
const model = (id: string, name: string) =>
	({
		id,
		planId: PLAN,
		name,
		revision: 3,
		checksum: `${id}-checksum`,
		contractVersion: 2,
		compatibilityMode: "CANONICAL",
		status: "DRAFT",
	}) as unknown as ModelSpecView;
const dwd = model("10000000-0000-0000-0000-000000000001", "dwd_patent");
const dws = model("10000000-0000-0000-0000-000000000002", "dws_patent_month");

const row = (source: ModelSpecView, patch: Partial<ReleaseProgressModel> = {}): ReleaseProgressModel => ({
	modelSpecId: source.id,
	modelName: source.name,
	revision: source.revision,
	structure: "NONE",
	data: "NONE",
	waitingFor: [],
	candidateId: null,
	note: null,
	...patch,
});
const release = (patch: Partial<ReleaseProgressCandidate> = {}): ReleaseProgressCandidate => ({
	id: RELEASE,
	version: 4,
	origin: "BATCH_WORKBENCH",
	status: "BUILT",
	reviewRequired: false,
	modelSpecIds: [dwd.id],
	allowedActions: [],
	primaryBlocker: null,
	...patch,
});
const progress = (patch: Partial<ReleaseProgress> = {}): ReleaseProgress => ({
	environment: "dev",
	summary: "未构建 2 个。部署所选模型的表结构；数据运行需要单独发起",
	primary: {
		action: "BUILD",
		label: "开始构建",
		hint: "先建表，ODS 有数据的模型接着试算",
		candidateId: null,
		candidateVersion: null,
	},
	models: [row(dwd), row(dws)],
	candidates: [],
	...patch,
});
const passedCheck = (patch: Partial<ModelCheckResult> = {}): ModelCheckResult =>
	({
		checksum: "check-1",
		checkedAt: "2026-11-03T01:00:00Z",
		canBuild: true,
		waitingForData: false,
		counts: {},
		models: [dwd, dws].map((item) => ({
			modelSpecId: item.id,
			modelName: item.name,
			revision: 3,
			implementationRevision: 1,
			targetTable: item.name,
			targetAction: "CREATE",
			issues: [],
		})),
		general: [],
		plan: { canStart: true, blockers: [], orderedEntries: [] },
		...patch,
	}) as unknown as ModelCheckResult;

let container: HTMLDivElement;
let root: Root;

const flush = async () => {
	for (let index = 0; index < 4; index++) {
		await act(async () => {
			await Promise.resolve();
		});
	}
};
const text = () => document.body.textContent || "";
// antd puts a space between two Chinese characters in a button.
const button = (label: string) =>
	Array.from(document.body.querySelectorAll("button")).find(
		(item) => item.textContent?.replace(/\s/g, "") === label.replace(/\s/g, ""),
	);
const click = async (label: string) => {
	const target = button(label);
	if (!target) throw new Error(`button ${label} not found in: ${text()}`);
	await act(async () => target.click());
	await flush();
};
const render = async (element: ReactNode) => {
	await act(async () => root.render(element));
	await flush();
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	Object.values(api).forEach((mock) => mock.mockReset());
	api.progress.mockResolvedValue(progress());
	api.check.mockResolvedValue(passedCheck());
	api.cancelWaits.mockResolvedValue({ cancelled: 1 });
	vi.stubGlobal("crypto", { randomUUID: vi.fn(() => "idem-1") });
	vi.spyOn(window, "confirm").mockReturnValue(true);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.unstubAllGlobals();
	vi.restoreAllMocks();
	vi.useRealTimers();
});

it("shows the three steps and builds the selected models with the server's one action", async () => {
	const started = progress({
		summary: "排队试算 1 个，等数据 1 个。建表和试算完成后自动刷新",
		primary: {
			action: "NONE",
			label: "构建中…",
			hint: "建表和试算完成后自动刷新",
			candidateId: null,
			candidateVersion: null,
		},
		models: [
			row(dwd, { structure: "BUILDING", data: "QUEUED" }),
			row(dws, { structure: "BUILDING", data: "WAITING_DATA", waitingFor: ["ods_patent"] }),
		],
	});
	api.build.mockResolvedValue({ started: true, structureBuild: null, progress: started });

	await render(<ModelPublishDialog canMaintain models={[dwd, dws]} onClose={vi.fn()} />);

	expect(text()).toContain("1. 检查");
	expect(text()).toContain("2. 构建");
	expect(text()).toContain("3. 发布");
	expect(document.body.querySelector('[aria-current="step"]')?.textContent).toContain("构建");
	expect(api.progress).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [dwd.id, dws.id] });
	expect(api.check).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [dwd.id, dws.id] });
	expect(text()).toContain("未建");
	expect(text()).toContain("未试算");

	await click("开始构建");

	expect(api.build).toHaveBeenCalledWith(PLAN, "idem-1", { environment: "dev", modelSpecIds: [dwd.id, dws.id] });
	expect(text()).toContain("已开始部署表结构");
	expect(text()).toContain("数据运行需要单独发起");
	expect(text()).not.toContain("数据到了自动试算");
	expect(text()).toContain("建表中");
	expect(text()).toContain("排队试算");
	expect(text()).toContain("等待 ods_patent 接入数据");
	expect(button("构建中…")?.disabled).toBe(true);
});

it("shows the server explanation when structures are already deployed without suggesting an active calculation", async () => {
	api.build.mockResolvedValue({
		started: false,
		structureBuild: null,
		progress: progress({
			primary: {
				action: "NONE",
				label: "结构已部署",
				hint: "表结构已就绪；数据运行需要单独规划并发起",
				candidateId: null,
				candidateVersion: null,
			},
			models: [row(dwd, { structure: "READY", data: "NONE" })],
		}),
	});
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);
	await click("开始构建");
	expect(text()).toContain("表结构已就绪；数据运行需要单独规划并发起");
	expect(text()).not.toContain("构建已在进行中");
	expect(text()).not.toContain("自动试算");
});

it("keeps the build intent key for a retry after a failed request", async () => {
	const keys = ["idem-1", "idem-2"];
	vi.stubGlobal("crypto", { randomUUID: vi.fn(() => keys.shift()) });
	api.build.mockRejectedValueOnce(new Error("网络中断")).mockResolvedValue({
		started: false,
		structureBuild: null,
		progress: progress({
			primary: { action: "NONE", label: "构建中…", hint: null, candidateId: null, candidateVersion: null },
		}),
	});
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	await click("开始构建");
	expect(text()).toContain("网络中断");
	await click("开始构建");

	expect(api.build.mock.calls.map((call) => call[1])).toEqual(["idem-1", "idem-1"]);
	expect(text()).toContain("构建中…");
});

it("opens at the check step and keeps the build closed while a model has to change", async () => {
	api.check.mockResolvedValue(
		passedCheck({
			canBuild: false,
			counts: { MODEL_CHANGE: 1 },
			models: [
				{
					modelSpecId: dwd.id,
					modelName: dwd.name,
					revision: 3,
					implementationRevision: 1,
					targetTable: "dwd_patent",
					targetAction: "CREATE",
					issues: [
						{
							category: "MODEL_CHANGE",
							code: "MODELING_SQL_READ_SET_VIOLATION",
							message: "SQL 读取了未声明的表",
							blocking: true,
						},
					],
				},
			],
		}),
	);

	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	expect(document.body.querySelector('[aria-current="step"]')?.textContent).toContain("检查");
	expect(text()).toContain("SQL 读取了未声明的表");
	expect(button("开始构建")?.disabled).toBe(true);
	expect(text()).toContain("请先处理检查问题（改模型）：dwd_patent：SQL 读取了未声明的表");
	expect(api.build).not.toHaveBeenCalled();
});

it("retries an environment failure on the same release", async () => {
	api.progress.mockResolvedValue(
		progress({
			primary: {
				action: "RETRY_BUILD",
				label: "重试",
				hint: "构建因环境问题失败，可以直接重试",
				candidateId: RELEASE,
				candidateVersion: 4,
			},
			models: [row(dwd, { structure: "READY", data: "TRIAL_FAILED", candidateId: RELEASE, note: "dbt 暂不可用" })],
			candidates: [release({ status: "BUILD_FAILED", allowedActions: ["RETRY_BUILD", "CANCEL_CANDIDATE"] })],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	expect(text()).toContain("试算未通过");
	expect(text()).toContain("dbt 暂不可用");
	await click("重试");

	expect(api.retry).toHaveBeenCalledWith(PLAN, { id: RELEASE, version: 4 }, "idem-1", "从模型工作台构建");
});

it.each([
	["BATCH_WORKBENCH", "quality"],
	["SINGLE_MODEL_INTENT", "publicationIntent"],
] as const)("starts the quality check of a %s release through its own endpoint", async (origin, endpoint) => {
	api.progress.mockResolvedValue(
		progress({
			primary: {
				action: "RUN_QUALITY",
				label: "质量检查",
				hint: "试算已完成",
				candidateId: RELEASE,
				candidateVersion: 4,
			},
			models: [row(dwd, { structure: "READY", data: "TRIAL_BUILT", candidateId: RELEASE })],
			candidates: [release({ origin, allowedActions: ["RUN_QUALITY"] })],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	await click("质量检查");

	if (endpoint === "quality")
		expect(api.quality).toHaveBeenCalledWith(PLAN, { id: RELEASE, version: 4 }, "idem-1", "从模型工作台构建");
	else
		expect(api.publicationIntent).toHaveBeenCalledWith(
			dwd.id,
			{ id: RELEASE, version: 4 },
			"idem-1",
			"从模型工作台构建",
		);
});

it("publishes the passed release with the version note from the publish step", async () => {
	const onChanged = vi.fn();
	api.progress.mockResolvedValue(
		progress({
			summary: "试算通过 1 个。试算和质量检查已通过",
			primary: {
				action: "PUBLISH",
				label: "发布",
				hint: "试算和质量检查已通过",
				candidateId: RELEASE,
				candidateVersion: 4,
			},
			models: [row(dwd, { structure: "READY", data: "TRIAL_PASSED", candidateId: RELEASE })],
			candidates: [release({ status: "QUALITY_PASSED", allowedActions: ["PUBLISH", "CANCEL_CANDIDATE"] })],
		}),
	);
	await render(
		<ModelReleaseProgressDialog canMaintain mode="release" models={[dwd]} onChanged={onChanged} onClose={vi.fn()} />,
	);

	expect(document.body.querySelector('[aria-current="step"]')?.textContent).toContain("发布");
	expect(text()).toContain("发布单 v4");
	const note = document.body.querySelector("input") as HTMLInputElement;
	await act(async () => {
		const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
		setter?.call(note, "专利月报首发");
		note.dispatchEvent(new Event("input", { bubbles: true }));
	});
	api.publishOrdered.mockResolvedValue({
		published: [{ candidateId: RELEASE, modelNames: [dwd.name], status: "PUBLISHED" }],
		failure: null,
		progress: progress({ models: [row(dwd, { structure: "READY", data: "PUBLISHED", candidateId: RELEASE })] }),
	});
	await click("发布");

	expect(api.publishOrdered).toHaveBeenCalledWith(PLAN, "idem-1", {
		environment: "dev",
		modelSpecIds: [dwd.id],
		reason: "专利月报首发",
	});
	expect(api.publish).not.toHaveBeenCalled();
	expect(text()).toContain(`已按顺序发布：${dwd.name}`);
	expect(onChanged).toHaveBeenCalled();
});

it("lets a reviewer approve without running the maintainer check", async () => {
	api.progress.mockResolvedValue(
		progress({
			primary: { action: "APPROVE", label: "评审通过", hint: "等待评审", candidateId: RELEASE, candidateVersion: 4 },
			models: [row(dwd, { structure: "READY", data: "REVIEWING", candidateId: RELEASE })],
			candidates: [release({ status: "REVIEW_PENDING", allowedActions: ["APPROVE", "REJECT"] })],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain={false} models={[dwd]} onClose={vi.fn()} />);

	expect(api.check).not.toHaveBeenCalled();
	expect(text()).toContain("可查看进度");
	await click("评审通过");
	expect(api.approve).toHaveBeenCalledWith(PLAN, { id: RELEASE, version: 4 }, "idem-1", "从模型工作台构建");

	await click("驳回（dwd_patent · 发布单 v4）");
	expect(window.confirm).toHaveBeenCalled();
	expect(api.reject).toHaveBeenCalledWith(PLAN, { id: RELEASE, version: 4 }, "idem-1", "从模型工作台构建");
});

it("does not let a reader start a build", async () => {
	await render(<ModelReleaseProgressDialog canMaintain={false} models={[dwd]} onClose={vi.fn()} />);

	expect(button("开始构建")?.disabled).toBe(true);
	expect(text()).toContain("需要模型维护权限才能构建");
});

it("puts rare actions under 更多 and asks before closing a release", async () => {
	api.progress.mockResolvedValue(
		progress({
			summary: "等数据 1 个，已试算 1 个。等待 ods_patent 接入数据，接入后需单独发起数据运行",
			primary: {
				action: "NONE",
				label: "开始构建",
				hint: "等待 ods_patent 接入数据，接入后需单独发起数据运行",
				candidateId: null,
				candidateVersion: null,
			},
			models: [
				row(dwd, { structure: "READY", data: "WAITING_DATA", waitingFor: ["ods_patent"] }),
				row(dws, { structure: "READY", data: "TRIAL_BUILT", candidateId: RELEASE }),
			],
			candidates: [release({ modelSpecIds: [dws.id], allowedActions: ["RUN_QUALITY", "CANCEL_CANDIDATE"] })],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd, dws]} onClose={vi.fn()} />);

	expect(text().split("等待 ods_patent 接入数据，接入后需单独发起数据运行")).toHaveLength(2);
	expect(button("开始构建")?.disabled).toBe(true);
	await click("取消等待（1 个模型）");
	expect(api.cancelWaits).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [dwd.id] });

	vi.mocked(window.confirm).mockReturnValueOnce(false);
	await click("取消发布单（dws_patent_month · 发布单 v4）");
	expect(api.cancel).not.toHaveBeenCalled();
	await click("取消发布单（dws_patent_month · 发布单 v4）");
	expect(api.cancel).toHaveBeenCalledWith(PLAN, { id: RELEASE, version: 4 }, "idem-1", "从模型工作台构建");
});

it("explains a release that changed meanwhile and reloads the progress", async () => {
	api.progress.mockResolvedValue(
		progress({
			primary: { action: "PUBLISH", label: "发布", hint: null, candidateId: RELEASE, candidateVersion: 4 },
			models: [row(dwd, { structure: "READY", data: "TRIAL_PASSED", candidateId: RELEASE })],
			candidates: [release({ status: "QUALITY_PASSED", allowedActions: ["PUBLISH"] })],
		}),
	);
	api.publishOrdered.mockRejectedValue(
		Object.assign(new Error("conflict"), { response: { data: { code: "MODEL_RELEASE_CANDIDATE_VERSION_CONFLICT" } } }),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);
	const reads = api.progress.mock.calls.length;

	await click("发布");

	expect(api.progress.mock.calls.length).toBeGreaterThan(reads);
	expect(text()).toMatch(/发布单状态已发生变化|conflict/);
});

it("keeps polling while a trial runs and stops once it settles", async () => {
	vi.useFakeTimers();
	const running = progress({
		primary: { action: "NONE", label: "构建中…", hint: null, candidateId: null, candidateVersion: null },
		models: [row(dwd, { structure: "READY", data: "TRIAL_RUNNING", candidateId: RELEASE })],
	});
	const settled = progress({
		primary: { action: "RUN_QUALITY", label: "质量检查", hint: null, candidateId: RELEASE, candidateVersion: 5 },
		models: [row(dwd, { structure: "READY", data: "TRIAL_BUILT", candidateId: RELEASE })],
		candidates: [release({ version: 5, allowedActions: ["RUN_QUALITY"] })],
	});
	api.progress.mockResolvedValueOnce(running).mockResolvedValueOnce(settled);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);
	expect(text()).toContain("试算中");

	await act(async () => {
		vi.advanceTimersByTime(5000);
	});
	await flush();

	expect(api.progress).toHaveBeenCalledTimes(2);
	expect(text()).toContain("已试算，待质量检查");
	await act(async () => {
		vi.advanceTimersByTime(60000);
	});
	expect(api.progress).toHaveBeenCalledTimes(2);
});

it("keeps polling after a background read fails", async () => {
	vi.useFakeTimers();
	const running = progress({
		primary: { action: "NONE", label: "构建中…", hint: null, candidateId: null, candidateVersion: null },
		models: [row(dwd, { structure: "READY", data: "TRIAL_RUNNING", candidateId: RELEASE })],
	});
	api.progress
		.mockResolvedValueOnce(running)
		.mockRejectedValueOnce(new Error("network"))
		.mockResolvedValueOnce(running);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	for (const reads of [2, 3]) {
		await act(async () => {
			vi.advanceTimersByTime(5000);
		});
		await flush();
		expect(api.progress).toHaveBeenCalledTimes(reads);
	}
	expect(text()).not.toContain("network");
});

it("reads the progress of the newly chosen environment and ignores a late answer for the old one", async () => {
	let answerDev: (value: ReleaseProgress) => void = () => {};
	api.progress.mockImplementation((_plan: string, data: { environment: string }) =>
		data.environment === "dev"
			? new Promise<ReleaseProgress>((resolve) => {
					answerDev = resolve;
				})
			: Promise.resolve(
					progress({
						environment: "test",
						summary: "测试环境：已发布 1 个",
						primary: { action: "NONE", label: "已发布", hint: null, candidateId: null, candidateVersion: null },
						models: [row(dwd, { structure: "READY", data: "PUBLISHED" })],
					}),
				),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);
	const select = document.body.querySelector("select") as HTMLSelectElement;

	await act(async () => {
		select.value = "test";
		select.dispatchEvent(new Event("change", { bubbles: true }));
	});
	await flush();
	await act(async () => answerDev(progress({ summary: "开发环境：未构建" })));
	await flush();

	expect(text()).toContain("测试环境：已发布 1 个");
	expect(text()).not.toContain("开发环境：未构建");
	expect(text()).toContain("调度计划");
});

it("refuses a selection that cannot go through the release flow", async () => {
	const legacy = { ...dwd, compatibilityMode: "LEGACY" } as unknown as ModelSpecView;
	const otherPlan = { ...dws, planId: "20000000-0000-0000-0000-000000000009" } as ModelSpecView;

	expect(releaseSelectionProblem([])).toBe("请至少选择一个模型。");
	expect(releaseSelectionProblem([legacy])).toBe("历史只读模型不能进入发布与构建链路。");
	expect(releaseSelectionProblem([dwd, otherPlan])).toBe("批量构建只能选择同一规划下的模型。");

	await render(<ModelReleaseProgressDialog canMaintain models={[legacy]} onClose={vi.fn()} />);
	expect(text()).toContain("历史只读模型不能进入发布与构建链路。");
	expect(api.progress).not.toHaveBeenCalled();
});

it("opens at the step that still needs the user", () => {
	expect(currentStep(null, null)).toBe("check");
	expect(currentStep(progress(), passedCheck({ canBuild: false }))).toBe("check");
	expect(currentStep(progress(), passedCheck())).toBe("build");
	expect(
		currentStep(
			progress({
				primary: { action: "APPROVE", label: "评审通过", hint: null, candidateId: RELEASE, candidateVersion: 4 },
				models: [row(dwd, { structure: "READY", data: "REVIEWING", candidateId: RELEASE })],
			}),
			passedCheck(),
		),
	).toBe("publish");
});

it.each([0, 1])("reports the actual cancellation count %s when waits changed concurrently", async (cancelled) => {
	const waiting = progress({
		primary: { action: "NONE", label: "开始构建", hint: null, candidateId: null, candidateVersion: null },
		models: [
			row(dwd, { structure: "READY", data: "WAITING_DATA", waitingFor: ["ods_patent"] }),
			row(dws, { structure: "READY", data: "QUEUED" }),
		],
	});
	const running = progress({
		primary: { action: "NONE", label: "构建中…", hint: null, candidateId: null, candidateVersion: null },
		models: [row(dwd, { structure: "READY", data: "TRIAL_RUNNING" }), row(dws)],
	});
	api.progress.mockResolvedValueOnce(waiting).mockResolvedValue(running);
	api.cancelWaits.mockResolvedValue({ cancelled });
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd, dws]} onClose={vi.fn()} />);

	await click("取消等待（2 个模型）");

	expect(text()).toContain("已取消 " + cancelled + " 个模型的等待");
	expect(text()).toContain("其余模型状态已变化");
	expect(text()).not.toContain("这些模型不会再自动试算");
	expect(text()).toContain("试算中");
	expect(api.progress).toHaveBeenCalledTimes(2);
});

it("disables stale state-dependent actions until a failed manual refresh succeeds", async () => {
	const ready = progress({
		primary: { action: "PUBLISH", label: "发布", hint: null, candidateId: RELEASE, candidateVersion: 4 },
		models: [
			row(dwd, { structure: "READY", data: "TRIAL_PASSED", candidateId: RELEASE }),
			row(dws, { structure: "READY", data: "WAITING_DATA", waitingFor: ["ods_patent"] }),
		],
		candidates: [
			release({
				status: "QUALITY_PASSED",
				allowedActions: ["PUBLISH", "ABANDON_BUILD", "REJECT", "CANCEL_CANDIDATE", "ROLLBACK"],
			}),
		],
	});
	api.progress.mockResolvedValueOnce(ready).mockRejectedValueOnce(new Error("进度暂不可读")).mockResolvedValue(ready);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd, dws]} onClose={vi.fn()} />);

	await click("刷新状态");

	const mutations = [
		"发布",
		"取消等待（1 个模型）",
		"放弃构建（dwd_patent · 发布单 v4）",
		"驳回（dwd_patent · 发布单 v4）",
		"取消发布单（dwd_patent · 发布单 v4）",
		"回滚（dwd_patent · 发布单 v4）",
	];
	for (const label of mutations) {
		expect(button(label)?.disabled).toBe(true);
		await click(label);
	}
	for (const mutation of [api.publishOrdered, api.cancelWaits, api.abandon, api.reject, api.cancel, api.rollback]) {
		expect(mutation).not.toHaveBeenCalled();
	}
	expect(button("重新检查")?.disabled).toBe(false);
	expect(button("刷新状态")?.disabled).toBe(false);
	const checks = api.check.mock.calls.length;
	await click("重新检查");
	expect(api.check).toHaveBeenCalledTimes(checks + 1);
	expect(button("发布")?.disabled).toBe(true);

	await click("刷新状态");
	for (const label of mutations) expect(button(label)?.disabled).toBe(false);
	expect(text()).not.toContain("进度暂不可读");
});

it("blocks whole-release commands until all candidate models are selected", async () => {
	const shared = progress({
		primary: { action: "PUBLISH", label: "发布", hint: null, candidateId: RELEASE, candidateVersion: 4 },
		models: [row(dwd, { structure: "READY", data: "TRIAL_PASSED", candidateId: RELEASE })],
		candidates: [
			release({
				status: "QUALITY_PASSED",
				modelSpecIds: [dwd.id, dws.id],
				allowedActions: ["PUBLISH", "ABANDON_BUILD", "REJECT", "CANCEL_CANDIDATE", "ROLLBACK"],
			}),
		],
	});
	api.progress.mockResolvedValue(shared);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	expect(button("发布")?.disabled).toBe(true);
	expect(text()).toContain("请选中该发布单的全部模型后操作");
	for (const label of [
		"放弃构建（dwd_patent等 2 个模型 · 发布单 v4）",
		"驳回（dwd_patent等 2 个模型 · 发布单 v4）",
		"取消发布单（dwd_patent等 2 个模型 · 发布单 v4）",
		"回滚（dwd_patent等 2 个模型 · 发布单 v4）",
	]) {
		expect(button(label)).toBeUndefined();
	}
	await click("发布");
	expect(api.publishOrdered).not.toHaveBeenCalled();

	api.publishOrdered.mockResolvedValue({ published: [], failure: null, progress: shared });
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd, dws]} onClose={vi.fn()} />);
	expect(button("发布")?.disabled).toBe(false);
	await click("发布");
	expect(api.publishOrdered).toHaveBeenCalledOnce();
	expect(button("取消发布单（dwd_patent等 2 个模型 · 发布单 v4）")).toBeDefined();
});

it("keeps selection-scoped build and wait cancellation available with a wider related release", async () => {
	const wider = release({ modelSpecIds: [dwd.id, dws.id], allowedActions: ["CANCEL_CANDIDATE"] });
	const buildable = progress({ models: [row(dwd)], candidates: [wider] });
	const waiting = progress({
		primary: { action: "NONE", label: "开始构建", hint: null, candidateId: null, candidateVersion: null },
		models: [row(dwd, { structure: "READY", data: "WAITING_DATA", waitingFor: ["ods_patent"] })],
		candidates: [wider],
	});
	api.progress.mockResolvedValueOnce(buildable).mockResolvedValue(waiting);
	api.build.mockResolvedValue({ started: true, structureBuild: null, progress: waiting });
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);

	expect(button("开始构建")?.disabled).toBe(false);
	expect(button("取消发布单（dwd_patent等 2 个模型 · 发布单 v4）")).toBeUndefined();
	await click("开始构建");
	expect(api.build).toHaveBeenCalledWith(PLAN, "idem-1", { environment: "dev", modelSpecIds: [dwd.id] });

	await click("取消等待（1 个模型）");
	expect(api.cancelWaits).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [dwd.id] });
	expect(text()).toContain("已取消 1 个模型的等待");
	expect(text()).not.toContain("其余模型状态已变化");
});

vi.mock("./useModelingAccess", async (original) => ({
	...(await original<typeof import("./useModelingAccess")>()),
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: true } }),
}));

it("identifies releases with the same version and confirms the complete rollback scope", async () => {
	const second = "30000000-0000-0000-0000-000000000002";
	const dimension = model("10000000-0000-0000-0000-000000000003", "dim_patent_type");
	api.progress.mockResolvedValue(
		progress({
			primary: { action: "NONE", label: "已发布", hint: null, candidateId: null, candidateVersion: null },
			models: [
				row(dwd, { data: "PUBLISHED", candidateId: RELEASE }),
				row(dws, { data: "PUBLISHED", candidateId: second }),
				row(dimension, { data: "PUBLISHED", candidateId: second }),
			],
			candidates: [
				release({ version: 7, status: "PUBLISHED", allowedActions: ["ROLLBACK"] }),
				release({
					id: second,
					version: 7,
					status: "PUBLISHED",
					modelSpecIds: [dws.id, dimension.id],
					allowedActions: ["ROLLBACK"],
				}),
			],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd, dws, dimension]} onClose={vi.fn()} />);
	const labels = Array.from(document.querySelectorAll('[role="menuitem"]')).map((item) => item.textContent);
	expect(labels).toEqual([
		"重新检查",
		"刷新状态",
		"回滚（dwd_patent · 发布单 v7）",
		"回滚（dws_patent_month等 2 个模型 · 发布单 v7）",
	]);
	vi.mocked(window.confirm).mockReturnValueOnce(false);
	await click("回滚（dws_patent_month等 2 个模型 · 发布单 v7）");
	expect(api.rollback).not.toHaveBeenCalled();
	expect(window.confirm).toHaveBeenLastCalledWith(
		expect.stringContaining("模型：dws_patent_month、dim_patent_type。执行环境：dev。"),
	);
	await click("回滚（dws_patent_month等 2 个模型 · 发布单 v7）");
	expect(api.rollback).toHaveBeenCalledExactlyOnceWith(PLAN, { id: second, version: 7 }, "idem-1", "从模型工作台构建");
});

it.each([true, false])(
	"distinguishes approved from published and respects publish permission (%s)",
	async (canPublish) => {
		api.progress.mockResolvedValue(
			progress({
				primary: {
					action: canPublish ? "PUBLISH" : "NONE",
					label: "发布",
					hint: canPublish ? "审核通过，可以发布" : "等待有发布职责的人员继续发布",
					candidateId: RELEASE,
					candidateVersion: 4,
				},
				models: [row(dwd, { structure: "READY", data: "TRIAL_PASSED", candidateId: RELEASE })],
				candidates: [release({ status: "APPROVED", allowedActions: canPublish ? ["PUBLISH"] : [] })],
			}),
		);
		await render(<ModelReleaseProgressDialog canMaintain mode="release" models={[dwd]} onClose={vi.fn()} />);
		expect(text()).toContain("已审核，待发布");
		expect(text()).not.toContain("· 已通过");
		expect(button("发布")?.disabled).toBe(!canPublish);
		if (canPublish) {
			await click("发布");
			expect(api.publishOrdered).toHaveBeenCalledTimes(1);
		} else {
			expect(api.publishOrdered).not.toHaveBeenCalled();
		}
	},
);

it("shows the backend current state and an actionable upstream failure", async () => {
	api.progress.mockResolvedValue(
		progress({
			models: [
				row(dwd, {
					structure: "READY",
					data: "WAITING_DATA",
					waitingFor: ["ods_quality_issue_v2"],
					progress: {
						state: "NEEDS_ATTENTION",
						reasonCode: "MODEL_UPSTREAM_INGESTION_FAILED",
						message: "上游 ods_quality_issue_v2：字段超长，拒绝 1 行",
						taskId: null,
						executionId: null,
						observedAt: null,
						upstreams: [
							{
								modelSpecId: "ods",
								tableName: "ods_quality_issue_v2",
								state: "NEEDS_ATTENTION",
								reasonCode: "ODS_ROWS_REJECTED",
								message: "字段超长，拒绝 1 行",
								taskId: 48,
								executionId: 71,
							},
						],
					},
				}),
			],
		}),
	);
	await render(<ModelReleaseProgressDialog canMaintain models={[dwd]} onClose={vi.fn()} />);
	expect(text()).toContain("需处理");
	expect(text()).toContain("字段超长，拒绝 1 行");
	expect(document.body.querySelector('a[href="#/foundation/data-sources/access/48"]')).not.toBeNull();
});
