// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ImportDeliveryCandidate } from "@/api/modelImportDeliveryApi";
import type { ReleaseProgress } from "@/api/modelReleaseProgressApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelReleaseProgressDialog } from "./ModelReleaseProgressDialog";
import { ReverseImportDeliveryReview } from "./ReverseImportDeliveryReview";
import { RELEASE_ACTION_LABELS } from "./releaseActions";

const api = vi.hoisted(() => ({
	progress: vi.fn(),
	approve: vi.fn(),
	publish: vi.fn(),
	publishOrdered: vi.fn(),
	check: vi.fn(),
}));
vi.mock("@/api/modelReleaseProgressApi", () => ({
	getReleaseProgress: api.progress,
	startReleaseProgressBuild: vi.fn(),
	publishReleaseProgress: api.publishOrdered,
}));
vi.mock("@/api/modelSpecApi", () => ({
	approveReleaseCandidateReview: api.approve,
	publishReleaseCandidate: api.publish,
	checkModels: api.check,
	abandonReleaseCandidateBuild: vi.fn(),
	cancelBuildWaits: vi.fn(),
	cancelReleaseCandidate: vi.fn(),
	rejectReleaseCandidateReview: vi.fn(),
	retryReleaseCandidate: vi.fn(),
	retryReleaseCandidateRegistration: vi.fn(),
	rollbackReleaseCandidate: vi.fn(),
	runReleaseCandidateQuality: vi.fn(),
	startModelPublicationIntent: vi.fn(),
	submitReleaseCandidateReview: vi.fn(),
}));
vi.mock("react-router", () => ({
	Link: ({ children }: { children: ReactNode }) => <span>{children}</span>,
}));
vi.mock("./DeliveryContainer", () => ({
	DeliveryContainer: ({ children }: { children: ReactNode }) => <section>{children}</section>,
}));
vi.mock("@/components/table", () => ({
	CompactTable: () => <div />,
}));
vi.mock("./ModelCheckSummary", () => ({
	CHECK_CATEGORY_LABELS: {},
	ModelCheckSummary: () => <div />,
}));
vi.mock("./PrototypePrimitives", () => ({
	Button: ({
		children,
		disabled,
		onClick,
		title,
	}: {
		children: ReactNode;
		disabled?: boolean;
		onClick?: () => void;
		title?: string;
	}) => (
		<button type="button" disabled={disabled} onClick={onClick} title={title}>
			{children}
		</button>
	),
	RequestState: ({ title, description }: { title: string; description?: string }) => (
		<p>
			{title}
			{description}
		</p>
	),
}));
vi.mock("./services/planningProjectionService", () => ({
	normalizeModelingRequestFailure: (error: Error) => ({ message: error.message }),
}));

const PLAN = "plan";
const CANDIDATE = "release";
const models = [
	{
		id: "model-a",
		planId: PLAN,
		name: "模型A",
		revision: 1,
		status: "DRAFT",
		contractVersion: 2,
		compatibilityMode: "CANONICAL",
	},
	{
		id: "model-b",
		planId: PLAN,
		name: "模型B",
		revision: 1,
		status: "DRAFT",
		contractVersion: 2,
		compatibilityMode: "CANONICAL",
	},
] as ModelSpecView[];
const review = models.map((model) => ({
	modelSpecId: model.id,
	submittedRevision: 1,
	currentRevision: 1,
	name: model.name,
	changed: false,
}));
const candidate = (patch: Record<string, unknown> = {}) => ({
	id: CANDIDATE,
	version: 4,
	status: "REVIEW_PENDING",
	origin: "BATCH_WORKBENCH",
	environment: "dev",
	modelSpecIds: models.map((model) => model.id),
	modelCount: 2,
	excludedModelIds: [],
	review,
	reviewRequired: true,
	submittedBy: "submitter",
	allowedActions: ["APPROVE", "REJECT"],
	primaryBlocker: null,
	...patch,
});
const progress = (action = "APPROVE", patch: Record<string, unknown> = {}) =>
	({
		environment: "dev",
		summary: "发布单进度",
		primary: {
			action,
			label: action === "APPROVE" ? "通过并发布" : "发布",
			hint: null,
			candidateId: CANDIDATE,
			candidateVersion: 4,
		},
		models: models.map((model) => ({
			modelSpecId: model.id,
			modelName: model.name,
			revision: 1,
			structure: "READY",
			data: "REVIEWING",
			candidateId: CANDIDATE,
			waitingFor: [],
			note: null,
		})),
		candidates: [candidate()],
		...patch,
	}) as ReleaseProgress;

let root: Root;
let container: HTMLDivElement;
const button = (label: string) =>
	Array.from(container.querySelectorAll("button")).find((item) => item.textContent === label);
async function render(element: ReactNode) {
	await act(async () => root.render(element));
}
async function click(label: string) {
	const target = button(label);
	expect(target, label).toBeDefined();
	await act(async () => target?.click());
}
async function reason(value: string) {
	const input = container.querySelector<HTMLInputElement>('input:not([type="checkbox"])');
	expect(input).not.toBeNull();
	await act(async () => {
		Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, value);
		input?.dispatchEvent(new Event("input", { bubbles: true }));
	});
}
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
	Object.values(api).forEach((mock) => mock.mockReset());
	api.progress.mockResolvedValue(progress());
	api.check.mockResolvedValue({ canBuild: true, general: [], models: [] });
	vi.stubGlobal("crypto", { randomUUID: () => "request-key" });
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
	vi.unstubAllGlobals();
});

