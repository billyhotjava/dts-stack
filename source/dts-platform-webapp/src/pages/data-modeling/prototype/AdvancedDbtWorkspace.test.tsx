// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { DbtDraftFile } from "@/api/dbtImplementationDraftApi";
import type { ModelAuthoringContext } from "@/api/modelAuthoringApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { AdvancedDbtWorkspace, type AdvancedDbtWorkspaceProps } from "./AdvancedDbtWorkspace";

const getPreviewMock = vi.fn();

vi.mock("@/api/modelImplementationTransitionApi", async () => {
	const actual = await vi.importActual<typeof import("@/api/modelImplementationTransitionApi")>(
		"@/api/modelImplementationTransitionApi",
	);
	return {
		...actual,
		getDbtImplementationPreview: (...args: unknown[]) => getPreviewMock(...args),
	};
});

vi.mock("./DbtCodeEditor", () => ({
	DbtCodeEditor: ({
		path,
		content,
		readOnly,
		onChange,
	}: {
		path: string;
		content: string;
		readOnly: boolean;
		onChange: (content: string) => void;
	}) => (
		<textarea
			aria-label={`编辑 ${path}`}
			disabled={readOnly}
			onInput={(event) => onChange(event.currentTarget.value)}
			value={content}
		/>
	),
}));

const model = {
	id: "10000000-0000-0000-0000-000000000092",
	name: "biz_ads_patent_board",
	status: "DRAFT",
	revision: 3,
	checksum: "a".repeat(64),
	implementationMode: "DBT_MANAGED",
} as ModelSpecView;

const files: DbtDraftFile[] = [
	{ path: "dbt_project.yml", content: "name: patent_reverse_model\nversion: '1.0'\n" },
	{ path: "models/.dts_dependencies/source.sql", content: "select 1" },
	{ path: "models/ads/biz_ads_patent_board.sql", content: "select project_id" },
];

const context = (patch: Partial<ModelAuthoringContext> = {}): ModelAuthoringContext => ({
	model,
	implementation: null,
	provenance: { origin: "DBT_ZIP_IMPORT", sourceKind: "FROZEN_SOURCE_BUNDLE", lossless: true },
	projection: {
		coverage: "PARTIAL",
		lossless: false,
		managedPaths: ["models/ads/biz_ads_patent_board.sql"],
		rawNodes: [
			{
				nodeId: "raw-1",
				kind: "RAW_SQL",
				editable: true,
				sourcePath: "models/ads/biz_ads_patent_board.sql",
				line: 1,
			},
		],
		reasons: [],
	},
	openDraft: {
		draftId: "draft-92",
		planId: "plan-92",
		modelSpecId: model.id,
		baseModelRevision: 3,
		baseModelChecksum: model.checksum,
		state: "DRAFT",
		etag: "etag-1",
		expiresAt: "2026-09-01T00:00:00Z",
		sourceBundle: null,
	},
	allowedActions: ["OPEN_VISUAL", "OPEN_CODE", "EDIT_MODEL", "EDIT_IMPLEMENTATION", "SAVE", "VALIDATE", "COMMIT"],
	publishedForkRequired: false,
	...patch,
});

const props = (patch: Partial<AdvancedDbtWorkspaceProps> = {}): AdvancedDbtWorkspaceProps => ({
	model,
	context: context(),
	files,
	savedFiles: files,
	validation: null,
	commit: null,
	dirty: false,
	busy: "",
	conflict: false,
	failure: "",
	canMaintain: true,
	onBack: vi.fn(),
	onCreate: vi.fn(),
	onFilesChange: vi.fn(),
	onSave: vi.fn(),
	onValidate: vi.fn(),
	onCommit: vi.fn(),
	...patch,
});

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	getPreviewMock.mockReset();
	getPreviewMock.mockResolvedValue({ files: [] });
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

const render = async (value: AdvancedDbtWorkspaceProps) =>
	act(async () => root.render(<AdvancedDbtWorkspace {...value} />));

