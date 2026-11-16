import { Alert, Modal, Spin, Table, Typography } from "antd";
import { useEffect, useState } from "react";
import { type FileSourceRow, lookupFileSourceRow } from "@/api/fileSourceRows";
import { getModelPreviewExecutionFile, type ModelNodeSourceRow } from "@/api/modelNodePreviewApi";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

export function ModelNodeOriginalRowDialog({ source, onClose }: { source: ModelNodeSourceRow; onClose: () => void }) {
	const [row, setRow] = useState<FileSourceRow>();
	const [error, setError] = useState("");
	const [loading, setLoading] = useState(true);
	useEffect(() => {
		let current = true;
		const load = async () => {
			try {
				const file = await getModelPreviewExecutionFile(source.taskId, source.executionId);
				const number = Number(source.rowNumber);
				if (
					file.contractVersion !== 1 ||
					!file.positionVerified ||
					!file.fileId ||
					!file.fileHash ||
					!source.fileChecksum ||
					file.fileHash.toLowerCase() !== source.fileChecksum.toLowerCase() ||
					!Number.isSafeInteger(number) ||
					number < 1
				) {
					throw new Error("该批次未保留可验证的原文件行号，无法定位原值。");
				}
				const value = await lookupFileSourceRow({
					fileId: file.fileId,
					fileChecksum: file.fileHash,
					rowNumber: number,
					...(file.fileType === "csv"
						? {}
						: { sheetName: source.sheetName || file.sheetName || undefined, sheetIndex: file.sheetIndex ?? undefined }),
				});
				if (current) setRow(value);
			} catch (failure) {
				if (current) setError(normalizeModelingRequestFailure(failure, "原文件读取失败或当前用户无权查看").message);
			} finally {
				if (current) setLoading(false);
			}
		};
		void load();
		return () => {
			current = false;
		};
	}, [source]);
	return (
		<Modal open title="原文件行记录" width={900} footer={null} onCancel={onClose}>
			{error ? <Alert type="error" showIcon message={error} /> : null}
			<Spin spinning={loading}>
				{row ? (
					<>
						<Typography.Paragraph>
							{row.sheetName || "文件记录"} · {row.rowNumberKind === "CSV_RECORD" ? "记录号" : "行号"} {row.rowNumber}
						</Typography.Paragraph>
						<Table
							size="small"
							pagination={false}
							scroll={{ x: 650, y: 400 }}
							rowKey="columnIndex"
							dataSource={row.cells}
							columns={[
								{ title: "列", dataIndex: "columnIndex" },
								{ title: "单元格", dataIndex: "address" },
								{ title: "类型", dataIndex: "type" },
								{
									title: "原值",
									dataIndex: "value",
									render: (value: string | null) => (
										<pre style={{ margin: 0, whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
											{value === null ? "NULL" : value}
										</pre>
									),
								},
								{ title: "公式", dataIndex: "formula" },
							]}
						/>
					</>
				) : null}
			</Spin>
		</Modal>
	);
}
