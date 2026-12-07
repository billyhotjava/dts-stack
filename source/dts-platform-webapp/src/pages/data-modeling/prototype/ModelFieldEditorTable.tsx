import { ModelReferenceMaintenanceButton } from "./ModelReferenceMaintenance";
import { ModelFieldDisplaySettings, useModelFieldDisplay } from "./ModelFieldDisplayPreferences";
import { ModelMetadataActions } from "./ModelMetadataActions";
import { useMemo, useState } from "react";
import { actionColumn, type CompactColumns, CompactTable } from "@/components/table";
import type { ModelSpecField } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button, RequestState } from "./PrototypePrimitives";
import type { ModelSpecDraft, ModelWorkbenchContext } from "./services/modelWorkbenchService";

const DATA_TYPES = ["STRING", "BOOLEAN", "INT", "BIGINT", "DECIMAL", "DATE", "TIMESTAMP", "TIMESTAMPTZ", "JSONB"];
const SECURITY_LEVELS = [
	{ value: "PUBLIC", label: "公开" },
	{ value: "INTERNAL", label: "内部" },
	{ value: "SECRET", label: "秘密" },
	{ value: "CONFIDENTIAL", label: "机密" },
];
const IMPORT_UNAVAILABLE_REASON = "当前编辑器不可导入字段；请打开可编辑的模型草稿";

export type ModelFieldEditorTableProps = {
	fields: ModelSpecField[];
    physicalMetadata?:Record<string,{dataType?:string;identity?:boolean;defaultValue?:string|null}>;
	bindings: ModelSpecDraft["standardBindings"];
	standards: ModelWorkbenchContext["standards"];
	fieldRowIds: string[];
	dimensionMode: boolean;
	readOnly: boolean;
	onAddFields: (count: number) => void;
	onRemoveBlankFields: () => void;
	onUpdate: (index: number, patch: Partial<ModelSpecField>) => void;
	onDelete: (index: number) => void;
	onStandardChange: (index: number, value: string) => void;
	canAssociate: boolean;
	canOpenCode: boolean;
	showCodeAction?: boolean;
	onOpenCode: () => void;
	onOpenAssociation: () => void;
	onOpenImport?: () => void;
	onImportExcelFields?: (fields: ModelSpecField[]) => void;
};

export const isBlankModelField = (field: ModelSpecField): boolean => !field.name.trim() && !field.displayName?.trim();

export const dimensionPrimaryKeyPatch = (checked: boolean): Partial<ModelSpecField> =>
	checked ? { role: "KEY", nullable: false } : { role: "ATTRIBUTE" };

export const dimensionNonNullPatch = (checked: boolean): Partial<ModelSpecField> => ({ nullable: !checked });

type FieldRow = { key: string; field: ModelSpecField; index: number };

export function selectableDataTypes(value: string) {
	const normalized = value.trim().toUpperCase();
	if (!normalized) return DATA_TYPES;
	const matchIndex = DATA_TYPES.findIndex((item) => item === normalized);
	if (matchIndex >= 0) {
		return DATA_TYPES.map((item, idx) => (idx === matchIndex ? value : item));
	}
	return [...DATA_TYPES, value];
}