describe("AdvancedDbtWorkspace unified authoring view", () => {
	it("returns from code view to visual mode via the unified segmented switch", async () => {
		const value = props();
		await render(value);
		const backButton = container.querySelector<HTMLButtonElement>('button[aria-label="返回可视化模式"]');
		expect(backButton).not.toBeNull();
		act(() => backButton?.click());
		expect(value.onBack).toHaveBeenCalledTimes(1);
	});

	it("auto-focuses the model primary SQL file instead of dbt_project.yml and tracks modified badges", async () => {
		const modifiedFiles: DbtDraftFile[] = [
			files[0],
			files[1],
			{ path: "models/ads/biz_ads_patent_board.sql", content: "select project_id, project_name" },
		];
		const value = props({ dirty: true, files: modifiedFiles, savedFiles: files });
		await render(value);

		// Automatically opens the primary model SQL file rather than alphabetically first dbt_project.yml
		const editor = container.querySelector<HTMLTextAreaElement>(
			'textarea[aria-label="编辑 models/ads/biz_ads_patent_board.sql"]',
		);
		expect(editor).not.toBeNull();
		expect(editor?.disabled).toBe(false);

		// Displays dbt Studio style project root & M status badge for modified files
		expect(container.textContent).toContain("patent_reverse_model");
		expect(container.textContent).toContain("未保存变更");
		expect(container.querySelector(".dmx-ide-status-badge--m")?.textContent).toBe("M");

		act(() => {
			if (!editor) return;
			const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set;
			setter?.call(editor, "select project_id, patent_title");
			editor.dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(value.onFilesChange).toHaveBeenCalledWith([
			files[0],
			files[1],
			{ path: "models/ads/biz_ads_patent_board.sql", content: "select project_id, patent_title" },
		]);
	});

	it("allows direct online SQL editing for OFFLINE_DBT imported models with non-blocking provenance guidance", async () => {
		const value = props({
			context: context({
				maintainedBy: "OFFLINE_DBT",
			}),
		});
		await render(value);
		expect(container.textContent).toContain("dbt 工程导入");
		expect(container.textContent).toContain("提交加工配置后将自动转为平台维护");
		const editor = container.querySelector<HTMLTextAreaElement>(
			'textarea[aria-label="编辑 models/ads/biz_ads_patent_board.sql"]',
		);
		expect(editor?.disabled).toBe(false);
	});

	it("auto-initializes an authoring draft when entering code view on an editable DRAFT model", async () => {
		const onAutoCreate = vi.fn();
		const value = props({
			context: context({
				openDraft: null,
				implementation: {
					id: "impl-1",
					implementationRevision: 1,
					implementationChecksum: "c".repeat(64),
				} as ModelAuthoringContext["implementation"],
			}),
			files: [],
			onAutoCreate,
		});
		await render(value);
		expect(onAutoCreate).toHaveBeenCalledTimes(1);
	});

	it("offers an explicit new draft for a stale implementation without modifying the old files", async () => {
		const openDraft = {
			...context().openDraft!,
			baseImplementationRevision: 2,
			baseImplementationChecksum: "b".repeat(64),
		};
		const value = props({
			context: context({
				openDraft,
				implementation: {
					id: "impl-1",
					implementationRevision: 3,
					implementationChecksum: "c".repeat(64),
				} as ModelAuthoringContext["implementation"],
			}),
			onAutoCreate: vi.fn(),
			onSubmit: vi.fn(),
		});
		const button = (label: string) =>
			Array.from(container.querySelectorAll<HTMLButtonElement>("button")).find((item) => item.textContent === label);
		const newDraftLabel = "从最新加工配置创建新草稿";
		await render(value);
		expect(value.onAutoCreate).not.toHaveBeenCalled();
		expect(button("提交加工配置")?.disabled).toBe(true);
		expect(container.querySelector<HTMLTextAreaElement>('textarea[aria-label="编辑 models/ads/biz_ads_patent_board.sql"]')?.disabled).toBe(true);
		expect(button(newDraftLabel)?.disabled).toBe(false);
		act(() => button(newDraftLabel)?.click());
		expect(value.onCreate).toHaveBeenCalledWith("");
		expect(value.onSave).not.toHaveBeenCalled();
		expect(value.onFilesChange).not.toHaveBeenCalled();

		await render({ ...value, dirty: true });
		expect(button(newDraftLabel)?.disabled).toBe(true);
		await render({ ...value, canMaintain: false });
		expect(button(newDraftLabel)).toBeUndefined();
		await render({ ...value, context: { ...value.context!, allowedActions: ["OPEN_CODE", "EDIT_MODEL", "SAVE"] } });
		expect(button(newDraftLabel)).toBeUndefined();
	});

	it("keeps system dependencies immutable and uses the shared lifecycle callbacks", async () => {
		const value = props({
			dirty: true,
			validation: {
				modelIssues: [],
				projectionIssues: [],
				implementationValidation: {
					draftId: "draft-92",
					state: "VALIDATED",
					etag: "etag-2",
					expiresAt: "2026-09-01T00:00:00Z",
					validatedChecksum: "b".repeat(64),
					diagnostics: [],
					proposedStructure: [],
				},
			},
		});
		await render(value);
		// Expand .dts_dependencies folder first, then click source.sql
		const depDirButton = container.querySelector<HTMLButtonElement>(
			'button[aria-label="选择目录 models/.dts_dependencies"]',
		);
		expect(depDirButton).not.toBeNull();
		await act(async () => depDirButton?.click());

		const dependencyButton = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("系统依赖"),
		);
		expect(dependencyButton).toBeDefined();
		await act(async () => dependencyButton?.click());
		expect(
			container.querySelector<HTMLTextAreaElement>('textarea[aria-label="编辑 models/.dts_dependencies/source.sql"]')
				?.disabled,
		).toBe(true);
		const byText = (text: string) =>
			Array.from(container.querySelectorAll("button")).find((item) => item.textContent?.replace(/\s/g, "") === text);
		act(() => byText("保存草稿")?.click());
		act(() => byText("校验")?.click());
		expect(value.onSave).toHaveBeenCalledTimes(1);
		expect(value.onValidate).toHaveBeenCalledTimes(1);
		expect(byText("提交加工配置")?.hasAttribute("disabled")).toBe(true);
	});

	it("shows published fork action, previews read-only SQL files, and never exposes ownership takeover", async () => {
		getPreviewMock.mockResolvedValue({
			files: [
				{
					path: "models/ads/biz_ads_patent_board.sql",
					content: "select * from dwd_patent",
					checksum: "1",
					nodeKind: "MODEL",
					artifactTypes: [],
				},
			],
		});
		const value = props({
			context: context({
				openDraft: null,
				publishedForkRequired: true,
				implementation: {
					id: "impl-1",
					implementationRevision: 2,
					implementationChecksum: "c".repeat(64),
				} as ModelAuthoringContext["implementation"],
				allowedActions: ["OPEN_VISUAL", "OPEN_CODE", "FORK_DRAFT"],
			}),
			files: [],
		});
		await render(value);
		await act(async () => {
			await Promise.resolve();
		});
		expect(container.textContent).toContain("创建新草稿版本");
		expect(container.textContent).not.toContain("接管代码实现");
		expect(container.textContent).not.toContain("所有权");
		const previewEditor = container.querySelector<HTMLTextAreaElement>(
			'textarea[aria-label="编辑 models/ads/biz_ads_patent_board.sql"]',
		);
		expect(previewEditor).not.toBeNull();
		expect(previewEditor?.disabled).toBe(true);
	});

	it("shows projection diagnostics and blocks commit while the shared model snapshot is invalid", async () => {
		const value = props({
			validation: {
				modelIssues: [
					{ code: "MODEL_SPEC_NAME_REQUIRED", field: "name", severity: "ERROR", message: "请填写模型名称" },
				],
				projectionIssues: [
					{
						code: "MODEL_AUTHORING_PROJECTION_ALIAS_UNAVAILABLE",
						severity: "WARNING",
						message: "请在代码视图检查表达式",
					},
				],
				implementationValidation: {
					draftId: "draft-92",
					state: "VALIDATED",
					etag: "etag-2",
					expiresAt: "2026-09-01T00:00:00Z",
					validatedChecksum: "b".repeat(64),
					diagnostics: [],
					proposedStructure: [],
				},
			},
		});
		await render(value);

		expect(container.textContent).toContain("请填写模型名称");
		expect(container.textContent).toContain("MODEL_AUTHORING_PROJECTION_ALIAS_UNAVAILABLE");
		const commit = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("提交加工配置"),
		);
		expect(commit?.hasAttribute("disabled")).toBe(true);
	});

	it("enables one-click submit in code mode when unified onSubmit handler is wired", async () => {
		const onSubmit = vi.fn();
		const value = props({
			dirty: true,
			onSubmit,
		});
		await render(value);
		const submit = Array.from(container.querySelectorAll("button")).find(
			(item) => item.textContent?.replace(/\s/g, "") === "提交加工配置",
		);
		expect(submit).toBeDefined();
		expect(submit?.hasAttribute("disabled")).toBe(false);
		await act(async () => submit?.click());
		expect(onSubmit).toHaveBeenCalledTimes(1);
	});
});
