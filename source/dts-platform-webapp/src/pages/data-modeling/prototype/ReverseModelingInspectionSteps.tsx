import { FileArchive } from "lucide-react";
import "./ReverseImportConfirmation.css";
import type { ReactNode } from "react";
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
import { type ImportBatchControls, ReverseImportBatchSettings } from "./ReverseImportBatchSettings";
import { kitSourcesToCheck, ReverseImportKitFreshness } from "./ReverseImportKitFreshness";
import { ReverseImportSection } from "./ReverseImportSection";
import { ImportSemanticsTable } from "./ReverseImportSemanticsTable";
import { ReverseImportSourceCandidates } from "./ReverseImportSourceCandidates";
import { ReverseImportSourceMappingSheet } from "./ReverseImportSourceMappingSheet";
import { ReverseImportSourceRegistration } from "./ReverseImportSourceRegistration";
import { ReverseModelingDiagnostics } from "./ReverseModelingDiagnostics";
import {
	type PreviewReadinessInput,
	requiredImportSources,
	resolveImportSourceReadiness,
} from "./services/importSourceMapping";
import { createRenameMapping, type RenameMapping } from "./services/modelImportUiState";
import { candidateEligibility, inspectionSummary, packageProfileLabel } from "./services/reverseModelingInspection";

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

/** Every field carries a confirmed level; field-level confirmation may leave them different. */
export function modelFieldsClassified(override: ModelSpecImportSemanticOverride, fieldNames: string[]): boolean {
	const levels = new Map(
		(override.standardBindings || []).map((binding) => [binding.fieldName, binding.securityLevel]),
	);
	return fieldNames.length > 0 && fieldNames.every((fieldName) => Boolean(levels.get(fieldName)));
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
	if (!planId) issues.push("请先建立当前部门公共层");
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
		else if (!modelFieldsClassified(override, fieldNames)) issues.push(`${label}：请确认发布密级`);
	}
	return issues;
}

/** Per-object issues sharing one reason collapse into a single line, so a large package lists each reason once. */
export function summarizeReadinessIssues(issues: string[], shown = 3): string[] {
	const byReason = new Map<string, string[]>();
	for (const issue of issues) {
		const at = issue.indexOf("：");
		const reason = at < 0 ? issue : issue.slice(at + 1);
		byReason.set(reason, [...(byReason.get(reason) || []), at < 0 ? "" : issue.slice(0, at)]);
	}
	return Array.from(byReason, ([reason, subjects]) =>
		subjects.length > shown
			? [`${reason}（${subjects.length} 项：${subjects.slice(0, shown).join("、")} 等）`]
			: subjects.map((subject) => (subject ? `${subject}：${reason}` : reason)),
	).flat();
}

/** What still blocks 生成预览, one line per reason. */
export function PreviewReadiness({ issues }: { issues: string[] }) {
	if (!issues.length) return null;
	return (
		<section className="dmx-reverse-readiness" aria-label="生成预览前待完成" role="status">
			<strong>生成预览前还需完成</strong>
			<ul>
				{summarizeReadinessIssues(issues).map((issue) => (
					<li key={issue}>{issue}</li>
				))}
			</ul>
		</section>
	);
}

export function StrategyStep({ archive, onArchive }: { archive: File | null; onArchive: (file: File | null) => void }) {
	return (
		<div className="dmx-dbt-drop">
			<div className="mb-2 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-4 py-2 text-center text-sm font-medium text-red-700">
				<span className="text-red-500">★</span>
				<span className="text-center">非密模块禁止处理涉密数据</span>
			</div>
			<input
				accept=".zip,application/zip"
				aria-label="选择 dbt ZIP"
				className="dmx-dropzone-input"
				onChange={(event) => onArchive(event.target.files?.[0] || null)}
				type="file"
			/>
			<FileArchive size={30} />
			<strong>选择 dbt 项目 ZIP</strong>
			{archive ? <small>已选择：{archive.name}</small> : null}
		</div>
	);
}

