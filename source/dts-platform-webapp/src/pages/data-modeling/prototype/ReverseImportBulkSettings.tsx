import { useId, useState } from "react";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { importModelDomainId } from "./ReverseImportDomain";
import type { ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import type { DataMartView } from "@/features/modeling/contracts/dataMartContract";
import type { SubjectDomainView } from "@/features/modeling/contracts/subjectDomainContract";
import { Button } from "./PrototypePrimitives";
import type { ImportBatchControls } from "./ReverseImportBatchSettings";
import { belowImportFloor } from "./ReverseImportPackageMetadata";
import { ReverseImportSection } from "./ReverseImportSection";
import {
	IMPORT_FIELD_LABELS,
	type ImportBulkField,
	type ImportModel,
	type ImportValueSource,
	VALUE_SOURCE_LABELS,
} from "./ReverseImportValueSources";
import { applyModelSecurityLevel } from "./ReverseModelingInspectionSteps";
export type ImportSourceFilter = { field: ImportBulkField; source: ImportValueSource | "" };
export function ReverseImportBulkSettings({
	filter,
	onFilter,
	models,
	effective,
	controls,
	businessProcesses,
	dataMarts,
	subjectDomains,
	domainMappings,
    domains = [],
}: {
	filter: ImportSourceFilter;
	onFilter: (value: ImportSourceFilter) => void;
	models: ImportModel[];
	effective: Record<string, ModelSpecImportSemanticOverride>;
	controls?: ImportBatchControls;
	businessProcesses: Sprint64BusinessProcess[];
	dataMarts: DataMartView[];
	subjectDomains: SubjectDomainView[];
	domainMappings: Record<string, string>;
    domains?: ModelingImportContext["domains"];
}) {
	const valueInputId = useId();
	const [value, setValue] = useState("");
	const [error, setError] = useState("");
	const [message, setMessage] = useState("");
	const field = filter.field;
	const apply = () => {
		setError("");
		setMessage("");
		if (!models.length || !value.trim() || !controls?.onApplyChanges) return;
		const changes: Record<string, ModelSpecImportSemanticOverride> = {};
		try {
			for (const model of models) {
				const before = effective[model.dbtUniqueId] || { modelUniqueId: model.dbtUniqueId };
				const next = { ...before };
				const type = before.modelType || model.semantics?.modelType;
				if (field === "domainId") {
                    if (!domains.some((domain) => domain.domainId === value)) throw new Error("请选择当前可见数据域，整批未修改。");
                    next.domainId = value;
                    next.businessProcessId = undefined;
                } else if (field === "businessProcessId") {
					const process = businessProcesses.find((item) => item.id === value);
					if (type !== "FACT") throw new Error("业务过程仅适用于明细表，请先缩小模型范围。");
					if (!process || process.domainId !== importModelDomainId(model, before, domainMappings))
						throw new Error("筛选模型与所选业务过程的数据域不一致，整批未修改。");
					next.businessProcessId = value;
				} else if (field === "dataMartId") {
					if (type !== "APPLICATION" || !dataMarts.some((item) => item.id === value))
						throw new Error("数据集市仅适用于应用表，请先缩小模型范围。");
					if (
						before.subjectDomainId &&
						subjectDomains.find((item) => item.id === before.subjectDomainId)?.martId !== value
					)
						throw new Error("模型已确认其他集市的主题域，请先调整主题域归属。");
					next.dataMartId = value;
				} else if (field === "subjectDomainId") {
					const subject = subjectDomains.find((item) => item.id === value);
					if (type !== "APPLICATION" || !subject || subject.martId !== before.dataMartId)
						throw new Error("所选主题域与模型的数据集市不一致，整批未修改。");
					next.subjectDomainId = value;
				} else if (field === "standardBindings") {
					const names = (model.columns || []).map((column) => column.name);
					if (!names.length) throw new Error("筛选结果中有模型未提供字段，无法确认密级，整批未修改。");
					if (belowImportFloor(model, value, controls.classificationFloors))
						throw new Error("所选密级低于部分模型的包内声明下限或上游封存密级，整批未修改。");
					changes[model.dbtUniqueId] = applyModelSecurityLevel(before, names, value);
					continue;
				} else if (field === "grain") next.grain = { statement: value.trim(), keys: before.grain?.keys || [] };
				else if (field === "businessKeys") {
					const keys = [
						...new Set(
							value
								.split(",")
								.map((item) => item.trim())
								.filter(Boolean),
						),
					];
					if (!keys.length) throw new Error("请填写至少一个业务主键。");
					next.businessKeys = keys;
					next.grain = { statement: before.grain?.statement, keys };
				} else {
					Object.assign(next, { [field]: value.trim() });
					if (field === "modelType") {
						if (value !== "FACT") next.businessProcessId = undefined;
						if (value !== "APPLICATION") {
							next.dataMartId = undefined;
							next.subjectDomainId = undefined;
						}
					}
				}
				changes[model.dbtUniqueId] = next;
			}
			controls.onApplyChanges(changes, [field]);
			setMessage(`已设置 ${models.length} 个模型的${IMPORT_FIELD_LABELS[field]}。`);
		} catch (failure) {
			setError(failure instanceof Error ? failure.message : "批量设置未生效。");
		}
	};
	const options: Array<[string, string]> | null =
		field === "domainId" ? domains.map((item) => [item.domainId, item.name || item.code || item.domainId]) : field === "modelType"
			? [
					["SOURCE", "来源表"],
					["DIMENSION", "维度表"],
					["FACT", "明细表"],
					["SUMMARY", "汇总表"],
					["APPLICATION", "应用表"],
				]
			: field === "layer"
				? ["ODS", "DWD", "DWS", "ADS"].map((item) => [item, item])
				: field === "standardBindings"
					? [
							["PUBLIC", "公开"],
							["INTERNAL", "内部"],
							["SECRET", "秘密"],
							["CONFIDENTIAL", "机密"],
						]
					: field === "businessProcessId"
						? businessProcesses.map((item) => [item.id, `${item.name} · ${item.processId}`])
						: field === "dataMartId"
							? dataMarts.map((item) => [item.id, `${item.name} · ${item.code}`])
							: field === "subjectDomainId"
								? subjectDomains.map((item) => [item.id, `${item.name} · ${item.code}`])
								: null;
	// Collapsed until needed; opens on its own while a provenance filter narrows the table below.
	return (
		<ReverseImportSection
			nested
			title="批量设置"
			summary={`${models.length} 个已勾选模型`}
			defaultOpen={Boolean(filter.source)}
		>
			<section aria-label="取值来源与批量设置" className="dmx-import-batch-settings">
				<div className="dmx-mapping-grid">
					<label>
						<span>配置字段</span>
						<select
							aria-label="取值来源字段"
							value={field}
							onChange={(event) => {
								onFilter({ ...filter, field: event.target.value as ImportBulkField });
								setValue("");
								setError("");
								setMessage("");
							}}
						>
							{Object.entries(IMPORT_FIELD_LABELS).map(([key, label]) => (
								<option key={key} value={key}>
									{label}
								</option>
							))}
						</select>
					</label>
					<label>
						<span>取值来源</span>
						<select
							aria-label="取值来源"
							value={filter.source}
							onChange={(event) => {
								onFilter({ ...filter, source: event.target.value as ImportValueSource | "" });
								setError("");
								setMessage("");
							}}
						>
							<option value="">全部来源</option>
							{Object.entries(VALUE_SOURCE_LABELS).map(([key, label]) => (
								<option key={key} value={key}>
									{label}
								</option>
							))}
						</select>
					</label>
					{controls?.onApplyChanges ? (
						<label htmlFor={valueInputId}>
							<span>批量设置为</span>
							{options ? (
								<select
									id={valueInputId}
									aria-label="批量设置值"
									value={value}
									onChange={(event) => {
										setValue(event.target.value);
										setError("");
									}}
								>
									<option value="">请选择</option>
									{options.map(([key, label]) => (
										<option key={key} value={key}>
											{label}
										</option>
									))}
								</select>
							) : (
								<input
									id={valueInputId}
									aria-label="批量设置值"
									value={value}
									onChange={(event) => {
										setValue(event.target.value);
										setError("");
									}}
								/>
							)}
						</label>
					) : null}
				</div>
				{controls?.onApplyChanges ? (
					<Button
						disabled={!models.length || !value.trim()}
						onClick={apply}
						title={`作用于全部筛选结果中已勾选且可导入的 ${models.length} 个模型，包含其他分页`}
					>
						应用到筛选模型
					</Button>
				) : null}
				{controls?.onInheritMany ? (
					<Button
						disabled={!models.length}
						onClick={() => {
							controls.onInheritMany?.(
								models.map((model) => model.dbtUniqueId),
								[field],
							);
							setError("");
							setMessage(`已恢复 ${models.length} 个模型的${IMPORT_FIELD_LABELS[field]}继承。`);
						}}
					>
						筛选模型恢复继承
					</Button>
				) : null}
				{error ? <p role="alert">{error}</p> : null}
				{message ? <output>{message}</output> : null}
			</section>
		</ReverseImportSection>
	);
}
