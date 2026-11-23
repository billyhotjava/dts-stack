import { DownOutlined } from "@ant-design/icons";
import { Button, Input, InputNumber, Select, Space, Tag, Typography } from "antd";
import { type ReactNode, useState } from "react";
import type { ManagedFileColumn } from "@/api/ingestion";
import { type CompactColumns, CompactTable } from "@/components/table";
import {
	buildFilePreviewRows,
	DEFAULT_FILE_PREVIEW_LIMIT,
	MAX_FILE_PREVIEW_LIMIT,
	normalizeFilePreviewLimit,
} from "./shared/filePreview";
import {
	applyTargetColumn,
	fillUnmatchedByPosition,
	type TargetSchemaColumn,
	validateFileTargetColumns,
} from "./shared/fileTargetSchemaMapping";

type Props = {
	columns: ManagedFileColumn[];
	targetColumns: TargetSchemaColumn[];
	fileAutoId?: boolean;
	preview?: string[][];
	onChange: (columns: ManagedFileColumn[]) => void;
	renderClassification?: (column: ManagedFileColumn, index: number) => ReactNode;
	/** Writing back to the reference table requires an existing field and its type. */
	lockToTargetColumns?: boolean;
	loadingTargetColumns?: boolean;
};

const CUSTOM_FIELD = ":custom";

const targetOptionLabel = (target: TargetSchemaColumn) => {
	const { type, columnSize, decimalDigits } = target;
	let displayType = type;
	if (!type.includes("(") && columnSize) {
		if (/char/i.test(type)) displayType = `${type}(${columnSize})`;
		if (/numeric|decimal/i.test(type)) {
			displayType = `${type}(${columnSize}${decimalDigits === undefined ? "" : `,${decimalDigits}`})`;
		}
	}
	return `${target.name}${target.description ? `（${target.description}）` : ""} · ${displayType}`;
};

type GridRow =
	| { key: "source" | "name" | "type" | "description" | "status" | "classification"; label: string }
	| { key: string; label: string; previewIndex: number };