type ConfirmStepProps = {
	batchControls?: ImportBatchControls;
	/** Per-key target mapping of package-local grouping keys (S106 F2-T01), shown after the batch defaults. */
	keyMappingPanel?: ReactNode;
	/** Field classification confirmation and the CSV worksheets, shown under 高级选项 after the model list. */
	worksheetPanel?: ReactNode;
	onSourcesChanged?: (sources: ModelingImportSourceBinding[], planId: string) => void;
	inspection: DbtArchiveInspection;
	plans: ModelingImportContextHeader[];
	planId: string;
	plansLoading: boolean;
	/** Rendered in place of the empty plan hint, e.g. the department public-layer initializer. */
	planInitializer?: ReactNode;
	/** Compatibility for embedded callers; department ownership is no longer selectable here. */
	onPlanId?: (value: string) => void;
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
	const currentPlan = plans.find((plan) => plan.id === planId);
	const planName = currentPlan?.name?.endsWith("公共层") ? currentPlan.name : "当前部门公共层";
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
		if (diagnostic.blocksImport || diagnostic.axis !== "IMPORT_PROJECTION" || !diagnostic.code.startsWith("SQL_"))
			return false;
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
	const modelNames = Object.fromEntries(
		inspection.package.models.map((model) => [
			model.dbtUniqueId,
			semanticOverrides[model.dbtUniqueId]?.businessName || model.name,
		]),
	);
	const groups = [
		{ title: "导入前需处理", blocking: true, items: remaining.filter((item) => item.blocksImport) },
		{
			title: "待补充的模型信息",
			blocking: false,
			items: remaining.filter((item) => !item.blocksImport && item.recoveryAction === "COMPLETE_MAPPING"),
		},
	];
	const notices = remaining.filter((item) => !item.blocksImport && item.recoveryAction !== "COMPLETE_MAPPING");
	return (
		<>
			<section className="dmx-confirm-report" aria-label="包检查结果">
				<h3>包检查结果</h3>
				<strong>
					{inspection.compatibility.importProjection === "BLOCKED"
						? "导入受阻，请先处理下方提示"
						: summary.blocked || summary.requiresMapping || diagnostics.some((item) => item.blocksImport)
							? `已识别 ${summary.discovered} 个模型，请先处理下方提示`
							: summary.eligible
								? `已识别 ${summary.discovered} 个模型，请确认导入信息`
								: "未发现可导入的模型"}
				</strong>
				<div className="dmx-inspection-summary">
					{summary.eligible > 0 ? <Status tone="success">可导入 {summary.eligible}</Status> : null}
					{summary.requiresMapping > 0 ? <Status tone="warning">待补充 {summary.requiresMapping}</Status> : null}
					{summary.blocked > 0 ? <Status tone="danger">不可导入 {summary.blocked}</Status> : null}
				</div>
				<ReverseModelingDiagnostics groups={groups} modelNames={modelNames} />
				<details aria-label="包技术检查详情" className="dmx-confirm-technical">
					<summary>技术检查详情</summary>
					<p>{packageProfileLabel(profile)}</p>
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
							<small>草稿导入检查</small>
							<strong>
								{inspection.compatibility.importProjection === "IMPORTABLE"
									? "具备草稿导入能力，具体范围以模型状态为准"
									: inspection.compatibility.importProjection === "BLOCKED"
										? "导入受阻"
										: "仅可查看结构"}
							</strong>
						</div>
						<div>
							<small>构建环境检查记录</small>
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
					{summary.technicalOnly > 0 ? (
						<p>辅助加工节点 {summary.technicalOnly} 个，随相关模型导入，不单独创建业务模型。</p>
					) : null}
					<ReverseModelingDiagnostics
						groups={[{ title: "导入与后续构建说明", blocking: false, items: notices }]}
						modelNames={modelNames}
					/>
					{diagnostics.map((diagnostic, index) => (
						<p key={`${diagnostic.code}-${index}`}>
							{diagnostic.axis} · {diagnostic.code}：{diagnostic.message}
						</p>
					))}
				</details>
			</section>
			<section aria-label="部门公共层与数据来源" className="dmx-confirm-scope">
				<p className="dmx-confirm-ownership">
					<span>模型归属：</span>
					<output aria-label="导入所属部门公共层">
						{plansLoading ? "正在读取部门公共层…" : currentPlan ? planName : "尚未建立部门公共层"}
					</output>
					<small>切换部门请返回模型工作台。</small>
				</p>
				{!plansLoading && !currentPlan
					? planInitializer || <small role="alert">当前部门尚未建立部门公共层，请先创建后继续导入。</small>
					: null}
				{!batchControls && packageDomains.length ? (
					<div className="dmx-mapping-grid">
						{packageDomains.map((code) => (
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
						))}
					</div>
				) : null}
				{packageSources.length > 0 ? (
					<ReverseImportSection title="外部来源映射" summary={`已匹配 ${mappedSources}/${packageSources.length}`}>
						<ReverseImportSourceCandidates
							onSourceMapping={onSourceMapping}
							onSourcesChanged={onSourcesChanged}
							planId={planId}
							relations={packageSources}
						/>
						{onSourcesChanged ? (
							<ReverseImportSourceRegistration key={planId} planId={planId} onSourcesChanged={onSourcesChanged} />
						) : null}
						{!sources.length && packageSources.length ? (
							<p role="alert">当前部门公共层没有已确认的来源，请先登记来源。</p>
						) : null}
						{packageSources.length ? (
							// Same-name sources are matched automatically (the selects show the resolved binding); this is for the rest.
							<ReverseImportSection
								nested
								title="手动指定来源"
								summary={`已匹配 ${mappedSources}/${packageSources.length}`}
								defaultOpen={sources.length > 0 && mappedSources < packageSources.length}
							>
								<div className="dmx-mapping-grid">
									{packageSources.map(([sourceId, sourceName]) => (
										<label key={sourceId}>
											<span>来源 {sourceName}</span>
											<select
												onChange={(event) => onSourceMapping(sourceId, event.target.value)}
												value={sourceMappings[sourceId] || ""}
											>
												<option value="">未匹配</option>
												{sources.map((binding) => (
													<option key={binding.bindingId} value={binding.bindingId}>
														{binding.displayName || binding.sourceId || binding.bindingId}
													</option>
												))}
											</select>
										</label>
									))}
								</div>
								{sources.length ? (
									<ReverseImportSourceMappingSheet
										fileName={inspection.package.dbt?.projectName || "dbt"}
										mappings={sourceMappings}
										onApply={(applied) =>
											Object.entries(applied).forEach(([id, binding]) => onSourceMapping(id, binding))
										}
										relations={packageSources}
										sources={sources}
									/>
								) : null}
							</ReverseImportSection>
						) : null}
						<ReverseImportKitFreshness
							planId={planId}
							sources={kitSourcesToCheck(
								inspection.package,
								packageSources.map(([sourceId]) => sourceId),
							)}
						/>
					</ReverseImportSection>
				) : null}
			</section>
			{batchControls || keyMappingPanel ? (
				<ReverseImportSection title="业务归属与发布设置">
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
			<ReverseImportSection
				title="高级选项"
				summary={`字段密级 · 表格批量编辑 · 重命名映射${renameMappings.length ? ` ${renameMappings.length} 条` : ""}`}
				defaultOpen={renameMappings.length > 0}
			>
				{worksheetPanel}
				<section aria-label="重新导入重命名映射" className="dmx-rename-mappings">
					<h4>重新导入重命名映射</h4>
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
