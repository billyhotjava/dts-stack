// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ReleaseProgress, ReleaseProgressModel } from "@/api/modelReleaseProgressApi";
import type { ModelCheckResult } from "@/api/modelSpecApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelProgressStatusLine, progressPhrase } from "./ModelProgressStatusLine";

const api = vi.hoisted(() => ({ progress: vi.fn(), check: vi.fn() }));

vi.mock("@/api/modelReleaseProgressApi", () => ({ getReleaseProgress: api.progress }));
vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	checkModels: api.check,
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
const ID = "10000000-0000-0000-0000-000000000001";
const model = (revision = 3) =>
	({
		id: ID,
		planId: PLAN,
		name: "dwd_patent",
		revision,
		checksum: `c${revision}`,
		status: "DRAFT",
	}) as unknown as ModelSpecView;
const row = (patch: Partial<ReleaseProgressModel> = {}): ReleaseProgressModel => ({
	modelSpecId: ID,
	modelName: "dwd_patent",
	revision: 3,
	structure: "NONE",
	data: "NONE",
	waitingFor: [],
	candidateId: null,
	note: null,
	...patch,
});
const progress = (models: ReleaseProgressModel[]): ReleaseProgress => ({
	environment: "dev",
	summary: "",
	primary: { action: "NONE", label: "", hint: null, candidateId: null, candidateVersion: null },
	models,
	candidates: [],
});
const check = (issues: ModelCheckResult["models"][number]["issues"] = []) =>
	({
		checksum: "check-1",
		checkedAt: "2026-11-03T01:00:00Z",
		canBuild: !issues.some((issue) => issue.blocking),
		waitingForData: false,
		counts: issues.length ? { MODEL_CHANGE: issues.length } : {},
		models: [
			{
				modelSpecId: ID,
				modelName: "dwd_patent",
				revision: 3,
				implementationRevision: 1,
				targetTable: "dwd_patent",
				targetAction: "CREATE",
				issues,
			},
		],
		general: [],
		plan: { canStart: true, blockers: [], orderedEntries: [] },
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
const text = () => (document.body.textContent || "").replace(/\s/g, "");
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
type Props = Parameters<typeof ModelProgressStatusLine>[0];
const defaults = (): Props => ({
	model: model(),
	dirty: false,
	uncommittedDraft: false,
	canMaintain: true,
	onOpenRelease: vi.fn(),
});
const render = async (props: Partial<Props> = {}) => {
	const merged = { ...defaults(), ...props };
	await act(async () => root.render(<ModelProgressStatusLine {...merged} />));
	await flush();
	return merged;
};

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	api.progress.mockReset().mockResolvedValue(progress([row()]));
	api.check.mockReset().mockResolvedValue(check());
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
	vi.useRealTimers();
});

it("reads the progress of the open model and opens the dialog from the line", async () => {
	api.progress.mockResolvedValue(progress([row({ structure: "READY", data: "TRIAL_RUNNING" })]));
	const props = await render();

	expect(api.progress).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [ID] });
	expect(api.check).not.toHaveBeenCalled();
	await click("r3 · 试算中");
	expect(props.onOpenRelease).toHaveBeenCalled();
});

it("points a model that waits for ODS data to data access", async () => {
	api.progress.mockResolvedValue(
		progress([row({ structure: "READY", data: "WAITING_DATA", waitingFor: ["ods_patent_register"] })]),
	);
	await render();

	const link = document.body.querySelector("a");
	expect(link?.getAttribute("href")).toBe("/foundation/data-sources");
	expect(text()).toContain("r3·表已建·等待ods_patent_register接入数据，接入后需单独发起数据运行");
});

it("says unsaved or unsubmitted changes before any progress", async () => {
	await render({ dirty: true });
	expect(text()).toContain("r3·有修改未保存");
	await render({ uncommittedDraft: true });
	expect(text()).toContain("r3·加工配置未提交");
	await render({ model: null });
	expect(text()).toContain("草稿·未保存");
});

