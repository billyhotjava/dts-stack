import type { Sprint64BusinessProcess } from "@/api/sprint64GovernanceApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { IndicatorAnalysisFields } from "./IndicatorAnalysisFields";
import { IndicatorCustomAttributesFields } from "./IndicatorCustomAttributesFields";
import { MetricDefinitionBindingFields } from "./MetricDefinitionBindingFields";
import { MetricOwnershipSelect } from "./MetricOwnershipSelect";
import { ModifierDefinitionEditor } from "./ModifierDefinitionEditor";
import type { IndicatorDefinition, IndicatorEditValues } from "./services/indicatorProjectionService";
import type { PlanningCatalogDomain } from "./services/planningCatalogDomainService";
import { resolveBusinessProcessBinding } from "./services/planningContextPolicyService";

export function MetricEditor({
	values,
	onChange,
	codeLocked,
	businessCategories = [],
	dataDomains,
	processes,
	metricModels = [],
	indicators = [],
}: {
	values: IndicatorEditValues;
	onChange: (values: IndicatorEditValues) => void;
	codeLocked: boolean;
	businessCategories?: PlanningCatalogDomain[];
	dataDomains: PlanningCatalogDomain[];
	processes: Sprint64BusinessProcess[];
	metricModels?: ModelSpecView[];
	indicators?: IndicatorDefinition[];
}) {
	const set = (key: keyof IndicatorEditValues, value: unknown) => onChange({ ...values, [key]: value });
	const isModifier = ["MODIFIER", "TIME_PERIOD"].includes(String(values.category || "").toUpperCase());
	const allDomains = Array.from(
		new Map([...businessCategories, ...dataDomains].map((item) => [item.id, item])).values(),
	);
	if (isModifier) {
		return (
			<ModifierDefinitionEditor
				codeLocked={codeLocked}
				dataDomains={allDomains}
				onChange={onChange}
				values={values}
			/>
		);
	}
	const metricType = String(values.metricType || "ATOMIC").toUpperCase();
	const selectedDomainId = String(values.dataDomainId || "");
	const processBinding = resolveBusinessProcessBinding(values.businessProcessId, processes);
	const resolveRootDomain = (domain: PlanningCatalogDomain | undefined): PlanningCatalogDomain | undefined => {
		let current = domain;
		const visited = new Set<string>();
		while (current?.parentId && !visited.has(current.id)) {
			visited.add(current.id);
			const parent = allDomains.find((item) => item.id === current?.parentId);
			if (!parent) break;
			current = parent;
		}
		return current;
	};
	return (
		<div className="dmx-metric-scroll">
			<section className="dmx-metric-section">
				<h3>指标基本信息</h3>
				<div>
					<MetricField label="英文缩写" required>
						<input
							disabled={codeLocked}
							onChange={(event) => set("code", event.target.value)}
							value={String(values.code || "")}
						/>
					</MetricField>
					<MetricField label="中文名称" required>
						<input onChange={(event) => set("name", event.target.value)} value={String(values.name || "")} />
					</MetricField>
					<MetricField label="指标类型" required>
						<input
							disabled
							value={{ ATOMIC: "原子指标", DERIVED: "派生指标", COMPOSITE: "复合指标" }[metricType] || metricType}
						/>
					</MetricField>
					<MetricField label="数据域" required={metricType !== "COMPOSITE"}>
						<select
							aria-label="数据域"
							onChange={(event) => {
								const id = event.target.value;
								const dataDomain = allDomains.find((item) => item.id === id);
								const rootDomain = resolveRootDomain(dataDomain);
								onChange({
									...values,
									businessCategoryId: rootDomain?.id || dataDomain?.id || null,
									category: rootDomain?.name || dataDomain?.name || null,
									dataDomainId: id || null,
									businessProcessId: null,
									domain: dataDomain?.code || null,
								});
							}}
							value={selectedDomainId}
						>
							<option value="">{metricType === "COMPOSITE" ? "跨域时留空" : "请选择数据域"}</option>
							{allDomains.map((item) => (
								<option key={item.id} value={item.id}>
									{item.name}（{item.code}）
								</option>
							))}
						</select>
					</MetricField>
					{metricType === "ATOMIC" ? (
						<MetricField label="业务过程" required>
							{processBinding.showSelector ? (
								<select
									aria-label="业务过程"
									onChange={(event) => set("businessProcessId", event.target.value || null)}
									value={String(values.businessProcessId || "")}
								>
									<option value="">请选择业务过程</option>
									{processBinding.processes.map((item) => (
										<option key={item.id} value={item.id}>
											{item.name}（{item.processId}）
										</option>
									))}
								</select>
							) : (
								<small>{processBinding.message}</small>
							)}
						</MetricField>
					) : null}
					<MetricField label="指标分组编码">
						<input
							onChange={(event) => set("metricGroupCode", event.target.value)}
							placeholder="例如 finance.budget"
							value={String(values.metricGroupCode || "")}
						/>
					</MetricField>
					<MetricField label="负责人">
						<MetricOwnershipSelect
							kind="user"
							value={String(values.owner || "")}
							onChange={(value, deptCode) =>
								onChange({ ...values, owner: value, ...(deptCode ? { ownerDept: deptCode } : {}) })
							}
						/>
					</MetricField>
					<MetricField label="责任部门">
						<MetricOwnershipSelect
							kind="department"
							value={String(values.ownerDept || "")}
							onChange={(value) => set("ownerDept", value)}
						/>
					</MetricField>
					<MetricField label="业务口径" required wide>
						<textarea
							onChange={(event) => set("definition", event.target.value)}
							value={String(values.definition || "")}
						/>
					</MetricField>
					<MetricField label="兼容文本" wide>
						<small>数据域编码：{String(values.domain || "—")}</small>
					</MetricField>
				</div>
			</section>
			<section className="dmx-metric-section">
				<h3>计算口径</h3>
				<div>
					<MetricDefinitionBindingFields
						indicators={indicators}
						models={metricModels}
						onChange={onChange}
						values={values}
					/>
					<MetricField label="数据单位">
						<input onChange={(event) => set("unit", event.target.value)} value={String(values.unit || "")} />
					</MetricField>
					<MetricField label="小数位数">
						<input
							min="0"
							onChange={(event) => set("precisionScale", Number(event.target.value))}
							type="number"
							value={Number(values.precisionScale || 0)}
						/>
					</MetricField>
				</div>
			</section>
			<IndicatorAnalysisFields values={values} onChange={onChange} indicators={indicators} />
			<IndicatorCustomAttributesFields
				onChange={(customAttributes) => set("customAttributes", customAttributes)}
				values={values}
			/>
		</div>
	);
}

function MetricField({
	label,
	required = false,
	wide = false,
	children,
}: {
	label: string;
	required?: boolean;
	wide?: boolean;
	children: React.ReactNode;
}) {
	return (
		<div className={`dmx-metric-field${wide ? " wide" : ""}`}>
			<span className={required ? "required" : ""}>{label}：</span>
			<div>{children}</div>
		</div>
	);
}
