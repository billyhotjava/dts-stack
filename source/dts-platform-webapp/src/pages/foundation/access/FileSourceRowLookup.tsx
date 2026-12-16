import { Alert, Button, InputNumber, Space, Table, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import { type FileSourceCell, type FileSourceRow, lookupFileSourceRow } from "@/api/fileSourceRows";
import type { ManagedFileUploadResult } from "@/api/ingestion";

const TYPE_LABELS: Record<string, string> = {
	STRING: "文本",
	NUMERIC: "数值",
	BOOLEAN: "是/否",
	FORMULA: "公式",
	ERROR: "错误值",
	BLANK: "空单元格",
	MISSING: "未填写",
};

export function OriginalValue({ value }: { value: string | null }) {
	if (value === null) return <Typography.Text type="secondary">未填写</Typography.Text>;
	if (value === "") return <Typography.Text type="secondary">空字符串</Typography.Text>;
	return (
		<pre style={{ margin: 0, whiteSpace: "pre-wrap", overflowWrap: "anywhere", maxHeight: 160, overflow: "auto" }}>
			{value}
		</pre>
	);
}

export type SourceFileReference = Pick<
	ManagedFileUploadResult,
	"fileId" | "fileHash" | "fileType" | "originalName" | "sheetName" | "sheetIndex" | "resProfile"
>;

export function FileSourceRowLookup({ file, disabled = false }: { file: SourceFileReference; disabled?: boolean }) {
	const [rowNumber, setRowNumber] = useState<number | null>(file.resProfile?.firstDataLine ?? 2);
	const [result, setResult] = useState<FileSourceRow | null>(null);
	const [error, setError] = useState<string | null>(null);
	const [loading, setLoading] = useState(false);
	const generation = useRef(0);
	const identity = JSON.stringify([file.fileId, file.fileHash, file.sheetName, file.sheetIndex]);
	const csv = file.fileType === "csv";
	const available = Boolean(file.fileId && file.fileHash);
	// biome-ignore lint/correctness/useExhaustiveDependencies: File identity and upload activity invalidate pending requests and rendered original values.
	useEffect(() => {
		generation.current += 1;
		setResult(null);
		setError(null);
		setLoading(false);
		return () => {
			generation.current += 1;
		};
	}, [identity, disabled]);

	const lookup = async () => {
		if (!file.fileHash || !rowNumber || !Number.isInteger(rowNumber)) return;
		const request = ++generation.current;
		setResult(null);
		setError(null);
		setLoading(true);
		try {
			const row = await lookupFileSourceRow({
				fileId: file.fileId,
				fileChecksum: file.fileHash,
				rowNumber,
				...(csv ? {} : { sheetName: file.sheetName, sheetIndex: file.sheetIndex }),
			});
			if (request === generation.current) setResult(row);
		} catch (failure) {
			if (request === generation.current) setError(failure instanceof Error ? failure.message : "原文件数据查询失败");
		} finally {
			if (request === generation.current) setLoading(false);
		}
	};

	return (
		<Space direction="vertical" size={12} style={{ width: "100%" }}>
			<Typography.Text strong>查看原文件数据</Typography.Text>
			<Typography.Text type="secondary">
				{csv
					? "按 CSV 记录序号查询，包含表头；引号内换行仍属于同一条记录。"
					: "按原文件中的行号查询，包含表头；空白行不会重新编号。"}
			</Typography.Text>
			<Space wrap>
				<InputNumber
					aria-label={csv ? "CSV记录序号" : "原文件行号"}
					min={1}
					max={100001}
					precision={0}
					value={rowNumber}
					onChange={(value) => {
						setRowNumber(value);
						setResult(null);
						setError(null);
					}}
					disabled={disabled || loading || !available}
				/>
				<Button onClick={() => void lookup()} loading={loading} disabled={disabled || !available || !rowNumber}>
					查看原始值
				</Button>
			</Space>
			{!available ? <Typography.Text type="secondary">原文件信息不完整，请重新上传文件后查询。</Typography.Text> : null}
			{error ? <Alert type="error" showIcon message={error} /> : null}
			{result ? (
				<>
					<Typography.Text>
						{file.originalName}
						{result.sheetName ? ` · 工作表“${result.sheetName}”` : ""} ·{" "}
						{csv ? `第${result.rowNumber}条记录` : `原文件第${result.rowNumber}行`}
					</Typography.Text>
					<Table<FileSourceCell>
						rowKey="columnIndex"
						size="small"
						pagination={false}
						scroll={{ x: 760 }}
						dataSource={result.cells}
						columns={[
							{
								title: "原字段",
								width: 160,
								render: (_, cell) => result.headerCells[cell.columnIndex]?.value || `第${cell.columnIndex + 1}列`,
							},
							{ title: "位置", width: 90, render: (_, cell) => cell.address || `第${cell.columnIndex + 1}列` },
							{
								title: "原始内容",
								width: 240,
								render: (_, cell) => <OriginalValue value={cell.formula === null ? cell.value : `=${cell.formula}`} />,
							},
							{ title: "内容类型", width: 100, render: (_, cell) => TYPE_LABELS[cell.type] || cell.type },
							{
								title: "已保存的公式结果",
								width: 170,
								render: (_, cell) => (cell.formula === null ? "—" : <OriginalValue value={cell.value} />),
							},
						]}
					/>
				</>
			) : null}
		</Space>
	);
}
