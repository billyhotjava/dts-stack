import { lazy, Suspense, useEffect, useMemo, useRef, useState } from "react";
import type { DbtDraftFile } from "@/api/dbtImplementationDraftApi";
import type {
	ModelAuthoringCommit,
	ModelAuthoringContext,
	ModelAuthoringProjectionNode,
	ModelAuthoringValidation,
} from "@/api/modelAuthoringApi";
import { getDbtImplementationPreview } from "@/api/modelImplementationTransitionApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { DbtEditorFocusLocation } from "./DbtCodeEditor";
import { DbtFileTypeIcon, DbtProjectFiles } from "./DbtProjectFiles";
import { dbtDraftStatusLabel } from "./dbtCodeEditorContract";
import { isReadOnlyProjectPath } from "./dbtProjectFileOperations";
import { hasStaleAuthoringImplementation } from "./modelAuthoringDraftLifecycle";
import { ModelCodeEditorActions } from "./ModelCodeEditorActions";
import { ModelCompactSecondaryActions } from "./ModelCompactEditorActions";
import type { WorkbenchDialog } from "./ModelWorkbenchDialog";
import { modelingCapabilityReasonsText, modelingCapabilityReasonText, rawNodeKindText } from "./modelingWorkbenchMode";
import { OfflineMaintenanceNotice } from "./OfflineMaintenanceNotice";
import { Button, RequestState, Status } from "./PrototypePrimitives";
import { SuggestedIngestionActionButton } from "./SuggestedIngestionActionButton";
import type { SuggestedIngestionAction } from "./services/planningProjectionService";

const LazyDbtCodeEditor = lazy(() => import("./DbtCodeEditor").then((module) => ({ default: module.DbtCodeEditor })));

const isManagedDependencyPath = (path: string) => path.replace(/\\/g, "/").startsWith("models/.dts_dependencies/");
const VALID_PHYSICAL_NAME = /^[a-z][a-z0-9_]{0,62}$/;

const provenanceLabel = (context: ModelAuthoringContext | null) => {
	switch (context?.provenance.origin) {
		case "SYSTEM_GENERATED":
			return "平台生成";
		case "MANUAL_CODE":
			return "手工代码";
		case "DBT_ZIP_IMPORT":
			return "dbt 工程导入";
		default:
			return context?.maintainedBy === "OFFLINE_DBT" ? "dbt 工程导入" : "SQL 模型";
	}
};

const coverageLabel = (coverage?: string) => {
	switch (coverage) {
		case "FULL":
			return "支持双向可视化";
		case "PARTIAL":
			return "部分可视化映射";
		case "NONE":
			return "SQL 代码驱动";
		default:
			return "SQL 模式";
	}
};

function resolvePrimaryModelPath(
	files: DbtDraftFile[],
	context: ModelAuthoringContext | null,
	physicalName: string,
	modelName: string,
): string {
	if (!files.length) return "";
	const fileSet = new Set(files.map((item) => item.path));
	for (const managed of context?.projection?.managedPaths || []) {
		if (managed && fileSet.has(managed) && !isManagedDependencyPath(managed)) return managed;
	}
	for (const raw of context?.projection?.rawNodes || []) {
		if (raw.sourcePath && fileSet.has(raw.sourcePath) && !isManagedDependencyPath(raw.sourcePath)) {
			return raw.sourcePath;
		}
	}
	for (const input of context?.implementation?.inputs || []) {
		if ("generatorType" in input && typeof input.config?.resourcePath === "string") {
			const resourcePath = input.config.resourcePath;
			if (fileSet.has(resourcePath)) return resourcePath;
		}
	}
	const candidates = [physicalName, modelName].map((value) => value.trim().toLowerCase()).filter(Boolean);
	for (const candidate of candidates) {
		const exact = files.find(
			(file) => !isManagedDependencyPath(file.path) && file.path.toLowerCase().endsWith(`/${candidate}.sql`),
		);
		if (exact) return exact.path;
	}
	const firstModelSql = files.find(
		(file) =>
			!isManagedDependencyPath(file.path) &&
			file.path.startsWith("models/") &&
			file.path.toLowerCase().endsWith(".sql"),
	);
	if (firstModelSql) return firstModelSql.path;
	const anySql = files.find((file) => !isManagedDependencyPath(file.path) && file.path.toLowerCase().endsWith(".sql"));
	return anySql?.path || files[0]?.path || "";
}