it("uses one set of labels for review and publication commands", () => {
	expect(RELEASE_ACTION_LABELS).toMatchObject({
		SUBMIT_REVIEW: "提交审核",
		APPROVE: "通过并发布",
		REJECT: "驳回",
		PUBLISH: "发布",
		ROLLBACK: "回滚",
		CANCEL_CANDIDATE: "取消发布单",
	});
});

it("does not imply mandatory review for a batch when review is disabled", async () => {
	await render(
		<ReverseImportDeliveryReview
			candidate={
				candidate({
					status: "REVIEW_PENDING",
					reviewRequired: false,
					allowedActions: ["PUBLISH"],
				}) as ImportDeliveryCandidate
			}
			busy={false}
			onCommand={vi.fn()}
		/>,
	);
	expect(container.textContent).not.toMatch(/待审核|审核范围|尚未审核|提交审核|通过并发布/);
	expect(container.textContent).toContain("待发布");
	expect(button("模型范围与质量概况")).toBeDefined();
	expect(button("发布")).toBeDefined();
});

it("approves and publishes a batch's retained models through the allowed command", async () => {
	const command = vi.fn().mockResolvedValue(undefined);
	await render(
		<ReverseImportDeliveryReview candidate={candidate() as ImportDeliveryCandidate} busy={false} onCommand={command} />,
	);
	await click("审核范围与质量概况");
	await act(async () => container.querySelector<HTMLInputElement>('[aria-label="保留 模型B"]')?.click());
	await reason("核对完成");
	await click("通过并发布");
	expect(command).toHaveBeenCalledWith("APPROVE", "核对完成", ["model-b"]);
});

it("sends the excluded models when approving an ordinary multi-model release", async () => {
	await render(<ModelReleaseProgressDialog models={models} canMaintain mode="release" onClose={vi.fn()} />);
	const excluded = container.querySelector<HTMLInputElement>('[aria-label="本次不发布 模型B"]');
	expect(excluded).not.toBeNull();
	await act(async () => excluded?.click());
	await click("通过并发布");
	expect(api.approve).toHaveBeenCalledWith(PLAN, { id: CANDIDATE, version: 4 }, "request-key", "从模型工作台发布", [
		"model-b",
	]);
});

it("keeps at least one model in the ordinary approval scope", async () => {
	await render(<ModelReleaseProgressDialog models={models} canMaintain mode="release" onClose={vi.fn()} />);
	for (const name of ["模型A", "模型B"]) {
		const input = container.querySelector<HTMLInputElement>(`[aria-label="本次不发布 ${name}"]`);
		expect(input).not.toBeNull();
		await act(async () => input?.click());
	}
	expect(button("通过并发布")?.disabled).toBe(true);
	expect(api.approve).not.toHaveBeenCalled();
});

it("reloads saved approval and follows the server's publication retry after a failed response", async () => {
	const approved = progress("PUBLISH", {
		candidates: [candidate({ version: 5, status: "APPROVED", allowedActions: ["PUBLISH"] })],
		primary: {
			action: "PUBLISH",
			label: "发布",
			hint: "审核已保存，可继续发布",
			candidateId: CANDIDATE,
			candidateVersion: 5,
		},
	});
	api.progress.mockResolvedValueOnce(progress()).mockResolvedValue(approved);
	api.approve.mockRejectedValue(new Error("审核已保存，发布未完成"));
	await render(<ModelReleaseProgressDialog models={models} canMaintain mode="release" onClose={vi.fn()} />);
	await click("通过并发布");
	expect(container.textContent).toContain("审核已保存，发布未完成");
	expect(button("发布")?.disabled).toBe(false);
	api.publishOrdered.mockResolvedValue({ published: [], failure: null, progress: approved });
	await click("发布");
	expect(api.publishOrdered).toHaveBeenCalledWith(PLAN, "request-key", {
		environment: expect.any(String),
		modelSpecIds: models.map((model) => model.id),
		reason: "从模型工作台发布",
	});
	expect(api.publish).not.toHaveBeenCalled();
});

it("keeps the server's direct publish action for a historical pending release with review disabled", async () => {
	api.progress.mockResolvedValue(
		progress("PUBLISH", {
			candidates: [candidate({ reviewRequired: false, allowedActions: ["PUBLISH"] })],
		}),
	);
	await render(<ModelReleaseProgressDialog models={models} canMaintain mode="release" onClose={vi.fn()} />);
	expect(container.querySelector('[aria-label="本次不发布 模型B"]')).toBeNull();
	expect(container.textContent).toContain("待发布");
	expect(container.textContent).not.toContain("待审核");
	api.publishOrdered.mockResolvedValue({ published: [], failure: null, progress: progress("PUBLISH") });
	await click("发布");
	expect(api.publishOrdered).toHaveBeenCalled();
	expect(api.approve).not.toHaveBeenCalled();
});
