import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const read = (relative: string) => readFileSync(new URL(relative, import.meta.url), "utf8");

function collectSource(directory: string): string {
	return readdirSync(directory)
		.flatMap((entry) => {
			const path = `${directory}/${entry}`;
			return statSync(path).isDirectory()
				? collectSource(path)
				: /\.tsx?$/.test(path) && !/\.test\./.test(path)
					? readFileSync(path, "utf8")
					: "";
		})
		.join("\n");
}

describe("prototype-owned data modeling frontend", () => {
	it("physically removes the retired workspace implementation", () => {
		for (const path of [
			"./pages/PlanningWorkspace.tsx",
			"./pages/HomeWorkspace.tsx",
			"./pages/StandardsWorkspace.tsx",
			"./pages/DimensionalModelingWorkspace.tsx",
			"./pages/MetricsWorkspace.tsx",
			"./pages/ToolsWorkspace.tsx",
			"./pages/RelationshipGraphWorkspace.tsx",
			"./components/WorkspacePage.tsx",
			"./components/ModelingEditor.tsx",
			"./components/ReverseModelingWizard.tsx",
		]) {
			expect(existsSync(new URL(path, import.meta.url)), `${path} must be deleted`).toBe(false);
		}
	});

	it("uses the prototype surface without retired pages or embedded demo facts", () => {
		const entry = read("./DataModelingPage.tsx");
		const prototypeRoot = fileURLToPath(new URL("./prototype", import.meta.url));
		const source = `${entry}\n${collectSource(prototypeRoot)}`;

		expect(entry).toContain('from "./prototype/DataModelingSurface"');
		expect(source).not.toMatch(
			/PlanningWorkspace|HomeWorkspace|StandardsWorkspace|DimensionalModelingWorkspace|MetricsWorkspace/,
		);
		expect(source).not.toMatch(/prototypeData|usePrototypeToast|建设计划/);
		expect(source).not.toMatch(/项目模型Demo|monthly_execution_rate|月度预算执行率/);

		for (const label of ["建模概览", "数仓规划", "数据标准", "维度建模", "数据指标", "通用工具", "关系图"]) {
			expect(source).toContain(label);
		}
		for (const label of ["创建维度", "创建贴源表"]) {
			expect(source).toContain(label);
		}
		for (const label of ["维度表", "明细表", "汇总表", "应用表"]) expect(source).toContain(`label: "${label}"`);
	});

	it("does not expose the retired construction-plan workflow in the workbench owner", () => {
		const planningService = read("./prototype/services/planningProjectionService.ts");
		const workbenchService = read("./prototype/services/modelWorkbenchService.ts");
		const workbenchEditor = read("./prototype/ModelingWorkbenchEditor.tsx");
		const workbenchSource = `${read("./prototype/ModelingWorkbenchPage.tsx")}\n${workbenchService}\n${workbenchEditor}`;

		expect(planningService).not.toMatch(/warehousePlanApi|warehouseStageLabel|listWarehousePlans/);
		expect(workbenchSource).not.toMatch(
			/建设计划|saveWarehousePlanPolicy|loadConfirmedPlanDomains|listWarehousePlans|目标建设计划/,
		);
	});

	it("keeps workbench route selection and navigation guards deterministic", async () => {
		const module = (await import("./prototype/modelingWorkbenchNavigation")) as Record<string, unknown>;
		const resolveRequestedModelSelection = module.resolveRequestedModelSelection as
			| ((
					models: Array<{ id: string }>,
					requestedModelId: string,
			  ) => { selectedModel: { id: string } | null; normalizedModelId: string })
			| undefined;
		const shouldBlockWorkbenchNavigation = module.shouldBlockWorkbenchNavigation as
			| ((dirty: boolean, currentPathname: string, nextPathname: string) => boolean)
			| undefined;
		const fallback = { id: "model-1" };
		const requested = { id: "model-2" };

		expect(resolveRequestedModelSelection).toBeTypeOf("function");
		if (!resolveRequestedModelSelection) return;
		const normalized = resolveRequestedModelSelection([fallback, requested], "missing-model");
		expect(normalized).toEqual({
			selectedModel: null,
			normalizedModelId: "",
		});
		expect(resolveRequestedModelSelection([fallback, requested], normalized.normalizedModelId)).toEqual(normalized);
		expect(resolveRequestedModelSelection([fallback, requested], requested.id)).toEqual({
			selectedModel: requested,
			normalizedModelId: requested.id,
		});
		expect(resolveRequestedModelSelection([], "missing-model")).toEqual({
			selectedModel: null,
			normalizedModelId: "",
		});

		expect(shouldBlockWorkbenchNavigation).toBeTypeOf("function");
		if (!shouldBlockWorkbenchNavigation) return;
		expect(
			shouldBlockWorkbenchNavigation(true, "/data-modeling/dimensions/workbench", "/data-modeling/dimensions/reverse"),
		).toBe(true);
		expect(
			shouldBlockWorkbenchNavigation(
				true,
				"/data-modeling/dimensions/workbench",
				"/data-modeling/dimensions/workbench",
			),
		).toBe(false);
		expect(
			shouldBlockWorkbenchNavigation(false, "/data-modeling/dimensions/workbench", "/data-modeling/dimensions/reverse"),
		).toBe(false);
	}, 20000);

	it("integrates the approved editor contract into the workbench orchestrator", () => {
		const modeling =
			read("./prototype/ModelingWorkbenchBody.tsx") +
			read("./prototype/useModelingWorkbenchController.tsx") +
			read("./prototype/ModelWorkbenchNavigationGuard.tsx");
		const editor = ["ModelingWorkbenchEditor", "ModelDefinitionForm", "ModelImplementationForm"]
			.map((name) => read(`./prototype/${name}.tsx`))
			.join("\n");
		const fieldTable = read("./prototype/ModelFieldEditorTable.tsx");
		const workbenchService = read("./prototype/services/modelWorkbenchService.ts");
		const implementationBinding = read("./prototype/ModelImplementationBindingFields.tsx");
		const implementationExecution = read("./prototype/ModelImplementationExecutionFields.tsx");
		const partitionFieldSelector = read("./prototype/ModelPartitionFieldSelector.tsx");
		const sourceInventory = read("./prototype/ModelSourceInventoryDialog.tsx");
		const modelingLineCount = read("./prototype/ModelingWorkbenchPage.tsx").trimEnd().split("\n").length;

		for (const label of ["数仓分层", "表名规则", "表中文名", "生命周期", "负责人"]) expect(editor).toContain(label);
		expect(implementationExecution).toContain("存储策略");
		expect(read("./prototype/ModelTargetQualityPanel.tsx")).toContain("目标表质量规则");
		// Sprint-92：可视化与代码是同一创作草稿的两个视图，不再暴露第二套“高级工作区”心智。
		expect(implementationBinding).not.toContain("高级 dbt 工作区");
		expect(editor).not.toContain("<span>业务分类</span>");
		for (const label of ["序号", "字段名称", "类型", "字段显示名", "主键", "非空", "维度属性编码"])
			expect(read("./prototype/fieldColumnPreferences.ts")).toContain(label);
		expect(fieldTable).toContain("useModelFieldDisplay");
		expect(fieldTable).not.toContain("安全等级");
		expect(fieldTable).toContain("onClick={onOpenImport}");
		expect(fieldTable).toContain("disabled={readOnly || !onOpenImport}");
		expect(modeling).toMatch(/import \{ ModelingWorkbenchEditor \} from "\.\/ModelingWorkbenchEditor"/);
		expect(modeling).toMatch(/import \{[^}]*modelDraftFingerprint[^}]*\} from "\.\/modelWorkbenchPresentation"/s);
		expect(modeling).not.toMatch(/saveDimensionDefinitionDraft/);
		expect(modeling).not.toMatch(/useConceptDimensionWorkflow|confirmConceptVersion/);
		expect(modeling).not.toMatch(/ConceptDimensionRecordDialog/);
		expect(modeling).toMatch(/saveModelDefinitionDraft|saveExistingModelDefinition/);
		expect(modeling).toMatch(/ModelWorkbenchCatalogList/);
		expect(modeling).not.toMatch(
			/ModelWorkbenchCatalogPanel|catalogMode|buildWorkbenchCatalogGroups|workbenchCatalogEmptyMessage/,
		);
		expect(modeling).not.toContain("请从目录选择模型");
		expect(modeling).toMatch(/loadModelWorkbenchDraft/);
		expect(modeling).not.toContain("await load(saved.id)");
		expect(workbenchService).toMatch(/saveModelImplementation|targetPhysicalName/);
		expect(editor).toMatch(/import \{ ModelImplementationBindingFields \} from "\.\/ModelImplementationBindingFields"/);
		expect(editor).toMatch(
			/import \{ ModelImplementationExecutionFields \} from "\.\/ModelImplementationExecutionFields"/,
		);
		expect(editor).toContain("<ModelImplementationExecutionFields");
		expect(implementationExecution).toMatch(
			/import \{ ModelPartitionFieldSelector \} from "\.\/ModelPartitionFieldSelector"/,
		);
		expect(implementationExecution).toContain("<ModelPartitionFieldSelector");
		expect(partitionFieldSelector).toContain('aria-label="分区字段"');
		expect(partitionFieldSelector).toContain("已选分区字段");
		expect(editor).toContain("validationErrors.partitionFields");
		for (const label of ["数据来源方式", "输入源表", "上游模型", "事实类型", "时间字段", "应用场景"])
			expect(implementationBinding).toContain(label);
		expect(editor).toContain("产出表英文名");
		expect(workbenchService).toMatch(
			/collectCurrentWarehousePlanSources|sourceRefs: draft\.sourceRefs|dependsOn: draft\.dependsOn/,
		);
		expect(read("./prototype/useModelDraftFields.ts")).toMatch(/applyModelDraftFieldPatch/);
		expect(modeling).toMatch(/reconcileModelDraftSources/);
		expect(implementationBinding).not.toMatch(/disabled=\{!context\.planId\}/);
		expect(sourceInventory).toContain("initializeModelSpecCreationContext()");
		expect(sourceInventory).not.toContain("createWarehousePlan");
		expect(sourceInventory).toContain("saveWarehousePlanSources");
		expect(modeling).toMatch(/isConceptDimensionDraft/);
		expect(modeling).toMatch(/conceptDimensionDraftFromView/);
		expect(editor).toContain("版本与记录");
		expect(modeling).toContain("<ModelWizardFrame");
		expect(editor).toContain("<ModelWizardEditorActions");
		expect(modeling).toContain('"beforeunload"');
		expect(modeling).toMatch(/const blocker\s*=\s*useBlocker\(/);
		expect(modeling).toContain("blocker.proceed()");
		expect(modeling).toContain("onStay={blocker.reset}");
		expect(modeling).not.toMatch(/function ModelEditor|function FieldTable/);
		expect(modelingLineCount).toBeLessThanOrEqual(800);
	});

	it("keeps warehouse-layer code conflicts actionable", () => {
		const planningEditors = read("./prototype/PlanningEditors.tsx");

		expect(planningEditors).toContain('failure.code === "WAREHOUSE_LAYER_CODE_CONFLICT"');
		expect(planningEditors).toContain("已删除编码不能复用");
		expect(planningEditors).toMatch(/codeInputRef\.current\?\.focus\(\)/);
	});

	it("connects production pages to canonical owners and keeps unsupported actions disabled", () => {
		const planning = read("./prototype/PlanningPage.tsx");
		const dataArchitecturePage = read("../data-architecture/DataArchitecturePage.tsx");
		const dataArchitectureNavigation = read("../data-architecture/navigation.ts");
		const planningEditors = read("./prototype/PlanningEditors.tsx");
		const catalogEditors = read("./prototype/PlanningCatalogEditors.tsx");
		const planningStyles = read("./data-modeling.css");
		const modeling =
			read("./prototype/ModelingWorkbenchBody.tsx") + read("./prototype/useModelingWorkbenchController.tsx");
		const catalogList = read("./prototype/ModelWorkbenchCatalogList.tsx");
		const createMenu = read("./prototype/ModelWorkbenchCreateMenu.tsx");
		const catalogActions = read("./prototype/useCatalogActions.ts");
		const modelDialogs = read("./prototype/ModelWorkbenchDialog.tsx");
		const advancedDbtWorkspace = read("./prototype/AdvancedDbtWorkspace.tsx");
		const modelPublishDialog = read("./prototype/ModelPublishDialog.tsx");
		const modelReleaseWorkflow = read("./prototype/ModelReleaseWorkflowPanel.tsx");
		const modelSpecApi = read("../../api/modelSpecApi.ts");
		const reverse = read("./prototype/ReverseModelingPage.tsx") + read("./prototype/ReverseImportCompleteStep.tsx");
		const tools = read("./prototype/ToolsPage.tsx");
		const toolWorkflows = read("../../features/modeling/navigation/dataModelingToolWorkflows.ts");
		const standardsService = read("./prototype/services/standardsProjectionService.ts");
		const relationshipService = read("../../api/services/modelingRelationshipGraphService.ts");
		const relationshipPage = read("./prototype/RelationshipGraphPage.tsx");
		const metrics = read("./prototype/MetricsPage.tsx");
		const prototypeSource = collectSource(fileURLToPath(new URL("./prototype", import.meta.url)));

		expect(planning).toMatch(/Drawer|新建/);
		expect(planning).not.toMatch(/PlanningSidebar|navigationSurface|sidebarActiveView|dmx-planning-layout/);
		expect(dataArchitecturePage).not.toContain("resolveDataArchitectureNavigation");
		expect(dataArchitecturePage).not.toMatch(/navigationSurface|sidebarActiveView/);
		expect(dataArchitectureNavigation).not.toMatch(/modelingSpaceDataArchitecturePath|source:\s*"modeling-space"/);
		expect(planning).toMatch(/CatalogDomainForm|BusinessProcessForm|DataMartForm|SubjectDomainForm/);
		expect(planningEditors).toMatch(/createBusinessProcessApi|createDataMart|createSubjectDomain/);
		expect(planningEditors).toMatch(/confirmDataMart|confirmSubjectDomain/);
		expect(catalogEditors).toMatch(/CatalogDomainForm|listPlanningCatalogDomains/);
		expect(catalogEditors).not.toMatch(/loadPlanningContextPolicy|warehousePlanApi|建模策略/);
		expect(existsSync(new URL("./prototype/PlanningSidebar.tsx", import.meta.url))).toBe(false);
		expect(planningStyles).not.toMatch(/\.dmx-planning-(?:layout|sidebar)/);
		const publishSectionRule = planningStyles.match(/\.dmx-publish-grid > section\s*\{([^}]*)\}/)?.[1] || "";
		expect(publishSectionRule).toContain("min-width: 0");
		expect(modeling).toMatch(/saveModelDraft|ModelWorkbenchDialog/);
		expect(catalogActions).not.toMatch(/archiveModelSpec/);
		expect(catalogActions).toContain("共享任务继续加工其余模型");
		expect(catalogActions).toContain("数仓物理表及数据");
		expect(catalogList).toContain("全部状态");
		expect(catalogList).toContain("全部数据域");
		expect(catalogList).toMatch(/title: "版本与更新",\s*dataIndex: "revision"/);
		expect(catalogList).not.toContain("planId.slice(0, 8)");
		expect(catalogList).toContain("MODEL_CURRENT_PROGRESS_LABELS[status]");
		expect(catalogList).not.toContain("statusLabel(row.status)");
		expect(modeling).not.toMatch(/ModelWorkbenchCatalogPanel|WorkbenchCatalogTree|buildWorkbenchCatalogGroups/);
		expect(catalogList).toMatch(/ModelWorkbenchCreateMenu|新建模型/);
		expect(catalogList).not.toContain("进入目录编辑器");
		expect(createMenu).not.toMatch(/onCreate\("dimension"/);
		expect(createMenu).toContain('kind: "dimension-table"');
		expect(createMenu).toContain("创建贴源表");
		expect(createMenu).toContain('label: "创建维度表"');
		expect(createMenu).toContain('label: "创建明细表"');
		expect(createMenu).toContain('label: "创建汇总表"');
		expect(createMenu).toContain('label: "创建应用表"');
		expect(modeling).not.toMatch(/onConfirmDimension=/);
		expect(modeling).toMatch(/fieldRowIds|key=\{fieldRowIds\[index\]\}/);
		expect(createMenu).not.toContain("概念模型");
		expect(createMenu).toContain("模型类型");
		expect(createMenu).not.toContain("请选择业务分类");
		expect(read("./prototype/ModelCompactEditorActions.tsx")).toContain("查看关联");
		expect(catalogList).toContain("结构与运行");
		expect(modeling).toMatch(/useCatalogActions/);
		expect(catalogActions).toMatch(/deleteModelSpec|deleteDimensionDefinition|retireDimensionDefinition/);
		expect(modeling).toMatch(
			/getModelAuthoringContext|authoringContext|implementationRevision|useDataModelingMenuGrant/,
		);
		expect(advancedDbtWorkspace).toMatch(/EDIT_IMPLEMENTATION|canMaintain/);
		expect(`${modeling}\n${advancedDbtWorkspace}`).not.toMatch(/接管代码实现|当前由代码维护|转为可视化维护/);
		expect(`${modelDialogs}\n${advancedDbtWorkspace}`).not.toMatch(/\/api\/etl\/dbt\/files|\/etl\/dbt\/files/);
		expect(existsSync(new URL("./prototype/services/compileSelectedModels.ts", import.meta.url))).toBe(false);
		expect(modelPublishDialog).not.toContain("ModelDefinitionPublicationPanel");
		expect(modelPublishDialog).toContain("ModelReleaseProgressDialog");
		const releaseProgressDialog = read("./prototype/ModelReleaseProgressDialog.tsx");
		expect(releaseProgressDialog).toContain("startReleaseProgressBuild");
		expect(releaseProgressDialog.match(/modelSpecIds: requestedIds/g)).toHaveLength(2);
		expect(modelPublishDialog).not.toMatch(
			/startModelBuildIntent|buildReleaseCandidate|runReleaseCandidateQuality|ModelPublishFlow/,
		);
		expect(modelSpecApi).not.toMatch(/export const (startModelBuildIntent|buildReleaseCandidate)/);
		expect(modelReleaseWorkflow).toMatch(/发布流程|工程验证|治理数据质量|发布登记|上线就绪|无需另行审批/);
		expect(modelReleaseWorkflow).toMatch(/ruleVersionId|bindingId|runId|evidenceChecksum|violations/);
		expect(modelReleaseWorkflow).toMatch(/PUBLISHED|ONLINE|latestRelation/);
		expect(modelDialogs.trimEnd().split("\n").length).toBeLessThanOrEqual(850);
		expect(advancedDbtWorkspace).toMatch(/state === "COMMITTED"|创建新草稿版本/);
		expect(reverse).toMatch(/inspectDbtModelArchive|previewModelSpecImport|applyModelSpecImport/);
		expect(reverse).toMatch(/retryModelSpecImport|forwardUndoModelSpecImport|renameMappings/);
		expect(reverse).toMatch(/defaultImportConflictResolutions|key=\{mapping\._clientId\}/);
		expect(reverse).toContain('item.action !== "BLOCKED"');
		expect(reverse).toMatch(/conversionMode === "DBT_BACKED"|isAdvancedDbtImportResult/);
		expect(reverse).toContain("open=advanced");
		// 旧的 ?open=advanced 深链仍被支持，只是消费点收口到了 modelingWorkbenchMode。
		expect(modeling).toMatch(/normalizeWorkbenchView/);
		expect(read("./prototype/modelingWorkbenchMode.ts")).toMatch(/params\.get\("open"\) === "advanced"/);
		// Sprint-91：进入代码模式改为写 URL 的 view 参数，不再有 dialog 状态。
		expect(modeling).toMatch(/params\.set\("view", "code"\)/);
		expect(reverse).toContain("useDataModelingMenuGrant");
		expect(prototypeSource).not.toContain("useCatalogMaintainerAccess");
		expect(standardsService).not.toContain("deleteGlossaryTerm");
		expect(relationshipService).toContain("limit: GRAPH_PAGE_SIZE");
		expect(relationshipService).not.toMatch(/kind:\s*kindForView|query:\s*query\.query/);
		// The page preserves the existing formula while the canonical editor owns inputs.
		expect(metrics).toContain('expressionSql: selected.expressionSql || ""');
		expect(metrics).not.toMatch(/(?:value|defaultValue)=\{[^}]*expressionSql/);
		expect(metrics).toContain("<MetricEditor");
		expect(metrics).not.toMatch(/loadPlanningContextPolicy|warehousePlanApi|建模策略/);
		expect(metrics).toContain('from "@/components/table"');
		expect(metrics).toMatch(/<CompactTable<IndicatorDefinition>/);
		expect(metrics).toContain('className="dmx-list-toolbar"');
		expect(metrics).toContain("返回指标列表");
		expect(metrics).not.toMatch(/<aside className="dmx-metric-catalog"/);
		expect(metrics).not.toContain("dmx-metric-tree");
		expect(tools).toMatch(/getDataModelingToolWorkflows/);
		expect(tools).not.toMatch(/mock|demo/i);
		expect(toolWorkflows).toContain('title: "dbt ZIP 建模"');
		expect(toolWorkflows).toContain('owner: "统一模型创作"');
		expect(relationshipPage).toMatch(/LineageGraph|projectModelingRelationshipGraph/);
		expect(relationshipPage).toContain('aria-label="选择数仓规划"');
		expect(relationshipPage).not.toMatch(/positionNodes|<svg/);
	});

	it("keeps the product copy aligned with the approved menu corrections", () => {
		const navigation = read("./navigation.ts");
		expect(navigation).toContain('title: "建模概览"');
		expect(navigation).not.toContain('title: "建模策略"');
		expect(navigation).not.toMatch(/title: "首页"|title: "系统管理"|home\/recent|home\/tasks/);
	});
});

describe("data mart form guidance (S10DC-125)", () => {
	it("explains immutable retirement and the accepted code format in the planning editor", () => {
		const editors = read("./prototype/PlanningEditors.tsx");
		expect(editors).toContain("已退役的数据集市仅供查看");
		expect(editors).toContain("RISK_MART_V1_0");
	});
});

it("opens read-only recompute evidence from the current model workbench selection", () => {
	const catalog = read("./prototype/ModelWorkbenchCatalogList.tsx");
	const preview = read("./prototype/ModelRecomputePreviewAction.tsx");
	const runApi = read("../../api/modelRunPlanApi.ts");
	expect(catalog).toMatch(/<ModelRecomputePreviewAction models=\{selectedModels\}/);
	expect(preview).toContain('tab: "schedule", planId');
	expect(preview).toContain("modelRunSubmissionFeedback(submitted)");
	expect(preview).not.toMatch(/deployPlanExecution|runPlanExecutionNow/);
	expect(runApi).toMatch(/api\.get<ModelRecomputePreview>\(\{\s*url: `[^`]*\/recompute-preview`/);
});
