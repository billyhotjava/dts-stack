import { ModelCompactSecondaryActions } from "./ModelCompactEditorActions";
import { ModelHeaderFactCards } from "./ModelHeaderFactCards";
import { ModelWorkbenchHeader } from "./ModelWorkbenchHeader";
import "./modelWorkbenchLayout.css";
import { Button as AntButton, Space } from "antd";
import { AlertTriangle } from "lucide-react";
import { Link } from "react-router";
import { ModelAccessDrawer } from "./ModelAccessDrawer";
import { ModelMetadataActions } from "./ModelMetadataActions";
import { ModelReferenceMaintenanceButton, ModelReferenceMaintenanceProvider } from "./ModelReferenceMaintenance";
import { ModelWizardFrame } from "./ModelWizardFrame";
import { ModelWorkbenchNavigationGuard } from "./ModelWorkbenchNavigationGuard";
import { mergeImportedFields } from "./services/modelFieldSources";

export { resolveRequestedModelSelection, shouldBlockWorkbenchNavigation } from "./modelingWorkbenchNavigation";

import { statusLabel } from "@/utils/customerDisplayLabels";

import type { DataModelingRoute } from "../types";
import { AdvancedDbtWorkspace } from "./AdvancedDbtWorkspace";
import { ModelingWorkbenchEditor } from "./ModelingWorkbenchEditor";
import { ModelPublishDialog } from "./ModelPublishDialog";
import { ModelWorkbenchCatalogList } from "./ModelWorkbenchCatalogList";
import { ModelWorkbenchDialog } from "./ModelWorkbenchDialog";

