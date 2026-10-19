import { FileArchive } from "lucide-react";
import { type ReactNode } from "react";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type {
	ModelingImportContextHeader,
	ModelingImportDomainBinding,
	ModelingImportSourceBinding,
} from "@/api/services/modelingImportContextService";
import type { Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { Button, Status } from "./PrototypePrimitives";
import { createRenameMapping, type RenameMapping } from "./services/modelImportUiState";
import { candidateEligibility, inspectionSummary, packageProfileLabel } from "./services/reverseModelingInspection";

import { ReverseImportBatchSettings, type ImportBatchControls } from "./ReverseImportBatchSettings";
import {
	type PreviewReadinessInput,
	requiredImportSources,
	resolveImportSourceReadiness,
	suggestImportSourceMappings,
} from "./services/importSourceMapping";
import { kitSourcesToCheck, ReverseImportKitFreshness } from "./ReverseImportKitFreshness";
import { ReverseImportSourceCandidates } from "./ReverseImportSourceCandidates";
import { ReverseImportSourceMappingSheet } from "./ReverseImportSourceMappingSheet";
import { ReverseImportSourceRegistration } from "./ReverseImportSourceRegistration";
import { ReverseModelingDiagnostics } from "./ReverseModelingDiagnostics";
import { ImportSemanticsTable } from "./ReverseImportSemanticsTable";
import { ReverseImportSection } from "./ReverseImportSection";

type ImportStandardBinding = NonNullable<ModelSpecImportSemanticOverride["standardBindings"]>[number];

function hasBindingEvidence(binding: ImportStandardBinding): boolean {
	return Object.entries(binding).some(
		([key, value]) => key !== "fieldName" && value !== undefined && value !== null && value !== "",
	);
}

export function applyModelSecurityLevel(
	override: ModelSpecImportSemanticOverride,
	fieldNames: string[],
	securityLevel: string,
): ModelSpecImportSemanticOverride {
	const current = new Map((override.standardBindings || []).map((binding) => [binding.fieldName, binding]));
	const targetFields = new Set(fieldNames.filter(Boolean));
	const untouched = (override.standardBindings || []).filter((binding) => !targetFields.has(binding.fieldName));
	const updated = fieldNames
		.filter(Boolean)
		.map((fieldName) => ({
			...(current.get(fieldName) || { fieldName }),
			securityLevel: securityLevel || undefined,
		}))
		.filter(hasBindingEvidence);
	return { ...override, standardBindings: [...untouched, ...updated] };
}

export function modelSecurityLevel(override: ModelSpecImportSemanticOverride, fieldNames: string[]): string {
	if (!fieldNames.length) return "";
	const levels = fieldNames.map(
		(fieldName) => override.standardBindings?.find((binding) => binding.fieldName === fieldName)?.securityLevel || "",
	);
	return levels.every((level) => level && level === levels[0]) ? levels[0] : "";
}

const NO_FIELD_CONTRACT_HINT =
	"dbt 包未提供带类型的字段定义（需 contract.enforced 且各列声明 data_type），无法确认字段发布密级";

/** Everything still blocking 生成预览, in the order a user can resolve it; empty means ready. */
export function previewReadinessIssues({
	inspection,
	planId,
	selected,
	semanticOverrides,
	sources = [],
	sourceMappings = {},
}: PreviewReadinessInput): string[] {
	if (!inspection) return ["请先完成包检查"];
	const issues: string[] = [];
	if (!planId) issues.push("请选择数仓规划");
	if (!selected.length) issues.push("请至少勾选一个可导入模型");
	issues.push(...resolveImportSourceReadiness(inspection.package, selected, sources, sourceMappings).issues);
	const byId = new Map(inspection.package.models.map((model) => [model.dbtUniqueId, model]));
	for (const uniqueId of selected) {
		const model = byId.get(uniqueId);
		if (!model) continue;
		const label = model.name || uniqueId;
		const override = semanticOverrides[uniqueId] || { modelUniqueId: uniqueId };
		const fieldNames = (model.columns || []).map((column) => column.name);
		if (!fieldNames.length) issues.push(`${label}：${NO_FIELD_CONTRACT_HINT}，请取消勾选或补充后重新上传`);
		else if (!modelSecurityLevel(override, fieldNames)) issues.push(`${label}：请确认发布密级`);
	}
	return issues;
}

export function StrategyStep({ archive, onArchive }: { archive: File | null; onArchive: (file: File | null) => void }) {
	return (
		<>
			<div className="dmx-strategy-cards dmx-strategy-cards-single">
				<button className="active" disabled type="button">
					<FileArchive size={22} />
					<span>
						<strong>导入 dbt ZIP</strong>
						<small>识别包类型、结构记录与可导入范围</small>
					</span>
				</button>
			</div>
			<div className="dmx-dbt-drop">
				<input
					accept=".zip,application/zip"
					aria-label="选择 dbt ZIP"
					className="dmx-dropzone-input"
					onChange={(event) => onArchive(event.target.files?.[0] || null)}
					type="file"
				/>
				<FileArchive size={30} />
				<strong>选择 dbt 项目 ZIP</strong>
				<p>先检查包内容，不执行其中的 SQL 或宏；检查完成后再选择数仓规划并生成预览。</p>
				{archive ? <small>已选择：{archive.name}</small> : null}
			</div>
		</>
	);
}

type ConfirmStepProps = {
	batchControls?: ImportBatchControls;
	/** Per-key target mapping of package-local grouping keys (S106 F2-T01), shown after the batch defaults. */
	keyMappingPanel?: ReactNode;
	/** Field classification confirmation and the CSV worksheets, shown after the model list. */
	worksheetPanel?: ReactNode;
	onSourcesChanged?: (sources: ModelingImportSourceBinding[], planId: string) => void;
	inspection: DbtArchiveInspection;
	plans: ModelingImportContextHeader[];
	planId: string;
	plansLoading: boolean;
	/** Rendered in place of the empty plan hint, e.g. the department public-layer initializer. */
	planInitializer?: ReactNode;
	onPlanId: (value: string) => void;
	selected: string[];
	onSelected: (ids: string[]) => void;
	domains: ModelingImportDomainBinding[];
	domainMappings: Record<string, string>;
	onDomainMapping: (code: string, value: string) => void;
	sources: ModelingImportSourceBinding[];
	sourceMappings: Record<string, string>;
	onSourceMapping: (code: string, value: string) => void;
	businessProcesses: Sprint64BusinessProcess[];
	dataMarts: DataMartView[];
	subjectDomains: SubjectDomainView[];
	renameMappings: RenameMapping[];
	onRenameMappings: (mappings: RenameMapping[]) => void;
	semanticOverrides: Record<string, ModelSpecImportSemanticOverride>;
	onSemanticOverride: (id: string, value: ModelSpecImportSemanticOverride) => void;
};

export function ConfirmStep(props: ConfirmStepProps) {
	const {
		inspection,
		batchControls,
		keyMappingPanel,
		worksheetPanel,
		onSourcesChanged,
		plans,
		planId,
		plansLoading,
		planInitializer,
		onPlanId,
		selected,
		onSelected,
		domains,
		domainMappings,
		onDomainMapping,
		sources,
		sourceMappings,
		onSourceMapping,
		businessProcesses,
		dataMarts,
		subjectDomains,
		renameMappings,
		onRenameMappings,
		semanticOverrides,
		onSemanticOverride,
	} = props;
	const summary = inspectionSummary(inspection);
	const profile =
		inspection.report?.packageProfile ||
		(inspection.package.dbt.manifestVersion === "source-project/v1" ? "SOURCE_ONLY" : "ARTIFACT_RICH");
	const packageDomains = Array.from(
		new Set(
			inspection.package.models
				.map((model) => model.semantics?.domainCode?.trim())
				.filter((value): value is string => Boolean(value)),
		),
	);
	const packageSources = requiredImportSources(inspection.package, selected);
	const mappedSources = packageSources.filter(([sourceId]) => sourceMappings[sourceId]).length;
	const planName = plans.find((plan) => plan.id === planId)?.name || planId;
	const diagnostics =
		inspection.report?.diagnostics ||
		inspection.compatibility.issues.map((issue) => ({
			...issue,
			axis: "IMPORT_PROJECTION" as const,
			severity: "ERROR" as const,
			blocksImport: true,
			modelUniqueId: null,
			affectedUniqueIds: [],
		}));
	const sqlNotices = diagnostics.filter((diagnostic) => {
		if (diagnostic.axis !== "IMPORT_PROJECTION" || !diagnostic.code.startsWith("SQL_")) return false;
		const ids = diagnostic.modelUniqueId ? [diagnostic.modelUniqueId] : diagnostic.affectedUniqueIds;
		const models = ids.length
			? ids.map((id) => inspection.package.models.find((model) => model.dbtUniqueId === id))
			: inspection.package.models;
		return (
			models.length > 0 &&
			models.every(
				(model) =>
					model &&
					model.conversion?.mode === "DBT_BACKED" &&
					candidateEligibility(inspection, model.dbtUniqueId) === "ELIGIBLE",
			)
		);
	});
	const remaining = diagnostics.filter((diagnostic) => !sqlNotices.includes(diagnostic));
	const groups = [
		{ title: "导入前需处理", blocking: true, items: remaining.filter((item) => item.blocksImport) },
		{
			title: "导入说明（不阻断草稿导入）",
			blocking: false,
			items: remaining.filter((item) => !item.blocksImport && item.axis !== "MATERIALIZATION"),
		},
		{
			title: "后续构建注意事项（不阻断草稿导入）",
			blocking: false,
			items: remaining.filter((item) => !item.blocksImport && item.axis === "MATERIALIZATION"),
		},
	];
	const canImport =
		inspection.compatibility.importProjection === "IMPORTABLE" &&
		summary.eligible > 0 &&
		summary.blocked === 0 &&
		summary.requiresMapping === 0 &&
		groups[0].items.length === 0;
	return (
		<>
			<div className="dmx-wizard-heading">
				<div>
					<h3>检查报告与模型映射</h3>
					<p>导入只生成模型草稿；是否可以构建，将在“构建与检查”阶段确认。</p>
				</div>
				<Status tone={inspection.compatibility.importProjection === "BLOCKED" ? "danger" : "info"}>
					{packageProfileLabel(profile)}
				</Status>
			</div>
			<div className="dmx-inspection-axes">
				<div>
					<small>包结构检查</small>
					<strong>
						{inspection.compatibility.inspection === "SUPPORTED"
							? "支持检查"
							: inspection.compatibility.inspection === "UNSUPPORTED"
								? "不支持"
								: "待确认"}
					</strong>
				</div>
				<div>
					<small>草稿导入能力</small>
					<strong>
						{inspection.compatibility.importProjection === "IMPORTABLE"
							? "可导入草稿"
							: inspection.compatibility.importProjection === "BLOCKED"
								? "导入受阻"
								: "仅可查看结构"}
					</strong>
				</div>
				<div>
					<small>后续构建环境</small>
					<strong>
						{inspection.compatibility.materialization === "CERTIFIED"
							? "已认证"
							: inspection.compatibility.materialization === "NOT_CERTIFIED"
								? "尚未认证"
								: inspection.compatibility.materialization === "UNSUPPORTED"
									? "不支持构建"
									: "待确认"}
					</strong>
				</div>
			</div>
			<div className="dmx-inspection-summary">
				<Status tone="info">识别 {summary.discovered}</Status>
				<Status>技术节点 {summary.technicalOnly}</Status>
				<Status tone="success">可导入 {summary.eligible}</Status>
				<Status tone="warning">待补充 {summary.requiresMapping}</Status>
				<Status tone={summary.blocked ? "danger" : "neutral"}>阻断 {summary.blocked}</Status>
			</div>
			<p>
				{canImport
					? "可以继续导入草稿。请完成下方模型映射并生成预览；导入不会自动发布或构建。"
					: "请处理受阻模型或补充映射，最终可导入范围以预览结果为准。"}
			</p>
			{sqlNotices.length > 0 ? (
				<div className="dmx-capability-note">
					<strong>SQL 编辑说明（不阻断草稿导入）</strong>
					<p>部分 SQL 无法完整转换为可视化配置，将保留原始 SQL。导入后请通过代码模式编辑，无需因此重新上传。</p>
				</div>
			) : null}
			<ReverseModelingDiagnostics
				groups={groups}
				modelNames={Object.fromEntries(
					inspection.package.models.map((model) => [
						model.dbtUniqueId,
						semanticOverrides[model.dbtUniqueId]?.businessName || model.name,
					]),
				)}
			/>
			{diagnostics.length > 0 ? (
				<details>
					<summary>查看技术诊断详情</summary>
					{diagnostics.map((diagnostic, index) => (
						<p key={`${diagnostic.code}-${index}`}>
							{diagnostic.axis} · {diagnostic.code}：{diagnostic.message}
						</p>
					))}
				</details>
			) : null}
			<ReverseImportSection
				title="数仓规划与来源"
				hint="先选定数仓规划，再把包内 source 映射到规划内已确认的来源。"
				summary={
					<>
						{planId ? planName : "未选择数仓规划"}
						{packageSources.length ? ` · 来源已映射 ${mappedSources}/${packageSources.length}` : ""}
					</>
				}
			>
				<div className="dmx-mapping-grid">
					<label className="dmx-reverse-plan">
						<span>数仓规划</span>
						<select disabled={plansLoading} onChange={(event) => onPlanId(event.target.value)} value={planId}>
							<option value="">请选择已确认的数仓规划</option>
							{plans.map((plan) => (
								<option key={plan.id} value={plan.id}>
									{plan.name || plan.id}
								</option>
							))}
						</select>
					</label>
					{!plansLoading && !plans.length
						? planInitializer || (
								<small className="dmx-reverse-plan-init" role="alert">
									当前部门尚未建立部门公共层（数仓规划）。请在模型工作台选择部门并创建部门公共层后，再返回逆向导入。
								</small>
							)
						: null}
					{!batchControls
						? packageDomains.map((code) => (
								<label key={code}>
									<span>数据域 {code}</span>
									<select
										onChange={(event) => onDomainMapping(code, event.target.value)}
										value={domainMappings[code] || ""}
									>
										<option value="">请选择已确认数据域</option>
										{domains.map((domain) => (
											<option key={domain.domainId} value={domain.domainId}>
												{domain.name || domain.code || domain.domainId}
											</option>
										))}
									</select>
								</label>
							))
						: null}
				</div>
				{onSourcesChanged ? (
					<ReverseImportSourceRegistration key={planId} planId={planId} onSourcesChanged={onSourcesChanged} />
				) : null}
				<ReverseImportSourceCandidates
					onSourceMapping={onSourceMapping}
					onSourcesChanged={onSourcesChanged}
					planId={planId}
					relations={packageSources}
				/>
				{!sources.length && packageSources.length ? (
					<p role="alert">当前建模环境没有已确认且结构一致的来源，请先登记并确认来源。</p>
				) : null}
				{packageSources.length ? (
					<section aria-label="来源映射" className="dmx-import-batch-settings">
						<h4>来源映射</h4>
						<p>未选择的来源会自动匹配；匹配不到时会阻断生成预览。</p>
						{sources.length ? (
							<Button
								onClick={() => {
									Object.entries(suggestImportSourceMappings(packageSources, sources, sourceMappings)).forEach(
										([id, binding]) => onSourceMapping(id, binding),
									);
								}}
							>
								按同名源表匹配
							</Button>
						) : null}
						<div className="dmx-mapping-grid">
							{packageSources.map(([sourceId, sourceName]) => (
								<label key={sourceId}>
									<span>来源 {sourceName}</span>
									<select
										onChange={(event) => onSourceMapping(sourceId, event.target.value)}
										value={sourceMappings[sourceId] || ""}
									>
										<option value="">自动匹配（可能阻断）</option>
										{sources.map((binding) => (
											<option key={binding.bindingId} value={binding.bindingId}>
												{binding.displayName || binding.sourceId || binding.bindingId}
											</option>
										))}
									</select>
								</label>
							))}
						</div>
					</section>
				) : null}
				{sources.length ? (
					<ReverseImportSourceMappingSheet
						fileName={inspection.package.dbt?.projectName || "dbt"}
						mappings={sourceMappings}
						onApply={(applied) => Object.entries(applied).forEach(([id, binding]) => onSourceMapping(id, binding))}
						relations={packageSources}
						sources={sources}
					/>
				) : null}
				<ReverseImportKitFreshness
					planId={planId}
					sources={kitSourcesToCheck(
						inspection.package,
						packageSources.map(([sourceId]) => sourceId),
					)}
				/>
			</ReverseImportSection>
			{batchControls || keyMappingPanel ? (
				<ReverseImportSection
					title="整包设置与分组键映射"
					hint="设置一次，模型默认继承；单个模型可在模型清单中单独调整。"
				>
					{batchControls ? (
						<ReverseImportBatchSettings
							controls={batchControls}
							context={{ domains, businessProcesses, dataMarts, subjectDomains }}
						/>
					) : null}
					{keyMappingPanel}
				</ReverseImportSection>
			) : null}
			<ReverseImportSection
				title="模型清单"
				hint="勾选要导入的模型，按需调整单个模型的业务名称、归属与发布密级。"
				summary={`已选择 ${selected.length} / ${inspection.package.models.length}`}
			>
				<ImportSemanticsTable
					batchControls={batchControls}
					inspection={inspection}
					domains={domains}
					onSelected={onSelected}
					onSemanticOverride={onSemanticOverride}
					selected={selected}
					semanticOverrides={semanticOverrides}
					businessProcesses={businessProcesses}
					dataMarts={dataMarts}
					domainMappings={domainMappings}
					subjectDomains={subjectDomains}
				/>
			</ReverseImportSection>
			{worksheetPanel}
			<ReverseImportSection
				title="重新导入重命名映射（可选）"
				hint="只处理明确确认的 old unique_id → new unique_id。"
				summary={renameMappings.length ? `${renameMappings.length} 条映射` : undefined}
				defaultOpen={renameMappings.length > 0}
			>
				<section className="dmx-rename-mappings">
					<Button onClick={() => onRenameMappings([...renameMappings, createRenameMapping()])}>新增映射</Button>
					{renameMappings.map((mapping, index) => (
						<div className="dmx-rename-mapping-row" key={mapping._clientId}>
							<input
								aria-label={`旧 unique_id ${index + 1}`}
								onChange={(event) =>
									onRenameMappings(
										renameMappings.map((item, row) =>
											row === index ? { ...item, oldUniqueId: event.target.value } : item,
										),
									)
								}
								placeholder="旧 unique_id"
								value={mapping.oldUniqueId}
							/>
							<span>→</span>
							<input
								aria-label={`新 unique_id ${index + 1}`}
								onChange={(event) =>
									onRenameMappings(
										renameMappings.map((item, row) =>
											row === index ? { ...item, newUniqueId: event.target.value } : item,
										),
									)
								}
								placeholder="新 unique_id"
								value={mapping.newUniqueId}
							/>
							<Button danger onClick={() => onRenameMappings(renameMappings.filter((_, row) => row !== index))}>
								删除
							</Button>
						</div>
					))}
				</section>
			</ReverseImportSection>
		</>
	);
}
