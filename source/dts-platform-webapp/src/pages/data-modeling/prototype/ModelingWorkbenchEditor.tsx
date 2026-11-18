import type {
	ModelAuthoringContext,
	ModelAuthoringProjectionNode,
	ModelAuthoringValidation,
} from "@/api/modelAuthoringApi";
import { selectedModelingDepartment } from "@/api/modelingAccessApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecField, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ConceptDimensionForm } from "./ConceptDimensionForm";
import { ModelAuthoringDiagnostics } from "./ModelAuthoringDiagnostics";
import { ModelCompactEditorActions } from "./ModelCompactEditorActions";
import { ModelDefinitionForm, type ModelDesignSection } from "./ModelDefinitionForm";
import { ModelDesignSections } from "./ModelDesignSections";
import { ModelFieldDisplayProvider } from "./ModelFieldDisplayPreferences";
import { ModelImplementationForm } from "./ModelImplementationForm";
import { UPSTREAM_SCOPE_HINTS } from "./ModelLogicalDependencies";
import { ModelWizardEditorActions } from "./ModelWizardEditorActions";
import type { WorkbenchDialog } from "./ModelWorkbenchDialog";
import { DEFAULT_DESIGN_SECTION } from "./modelDesignSections";
import { isConceptDimensionDraft } from "./modelWorkbenchPresentation";
import { Button } from "./PrototypePrimitives";
import {
	isModelSpecDraft,
	MODEL_KIND_CONFIG,
	type ModelDraft,
	type ModelDraftValidationErrors,
	type ModelWorkbenchContext,
} from "./services/modelWorkbenchService";
import "./modeling-workbench.css";
import {
	type ModelingWorkbenchView,
	modelingCapabilityReasonText,
	rawNodeKindText,
} from "./modelingWorkbenchMode";

const ignoreSectionChange = (_section: ModelDesignSection) => undefined;

export type ModelingWorkbenchEditorProps = {
	compact?: boolean;
	/** Chosen in the workbench tab row (URL `section`); defaults to the field list. */
	designSection?: ModelDesignSection;
	onDesignSectionChange?: (section: ModelDesignSection) => void;
	onEditDefinition?: () => void;
	onEditImplementation?: () => void;
	definitionOnly?: boolean;
	draft: ModelDraft;
	context: ModelWorkbenchContext;
	dimensionDefinitions: DimensionDefinitionView[];
	dimensionDefinitionFailure: string;
	currentOwnerId: string;
	selectedModel: ModelSpecView | null;
	authoringContext: ModelAuthoringContext | null;
	authoringFailure: string;
	authoringValidation: ModelAuthoringValidation | null;
	authoringBusy: string;
	authoringConflict: boolean;
	canMaintain: boolean;
	readOnly: boolean;
	saving: boolean;
	dirty: boolean;
	validationErrors: ModelDraftValidationErrors;
	failureMessage: string;
	editorAccessMessage: string;
	fieldRowIds: string[];
	materializationRefreshKey?: number;
	view: ModelingWorkbenchView;
	onViewChange: (view: ModelingWorkbenchView) => void;
	onChange: (draft: ModelDraft) => void;
	onSave: () => void;
	onStash: () => void;
	onSubmitImplementation: () => void;
	onNext: () => void;
	onPrevious: () => void;
	onValidateAuthoring: () => void;
	onCommitAuthoring: () => void;
	onForkPublished: () => void;
	onOpenRawNode: (node: ModelAuthoringProjectionNode) => void;
	onConfirmDimension?: () => void;
	onRefresh: () => void;
	onDialog: (dialog: Exclude<WorkbenchDialog, null>) => void;
	onGoToGraph?: () => void;
	onRemoveModel?: () => void;
	onAddFields: (count: number) => void;
	onRemoveBlankFields: () => void;
	onUpdateField: (index: number, patch: Partial<ModelSpecField>) => void;
	onDeleteField: (index: number) => void;
	onStandardChange: (index: number, value: string) => void;
	onSourcesChanged: (sources: WarehousePlanSourceBindingView[], planId: string) => void;
	onImportExcelFields?: (fields: ModelSpecField[]) => void;
};

