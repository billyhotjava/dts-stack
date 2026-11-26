// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { ReverseModelingPage } from "./ReverseModelingPage";

const mocks = vi.hoisted(() => ({
	authorization: vi.fn(),
	context: vi.fn(),
	plan: vi.fn(),
	importContext: vi.fn(),
	keyMappings: vi.fn(),
	runPreviewJob: vi.fn(),
	inspectionBegin: null as null | ((planId: string) => void),
	inspectionComplete: null as null | ((next: DbtArchiveInspection) => void),
}));

vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: mocks.authorization }));
vi.mock("@/api/modelSpecApi", () => ({
	getModelSpecCreationContext: mocks.context,
	initializeModelSpecCreationContext: vi.fn(),
}));
vi.mock("@/api/warehousePlanApi", () => ({ getWarehousePlan: mocks.plan }));
vi.mock("@/api/services/modelingImportContextService", () => ({
	loadModelingImportContext: mocks.importContext,
	listModelingImportContexts: vi.fn().mockResolvedValue({
		writable: true,
		plans: [{ id: "plan-info", code: "INFO", name: "信息部" }],
	}),
}));
vi.mock("@/api/modelSpecImportApi", () => ({
	listMyModelSpecImportPreviewJobs: vi.fn().mockResolvedValue([]),
	getModelSpecImportKeyMappings: mocks.keyMappings,
	previewPackageReference: (inspection: DbtArchiveInspection) => ({ modelPackage: inspection.package }),
	isApplyOutcomeUnknown: () => false,
}));
vi.mock("./services/importPreviewJob", () => ({
	runPreviewJob: mocks.runPreviewJob,
	followPreviewJob: vi.fn(),
	isActivePreviewJob: () => false,
	PreviewJobCancelled: class PreviewJobCancelled extends Error {},
	previewJobProgressText: () => "",
}));
vi.mock("./useReverseImportInspection", () => ({
	useReverseImportInspection: ({
		onBegin,
		onComplete,
	}: {
		onBegin: (planId: string) => void;
		onComplete: (next: DbtArchiveInspection) => void;
	}) => {
		mocks.inspectionBegin = onBegin;
		mocks.inspectionComplete = onComplete;
		return {
			job: null,
			jobId: "",
			available: true,
			start: async () => {
				onBegin("plan-info");
			},
			resume: vi.fn(),
			cancel: vi.fn(),
		};
	},
}));
vi.mock("./useImportUpstreamFloors", () => ({
	useImportUpstreamFloors: () => ({ floors: {}, loading: false, error: "", retry: vi.fn() }),
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./ReverseImportOfflineKit", () => ({ ReverseImportOfflineKit: () => null }));
vi.mock("./ReverseImportDeliveryHistory", () => ({ ReverseImportDeliveryHistory: () => null }));
vi.mock("./ReverseImportWorksheets", () => ({ ReverseImportWorksheets: () => null }));
vi.mock("./ReverseImportSemanticsTable", () => ({ ImportSemanticsTable: () => null }));
vi.mock("./ReverseImportGenerateStep", () => ({ GenerateStep: () => null }));

const makeInspection = (domainCodes: string[], checksum = "sha256:test"): DbtArchiveInspection =>
	({
		inspectionProof: "proof-1",
		compatibility: { importProjection: "READY", materialization: "CERTIFIED" },
		package: {
			packageChecksum: checksum,
			dbt: { projectName: "quality_ncr_analytics" },
			sources: [],
			models: domainCodes.map((domainCode, idx) => ({
				dbtUniqueId: `model.quality_ncr_analytics.dim_${idx}`,
				name: `dim_${idx}`,
				columns: [{ name: "id" }],
				dependencies: [],
				semantics: {
					modelType: "DIMENSION",
					layer: "DWD",
					domainCode,
					displayName: `维度_${idx}`,
				},
			})),
		},
		report: {
			packageProfile: "ARTIFACT_RICH",
			summary: {
				discovered: domainCodes.length,
				technicalOnly: 0,
				eligible: domainCodes.length,
				requiresMapping: 0,
				blocked: 0,
			},
			candidates: domainCodes.map((_, idx) => ({
				dbtUniqueId: `model.quality_ncr_analytics.dim_${idx}`,
				eligibility: "ELIGIBLE",
				diagnosticCodes: [],
			})),
			diagnostics: [],
		},
	}) as unknown as DbtArchiveInspection;

describe("ReverseModelingPage remembered domain handling", () => {
	let host: HTMLDivElement;
	let root: Root;
	let client: QueryClient;

	const findButton = (label: string) =>
		Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.trim() === label) as
			| HTMLButtonElement
			| undefined;

	const setSelect = async (selector: string, value: string) => {
		const el = host.querySelector<HTMLSelectElement>(selector);
		expect(el, `select ${selector}`).not.toBeNull();
		await act(async () => {
			if (!el) return;
			el.value = value;
			el.dispatchEvent(new Event("change", { bubbles: true }));
		});
	};

	const renderAndInspect = async (inspection: DbtArchiveInspection) => {
		await act(async () =>
			root.render(
				<QueryClientProvider client={client}>
					<MemoryRouter>
						<ReverseModelingPage
							route={{ workspace: "dimensions", view: "reverse", title: "逆向建模", description: "" }}
						/>
					</MemoryRouter>
				</QueryClientProvider>,
			),
		);
		await act(async () => findButton("快速开始")?.click());
		await act(async () => {
			mocks.inspectionBegin?.("plan-info");
			mocks.inspectionComplete?.(inspection);
		});
	};

	beforeEach(() => {
		vi.clearAllMocks();
		mocks.authorization.mockReturnValue({
			data: {
				canModel: true,
				canSelectDepartment: false,
				departmentCode: "INFO",
				departments: [{ code: "INFO", name: "信息部" }],
			},
		});
		mocks.context.mockResolvedValue({ departmentCode: "INFO", writable: true, planId: "plan-info" });
		mocks.plan.mockResolvedValue({ id: "plan-info", code: "INFO", name: "信息部", lifecycleStatus: "DRAFT" });
		mocks.importContext.mockResolvedValue({
			domains: [
				{ domainId: "d-project", code: "PROJECT_DOMAIN", name: "项目管理域" },
				{ domainId: "d-quality", code: "QA_DOMAIN", name: "质量管理数据域" },
			],
			sources: [],
			businessProcesses: [],
			dataMarts: [],
			subjectDomains: [],
			dimensionDefinitions: [],
		});
		mocks.runPreviewJob.mockResolvedValue({
			runId: "run-1",
			previewHash: "hash-1",
			status: "PREVIEWED",
			summary: { create: 1, update: 0, skip: 0, conflict: 0, blocked: 0 },
			items: [],
		});
		Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
		client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
		host = document.createElement("div");
		document.body.append(host);
		root = createRoot(host);
	});

	afterEach(async () => {
		await act(async () => root.unmount());
		client.clear();
		host.remove();
	});

	it("promotes a single remembered domain mapping into whole-package settings so switching batch domain takes effect in preview", async () => {
		mocks.keyMappings.mockResolvedValue({ DOMAIN: { QUALITY: "d-project" } });
		await renderAndInspect(makeInspection(["QUALITY", "QUALITY"]));

		await vi.waitFor(() => {
			expect(host.querySelector<HTMLSelectElement>('select[aria-label="整包数据域"]')?.value).toBe("d-project");
		});
		const groupSection = host.querySelector<HTMLDetailsElement>('details[aria-label="分组差异设置（可选）"]');
		expect(groupSection?.open).toBe(false);
		expect(groupSection?.textContent).toContain("全部沿用整包设置");

		await setSelect('select[aria-label="整包数据域"]', "d-quality");
		await setSelect('select[aria-label="整包发布密级"]', "INTERNAL");

		await vi.waitFor(() => expect(findButton("生成预览")?.disabled).toBe(false));
		await act(async () => findButton("生成预览")?.click());

		expect(mocks.runPreviewJob).toHaveBeenCalledTimes(1);
		const payload = mocks.runPreviewJob.mock.calls[0][0];
		expect(payload.context.domainMappings).toEqual({ QUALITY: "d-quality" });
		expect(payload.semanticOverrides.map((item: { domainId?: string }) => item.domainId)).toEqual([
			"d-quality",
			"d-quality",
		]);
	});

	it("auto-opens multi-domain remembered overrides and lets a whole-package domain change supersede them", async () => {
		mocks.keyMappings.mockResolvedValue({ DOMAIN: { QUALITY: "d-quality", PROJECT: "d-project" } });
		await renderAndInspect(makeInspection(["QUALITY", "PROJECT"], "sha256:multi"));

		await vi.waitFor(() => {
			const section = host.querySelector<HTMLDetailsElement>('details[aria-label="分组差异设置（可选）"]');
			expect(section?.open).toBe(true);
			expect(section?.textContent).toContain("已单独设置 2 组");
		});

		await setSelect('select[aria-label="整包数据域"]', "d-quality");
		await setSelect('select[aria-label="整包发布密级"]', "INTERNAL");

		await vi.waitFor(() => {
			const section = host.querySelector<HTMLDetailsElement>('details[aria-label="分组差异设置（可选）"]');
			expect(section?.textContent).toContain("全部沿用整包设置");
		});
		await vi.waitFor(() => expect(findButton("生成预览")?.disabled).toBe(false));
		await act(async () => findButton("生成预览")?.click());

		const payload = mocks.runPreviewJob.mock.calls[0][0];
		expect(payload.context.domainMappings).toEqual({ QUALITY: "d-quality", PROJECT: "d-quality" });
		expect(payload.semanticOverrides.map((item: { domainId?: string }) => item.domainId)).toEqual([
			"d-quality",
			"d-quality",
		]);
	});

	it("preserves an explicit in-session group override when whole-package domain changes", async () => {
		mocks.keyMappings.mockResolvedValue({ DOMAIN: { QUALITY: "d-quality", PROJECT: "d-project" } });
		await renderAndInspect(makeInspection(["QUALITY", "PROJECT"], "sha256:explicit"));

		await vi.waitFor(() => {
			expect(host.querySelector<HTMLSelectElement>('select[aria-label="数据域键 PROJECT"]')?.value).toBe("d-project");
		});
		// Explicitly edit PROJECT inside 分组差异设置 -> now pinned in-session
		await setSelect('select[aria-label="数据域键 PROJECT"]', "d-project");
		// Now change whole-package domain to d-quality -> clears remembered QUALITY, keeps explicit PROJECT
		await setSelect('select[aria-label="整包数据域"]', "d-quality");
		await setSelect('select[aria-label="整包发布密级"]', "INTERNAL");

		await vi.waitFor(() => expect(findButton("生成预览")?.disabled).toBe(false));
		await act(async () => findButton("生成预览")?.click());

		const payload = mocks.runPreviewJob.mock.calls[0][0];
		expect(payload.context.domainMappings).toEqual({ QUALITY: "d-quality", PROJECT: "d-project" });
		expect(payload.semanticOverrides.map((item: { domainId?: string }) => item.domainId)).toEqual([
			"d-quality",
			"d-project",
		]);
	});
});