export type AdvancedDbtWorkspaceProps = {
	model: ModelSpecView;
	context: ModelAuthoringContext | null;
	files: DbtDraftFile[];
	savedFiles?: DbtDraftFile[];
	validation: ModelAuthoringValidation | null;
	commit: ModelAuthoringCommit | null;
	dirty: boolean;
	busy: string;
	conflict: boolean;
	failure: string;
	suggestedIngestionAction?: SuggestedIngestionAction | null;
	initialTargetPhysicalName?: string;
	initialFocusNode?: ModelAuthoringProjectionNode | null;
	canMaintain: boolean;
	onBack: () => void;
	onCreate: (targetPhysicalName: string) => void;
	onAutoCreate?: (targetPhysicalName: string) => void;
	onTransferred?: () => void;
	onFilesChange: (files: DbtDraftFile[]) => void;
	onSave: () => void;
	onValidate: () => void;
	onCommit: () => void;
	onSubmit?: () => void;
	onNext?: () => void;
	onPrevious?: () => void;
	onDialog?: (dialog: Exclude<WorkbenchDialog, null>) => void;
	onGoToGraph?: () => void;
	onRefresh?: () => void;
	onRemoveModel?: () => void;
};

export function AdvancedDbtWorkspace(props: AdvancedDbtWorkspaceProps) {
	const {
		model,
		context,
		files,
		savedFiles,
		validation,
		commit,
		dirty,
		busy,
		conflict,
		failure,
		suggestedIngestionAction,
		initialTargetPhysicalName = "",
		initialFocusNode,
		canMaintain,
		onBack,
		onCreate,
		onAutoCreate,
		onTransferred,
		onFilesChange,
		onSave,
		onValidate,
		onCommit,
		onSubmit,
		onNext,
		onPrevious,
		onDialog,
		onGoToGraph,
		onRefresh,
		onRemoveModel,
	} = props;

	const draft = context?.openDraft || null;
	const staleImplementation = hasStaleAuthoringImplementation(context);
	const projection = context?.projection || null;
	const filePolicy = context?.filePolicy?.schemaVersion === 1 ? context.filePolicy : null;

	const [selectedPath, setSelectedPath] = useState("");
	const [targetPhysicalName, setTargetPhysicalName] = useState(initialTargetPhysicalName.trim());
	const [diagnosticFocus, setDiagnosticFocus] = useState<DbtEditorFocusLocation | null>(null);
	const [previewFiles, setPreviewFiles] = useState<DbtDraftFile[]>([]);
	const [previewLoading, setPreviewLoading] = useState(false);
	const [bottomTab, setBottomTab] = useState<"diagnostics" | "projection">("diagnostics");
	const autoCreateKeyRef = useRef("");
	const lastScopeRef = useRef("");

	const activeFiles = draft ? files : previewFiles;
	const baseline = draft ? (savedFiles ?? draft.sourceBundle?.files ?? []) : previewFiles;
	const scopeId = `${context?.model.id || model.id}/${draft?.draftId || "preview"}`;
	const projectKey = draft?.sourceBundle?.projectKey || "";

	const primaryModelPath = useMemo(
		() => resolvePrimaryModelPath(activeFiles, context, targetPhysicalName || initialTargetPhysicalName, model.name),
		[activeFiles, context, initialTargetPhysicalName, model.name, targetPhysicalName],
	);

	useEffect(() => {
		const scopeChanged = lastScopeRef.current !== scopeId;
		if (scopeChanged && activeFiles.length) {
			lastScopeRef.current = scopeId;
			if (!initialFocusNode?.sourcePath) {
				setSelectedPath(primaryModelPath || activeFiles[0]?.path || "");
				return;
			}
		}
		if (selectedPath && activeFiles.some((file) => file.path === selectedPath)) return;
		setSelectedPath(primaryModelPath || activeFiles[0]?.path || "");
	}, [activeFiles, initialFocusNode?.sourcePath, primaryModelPath, scopeId, selectedPath]);

	// biome-ignore lint/correctness/useExhaustiveDependencies: switching to another model must reset the target even when its name is identical.
	useEffect(() => {
		setTargetPhysicalName(initialTargetPhysicalName.trim());
	}, [initialTargetPhysicalName, model.id]);

	useEffect(() => {
		if (!initialFocusNode?.sourcePath) return;
		setSelectedPath(initialFocusNode.sourcePath);
		setDiagnosticFocus({
			path: initialFocusNode.sourcePath,
			line: initialFocusNode.line || 1,
			column: initialFocusNode.column || 1,
			token: Date.now(),
		});
	}, [initialFocusNode]);

	// Auto-initialize an authoring draft when entering Code Mode on an editable DRAFT model so the user lands directly in the SQL IDE.
	useEffect(() => {
		if (!onAutoCreate) return;
		if (!context || context.model.id !== model.id || draft || context.publishedForkRequired) return;
		if (!canMaintain || conflict || failure || busy) return;
		const candidate = (targetPhysicalName || initialTargetPhysicalName || model.name || "").trim();
		const readyToAutoOpen = Boolean(context.implementation) || VALID_PHYSICAL_NAME.test(candidate);
		if (!readyToAutoOpen) return;
		const key = `${model.id}:${context.model.revision}`;
		if (autoCreateKeyRef.current === key) return;
		autoCreateKeyRef.current = key;
		onAutoCreate(context.implementation ? "" : candidate);
	}, [
		busy,
		canMaintain,
		conflict,
		context,
		draft,
		failure,
		initialTargetPhysicalName,
		model.id,
		model.name,
		onAutoCreate,
		targetPhysicalName,
	]);

	// Load read-only dbt file preview for published models or view-only sessions when no open draft exists.
	useEffect(() => {
		const implRev = context?.implementation?.implementationRevision;
		const modelRev = context?.model.revision;
		if (draft || !context || context.model.id !== model.id || !implRev || !modelRev) {
			setPreviewFiles([]);
			setPreviewLoading(false);
			return;
		}
		if (!context.publishedForkRequired && canMaintain && onAutoCreate) {
			return;
		}
		let cancelled = false;
		setPreviewLoading(true);
		getDbtImplementationPreview(model.id, { modelRevision: modelRev, implementationRevision: implRev })
			.then((preview) => {
				if (cancelled) return;
				setPreviewFiles(preview.files.map(({ path, content }) => ({ path, content })));
			})
			.catch(() => {
				if (!cancelled) setPreviewFiles([]);
			})
			.finally(() => {
				if (!cancelled) setPreviewLoading(false);
			});
		return () => {
			cancelled = true;
		};
	}, [
		canMaintain,
		context,
		context?.implementation?.implementationRevision,
		context?.model.id,
		context?.model.revision,
		context?.publishedForkRequired,
		draft,
		model.id,
		onAutoCreate,
	]);

	const selectedFile = activeFiles.find((file) => file.path === selectedPath) || null;
	const selectedFileManaged = Boolean(selectedFile && isManagedDependencyPath(selectedFile.path));
	const canEditImplementation = Boolean(
		canMaintain &&
			context?.model.id === model.id &&
			draft?.modelSpecId === model.id &&
			context.allowedActions.includes("EDIT_IMPLEMENTATION") &&
			draft.state !== "COMMITTED" &&
			!conflict &&
			!staleImplementation &&
			!busy,
	);
	const diagnostics = [
		...(validation?.implementationValidation?.diagnostics || []),
		...(validation?.projectionIssues || []),
	];
	const totalIssueCount = (validation?.modelIssues.length || 0) + diagnostics.length;

	useEffect(() => {
		if (validation) setBottomTab("diagnostics");
	}, [validation]);

	const diagnosticsFor = (path: string) => diagnostics.filter((item) => item.path === path);
	const draftStatus = draft
		? dbtDraftStatusLabel({
				conflict,
				dirty,
				committed: draft.state === "COMMITTED",
				validated: draft.state === "VALIDATED",
			})
		: context?.publishedForkRequired
			? "已发布只读"
			: busy === "load" || busy === "create"
				? "准备中…"
				: "待初始化";
	const firstImplementation = !context?.implementation;
	const projectionReasons = (projection?.reasons || []).filter(
		(reason) => reason !== "MODEL_AUTHORING_PROJECTION_NOT_PREPARED" && reason !== "MODEL_AUTHORING_PROJECTION_PENDING",
	);

	return (
		<section aria-label="模型代码视图" className="dmx-advanced-dbt-workspace">
			<ModelCodeEditorActions
				model={model}
				context={context}
				files={files}
				validation={validation}
				commit={commit}
				dirty={dirty}
				busy={busy}
				conflict={conflict || staleImplementation}
				failure={failure}
				canMaintain={canMaintain}
				initialTargetPhysicalName={targetPhysicalName}
				onBack={onBack}
				onCreate={onCreate}
				onFilesChange={onFilesChange}
				onSave={onSave}
				onValidate={onValidate}
				onCommit={onCommit}
				onSubmit={onSubmit}
				onNext={onNext}
				onPrevious={onPrevious}
			/>
			{onDialog ? (
				<ModelCompactSecondaryActions
					persisted
					busy={Boolean(busy)}
					canMaintain={canMaintain}
					readOnly={!canEditImplementation}
					canonical={model.compatibilityMode === "CANONICAL"}
					onGoToGraph={onGoToGraph}
					onDialog={onDialog}
					onRefresh={onRefresh || (() => undefined)}
					onRemoveModel={onRemoveModel}
				/>
			) : null}

			<header className="dmx-mode-bar dmx-advanced-dbt-header">
				<div className="dmx-mode-bar__left">
					{/* biome-ignore lint/a11y/useSemanticElements: this is a styled navigation switch rather than a form fieldset. */}
					<div aria-label="模型表现模式" className="dmx-workbench-mode-switch" role="group">
						<button
							type="button"
							className="dmx-mode-switch__btn"
							aria-label="返回可视化模式"
							title="返回可视化模式"
							onClick={onBack}
						>
							<svg aria-hidden="true" viewBox="0 0 16 16" width="13" height="13" fill="none">
								<rect x="2" y="2.5" width="5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
								<rect x="9" y="2.5" width="5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
								<rect x="2" y="9" width="12" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
							</svg>
							<span>可视化模式</span>
						</button>
						<button type="button" className="dmx-mode-switch__btn active" aria-pressed="true">
							<svg aria-hidden="true" viewBox="0 0 16 16" width="13" height="13" fill="none">
								<path
									d="M5.2 4.5L2 8l3.2 3.5M10.8 4.5L14 8l-3.2 3.5M9.2 3l-2.4 10"
									stroke="currentColor"
									strokeWidth="1.35"
									strokeLinecap="round"
									strokeLinejoin="round"
								/>
							</svg>
							<span>代码模式</span>
						</button>
					</div>
					<div className="dmx-mode-bar__identity">
						<strong>SQL / dbt 工程编辑器</strong>
						<span>
							{model.name} · V{context?.model.revision || model.revision}
						</span>
					</div>
				</div>
				<div className="dmx-mode-bar__meta">
					{context ? <span className="dmx-mode-bar__chip">来源：{provenanceLabel(context)}</span> : null}
					{projection ? <span className="dmx-mode-bar__chip">{coverageLabel(projection.coverage)}</span> : null}
					<Status tone={conflict ? "danger" : dirty ? "warning" : draft?.state === "COMMITTED" ? "success" : "info"}>
						{draftStatus}
					</Status>
				</div>
			</header>

			<OfflineMaintenanceNotice
				canMaintain={canMaintain}
				maintainedBy={context?.maintainedBy}
				modelSpecId={model.id}
				onTransferred={onTransferred}
			/>

			{context?.publishedForkRequired && !draft ? (
				<output className="dmx-provenance-banner dmx-provenance-banner--published">
					<span className="dmx-provenance-banner__badge">已发布版本</span>
					<span className="dmx-provenance-banner__text">
						当前展示已发布模型的只读 SQL 代码。如需调整加工逻辑，请创建新草稿版本后再编辑。
					</span>
					{canMaintain ? (
						<Button
							primary
							disabled={Boolean(busy) || !context.allowedActions.includes("FORK_DRAFT")}
							onClick={() => onCreate(targetPhysicalName.trim())}
						>
							{busy === "create" ? "创建中…" : "创建新草稿版本"}
						</Button>
					) : null}
				</output>
			) : null}

			{failure ? (
				<div className="dmx-inline-error" role="alert">
					<div>{failure}</div>
					{suggestedIngestionAction ? (
						<div style={{ marginTop: 8 }}>
							<SuggestedIngestionActionButton action={suggestedIngestionAction} />
						</div>
					) : null}
				</div>
			) : null}
			{staleImplementation &&
			canMaintain &&
			context?.model.id === model.id &&
			context.allowedActions.includes("EDIT_IMPLEMENTATION") ? (
				<div className="dmx-provenance-banner">
					<span className="dmx-provenance-banner__text">新草稿将使用当前已提交的加工配置。</span>
					<Button
						primary
						disabled={Boolean(busy) || dirty}
						title={dirty ? "当前还有未保存的修改" : undefined}
						onClick={() => onCreate("")}
					>
						{busy === "create" ? "创建中…" : "从最新加工配置创建新草稿"}
					</Button>
				</div>
			) : null}

			{(busy === "load" || busy === "create" || previewLoading) && !draft && !activeFiles.length ? (
				<RequestState
					kind="loading"
					title={busy === "create" ? "正在初始化 SQL 编辑工作区…" : "正在读取模型 SQL 工程文件…"}
				/>
			) : !context ? (
				<RequestState description={failure || "服务端未返回模型编辑环境。"} kind="error" title="代码视图读取失败" />
			) : !draft && !activeFiles.length ? (
				<div className="dmx-advanced-dbt-intro">
					<div className="dmx-advanced-dbt-intro__body">
						<h3>{context.publishedForkRequired ? "创建新草稿版本以编辑 SQL" : "初始化模型 SQL 工程"}</h3>
						<p>
							{firstImplementation
								? "首次使用 SQL 模式编写加工逻辑前，请确认目标物理表英文名，系统将为您生成标准 dbt 模型文件结构。"
								: context.publishedForkRequired
									? "当前版本已发布，创建新草稿版本后即可在线编辑并校验 SQL 代码。"
									: "点击下方按钮打开当前模型的 dbt SQL 工程草稿。"}
						</p>
						{firstImplementation ? (
							<label className="dmx-form-field--wide">
								<span className="required">目标物理表名</span>
								<input
									aria-label="目标物理表名"
									disabled={Boolean(busy) || !canMaintain}
									maxLength={63}
									onChange={(event) => setTargetPhysicalName(event.target.value)}
									placeholder="例如 biz_dwd_project_follow_up"
									value={targetPhysicalName}
								/>
							</label>
						) : null}
						<div>
							<Button
								disabled={!canMaintain || Boolean(busy)}
								onClick={() => onCreate(targetPhysicalName.trim())}
								primary
							>
								{busy === "create" ? "创建中…" : context.publishedForkRequired ? "创建新草稿版本" : "开始编辑"}
							</Button>
						</div>
					</div>
				</div>
			) : (
				<div className="dmx-dbt-ide-shell">
					<div className="dmx-dbt-editor">
						<DbtProjectFiles
							key={scopeId}
							files={activeFiles}
							savedFiles={baseline}
							selectedPath={selectedPath}
							primaryModelPath={primaryModelPath}
							projectName={projectKey}
							policy={filePolicy}
							editable={canEditImplementation}
							scopeId={scopeId}
							onFilesChange={onFilesChange}
							onSelect={(path, location) => {
								setSelectedPath(path);
								setDiagnosticFocus(location ? { path, ...location, token: Date.now() } : null);
							}}
							renderEditor={(currentFile, actions) => {
								const segments = currentFile.path.split("/");
								const fileReadOnly =
									!canEditImplementation || isReadOnlyProjectPath(currentFile.path, filePolicy?.immutablePathPrefixes);
								return (
									<>
										<header className="dmx-ide-breadcrumb-bar">
											<nav className="dmx-ide-breadcrumbs" aria-label="当前文件路径">
												<span className="dmx-ide-breadcrumbs__root">{projectKey || "dbt_project"}</span>
												{segments.map((segment, index) => {
													const isLast = index === segments.length - 1;
													return (
														<span key={`${index}:${segment}`} className="dmx-ide-breadcrumbs__segment">
															<span className="dmx-ide-breadcrumbs__sep">›</span>
															{isLast ? (
																<strong className="dmx-ide-breadcrumbs__current">
																	<DbtFileTypeIcon
																		path={currentFile.path}
																		primary={currentFile.path === primaryModelPath}
																	/>
																	<span>{segment}</span>
																</strong>
															) : (
																<span>{segment}</span>
															)}
														</span>
													);
												})}
												{selectedFileManaged ? (
													<span className="dmx-ide-pill dmx-ide-pill--readonly">系统依赖 · 只读</span>
												) : fileReadOnly ? (
													<span className="dmx-ide-pill dmx-ide-pill--readonly">只读</span>
												) : null}
											</nav>
											<div className="dmx-ide-editor-actions">
												{draft ? (
													<button type="button" className="dmx-ide-toolbar-btn" onClick={actions.showChanges}>
														⇄ 与上次保存比较
													</button>
												) : null}
												{actions.canDelete ? (
													<>
														<button type="button" className="dmx-ide-toolbar-btn" onClick={actions.requestRename}>
															重命名
														</button>
														<button
															type="button"
															className="dmx-ide-toolbar-btn dmx-ide-toolbar-btn--danger"
															onClick={actions.requestDelete}
														>
															删除文件
														</button>
													</>
												) : null}
											</div>
										</header>
										<Suspense
											fallback={
												<textarea aria-label={`编辑 ${currentFile.path}`} disabled value={currentFile.content} />
											}
										>
											<LazyDbtCodeEditor
												key={`${scopeId}:${currentFile.path}`}
												scopeId={scopeId}
												content={currentFile.content}
												diagnostics={diagnosticsFor(currentFile.path)}
												focusLocation={diagnosticFocus}
												path={currentFile.path}
												onChange={(content) =>
													onFilesChange(
														files.map((file) => (file.path === currentFile.path ? { ...file, content } : file)),
													)
												}
												onSave={onSave}
												readOnly={fileReadOnly}
											/>
										</Suspense>
									</>
								);
							}}
						/>
					</div>

					<section className="dmx-ide-bottom-panel" aria-label="代码质量与映射状态">
						<div className="dmx-ide-bottom-panel__tabs" role="tablist">
							<button
								type="button"
								role="tab"
								aria-selected={bottomTab === "diagnostics"}
								className={`dmx-ide-bottom-tab${bottomTab === "diagnostics" ? " is-active" : ""}`}
								onClick={() => setBottomTab("diagnostics")}
							>
								<span>校验与质量</span>
								{validation ? (
									<span
										className={`dmx-ide-count-pill ${totalIssueCount > 0 ? "dmx-ide-count-pill--warn" : "dmx-ide-count-pill--ok"}`}
									>
										{totalIssueCount > 0 ? totalIssueCount : "通过"}
									</span>
								) : null}
							</button>
							<button
								type="button"
								role="tab"
								aria-selected={bottomTab === "projection"}
								className={`dmx-ide-bottom-tab${bottomTab === "projection" ? " is-active" : ""}`}
								onClick={() => setBottomTab("projection")}
							>
								<span>可视化映射与节点</span>
								{projection?.rawNodes.length ? (
									<span className="dmx-ide-count-pill">{projection.rawNodes.length}</span>
								) : null}
							</button>
							{primaryModelPath && selectedPath !== primaryModelPath ? (
								<button type="button" className="dmx-ide-bottom-jump" onClick={() => setSelectedPath(primaryModelPath)}>
									定位主模型 SQL ({primaryModelPath.split("/").pop()})
								</button>
							) : null}
						</div>

						{bottomTab === "diagnostics" ? (
							<div className="dmx-ide-bottom-panel__body">
								{validation ? (
									<div className="dmx-dbt-diagnostics">
										{validation.modelIssues.map((item) => (
											<div key={`${item.code}:${item.field}`}>
												<Status tone="danger">模型定义</Status>
												<b>{item.field}</b>
												<p>
													{item.message} <code>{item.code}</code>
												</p>
											</div>
										))}
										{diagnostics.map((item, index) => (
											<div key={`${item.code}:${index}`}>
												<Status tone={item.severity === "ERROR" ? "danger" : "warning"}>
													{item.severity === "ERROR" ? "错误" : "提示"}
												</Status>
												<b>{modelingCapabilityReasonText(item.code)}</b>
												<span>
													{item.path || item.modelUniqueId || "—"} · <code>{item.code}</code>
												</span>
												<p>{item.message}</p>
												{item.path && Number.isInteger(item.line) && Number(item.line) > 0 ? (
													<Button
														onClick={() => {
															setSelectedPath(item.path as string);
															setDiagnosticFocus({
																path: item.path as string,
																line: Number(item.line),
																column: Number(item.column) > 0 ? Number(item.column) : 1,
																token: Date.now(),
															});
														}}
														type="link"
													>
														定位到第 {item.line} 行
													</Button>
												) : null}
											</div>
										))}
										{!validation.modelIssues.length && !diagnostics.length ? (
											<div className="dmx-ide-bottom-empty dmx-ide-bottom-empty--ok">
												<Status tone="success">校验通过</Status>
												<span>当前 SQL 语法、依赖引用与模型结构均已通过静态检查，可直接点击「提交加工配置」。</span>
											</div>
										) : null}
									</div>
								) : (
									<div className="dmx-ide-bottom-empty">
										<span>&lt;/&gt;</span>
										<span>
											编写或修改 SQL 后，点击顶部「保存草稿」或「校验」查看语法、字段契约与依赖检查结果（支持 Ctrl/Cmd +
											S 快捷保存）。
										</span>
									</div>
								)}
							</div>
						) : (
							<div className="dmx-ide-bottom-panel__body">
								{projectionReasons.length ? (
									<p className="dmx-ide-projection-summary">{modelingCapabilityReasonsText(projectionReasons)}</p>
								) : (
									<p className="dmx-ide-projection-summary">
										当前 SQL 节点结构清晰，可在可视化模式与代码模式之间协同查看。
									</p>
								)}
								{projection?.rawNodes.length ? (
									<div className="dmx-ide-raw-nodes">
										{projection.rawNodes.map((node) => (
											<div key={node.nodeId} className="dmx-ide-raw-node-item">
												<code>{node.sourcePath || node.nodeId}</code>
												<span className="dmx-ide-pill">{rawNodeKindText(node.kind)}</span>
												{node.sourcePath ? (
													<Button
														type="link"
														onClick={() => {
															setSelectedPath(node.sourcePath as string);
															setDiagnosticFocus({
																path: node.sourcePath as string,
																line: node.line || 1,
																column: node.column || 1,
																token: Date.now(),
															});
														}}
													>
														打开文件
													</Button>
												) : null}
											</div>
										))}
									</div>
								) : null}
							</div>
						)}
					</section>
				</div>
			)}

			{commit ? (
				<div className="dmx-capability-note">
					加工已提交：模型 V{commit.receipt.modelRevision}，加工 V{commit.receipt.implementationRevision}，制品{" "}
					{commit.receipt.artifactCount} 个。
				</div>
			) : null}
		</section>
	);
}