export function ModelFieldEditorTable({
	fields,
    physicalMetadata={},
	bindings,
	standards,
	fieldRowIds,
	dimensionMode,
	readOnly,
	onAddFields,
	onRemoveBlankFields,
	onUpdate,
	onDelete,
	onStandardChange,
	canAssociate,
	canOpenCode,
	showCodeAction = true,
	onOpenCode,
	onOpenAssociation,
	onOpenImport,
	onImportExcelFields,
}: ModelFieldEditorTableProps) {
	const [insertCount, setInsertCount] = useState("1");
	const display=useModelFieldDisplay(dimensionMode);
    const {preferences}=display.state;
    const showStandards=preferences.visible.includes("standard") || preferences.visible.includes("securityLevel");
	const addFields = () => {
		const parsed = Number.parseInt(insertCount, 10);
		onAddFields(Number.isFinite(parsed) ? Math.max(1, Math.min(20, parsed)) : 1);
	};

	const rows: FieldRow[] = fields.map((field, index) => ({
		key: fieldRowIds[index] || `${field.name}-${index}`,
		field,
		index,
	}));

	const columns = useMemo<CompactColumns<FieldRow>>(() => {
		const base: CompactColumns<FieldRow> = [
			{ title: "序号", key: "seq", width: 64, render: (_, { index }) => <span className="dmx-field-seq">{index + 1}</span> },
			{
				title: "字段名称",
				key: "name",
				width: 240,
				render: (_, { field, index }) => (
					<input
						className="dmx-field-name-input"
						disabled={readOnly}
						onChange={(event) => onUpdate(index, { name: event.target.value })}
						spellCheck={false}
						value={field.name}
					/>
				),
			},
			{
				title: <span title="决定字段保存的值，如字符串、数字、日期。">数据类型</span>,
				key: "dataType",
				width: 170,
				render: (_, { field, index }) => (
					<select
						className="dmx-field-type-select"
						disabled={readOnly}
						onChange={(event) => onUpdate(index, { dataType: event.target.value.toUpperCase() })}
						value={field.dataType}
					>
						{selectableDataTypes(field.dataType).map((dataType) => (
							<option key={dataType} value={dataType}>
								{dataType.toUpperCase()}
							</option>
						))}
					</select>
				),
			},
			{
				title: "字段显示名",
				key: "displayName",
				width: 220,
				render: (_, { field, index }) => (
					<input
						className="dmx-field-display-input"
						disabled={readOnly}
						onChange={(event) => onUpdate(index, { displayName: event.target.value })}
						value={field.displayName || ""}
					/>
				),
			},
		];
		if (dimensionMode) {
			base.push(
				{
					title: "主键",
					key: "primaryKey",
					align: "center",
					render: (_, { field, index }) => (
						<input
							aria-label={`字段 ${index + 1} 为主键`}
							checked={field.role === "KEY"}
							disabled={readOnly}
							onChange={(event) => onUpdate(index, dimensionPrimaryKeyPatch(event.target.checked))}
							type="checkbox"
						/>
					),
				},
				{
					title: "非空",
					key: "nullable",
					align: "center",
					render: (_, { field, index }) => (
						<input
							aria-label={`字段 ${index + 1} 非空`}
							checked={!field.nullable}
							disabled={readOnly}
							onChange={(event) => onUpdate(index, dimensionNonNullPatch(event.target.checked))}
							type="checkbox"
						/>
					),
				},

			);
		} else {
			base.push({
				title: <span title="决定字段参与建模的方式，如键、属性、时间、度量；不由数据类型自动决定。">字段作用</span>,
				key: "role",
				render: (_, { field, index }) => (
					<select
						disabled={readOnly}
						onChange={(event) => onUpdate(index, { role: event.target.value as ModelSpecField["role"] })}
						value={field.role}
					>
						<option value="KEY">键（KEY）</option>
						<option value="ATTRIBUTE">属性</option>
						<option value="TIME">时间</option>
						<option value="MEASURE">度量</option>
					</select>
				),
			});
		}
		if (showStandards) {
			base.push(
				{
					title: "字段标准",
					key: "standard",
					render: (_, { field, index }) => {
						const binding = bindings.find((item) => item.fieldName === field.name);
						const standardValue =
							binding?.standardElementId && binding.standardElementVersion
								? `${binding.standardElementId}@${binding.standardElementVersion}`
								: "";
						const currentStandard = standards.find((standard) => standard.id === binding?.standardElementId);
						const bindingUnavailable =
							standardValue && !standards.some((standard) => `${standard.id}@${standard.version}` === standardValue);
						return (
							<div className="dmx-field-standard-cell">
								<select
									aria-label={`字段 ${index + 1} 标准`}
									disabled={readOnly || !field.name.trim()}
									onChange={(event) => onStandardChange(index, event.target.value)}
									value={standardValue}
								>
									<option value="">不关联</option>
									{bindingUnavailable ? (
										<option value={standardValue} disabled>
											{currentStandard?.name || "已关联标准"} · v{binding?.standardElementVersion}
											{currentStandard ? `（当前 v${currentStandard.version}，请核对）` : "（当前列表未找到，请核对）"}
										</option>
									) : null}
									{standards.map((standard) => (
										<option key={`${standard.id}@${standard.version}`} value={`${standard.id}@${standard.version}`}>
											{standard.name} · {standard.code} · v{standard.version}
										</option>
									))}
								</select>
								<ModelReferenceMaintenanceButton area="standards" fieldName={field.name} />
							</div>
						);
					},
				},
				{
					title: "字段密级",
					key: "securityLevel",
					render: (_, { field, index }) => (
						<select
							aria-label={`字段 ${index + 1} 密级`}
							disabled={readOnly || !field.name.trim()}
							onChange={(event) => onUpdate(index, { securityLevel: event.target.value || null })}
							value={field.securityLevel || ""}
						>
							<option value="">未设置</option>
							{SECURITY_LEVELS.map((level) => (
								<option key={level.value} value={level.value}>
									{level.label}
								</option>
							))}
						</select>
					),
				},
			);
		}
		if (!dimensionMode) {
			base.push({
				title: "允许为空",
				key: "allowNull",
				align: "center",
				render: (_, { field, index }) => (
					<input
						aria-label={`字段 ${index + 1} 允许为空`}
						checked={field.nullable}
						disabled={readOnly}
						onChange={(event) => onUpdate(index, { nullable: event.target.checked })}
						type="checkbox"
					/>
				),
			});
		}
        base.push(
            {title:"来源字段",key:"sourceFieldRef",render:(_,{field})=>field.sourceFieldRef || "未关联"},
            {title:"原始物理类型",key:"rawType",render:(_,{field})=>{
                const rawPhysical=physicalMetadata[field.name]?.dataType;
                const upperModelType=field.dataType.toUpperCase();
                return rawPhysical ? rawPhysical.toUpperCase() : (DATA_TYPES.includes(upperModelType) ? "未提供物理声明（模型类型 "+upperModelType+"）" : upperModelType);
            }},
            {title:"长度 / 精度",key:"lengthPrecision",render:(_,{field})=>{
                const type=physicalMetadata[field.name]?.dataType || field.dataType;
                const match=/\((\d+)(?:\s*,\s*(\d+))?\)/.exec(type);
                return match ? match[2] ? "精度 "+match[1]+" / 小数位 "+match[2] : "长度 "+match[1] : "未限定或不适用";
            }},
            {title:"生成方式 / 默认值（声明）",key:"generationDefault",render:(_,{field})=>{
                const m=physicalMetadata[field.name];
                return m ? (m.identity?"自增键":"无自动生成")+" / "+(m.defaultValue==="CURRENT_TIMESTAMP"?"数据库当前时间":m.defaultValue==="EXCEL_SOURCE"?"固定来源 excel":m.defaultValue || "未声明默认值") : "未提供声明，请结合结构预检核对";
            }},
            {title:"参考码表版本",key:"referenceCode",render:(_,{field})=>{
                const binding=bindings.find(b=>b.fieldName===field.name);
                return binding?.referenceCode ? binding.referenceCode+" · v"+(binding.referenceCodeVersion || "待确认") : "未关联";
            }},
            {title:"冗余来源",key:"redundancy",render:(_,{field})=>field.redundant ? field.redundancySourceRef || "待完善来源" : "非冗余字段"},
        );
		base.push(
			actionColumn<FieldRow>(
				({ index }) => [
					{ key: "delete", label: "删除", danger: true, disabled: readOnly, onClick: () => onDelete(index) },
				],
				{ fixed: false },
			),
		);
		return base.filter(column=>preferences.visible.includes(String(column.key))).sort((a,b)=>preferences.order.indexOf(String(a.key))-preferences.order.indexOf(String(b.key)));
	}, [bindings, dimensionMode, onDelete, onStandardChange, onUpdate, readOnly, showStandards, standards,preferences,physicalMetadata]);

	return (
		<section aria-label="字段编辑器">
			{/* One toolbar: add/remove rows, bring fields in, then column settings on the right. */}
			<div className="dmx-table-tools dmx-field-toolbar" role="group" aria-label="字段操作">
				<span className="dmx-field-insert">
					<Button disabled={readOnly} onClick={addFields}>
						插入字段
					</Button>
					<input
						aria-label="插入行数"
						disabled={readOnly}
						max="20"
						min="1"
						onChange={(event) => setInsertCount(event.target.value)}
						title="一次插入的行数"
						type="number"
						value={insertCount}
					/>
				</span>
				<Button disabled={readOnly || fields.length === 0} onClick={onRemoveBlankFields}>
					移除空白字段
				</Button>
				<Button
					disabled={readOnly || !onOpenImport}
					onClick={onOpenImport}
					title={readOnly || !onOpenImport ? IMPORT_UNAVAILABLE_REASON : undefined}
				>
					从表/视图导入
				</Button>
				{onImportExcelFields ? (
					<ModelMetadataActions
						portalDialogs
						mode="FIELDS"
						canMaintain={!readOnly}
						showExport={false}
						onFields={onImportExcelFields}
					/>
				) : null}
				<Button
					disabled={!canAssociate || readOnly || fields.length === 0}
					onClick={onOpenAssociation}
					title={
						!canAssociate || readOnly
							? "当前模型为只读或使用代码配置，请先创建可编辑草稿"
							: fields.length === 0
								? "请先新增或导入字段，再配置字段关联"
								: undefined
					}
				>
					字段关联
				</Button>
				{showCodeAction ? (
					<Button disabled={!canOpenCode || readOnly} onClick={onOpenCode}>
						代码模式
					</Button>
				) : null}
				{showStandards ? (
					<label>
						批量字段密级
						<select
							aria-label="批量设置字段密级"
							disabled={readOnly}
							onChange={(event) => {
								const securityLevel = event.target.value;
								if (!securityLevel) return;
								fields.forEach((field, index) => {
									if (field.name.trim()) onUpdate(index, { securityLevel });
								});
							}}
							value=""
						>
							<option value="">请选择并应用到全部字段</option>
							{SECURITY_LEVELS.map((level) => (
								<option key={level.value} value={level.value}>
									{level.label}
								</option>
							))}
						</select>
					</label>
				) : null}
				<ModelFieldDisplaySettings state={display.state} />
			</div>
			<CompactTable<FieldRow>
				className="dmx-field-editor-table"
				columns={columns}
				dataSource={rows}
				pagination={false}
				rowKey="key"
				locale={{
					emptyText: <RequestState description="点击插入字段新增字段。" kind="empty" title="暂无字段" />,
				}}
			/>
		</section>
	);
}