export function ModelingWorkbenchEditor(props: ModelingWorkbenchEditorProps) {
	const {
		draft,
		selectedModel,
		authoringContext,
		authoringFailure,
		authoringValidation,
		authoringBusy,
		authoringConflict,
		canMaintain,
		readOnly,
		saving,
		dirty,
		failureMessage,
		editorAccessMessage,
		onSave,
		onForkPublished,
		onOpenRawNode,
		onConfirmDimension,
		onRefresh,
		onDialog,
		onViewChange,
		view,
	} = props;
	const designSection = props.designSection || DEFAULT_DESIGN_SECTION;
	const setDesignSection = props.onDesignSectionChange || ignoreSectionChange;
	const conceptDimension = isConceptDimensionDraft(draft);
	const persisted = Boolean(selectedModel);
	const published = Boolean(
		!props.definitionOnly &&
			selectedModel &&
			(authoringContext?.publishedForkRequired || selectedModel.status === "PUBLISHED"),
	);
	const codeReferenceOnly = !props.definitionOnly && isModelSpecDraft(draft) && Boolean(draft.codeAuthoritative);
	const effectiveReadOnly = readOnly || codeReferenceOnly;
	const busy = saving || Boolean(authoringBusy);
	const projection = authoringContext?.projection;
	const importedSql =
		!conceptDimension && draft.implementationBase?.ownership === "DBT_MANAGED" && !draft.implementationInputMode;
	const projectionReasons = projection?.reasons.filter(
		(reason) => !importedSql || reason !== "MODEL_AUTHORING_PROJECTION_NOT_PREPARED",
	);
	const currentAuthoringContext =
		authoringContext?.model.id === selectedModel?.id &&
		authoringContext?.model.revision === selectedModel?.revision &&
		authoringContext?.model.checksum === selectedModel?.checksum
			? authoringContext
			: null;
	const displayedFailure =
		authoringFailure ||
		(authoringConflict ? "草稿版本已变化，请刷新后继续，平台不会自动覆盖他人修改。" : failureMessage);
	const visibleProjectionReasons =
		!published && projectionReasons?.length
			? Array.from(new Set(projectionReasons.map((reason) => modelingCapabilityReasonText(reason)).filter(Boolean)))
			: [];
	const upstreamNotes = (() => {
		if (!props.definitionOnly || designSection !== "upstream" || !isModelSpecDraft(draft)) return [];
		const modelType = MODEL_KIND_CONFIG[draft.createKind]?.modelType;
		const scopeMeta = modelType ? UPSTREAM_SCOPE_HINTS[modelType] : undefined;
		const dbtManaged = Boolean(
			draft.codeAuthoritative ||
				draft.implementationMode === "DBT_MANAGED" ||
				draft.implementationBase?.ownership === "DBT_MANAGED",
		);
		const items: string[] = [];
		if (scopeMeta?.hint) items.push(scopeMeta.hint);
		if (dbtManaged) {
			items.push("当前模型采用 SQL / dbt 代码加工，此处维护平台设计期血缘与版本锁定，实际执行表引用与 SQL 中的 ref 保持一致。");
		}
		return items;
	})();
	const hasFooterNotes = Boolean(
		editorAccessMessage ||
			codeReferenceOnly ||
			projection?.rawNodes.length ||
			visibleProjectionReasons.length ||
			upstreamNotes.length,
	);

	return (
		<ModelFieldDisplayProvider
			scope={props.currentOwnerId + ":" + (selectedModelingDepartment() || props.context.planId || "")}
			dimension={draft.createKind === "dimension-table"}
		>
			<div className="dmx-workbench-editor">
				{props.compact && !conceptDimension ? (
					<ModelCompactEditorActions
						props={props}
						published={published}
						context={currentAuthoringContext}
						busy={busy}
						readOnly={effectiveReadOnly}
					/>
				) : null}
				{selectedModel && !props.definitionOnly ? (
					<header className="dmx-mode-bar">
						<div className="dmx-mode-bar__left">
							{/* biome-ignore lint/a11y/useSemanticElements: this is a styled navigation switch rather than a form fieldset. */}
							<div aria-label="模型表现模式" className="dmx-workbench-mode-switch" role="group">
								<button
									type="button"
									className={`dmx-mode-switch__btn${view === "visual" ? " active" : ""}`}
									aria-pressed={view === "visual"}
									onClick={() => onViewChange("visual")}
								>
									<svg aria-hidden="true" viewBox="0 0 16 16" width="13" height="13" fill="none">
										<rect x="2" y="2.5" width="5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
										<rect x="9" y="2.5" width="5" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
										<rect x="2" y="9" width="12" height="4.5" rx="1" stroke="currentColor" strokeWidth="1.35" />
									</svg>
									<span>可视化模式</span>
								</button>
								<button
									type="button"
									className={`dmx-mode-switch__btn${view === "code" ? " active" : ""}`}
									aria-pressed={view === "code"}
									onClick={() => onViewChange("code")}
								>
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
								<strong>{importedSql || codeReferenceOnly ? "SQL 模型配置概览" : "可视化加工编排"}</strong>
								<span>
									{importedSql || codeReferenceOnly
										? "当前加工由 dbt SQL 驱动，切换到「代码模式」可直接在线编辑与校验工程文件"
										: "图形化配置来源绑定、过滤聚合与物化策略，也可随时切至「代码模式」查看或编写 SQL"}
								</span>
							</div>
						</div>
						<div className="dmx-mode-bar__meta">
							<span className="dmx-mode-bar__chip">
								{importedSql ? "来源：dbt SQL" : codeReferenceOnly ? "SQL 权威模式" : "可视化模式"}
							</span>
						</div>
					</header>
				) : null}

				{displayedFailure ? (
					<div className="dmx-inline-error" role="alert">
						{displayedFailure}
					</div>
				) : null}
				{authoringValidation?.modelIssues.length ? (
					<div className="dmx-dbt-diagnostics" role="alert">
						<h3>模型定义校验</h3>
						{authoringValidation.modelIssues.map((issue) => (
							<div key={`${issue.code}:${issue.field}`}>
								<b>{issue.field}</b>
								<p>{issue.message}</p>
							</div>
						))}
					</div>
				) : null}
				<ModelAuthoringDiagnostics validation={authoringValidation} />
				<fieldset
					className="dmx-editor-fieldset dmx-editor-scroll"
					disabled={(!props.compact || conceptDimension) && (effectiveReadOnly || busy)}
				>
					{props.compact && !conceptDimension ? (
						props.definitionOnly ? (
							<ModelDesignSections
								props={{ ...props, draft: draft as import("./services/modelWorkbenchService").ModelSpecDraft }}
								busy={busy}
								readOnly={effectiveReadOnly}
								activeSection={designSection}
								onSectionChange={setDesignSection}
							/>
						) : (
							<section aria-label="加工配置">
								{!persisted ? <p>请先保存模型设计，随后完善加工配置。</p> : null}
								<fieldset className="dmx-editor-section-fieldset" disabled={!persisted || effectiveReadOnly || busy}>
									<ModelImplementationForm
										{...props}
										draft={draft as import("./services/modelWorkbenchService").ModelSpecDraft}
									/>
								</fieldset>
							</section>
						)
					) : conceptDimension ? (
						<ConceptDimensionForm {...props} draft={draft} />
					) : props.definitionOnly ? (
						<ModelDefinitionForm {...props} draft={draft} />
					) : (
						<ModelImplementationForm {...props} draft={draft} />
					)}
				</fieldset>
				{hasFooterNotes ? (
					<aside className="dmx-workbench-footer-notes" aria-label="模型辅助说明">
						{editorAccessMessage ? <output className="dmx-editor-access-note">{editorAccessMessage}</output> : null}
						{codeReferenceOnly ? (
							<div className="dmx-capability-note dmx-footer-reference-note" role="status">
								代码已修改，当前页面展示上次可视化配置的只读参考，尚未与最新 SQL 同步；实际加工以代码为准，可进入代码模式继续编辑。
							</div>
						) : null}
						{projection?.rawNodes.length || visibleProjectionReasons.length || upstreamNotes.length ? (
							<section className="dmx-raw-nodes-card" aria-label="原始代码节点">
								{projection?.rawNodes.length ? (
									<div className="dmx-raw-nodes-card__list">
										{projection.rawNodes.map((node) => (
											<div key={node.nodeId} className="dmx-raw-nodes-card__row">
												<div className="dmx-raw-nodes-card__meta">
													<span className="dmx-raw-nodes-card__label">原始代码节点</span>
													<code className="dmx-raw-nodes-card__path">{node.sourcePath || node.nodeId}</code>
													<span className="dmx-raw-nodes-card__kind">{rawNodeKindText(node.kind)}</span>
												</div>
												<Button className="dmx-raw-nodes-card__locate" onClick={() => onOpenRawNode(node)}>
													在代码视图定位
												</Button>
											</div>
										))}
									</div>
								) : null}
								{upstreamNotes.length ? (
									<details className="dmx-projection-disclosure">
										<summary className="dmx-projection-disclosure__summary">
											<span className="dmx-projection-disclosure__title">
												上游依赖规则说明
												<small>{upstreamNotes.length} 项</small>
											</span>
											<span className="dmx-projection-disclosure__hint">点击展开查看分层血缘、密级传导与版本锁定说明</span>
										</summary>
										<ul className="dmx-projection-disclosure__list">
											{upstreamNotes.map((note) => (
												<li key={note}>{note}</li>
											))}
										</ul>
									</details>
								) : null}
								{visibleProjectionReasons.length ? (
									<details className="dmx-projection-disclosure">
										<summary className="dmx-projection-disclosure__summary">
											<span className="dmx-projection-disclosure__title">
												可视化转换说明
												<small>{visibleProjectionReasons.length} 项</small>
											</span>
											<span className="dmx-projection-disclosure__hint">
												当前由 SQL 驱动加工，不影响模型字段与业务定义维护；点击展开详情
											</span>
										</summary>
										<ul className="dmx-projection-disclosure__list">
											{visibleProjectionReasons.map((reason) => (
												<li key={reason}>{reason}</li>
											))}
										</ul>
									</details>
								) : null}
							</section>
						) : null}
					</aside>
				) : null}
				{conceptDimension ? (
					<div className="dmx-editor-toolbar">
						<Button disabled={!canMaintain || busy || effectiveReadOnly || !dirty} onClick={onSave} primary>
							保存草稿
						</Button>
						{draft.definitionBase?.status === "DRAFT" ? (
							<Button disabled={!canMaintain || busy || effectiveReadOnly || dirty} onClick={onConfirmDimension}>
								确认定义
							</Button>
						) : null}
					</div>
				) : props.compact ? null : (
					<ModelWizardEditorActions
						definition={Boolean(props.definitionOnly)}
						persisted={persisted}
						published={published}
						dirty={dirty}
						busy={busy}
						readOnly={effectiveReadOnly}
						canMaintain={canMaintain}
						context={currentAuthoringContext}
						onSave={onSave}
						onStash={props.onStash}
						onSubmit={props.onSubmitImplementation}
						onNext={props.onNext}
						onPrevious={props.onPrevious}
						onFork={onForkPublished}
					/>
				)}
				{persisted && !props.compact ? (
					<details>
						<summary>版本与记录</summary>
						<Button onClick={() => onDialog("versions")}>版本管理</Button>
						<Button onClick={() => onDialog("releases")}>发布记录</Button>
						<Button onClick={onRefresh} disabled={busy}>
							刷新模型
						</Button>
					</details>
				) : null}
			</div>
		</ModelFieldDisplayProvider>
	);
}
