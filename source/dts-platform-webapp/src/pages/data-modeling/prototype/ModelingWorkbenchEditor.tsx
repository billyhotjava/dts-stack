import { ModelDesignSections } from "./ModelDesignSections";
import { ModelCompactEditorActions } from "./ModelCompactEditorActions";
import { ModelFieldDisplayProvider } from "./ModelFieldDisplayPreferences";
import { DEFAULT_DESIGN_SECTION } from "./modelDesignSections";
import { selectedModelingDepartment } from "@/api/modelingAccessApi";
import type {
	ModelAuthoringContext,
	ModelAuthoringProjectionNode,
	ModelAuthoringValidation,
} from "@/api/modelAuthoringApi";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecField, ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ConceptDimensionForm } from "./ConceptDimensionForm";
import { ModelAuthoringDiagnostics } from "./ModelAuthoringDiagnostics";
import { ModelDefinitionForm, type ModelDesignSection } from "./ModelDefinitionForm";
import { ModelImplementationForm } from "./ModelImplementationForm";
import { ModelWizardEditorActions } from "./ModelWizardEditorActions";
import type { WorkbenchDialog } from "./ModelWorkbenchDialog";
import { isConceptDimensionDraft } from "./modelWorkbenchPresentation";
import { Button } from "./PrototypePrimitives";
import { isModelSpecDraft, type ModelDraft, type ModelDraftValidationErrors, type ModelWorkbenchContext } from "./services/modelWorkbenchService";
import "./modeling-workbench.css";
import { type ModelingWorkbenchView, modelingCapabilityReasonsText, rawNodeKindText } from "./modelingWorkbenchMode";

const ignoreSectionChange = (_section: ModelDesignSection) => undefined;

export type ModelingWorkbenchEditorProps = {
    compact?:boolean;
	/** Chosen in the workbench tab row (URL `section`); defaults to the field list. */
	designSection?: ModelDesignSection;
	onDesignSectionChange?: (section: ModelDesignSection) => void;
    onEditDefinition?:()=>void;
    onEditImplementation?:()=>void;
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
		!props.definitionOnly && selectedModel && (authoringContext?.publishedForkRequired || selectedModel.status === "PUBLISHED"),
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

	return (
		<ModelFieldDisplayProvider scope={props.currentOwnerId+":"+(selectedModelingDepartment() || props.context.planId || "")} dimension={draft.createKind==="dimension-table"}>
        <div className="dmx-workbench-editor">
            {props.compact && !conceptDimension ? <ModelCompactEditorActions props={props} published={published} context={currentAuthoringContext} busy={busy} readOnly={effectiveReadOnly}/> : null}
			{editorAccessMessage ? <output className="dmx-editor-access-note">{editorAccessMessage}</output> : null}
			{selectedModel && !props.definitionOnly ? (
				// biome-ignore lint/a11y/useSemanticElements: this is a styled navigation switch rather than a form fieldset.
				<div aria-label="模型表现模式" className="dmx-workbench-mode-switch" role="group">
					<Button className={view === "visual" ? "active" : ""} onClick={() => onViewChange("visual")} type="text">
						可视化模式
					</Button>
					<Button className={view === "code" ? "active" : ""} onClick={() => onViewChange("code")} type="text">
						代码模式
					</Button>
				</div>
			) : null}
			{!published && projectionReasons?.length && !projection?.rawNodes.length ? (
				<div className="dmx-capability-note">{modelingCapabilityReasonsText(projectionReasons)}</div>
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
			{projection?.rawNodes.length ? (
				<section className="dmx-raw-nodes-card" aria-label="原始代码节点">
					<div className="dmx-raw-nodes-card__header">
						<h3>原始代码节点</h3>
						<span>当前保留 SQL 代码实现，可跳转至代码视图查看或编辑</span>
					</div>
					<div className="dmx-raw-nodes-card__list">
						{projection.rawNodes.map((node) => (
							<div key={node.nodeId} className="dmx-raw-nodes-card__row">
								<div className="dmx-raw-nodes-card__meta">
									<code className="dmx-raw-nodes-card__path">{node.sourcePath || node.nodeId}</code>
									<span className="dmx-raw-nodes-card__kind">{rawNodeKindText(node.kind)}</span>
								</div>
								<Button className="dmx-raw-nodes-card__locate" onClick={() => onOpenRawNode(node)}>
									在代码视图定位
								</Button>
							</div>
						))}
					</div>
					{!published && projectionReasons?.length ? (
						<p className="dmx-raw-nodes-card__reasons">
							可视化转换说明：{modelingCapabilityReasonsText(projectionReasons)}
						</p>
					) : null}
				</section>
			) : null}

			{codeReferenceOnly ? (
				<div className="dmx-capability-note" role="status">
					代码已修改，以下为上次可视化配置的只读参考，尚未与当前 SQL 同步。实际加工以代码为准，请进入代码模式继续编辑。
				</div>
			) : null}
			<fieldset className="dmx-editor-fieldset dmx-editor-scroll" disabled={(!props.compact || conceptDimension) && (effectiveReadOnly || busy)}>
                {props.compact && !conceptDimension ? (
                    props.definitionOnly ? (
                        <ModelDesignSections props={{...props,draft:draft as import("./services/modelWorkbenchService").ModelSpecDraft}} busy={busy} readOnly={effectiveReadOnly} activeSection={designSection} onSectionChange={setDesignSection}/>
                    ) : <section aria-label="加工配置">
                        {!persisted?<p>请先保存模型设计，随后完善加工配置。</p>:null}
                        <fieldset className="dmx-editor-section-fieldset" disabled={!persisted || effectiveReadOnly || busy}>
                            <ModelImplementationForm {...props} draft={draft as import("./services/modelWorkbenchService").ModelSpecDraft}/>
                        </fieldset>
                    </section>
                ) : conceptDimension ? (
					<ConceptDimensionForm {...props} draft={draft} />
				) : props.definitionOnly ? (
					<ModelDefinitionForm {...props} draft={draft} />
				) : (
					<ModelImplementationForm {...props} draft={draft} />
				)}
			</fieldset>
			{conceptDimension ? (
				<div className="dmx-editor-toolbar">
					<Button disabled={!canMaintain || busy || effectiveReadOnly || !dirty} onClick={onSave} primary>
						保存草稿
					</Button>
					{draft.definitionBase?.status === "DRAFT" ? <Button disabled={!canMaintain || busy || effectiveReadOnly || dirty} onClick={onConfirmDimension}>确认定义</Button> : null}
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
		</div></ModelFieldDisplayProvider>
	);
}
