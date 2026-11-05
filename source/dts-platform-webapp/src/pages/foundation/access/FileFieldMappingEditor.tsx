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
	preview?: string[][];
	onChange: (columns: ManagedFileColumn[]) => void;
	renderClassification?: (column: ManagedFileColumn, index: number) => ReactNode;
	/** Bound model table: each file column picks one of targetColumns, and the type follows the model. */
	lockToTargetColumns?: boolean;
};

const targetOptionLabel = (target: TargetSchemaColumn) =>
	`${target.name}${target.description ? `（${target.description}）` : ""} · ${target.type}`;

type GridRow =
	| { key: "source" | "name" | "type" | "description" | "status" | "classification"; label: string }
	| { key: string; label: string; previewIndex: number };

export function FileFieldMappingEditor({
	columns,
	targetColumns,
	preview,
	onChange,
	renderClassification,
	lockToTargetColumns = false,
}: Props) {
	const [rowLimit, setRowLimit] = useState(DEFAULT_FILE_PREVIEW_LIMIT);
	const issues = validateFileTargetColumns(columns);
	const issuesByIndex = new Map(issues.map((issue) => [issue.index, issue]));
	const previewRows = buildFilePreviewRows(preview, rowLimit);
	const updateColumn = (index: number, patch: Partial<ManagedFileColumn>) => {
		onChange(columns.map((column, columnIndex) => (columnIndex === index ? { ...column, ...patch } : column)));
	};
	const targetsByName = new Map(targetColumns.map((target) => [target.name, target]));
	const mapped = (column: ManagedFileColumn) =>
		lockToTargetColumns ? targetsByName.has(column.name.trim()) : Boolean(column._odsMatched);
	const chooseTarget = (index: number, name: string) => {
		const target = targetsByName.get(name);
		if (target)
			onChange(
				columns.map((column, columnIndex) => (columnIndex === index ? applyTargetColumn(column, target) : column)),
			);
	};
	const fillByPosition = () =>
		onChange(
			fillUnmatchedByPosition(
				columns.map((column) => ({ ...column, _odsMatched: mapped(column) })),
				targetColumns,
			),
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
				if (lockToTargetColumns) {
					const used = new Set(columns.filter((_item, index) => index !== columnIndex).map((item) => item.name.trim()));
					return (
						<Select
							aria-label={`第 ${columnIndex + 1} 列字段名称`}
							className="w-full"
							showSearch
							optionFilterProp="label"
							placeholder="选择模型字段"
							popupMatchSelectWidth={false}
							value={mapped(column) ? column.name.trim() : undefined}
							status={!mapped(column) || issuesByIndex.has(columnIndex) ? "error" : undefined}
							options={targetColumns.map((target) => ({
								value: target.name,
								label: targetOptionLabel(target),
								disabled: used.has(target.name),
							}))}
							onChange={(name: string) => chooseTarget(columnIndex, name)}
						/>
					);
				}
				return (
					<Input
						aria-label={`第 ${columnIndex + 1} 列字段名称`}
						value={column.name}
						status={issuesByIndex.has(columnIndex) ? "error" : undefined}
						onChange={(event) => updateColumn(columnIndex, { name: event.target.value, _odsMatched: false })}
					/>
				);
			case "type":
				return (
					<Input
						aria-label={`第 ${columnIndex + 1} 列字段类型`}
						value={column.type}
						disabled={lockToTargetColumns}
						title={lockToTargetColumns ? "类型跟随模型字段" : undefined}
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
				if (lockToTargetColumns && !mapped(column)) return <Tag color="red">待选择模型字段</Tag>;
				if (issue) return <Tag color="red">{issue.message}</Tag>;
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
				<div>
					<Typography.Text strong>字段映射与数据预览</Typography.Text>
					<div>
						<Typography.Text type="secondary">
							{lockToTargetColumns
								? "每个文件列选择一个模型字段，类型跟随模型；系统已按字段名和中文名自动匹配。"
								: "每个文件列横向展示字段配置和样例数据；系统仅按名称自动匹配。"}
						</Typography.Text>
					</div>
				</div>
				<Space wrap>
					<Button disabled={!targetColumns.length || columns.every(mapped)} onClick={fillByPosition}>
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
