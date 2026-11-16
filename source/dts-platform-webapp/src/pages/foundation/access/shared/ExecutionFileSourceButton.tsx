import { Alert, Button, Modal, Space, Spin, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { type ExecutionFileSource, getExecutionFileSource } from "@/api/ingestionFileSource";
import { FileSourceRowLookup } from "../FileSourceRowLookup";

export default function ExecutionFileSourceButton({ taskId, executionId }: { taskId: number; executionId: number }) {
	const [open, setOpen] = useState(false);
	const [source, setSource] = useState<ExecutionFileSource | null>(null);
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const generation = useRef(0);
	useEffect(() => {
		generation.current++;
		setOpen(false);
		setSource(null);
		setLoading(false);
		setError(null);
		return () => {
			generation.current++;
		};
	}, [taskId, executionId]);
	const load = async () => {
		const request = ++generation.current;
		setOpen(true);
		setLoading(true);
		setSource(null);
		setError(null);
		try {
			const result = await getExecutionFileSource(taskId, executionId);
			if (request === generation.current) setSource(result);
		} catch (failure) {
			if (request === generation.current) setError(failure instanceof Error ? failure.message : "文件来源读取失败");
		} finally {
			if (request === generation.current) setLoading(false);
		}
	};
	return (
		<>
			<Button size="small" onClick={() => void load()}>
				文件来源
			</Button>
			<Modal
				title="本次运行的文件来源"
				open={open}
				width={920}
				footer={null}
				onCancel={() => {
					generation.current++;
					setOpen(false);
					setSource(null);
				}}
			>
				<Spin spinning={loading}>
					<Space direction="vertical" size="middle" style={{ width: "100%" }}>
						{error && <Alert type="error" showIcon message={error} />}
						{source?.reason && <Alert type="warning" showIcon message={source.reason} />}
						{source?.fileId && source.fileHash && source.fileType && (
							<>
								{source.positionVerified && (
									<Typography.Text type="secondary">落地数据的来源序号对应此文件的原始位置。</Typography.Text>
								)}
								<FileSourceRowLookup
									file={{
										fileId: source.fileId,
										fileHash: source.fileHash,
										fileType: source.fileType,
										originalName: source.originalName || "原始文件",
										sheetName: source.sheetName ?? undefined,
										sheetIndex: source.sheetIndex ?? undefined,
									}}
								/>
							</>
						)}
						<Typography.Paragraph type="secondary">
							业务字段清洗、异常行定位和去重在<Link to="/data-modeling/dimensions/workbench">模型工作台</Link>
							中统一配置。
						</Typography.Paragraph>
					</Space>
				</Spin>
			</Modal>
		</>
	);
}