export function FileFieldMappingEditor({
	columns,
	targetColumns,
	fileAutoId,
	preview,
	onChange,
	renderClassification,
	lockToTargetColumns = false,
	loadingTargetColumns = false,
}: Props) {
	const [rowLimit, setRowLimit] = useState(DEFAULT_FILE_PREVIEW_LIMIT);
	const [customColumns, setCustomColumns] = useState<ReadonlySet<number>>(() => new Set());
	const issues = validateFileTargetColumns(columns);
	const issuesByIndex = new Map(issues.map((issue) => [issue.index, issue]));
	const previewRows = buildFilePreviewRows(preview, rowLimit);
	const updateColumn = (index: number, patch: Partial<ManagedFileColumn>) => {
		onChange(columns.map((column, columnIndex) => (columnIndex === index ? { ...column, ...patch } : column)));
	};
	const targetsByName = new Map(targetColumns.map((target) => [target.name, target]));
	const selectedNames = columns.map((column) => column.name.trim().toLowerCase());
	const useDropdown = lockToTargetColumns || targetColumns.length > 0;
	const mapped = (column: ManagedFileColumn) =>
		targetsByName.has(column.name.trim()) && (lockToTargetColumns || Boolean(column._odsMatched));
	const keepCustom = (index: number) => !lockToTargetColumns && customColumns.has(index);
	const chooseTarget = (index: number, name?: string) => {
		const column = columns[index];
		const source = { ...column, label: column.label || column.name };
		if (name === CUSTOM_FIELD) {
			setCustomColumns((previous) => new Set([...previous, index]));
			updateColumn(index, { label: source.label, _odsMatched: false });
			return;
		}
		if (!name) {
			updateColumn(index, { label: source.label, name: "", _odsMatched: false });
			return;
		}
		const target = targetsByName.get(name);
		if (target) {
			updateColumn(
				index,
				applyTargetColumn({ ...source, length: undefined, precision: undefined, scale: undefined }, target),
			);
		}
	};
	const fillByPosition = () =>
		onChange(
			fillUnmatchedByPosition(
				columns.map((column, index) => ({ ...column, _odsMatched: mapped(column) || keepCustom(index) })),
				targetColumns,
				fileAutoId,
			).map((column, index) => (keepCustom(index) ? columns[index] : column)),
		);
	const rows: GridRow[] = [
		{ key: "source", label: "文件字段" },
		{ key: "name", label: "字段名称" },
		{ key: "type", label: "字段类型" },
		{ key: "description", label: "字段描述" },
		{ key: "status", label: "映射状态" },
		...(renderClassification ? ([{ key: "classification", label: "字段密级" }] as GridRow[]) : []),
		...previewRows.map((_row, previewIndex) => ({
			key: `preview-${previewIndex}`,
			label: String(previewIndex + 1),
			previewIndex,
		})),
	];
	const renderCell = (row: GridRow, column: ManagedFileColumn, columnIndex: number): ReactNode => {
		if ("previewIndex" in row) {
			const value = previewRows[row.previewIndex]?.[columnIndex] ?? "";
			return <span title={value}>{value}</span>;
		}
		switch (row.key) {
			case "source":
				return <span title={column.label || column.name}>{column.label || column.name}</span>;
			case "name":
				if (useDropdown && !keepCustom(columnIndex)) {
					const used = new Set(selectedNames.filter((_name, index) => index !== columnIndex));
					const options = targetColumns.map((target) => ({
						value: target.name,
						label: targetOptionLabel(target),
						disabled: used.has(target.name.trim().toLowerCase()),
					}));
					if (!lockToTargetColumns) {
						options.push({ value: CUSTOM_FIELD, label: "自定义字段", disabled: false });
					}
					return (
						<Select
							aria-label={`第 ${columnIndex + 1} 列字段名称`}
							className="w-full"
							showSearch
							allowClear
							loading={loadingTargetColumns}
							disabled={loadingTargetColumns}
							optionFilterProp="label"
							optionLabelProp="value"
							placeholder="选择目标字段"
							popupMatchSelectWidth={false}
							value={column.name.trim() || undefined}
							status={
								!loadingTargetColumns && (issuesByIndex.has(columnIndex) || (lockToTargetColumns && !mapped(column)))
									? "error"
									: undefined
							}
							options={options}
							onSelect={(name: string) => chooseTarget(columnIndex, name)}
							onClear={() => chooseTarget(columnIndex)}
						/>
					);
				}
				return (
					<Input
						aria-label={`第 ${columnIndex + 1} 列字段名称`}
						value={column.name}
						status={issuesByIndex.has(columnIndex) ? "error" : undefined}
						suffix={
							useDropdown ? (
								<Button
									type="text"
									size="small"
									icon={<DownOutlined />}
									aria-label="选择目标字段"
									title="选择目标字段"
									onClick={() =>
										setCustomColumns((previous) => new Set([...previous].filter((index) => index !== columnIndex)))
									}
								/>
							) : undefined
						}
						onChange={(event) => updateColumn(columnIndex, { name: event.target.value, _odsMatched: false })}
					/>
				);
			case "type":
				return (
					<Input
						aria-label={`第 ${columnIndex + 1} 列字段类型`}
						value={column.type}
						disabled={lockToTargetColumns}
						title={lockToTargetColumns ? "类型跟随目标字段" : undefined}
						onChange={(event) => updateColumn(columnIndex, { type: event.target.value })}
					/>
				);
			case "description":
				return (
					<Input
						aria-label={`第 ${columnIndex + 1} 列字段描述`}
						value={column.description}
						placeholder="可选"
						onChange={(event) => updateColumn(columnIndex, { description: event.target.value })}
					/>
				);
			case "status": {
				const issue = issuesByIndex.get(columnIndex);
				if (loadingTargetColumns) return <Tag>读取字段中</Tag>;
				if (issue) return <Tag color="red">{issue.message}</Tag>;
				if (lockToTargetColumns && !mapped(column)) return <Tag color="red">待选择目标字段</Tag>;
				if (keepCustom(columnIndex)) return <Tag>自定义字段</Tag>;
				return <Tag color={mapped(column) ? "green" : "default"}>{mapped(column) ? "已匹配" : "待确认"}</Tag>;
			}
			case "classification":
				return renderClassification ? <Space>{renderClassification(column, columnIndex)}</Space> : null;
		}
	};
	const tableColumns: CompactColumns<GridRow> = [
		{
			title: "",
			dataIndex: "label",
			key: "rowLabel",
			width: 120,
			fixed: "left",
			render: (value, row) => <Typography.Text strong={!("previewIndex" in row)}>{value}</Typography.Text>,
		},
		...columns.map((column, columnIndex) => ({
			title: `第 ${columnIndex + 1} 列`,
			key: `column-${columnIndex}`,
			width: 190,
			render: (_value: unknown, row: GridRow) => renderCell(row, column, columnIndex),
		})),
	];

	return (
		<div className="space-y-3">
			<div className="flex flex-wrap items-center justify-between gap-3">
				<Typography.Text strong>字段映射与数据预览</Typography.Text>
				<Space wrap>
					<Button
						disabled={!targetColumns.length || columns.every((column, index) => mapped(column) || keepCustom(index))}
						onClick={fillByPosition}
					>
						按顺序填充未匹配字段
					</Button>
					<Typography.Text>显示行数</Typography.Text>
					<InputNumber
						aria-label="预览显示行数"
						min={1}
						max={MAX_FILE_PREVIEW_LIMIT}
						precision={0}
						value={rowLimit}
						onChange={(value) => setRowLimit(normalizeFilePreviewLimit(value))}
					/>
				</Space>
			</div>
			<CompactTable<GridRow>
				size="small"
				bordered
				autoEllipsis={false}
				rowKey="key"
				dataSource={rows}
				pagination={false}
				scroll={{ x: Math.max(720, columns.length * 190 + 120) }}
				columns={tableColumns}
			/>
		</div>
	);
}