import { ModelPublishedRevisionHint } from "./ModelWorkbenchSummaryCells";
import { designSectionsFor } from "./modelDesignSections";
import { Button, PageHeader, RequestState, Status, Toast } from "./PrototypePrimitives";
import {
	isConceptDimensionDraft,
	isModelSpecDraft,
	MODEL_KIND_CONFIG,
	reconcileModelDraftSources,
} from "./services/modelWorkbenchService";
import { useModelingWorkbenchController } from "./useModelingWorkbenchController";
export function ModelingWorkbenchBody(_props: { route: DataModelingRoute }) {
	const {
		historical,
		tabManaged,
		tabActive,
		openRevision,
		openModelRevision,
		refreshReferences,
		selectedModel,
		selectedAccess,
		setSharingOpen,
		sharingOpen,
		loading,
		showEarlyList,
		failure,
		listContext,
		draft,
		editorLoading,
		saving,
		context,
		contextReady,
		canMaintain,
		materializationRefreshKey,
		cloneDimension,
		chooseDimension,
		chooseModel,
		createModel,
		goToDimensionGraph,
		goToGraph,
		setBatchMaterializationModels,
		refresh,
		removeDimension,
		removeModel,
		removeModels,
		conceptDraft,
		returnToList,
		setMaterializationRefreshKey,
		dirty,
		authoringCodeDirty,
		unsavedChanges,
		wizardStep,
		designSection,
		setDesignSection,
		requestedView,
		authoringBusy,
		authoringCommit,
		authoringConflict,
		authoringContext,
		authoringFailure,
		authoringFiles,
		authoringFocusNode,
		setWorkbenchView,
		commitAuthoring,
		authoring,
		syncWorkbenchUrl,
		createAuthoring,
		setAuthoringFiles,
		saveAuthoring,
		validateAuthoring,
		authoringValidation,
		dimensionDefinitionFailure,
		dimensionDefinitions,
		saveNeeded,
		editorAccess,
		fieldRowIds,
		setFieldRowIds,
		addFields,
		savingRef,
		setDraft,
		setValidationErrors,
		invalidateValidation,
		deleteField,
		setDialog,
		setAuthoringFocusNode,
		removeBlankFields,
		save,
		updateStandardBinding,
		setEditorSources,
		updateField,
		validationErrors,
		discardConfirmedRef,
		replaceDraft,
		cleanDraftRef,
		reloadAuthoring,
		dialog,
		batchMaterializationModels,
		message,
		load,
		currentOwnerId,
	} = useModelingWorkbenchController();
	const compactHeader = tabManaged && !historical && !conceptDraft;
	const designSections =
		draft && isModelSpecDraft(draft)
			? designSectionsFor(MODEL_KIND_CONFIG[draft.createKind].modelType).map((key) => ({
					key,
					count: key === "fields" ? draft.fields.length : undefined,
				}))
			: [];
	const authoringActions =
		selectedModel &&
		authoringContext?.model.id === selectedModel.id &&
		authoringContext.model.revision === selectedModel.revision &&
		authoringContext.model.checksum === selectedModel.checksum
			? authoringContext.allowedActions
			: null;
	const authoringReadOnly =
		(wizardStep === "implementation" && authoring.staleImplementation) ||
		(authoringActions != null &&
			!authoringActions.some((action) =>
				wizardStep === "definition"
					? action === "EDIT_MODEL" || action === "FORK_DRAFT"
					: action === "EDIT_IMPLEMENTATION" || action === "SAVE" || action === "VALIDATE" || action === "COMMIT",
			));
	const handleImportExcelFields =
		draft && isModelSpecDraft(draft)
			? (incoming: import("@/features/modeling/contracts/modelSpecV2Contract").ModelSpecField[]) => {
					if (savingRef.current || editorAccess.readOnly || historical) throw new Error("当前模型不可编辑");
					const fields = mergeImportedFields(draft.fields, incoming, "skip");
					if (fields.length > 1000) throw new Error("模型字段总数最多1000");
					const rowKeys = new Map(draft.fields.map((field, index) => [field.name, fieldRowIds[index]]));
					setFieldRowIds(fields.map((field) => rowKeys.get(field.name) || crypto.randomUUID()));
					setDraft({ ...draft, fields, implementationIdempotencyKey: crypto.randomUUID() });
					setValidationErrors({});
					invalidateValidation();
				}
			: undefined;
	const hasUncommittedDraft = Boolean(
		!authoring.staleImplementation && authoringContext?.openDraft && authoringContext.openDraft.state !== "COMMITTED",
	);
	const auxiliaryActions = draft ? (
		<div className="dmx-workbench-utilities" aria-label="模型辅助操作">
			{compactHeader ? <span className="dmx-more-menu__label">规划与字典</span> : null}
			<ModelReferenceMaintenanceButton menuStyle={compactHeader} />
			{draft && isModelSpecDraft(draft) ? (
				<ModelMetadataActions
					portalDialogs={compactHeader}
					menuStyle={compactHeader}
					showImportFields={!compactHeader}
					model={selectedModel}
					canExport={selectedAccess?.canEdit === true}
					canMaintain={canMaintain && !saving && !authoringBusy && !editorAccess.readOnly && !draft.codeAuthoritative}
					onFields={handleImportExcelFields}
				/>
			) : null}

			{selectedModel?.modelType === "APPLICATION" && (
				<Space wrap className="dmx-workbench-sharing">
					<span>负责人：{selectedAccess?.ownerName || "暂无显示名称"}</span>
					<AntButton size="small" onClick={() => setSharingOpen(true)}>
						编辑共享
					</AntButton>
				</Space>
			)}
		</div>
	) : null;
	return (
		<ModelReferenceMaintenanceProvider
			title={draft?.name || ""}
			revision={selectedModel?.revision}
			active={tabActive}
			onRefresh={refreshReferences}
		>
			<main className={`dmx-workbench-page${draft ? " dmx-workbench-page--editing" : ""}`}>
				{!draft ? <PageHeader title="维度建模" trail="数据建模 / 维度建模" /> : null}
				{draft && !compactHeader ? auxiliaryActions : null}

				{historical ? (
					<p role="status">
						当前为历史设计修订，只读展示该修订定义；加工与构建结果请从版本记录查看。
						{selectedModel ? (
							<Link
								to={"/data-modeling/dimensions/workbench?" + new URLSearchParams({ modelSpecId: selectedModel.id })}
							>
								打开当前设计
							</Link>
						) : null}
					</p>
				) : null}
				{selectedModel?.modelType === "APPLICATION" && (
					<ModelAccessDrawer
						modelId={selectedModel.id}
						access={selectedAccess}
						open={sharingOpen && tabActive}
						onClose={() => setSharingOpen(false)}
					/>
				)}
				{loading && !showEarlyList ? (
					<RequestState description="正在读取模型列表和数据域。" kind="loading" title="正在加载模型工作台" />
				) : failure?.kind === "permission" ? (
					<RequestState description={failure.message} kind="permission" title="无权访问模型工作台" />
				) : failure?.kind === "unavailable" ? (
					<div className="dmx-request-state dmx-request-state--error" role="alert">
						<AlertTriangle size={24} aria-hidden="true" />
						<div>
							<strong>模型不可打开</strong>
							<p>{failure.message}</p>
						</div>
						<Button onClick={returnToList}>返回模型列表</Button>
					</div>
				) : listContext && !draft && !editorLoading ? (
					<ModelWorkbenchCatalogList
						busy={saving}
						detailsReady={contextReady}
						canMaintain={canMaintain}
						dimensions={listContext.dimensions}
						domains={listContext.domains}
						failureMessage={failure?.message || ""}
						key="model-list"
						refreshKey={materializationRefreshKey}
						models={listContext.models}
						onCloneDimension={(item) => void cloneDimension(item)}
						onChooseDimension={chooseDimension}
						onChooseModel={(item) => void chooseModel(item)}
						onOpenModelRevision={openModelRevision}
						onCreate={createModel}
						onGoToGraphDimension={goToDimensionGraph}
						onGoToGraphModel={goToGraph}
						onMaterialize={setBatchMaterializationModels}
						onRefresh={refresh}
						onRemoveDimension={(item) => void removeDimension(item)}
						onRemoveModel={(item) => void removeModel(item)}
						onRemoveModels={(items) => void removeModels(items)}
					/>
				) : context && contextReady ? (
					<div className="dmx-model-workbench dmx-model-workbench--editor-only">
						<ModelWorkbenchHeader
							enabled={compactHeader}
							auxiliaryActions={auxiliaryActions}
							heading={
								<div className="dmx-editor-tab">
									<span className="dmx-editor-tab__icon-badge">
										<svg viewBox="0 0 18 18" width="17" height="17" fill="none" aria-hidden="true">
											<path
												d="M9 2L15.2 5.5v7L9 16l-6.2-3.5v-7L9 2Z"
												stroke="currentColor"
												strokeWidth="1.55"
												strokeLinejoin="round"
											/>
											<path d="M2.8 5.5L9 9l6.2-3.5M9 9v7" stroke="currentColor" strokeWidth="1.4" />
										</svg>
										<span className="dmx-sr-only">▤</span>
									</span>
									{draft ? (
										<span className="dmx-editor-tab__kind-pill">
											{isConceptDimensionDraft(draft)
												? "概念维度"
												: [
														MODEL_KIND_CONFIG[draft.createKind]?.label,
														isModelSpecDraft(draft) ? draft.warehouseLayerCode : "",
													]
														.filter(Boolean)
														.join(" · ")}
										</span>
									) : null}
									<strong>
										{draft?.name || (draft ? `新建${MODEL_KIND_CONFIG[draft.createKind].label}` : "模型编辑器")}
									</strong>
									{draft && isConceptDimensionDraft(draft) && draft.definitionBase ? (
										<Status tone="warning">{statusLabel(draft.definitionBase.status)}</Status>
									) : selectedModel ? (
										<Status tone={selectedModel.status === "PUBLISHED" ? "success" : "warning"}>
											{statusLabel(selectedModel.status)}
										</Status>
									) : null}
									{selectedModel && !historical ? (
										<ModelPublishedRevisionHint modelSpecId={selectedModel.id} refreshKey={materializationRefreshKey} />
									) : null}
									{!compactHeader ? (
										<Button
											className="dmx-editor-tab__back dmx-table-action"
											aria-label="返回模型列表"
											title="返回模型列表"
											onClick={returnToList}
											type="link"
										>
											返回
										</Button>
									) : null}
								</div>
							}
						>
							{compactHeader && selectedModel ? (
								<ModelHeaderFactCards
									model={selectedModel}
									dirty={saveNeeded || authoringCodeDirty}
									uncommittedDraft={hasUncommittedDraft}
									refreshKey={materializationRefreshKey}
								/>
							) : null}
							{compactHeader && wizardStep === "verification" && selectedModel ? (
								<ModelCompactSecondaryActions
									persisted
									saved={!unsavedChanges}
									busy={saving || Boolean(authoringBusy)}
									canMaintain={canMaintain}
									readOnly={editorAccess.readOnly || authoringReadOnly}
									canonical={selectedModel.compatibilityMode === "CANONICAL"}
									onGoToGraph={() => goToGraph(selectedModel)}
									onDialog={(nextDialog) => {
										if (!savingRef.current) setDialog(nextDialog);
									}}
									onRefresh={refresh}
									onRemoveModel={() => void removeModel(selectedModel)}
								/>
							) : null}
							<ModelWizardFrame
								compact={tabManaged && !historical}
								model={selectedModel}
								enabled={!conceptDraft && !historical}
								step={wizardStep}
								refreshKey={materializationRefreshKey}
								onRefresh={() => setMaterializationRefreshKey((value) => value + 1)}
								onRefreshModel={refresh}
								canMaintain={canMaintain}
								commandsBlocked={unsavedChanges}
								uncommittedDraft={hasUncommittedDraft}
								designSections={designSections}
								activeSection={designSection}
								onSectionChange={setDesignSection}
							>
								{editorLoading ? (
									<RequestState description="正在读取所选模型的版本与加工信息。" kind="loading" title="正在打开模型" />
								) : wizardStep === "implementation" && requestedView === "code" && selectedModel ? (
									<AdvancedDbtWorkspace
										busy={authoringBusy}
										canMaintain={canMaintain}
										commit={authoringCommit}
										conflict={authoringConflict}
										context={authoringContext}
										dirty={authoringCodeDirty || dirty}
										failure={authoringFailure}
										suggestedIngestionAction={authoring.failureAction}
										files={authoringFiles}
										savedFiles={authoring.savedFiles}
										initialFocusNode={authoringFocusNode}
										initialTargetPhysicalName={draft && isModelSpecDraft(draft) ? draft.physicalName : ""}
										model={selectedModel}
										onBack={() => setWorkbenchView("visual")}
										onCommit={() => void commitAuthoring()}
										onSubmit={() =>
											void authoring.submitImplementation("CODE").then((ok) => {
												if (ok) {
													setMaterializationRefreshKey((value) => value + 1);
													syncWorkbenchUrl((params) => params.set("step", "verification"));
												}
											})
										}
										onNext={() => syncWorkbenchUrl((params) => params.set("step", "verification"))}
										onPrevious={() => syncWorkbenchUrl((params) => params.set("step", "definition"))}
										onCreate={(targetPhysicalName) => void createAuthoring(targetPhysicalName)}
										onAutoCreate={(targetPhysicalName) => void createAuthoring(targetPhysicalName, { silent: true })}
										onTransferred={() => void reloadAuthoring(selectedModel.id)}
										onDialog={(nextDialog) => {
											if (!savingRef.current) setDialog(nextDialog);
										}}
										onGoToGraph={() => goToGraph(selectedModel)}
										onRefresh={refresh}
										onRemoveModel={() => void removeModel(selectedModel)}
										onFilesChange={setAuthoringFiles}
										onSave={() => void saveAuthoring("CODE")}
										onValidate={() => void validateAuthoring("CODE")}
										validation={authoringValidation}
									/>
								) : draft ? (
									<ModelingWorkbenchEditor
										compact={tabManaged && !historical}
										designSection={designSection}
										onDesignSectionChange={setDesignSection}
										onEditDefinition={() => syncWorkbenchUrl((params) => params.set("step", "definition"))}
										onEditImplementation={() => syncWorkbenchUrl((params) => params.set("step", "implementation"))}
										definitionOnly={wizardStep === "definition" && isModelSpecDraft(draft)}
										authoringBusy={authoringBusy}
										authoringConflict={authoringConflict}
										authoringContext={authoringContext}
										authoringFailure={authoringFailure}
										authoringValidation={authoringValidation}
										canMaintain={canMaintain}
										context={context}
										currentOwnerId={currentOwnerId}
										dimensionDefinitionFailure={dimensionDefinitionFailure}
										dimensionDefinitions={dimensionDefinitions}
										dirty={saveNeeded || authoringCodeDirty}
										draft={draft}
										editorAccessMessage={editorAccess.message}
										failureMessage={failure?.message || ""}
										suggestedIngestionAction={authoring.failureAction || failure?.suggestedIngestionAction || null}
										fieldRowIds={fieldRowIds}
										materializationRefreshKey={materializationRefreshKey}
										onViewChange={setWorkbenchView}
										onAddFields={addFields}
										onImportExcelFields={
											canMaintain && !saving && !authoringBusy && !editorAccess.readOnly
												? handleImportExcelFields
												: undefined
										}
										onChange={(nextDraft) => {
											if (savingRef.current) return;
											setDraft(
												isModelSpecDraft(nextDraft)
													? { ...nextDraft, implementationIdempotencyKey: crypto.randomUUID() }
													: nextDraft,
											);
											setValidationErrors({});
											invalidateValidation();
										}}
										onDeleteField={deleteField}
										onCommitAuthoring={() => void commitAuthoring()}
										onDialog={(nextDialog) => {
											if (!savingRef.current) setDialog(nextDialog);
										}}
										onGoToGraph={selectedModel ? () => goToGraph(selectedModel) : undefined}
										onRemoveModel={selectedModel ? () => void removeModel(selectedModel) : undefined}
										onRefresh={refresh}
										onForkPublished={() => void createAuthoring()}
										onOpenRawNode={(node) => {
											setAuthoringFocusNode(node);
											setWorkbenchView("code");
										}}
										onRemoveBlankFields={removeBlankFields}
										onSave={() => void save(!tabManaged)}
										onStash={() => void save(false)}
										onSubmitImplementation={() =>
											void authoring.submitImplementation("VISUAL").then((ok) => {
												if (ok) {
													setMaterializationRefreshKey((value) => value + 1);
													syncWorkbenchUrl((params) => params.set("step", "verification"));
												}
											})
										}
										onNext={() => syncWorkbenchUrl((params) => params.set("step", "verification"))}
										onPrevious={() => syncWorkbenchUrl((params) => params.set("step", "definition"))}
										onStandardChange={updateStandardBinding}
										onSourcesChanged={(sources, sourcePlanId) => {
											if (savingRef.current) return;
											setEditorSources(sources, sourcePlanId);
											setDraft((current) => {
												if (!current || !isModelSpecDraft(current)) return current;
												const next = reconcileModelDraftSources(current, sourcePlanId, sources);
												if (next.planId === current.planId && next.sourceRefs === current.sourceRefs) return current;
												return { ...next, implementationIdempotencyKey: crypto.randomUUID() };
											});
											setValidationErrors({});
											invalidateValidation();
										}}
										onUpdateField={updateField}
										onValidateAuthoring={() => void validateAuthoring("VISUAL")}
										readOnly={editorAccess.readOnly || authoringReadOnly}
										saving={saving}
										selectedModel={selectedModel}
										validationErrors={validationErrors}
										view={requestedView}
									/>
								) : (
									<RequestState description="未能打开模型，请返回模型列表重试。" kind="error" title="模型打开失败" />
								)}
							</ModelWizardFrame>
						</ModelWorkbenchHeader>
					</div>
				) : (
					<RequestState
						description={failure?.message || "服务端未返回模型工作台数据。"}
						kind="error"
						onRetry={() => void load()}
						title="模型工作台加载失败"
					/>
				)}
				{!tabManaged ? (
					<ModelWorkbenchNavigationGuard
						dirty={unsavedChanges}
						savingRef={savingRef}
						discardConfirmedRef={discardConfirmedRef}
						onSave={() => (requestedView === "code" ? saveAuthoring("CODE") : save(false))}
						onDiscard={() => {
							replaceDraft(cleanDraftRef.current);
							void reloadAuthoring();
						}}
					/>
				) : null}

				<ModelWorkbenchDialog
					definitionReadOnly={historical}
					restoreBlockedReason={
						unsavedChanges
							? "请先保存或放弃工作台中尚未保存的修改。"
							: saving || authoringBusy
								? "工作台正在保存，请稍后再创建草稿。"
								: undefined
					}
					onOpenCurrent={() => {
						setDialog(null);
						void refresh();
					}}
					onOpenRevision={openRevision}
					canMaintain={canMaintain}
					dialog={dialog}
					model={selectedModel}
					onClose={() => {
						if (dialog === "build") setMaterializationRefreshKey((current) => current + 1);
						setDialog(null);
					}}
				/>
				{batchMaterializationModels.length ? (
					<ModelPublishDialog
						canMaintain={canMaintain}
						models={batchMaterializationModels}
						onClose={() => {
							setBatchMaterializationModels([]);
							setMaterializationRefreshKey((current) => current + 1);
						}}
					/>
				) : null}

				<Toast message={message} />
			</main>
		</ModelReferenceMaintenanceProvider>
	);
}