it("checks on request and lists the problems behind a failed check", async () => {
	api.check.mockResolvedValue(
		check([{ category: "MODEL_CHANGE", code: "SQL_REFERENCE", message: "引用了不存在的表 ods_x", blocking: true }]),
	);
	await render();
	expect(text()).toContain("r3·未构建");

	await click("检查");
	expect(api.check).toHaveBeenCalledWith(PLAN, { environment: "dev", modelSpecIds: [ID] });
	expect(text()).toContain("r3·检查未通过（1项）");
	expect(text()).not.toContain("引用了不存在的表");

	await click("r3 · 检查未通过（1 项）");
	expect(text()).toContain("引用了不存在的表ods_x");
});

it("checks a submitted processing by itself, but not a saved definition", async () => {
	await render({ implementationRevision: 1 });
	expect(api.check).not.toHaveBeenCalled();

	await render({ model: model(4), implementationRevision: 2 });
	expect(api.check).toHaveBeenCalledTimes(1);
	expect(text()).toContain("r4·已检查，未构建");

	// Saving the definition raises the model revision only, and makes the earlier check out of date.
	await render({ model: model(5), implementationRevision: 2 });
	expect(api.check).toHaveBeenCalledTimes(1);
	expect(text()).toContain("r5·未构建");

	// While the context reloads the revision is unknown; that is not a submit.
	await render({ model: model(5), implementationRevision: 0 });
	await render({ model: model(5), implementationRevision: 2 });
	expect(api.check).toHaveBeenCalledTimes(1);

	await render({ model: model(6), implementationRevision: 3, uncommittedDraft: true });
	expect(api.check).toHaveBeenCalledTimes(1);
});

it("does not offer the check to readers", async () => {
	await render({ canMaintain: false });
	expect(text()).toContain("r3·未构建");
	expect(button("检查")).toBeUndefined();
});

it("asks to build again after the model changed", async () => {
	api.progress.mockResolvedValue(progress([row({ structure: "READY", data: "OUTDATED" })]));
	await render();
	expect(text()).toContain("r3·模型已修改，待重新构建");
});

it("keeps reading while a trial runs", async () => {
	vi.useFakeTimers();
	api.progress
		.mockResolvedValueOnce(progress([row({ structure: "READY", data: "TRIAL_RUNNING" })]))
		.mockResolvedValueOnce(progress([row({ structure: "READY", data: "TRIAL_PASSED" })]));
	await render();

	await act(async () => {
		vi.advanceTimersByTime(5000);
	});
	await flush();
	expect(api.progress).toHaveBeenCalledTimes(2);
	expect(text()).toContain("r3·试算通过，可发布");
	await act(async () => {
		vi.advanceTimersByTime(60000);
	});
	expect(api.progress).toHaveBeenCalledTimes(2);
});

it("leaves the wording to the check while nothing is built", () => {
	expect(progressPhrase(null)).toBeNull();
	expect(progressPhrase(row())).toBeNull();
	expect(progressPhrase(row({ data: "OUTDATED" }))).toBeNull();
	expect(progressPhrase(row({ structure: "READY" }))).toBe("表已建，未试算");
	expect(progressPhrase(row({ structure: "FAILED" }))).toBe("建表失败");
	expect(progressPhrase(row({ structure: "READY", data: "PUBLISHED" }))).toBe("已发布");
});

it("re-reads progress when submitted processing changes without a design revision change", async () => {
	api.progress
		.mockResolvedValueOnce(progress([row({ structure: "READY", data: "TRIAL_PASSED" })]))
		.mockResolvedValueOnce(progress([row({ structure: "READY", data: "OUTDATED" })]));
	await render({ implementationRevision: 1 });
	expect(text()).toContain("试算通过，可发布");

	await render({ implementationRevision: 2 });
	expect(api.progress).toHaveBeenCalledTimes(2);
	expect(text()).toContain("已检查，待重新构建");
	expect(text()).not.toContain("试算通过，可发布");
});

it("does not show an earlier build result when the new processing progress cannot be read", async () => {
	api.progress
		.mockResolvedValueOnce(progress([row({ structure: "READY", data: "TRIAL_PASSED" })]))
		.mockRejectedValueOnce(new Error("offline"));
	api.check.mockRejectedValue(new Error("check unavailable"));
	await render({ implementationRevision: 1 });
	await render({ implementationRevision: 2 });

	expect(text()).not.toContain("试算通过，可发布");
	expect(text()).toContain("检查失败，点此重试");
});
