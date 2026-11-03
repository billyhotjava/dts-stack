import { useMemo, useState } from "react";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import type { Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { Button, Status } from "./PrototypePrimitives";
import {
	EMPTY_IMPORT_DEFAULTS,
	type ImportBatchControls,
	ImportSubjectDomainNotice,
} from "./ReverseImportBatchSettings";
import { type ImportSourceFilter, ReverseImportBulkSettings } from "./ReverseImportBulkSettings";
import { importModelDomainId } from "./ReverseImportDomain";
import { useImportListPaging } from "./ReverseImportLargeList";
import { belowImportFloor } from "./ReverseImportPackageMetadata";
import {
	conventionRuleNumbers,
	effectiveValueSource,
	type ImportField,
	type ImportModel,
	VALUE_SOURCE_LABELS,
} from "./ReverseImportValueSources";
import { applyModelSecurityLevel, modelFieldsClassified, modelSecurityLevel } from "./ReverseModelingInspectionSteps";
import { candidateEligibility } from "./services/reverseModelingInspection";

const NO_FIELD_CONTRACT_HINT =
	"dbt 包未提供带类型的字段定义（需 contract.enforced 且各列声明 data_type），无法确认字段发布密级";
function ImportFieldSource({
	model,
	field,
	controls,
}: {
	model: ImportModel;
	field: ImportField;
	controls?: ImportBatchControls;
}) {
	const source = effectiveValueSource(model, field, {
		defaults: controls?.defaults || EMPTY_IMPORT_DEFAULTS,
		...controls,
	});
	return <small className="dmx-import-value-source">{VALUE_SOURCE_LABELS[source]}</small>;
}
/** Shown, not selectable, when every field is confirmed but at different levels. */
const MIXED_LEVELS = "__MIXED__";
const SECURITY_LEVEL_OPTIONS = [
	{ value: "PUBLIC", label: "公开" },
	{ value: "INTERNAL", label: "内部" },
	{ value: "SECRET", label: "秘密" },
	{ value: "CONFIDENTIAL", label: "机密" },
];

export function ImportSemanticsTable({
	batchControls,
	inspection,
	selected,
	onSelected,
	semanticOverrides,
	onSemanticOverride,
	businessProcesses,
	dataMarts,
	domainMappings,
	domains = [],
	subjectDomains,
}: {
	batchControls?: ImportBatchControls;
	inspection: DbtArchiveInspection;
	selected: string[];
	onSelected: (ids: string[]) => void;
	semanticOverrides: Record<string, ModelSpecImportSemanticOverride>;
	onSemanticOverride: (id: string, value: ModelSpecImportSemanticOverride) => void;
	businessProcesses: Sprint64BusinessProcess[];
	dataMarts: DataMartView[];
	domainMappings: Record<string, string>;
	domains?: ModelingImportContext["domains"];
	subjectDomains: SubjectDomainView[];
}) {
	const [sourceFilter, setSourceFilter] = useState<ImportSourceFilter>({ field: "businessName", source: "" });
	const selectedIds = useMemo(() => new Set(selected), [selected]);
	const rows = useMemo(
		() =>
			inspection.package.models
				.filter(
					(model) =>
						!sourceFilter.source ||
						effectiveValueSource(model, sourceFilter.field, {
							defaults: batchControls?.defaults || EMPTY_IMPORT_DEFAULTS,
							...batchControls,
						}) === sourceFilter.source,
				)
				.map((model, index) => ({
					key: model.dbtUniqueId,
					model,
					index,
				})),
		[inspection.package.models, sourceFilter, batchControls],
	);
	const list = useImportListPaging(
		rows,
		({ model }) => [
			model.dbtUniqueId,
			model.name,
			semanticOverrides[model.dbtUniqueId]?.businessName,
			semanticOverrides[model.dbtUniqueId]?.layer || model.semantics?.layer,
			semanticOverrides[model.dbtUniqueId]?.modelType || model.semantics?.modelType,
			selectedIds.has(model.dbtUniqueId) ? "已选择" : "未选择",
		],
		{ alwaysFilter: true, resetKey: `${sourceFilter.field}:${sourceFilter.source}` },
	);
	const columns = useMemo<CompactColumns<(typeof rows)[number]>>(
		() => [
			{
				title: "选择",
				key: "select",
				width: 56,
				align: "center",
				render: (_, { model }) => {
					const eligibility = candidateEligibility(inspection, model.dbtUniqueId);
					const checked = selected.includes(model.dbtUniqueId);
					return (
						<input
							aria-label={`选择模型 ${model.dbtUniqueId}`}
							checked={checked}
							disabled={eligibility === "BLOCKED"}
							onChange={(event) =>
								onSelected(
									event.target.checked
										? [...selected, model.dbtUniqueId]
										: selected.filter((id) => id !== model.dbtUniqueId),
								)
							}
							type="checkbox"
						/>
					);
				},
			},
			{
				title: "模型",
				width: 240,
				key: "object",
				render: (_, { model }) => (
					<div className="dmx-confirm-model">
						<strong>{model.name || model.dbtUniqueId}</strong>
						{batchControls?.custom.includes(model.dbtUniqueId) ? (
							<button type="button" onClick={() => batchControls.onInherit(model.dbtUniqueId)}>
								包含单项设置 · 恢复继承
							</button>
						) : null}
						<details aria-label={`模型技术详情 ${model.dbtUniqueId}`} className="dmx-confirm-model-detail">
							<summary>技术详情</summary>
							<p>{model.dbtUniqueId}</p>
							{model.conversion?.reasonCodes?.length ? <p>{model.conversion.reasonCodes.join("、")}</p> : null}
							{(inspection.report?.diagnostics || [])
								.filter(
									(item) =>
										item.modelUniqueId === model.dbtUniqueId || item.affectedUniqueIds.includes(model.dbtUniqueId),
								)
								.map((item) => (
									<p
										key={JSON.stringify([
											item.axis,
											item.code,
											item.modelUniqueId,
											item.affectedUniqueIds,
											item.message,
										])}
									>
										{item.code}：{item.message}
									</p>
								))}
							{conventionRuleNumbers(model) ? <p>目录规则 {conventionRuleNumbers(model)}</p> : null}
						</details>
					</div>
				),
			},
			{
				title: "导入状态",
				width: 200,
				key: "importStatus",
				render: (_, { model }) => {
					const eligibility = candidateEligibility(inspection, model.dbtUniqueId);
					const labels: Record<string, string> = {
						MISSING_MODEL_TYPE: "请补充模型类型",
						MISSING_LAYER: "请补充目标分层",
						MISSING_GRAIN: "请补充粒度说明和业务主键",
						MISSING_SOURCE: "请补充数据来源",
						MISSING_CONSUMPTION_SCENARIO: "请补充应用场景",
						MISSING_DIMENSION_DEFINITION_CODE: "请补充维度定义",
						INVALID_DIMENSION_DEFINITION_CODE: "维度定义编码格式不正确",
						SOURCE_SEMANTICS_INCOMPLETE: "请补充模型类型、分层和粒度等业务信息",
						DEPENDENCY_CYCLE: "模型依赖存在循环，请调整模型引用",
					};
					const affected = (inspection.report?.diagnostics || []).filter(
						(item) => item.modelUniqueId === model.dbtUniqueId || item.affectedUniqueIds.includes(model.dbtUniqueId),
					);
					const reasonCodes = Array.from(
						new Set([
							...(model.conversion?.reasonCodes || []),
							...(inspection.report?.candidates.find((item) => item.dbtUniqueId === model.dbtUniqueId)
								?.diagnosticCodes || []),
						]),
					);
					const reasons = Array.from(
						new Set(
							reasonCodes
								.map(
									(code) =>
										labels[code] ||
										affected.find((item) => item.code === code && !item.message.includes(code))?.message,
								)
								.filter((message): message is string => Boolean(message)),
						),
					);
					return (
						<div className="dmx-confirm-import-status">
							<Status
								tone={eligibility === "BLOCKED" ? "danger" : eligibility === "REQUIRES_MAPPING" ? "warning" : "success"}
							>
								{eligibility === "BLOCKED" ? "不可导入" : eligibility === "REQUIRES_MAPPING" ? "待补充" : "可导入"}
							</Status>
							{eligibility === "ELIGIBLE" ? (
								<small>
									{model.conversion?.mode === "DBT_BACKED" ? "保留 SQL，导入后在代码模式编辑" : "可在图形模式编辑"}
								</small>
							) : reasons.length ? (
								reasons.map((reason) => <small key={reason}>{reason}</small>)
							) : (
								<small>
									{eligibility === "REQUIRES_MAPPING" ? "请补充模型信息后生成预览" : "请查看技术详情，处理后重新检查"}
								</small>
							)}
						</div>
					);
				},
			},
			{
				title: "业务名称",
				width: 240,
				key: "businessName",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					return (
						<div className="dmx-import-value-field">
							<input
								onChange={(event) => patch({ businessName: event.target.value })}
								value={override.businessName || ""}
							/>
							<ImportFieldSource model={model} field="businessName" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "数据域",
				key: "domainId",
				width: 230,
				render: (_, { model }) => {
					const settings = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					return (
						<div className="dmx-import-value-field">
							<select
								aria-label={model.dbtUniqueId + " 数据域"}
								value={importModelDomainId(model, settings, domainMappings)}
								onChange={(event) =>
									onSemanticOverride(model.dbtUniqueId, {
										...settings,
										domainId: event.target.value || undefined,
										businessProcessId: undefined,
									})
								}
							>
								<option value="">恢复继承 / 暂不绑定</option>
								{domains.map((domain) => (
									<option key={domain.domainId} value={domain.domainId}>
										{domain.name || domain.code}
									</option>
								))}
							</select>
							<ImportFieldSource model={model} field="domainId" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "模型类型",
				width: 130,
				key: "modelType",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					return (
						<div className="dmx-import-value-field">
							<select
								onChange={(event) => patch({ modelType: event.target.value || undefined })}
								value={override.modelType || ""}
							>
								<option value="">请选择</option>
								<option value="SOURCE">来源表</option>
								<option value="DIMENSION">维度表</option>
								<option value="FACT">明细表</option>
								<option value="SUMMARY">汇总表</option>
								<option value="APPLICATION">应用表</option>
							</select>
							<ImportFieldSource model={model} field="modelType" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "目标分层",
				width: 120,
				key: "layer",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					return (
						<div className="dmx-import-value-field">
							<select
								onChange={(event) => patch({ layer: event.target.value || undefined })}
								value={override.layer || ""}
							>
								<option value="">请选择</option>
								<option value="ODS">ODS</option>
								<option value="DWD">DWD</option>
								<option value="DWS">DWS</option>
								<option value="ADS">ADS</option>
							</select>
							<ImportFieldSource model={model} field="layer" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "粒度说明",
				width: 280,
				key: "grain",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					return (
						<div className="dmx-import-value-field">
							<input
								onChange={(event) =>
									patch({ grain: { statement: event.target.value, keys: override.grain?.keys || [] } })
								}
								value={override.grain?.statement || ""}
							/>
							<ImportFieldSource model={model} field="grain" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "业务主键",
				width: 240,
				key: "businessKeys",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					return (
						<div className="dmx-import-value-field">
							<input
								onChange={(event) => {
									const keys = event.target.value
										.split(",")
										.map((item) => item.trim())
										.filter(Boolean);
									patch({ businessKeys: keys, grain: { statement: override.grain?.statement, keys } });
								}}
								placeholder="逗号分隔"
								value={(override.businessKeys || override.grain?.keys || []).join(",")}
							/>
							<ImportFieldSource model={model} field="businessKeys" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "发布密级",
				width: 140,
				key: "securityLevel",
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const fieldNames = (model.columns || []).map((column) => column.name);
					if (!fieldNames.length) {
						return (
							<select aria-label={`${model.dbtUniqueId} 发布密级`} disabled title={NO_FIELD_CONTRACT_HINT} value="">
								<option value="">未识别字段</option>
							</select>
						);
					}
					const level = modelSecurityLevel(override, fieldNames);
					const mixed = !level && modelFieldsClassified(override, fieldNames);
					const floors = batchControls?.classificationFloors;
					return (
						<div className="dmx-import-value-field">
							<select
								aria-label={`${model.dbtUniqueId} 发布密级`}
								onChange={(event) =>
									onSemanticOverride(
										model.dbtUniqueId,
										applyModelSecurityLevel(override, fieldNames, event.target.value),
									)
								}
								value={mixed ? MIXED_LEVELS : level}
							>
								<option value="">请确认</option>
								{mixed ? (
									<option disabled value={MIXED_LEVELS}>
										按字段设置
									</option>
								) : null}
								{SECURITY_LEVEL_OPTIONS.map((option) => (
									<option
										disabled={belowImportFloor(model, option.value, floors)}
										key={option.value}
										value={option.value}
									>
										{option.label}
									</option>
								))}
							</select>
							<ImportFieldSource model={model} field="standardBindings" controls={batchControls} />
						</div>
					);
				},
			},
			{
				title: "规划归属",
				width: 320,
				key: "planningContext",
				ellipsis: false,
				render: (_, { model }) => {
					const override = semanticOverrides[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
					const patch = (next: Partial<ModelSpecImportSemanticOverride>) =>
						onSemanticOverride(model.dbtUniqueId, { ...override, ...next, modelUniqueId: model.dbtUniqueId });
					const modelType = override.modelType || model.semantics?.modelType || "";
					if (modelType === "FACT") {
						const targetDomainId = importModelDomainId(model, override, domainMappings);
						const options = businessProcesses.filter((process) => process.domainId === targetDomainId);
						return (
							<label className="dmx-import-planning-field">
								<span>业务过程</span>
								<select
									aria-label={`${model.dbtUniqueId} 业务过程`}
									onChange={(event) => patch({ businessProcessId: event.target.value || undefined })}
									value={override.businessProcessId || ""}
								>
									<option value="">
										{!targetDomainId ? "请先映射数据域" : !options.length ? "该数据域无已确认业务过程" : "请选择"}
									</option>
									{options.map((process) => (
										<option key={process.id} value={process.id}>
											{process.name} · {process.processId}
										</option>
									))}
								</select>
								<ImportFieldSource model={model} field="businessProcessId" controls={batchControls} />
							</label>
						);
					}
					if (modelType === "APPLICATION") {
						const subjects = subjectDomains.filter((subject) => subject.martId === override.dataMartId);
						return (
							<div className="dmx-import-planning-fields">
								<label className="dmx-import-planning-field">
									<span>数据集市</span>
									<select
										aria-label={`${model.dbtUniqueId} 数据集市`}
										onChange={(event) =>
											patch({ dataMartId: event.target.value || undefined, subjectDomainId: undefined })
										}
										value={override.dataMartId || ""}
									>
										<option value="">请选择数据集市</option>
										{dataMarts.map((mart) => (
											<option key={mart.id} value={mart.id}>
												{mart.name} · {mart.code}
											</option>
										))}
									</select>
									<ImportFieldSource model={model} field="dataMartId" controls={batchControls} />
								</label>
								<label className="dmx-import-planning-field">
									<span>主题域</span>
									<select
										aria-label={`${model.dbtUniqueId} 主题域`}
										disabled={!override.dataMartId}
										onChange={(event) => patch({ subjectDomainId: event.target.value || undefined })}
										value={override.subjectDomainId || ""}
									>
										<option value="">
											{override.dataMartId && !subjects.length ? "该数据集市无已确认主题域" : "请选择主题域"}
										</option>
										{subjects.map((subject) => (
											<option key={subject.id} value={subject.id}>
												{subject.name} · {subject.code}
											</option>
										))}
									</select>
									<ImportSubjectDomainNotice dataMartId={override.dataMartId} hasSubjects={subjects.length > 0} />
									<ImportFieldSource model={model} field="subjectDomainId" controls={batchControls} />
								</label>
							</div>
						);
					}
					return <small>由上游模型继承</small>;
				},
			},
			{
				title: "字段数",
				width: 80,
				key: "columns",
				align: "right",
				render: (_, { model }) => model.columns?.length || 0,
			},
		],
		[
			batchControls,
			businessProcesses,
			dataMarts,
			domainMappings,
			domains,
			inspection,
			onSelected,
			onSemanticOverride,
			selected,
			semanticOverrides,
			subjectDomains,
		],
	);
	return (
		<section className="dmx-import-models">
			<div className="dmx-summary-line">
				<Button
					onClick={() =>
						onSelected(
							inspection.package.models
								.filter((model) => candidateEligibility(inspection, model.dbtUniqueId) !== "BLOCKED")
								.map((model) => model.dbtUniqueId),
						)
					}
				>
					全选可导入模型
				</Button>
				<Button onClick={() => onSelected([])}>取消全选</Button>
				<span>已选择 {selected.length} 个模型</span>
			</div>
			<ReverseImportBulkSettings
				filter={sourceFilter}
				onFilter={setSourceFilter}
				models={list.rows
					.map((row) => row.model)
					.filter(
						(model) =>
							selectedIds.has(model.dbtUniqueId) && candidateEligibility(inspection, model.dbtUniqueId) !== "BLOCKED",
					)}
				effective={semanticOverrides}
				controls={batchControls}
				businessProcesses={businessProcesses}
				dataMarts={dataMarts}
				subjectDomains={subjectDomains}
				domainMappings={domainMappings}
				domains={domains}
			/>
			{list.filter}
			<CompactTable
				className="dmx-import-semantics"
				columns={columns}
				dataSource={list.rows}
				pagination={list.pagination}
				rowKey="key"
				autoEllipsis={false}
				scroll={{ x: 1886, y: "min(480px, 55vh)" }}
			/>
		</section>
	);
}
