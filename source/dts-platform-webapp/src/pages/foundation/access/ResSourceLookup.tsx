import { Alert, Button, Descriptions, Modal, Spin, Typography } from "antd";
import { useEffect, useState } from "react";
import { OriginalValue } from "./FileSourceRowLookup";
import { lookupSource, qualityError, type SourceKey, type SourceResult } from "./resQuality";

export function ResSourceLookup({ taskId, revisionId, sourceLine, variable = "Time" }: SourceKey) {
	const key = JSON.stringify([taskId, revisionId, sourceLine, variable]);
	return <SourceDialog key={key} taskId={taskId} revisionId={revisionId} sourceLine={sourceLine} variable={variable} />;
}

function SourceDialog({ taskId, revisionId, sourceLine, variable }: SourceKey) {
	const [open, setOpen] = useState(false);
	const [result, setResult] = useState<SourceResult>();
	const [error, setError] = useState("");
	useEffect(() => {
		if (!open) return;
		let active = true;
		lookupSource({ taskId, revisionId, sourceLine, variable }).then(
			(row) => {
				if (active) setResult(row);
			},
			(reason) => {
				if (active) setError(qualityError(reason, "原件核对失败，请稍后重试。"));
			},
		);
		return () => {
			active = false;
		};
	}, [open, taskId, revisionId, sourceLine, variable]);
	return (
		<>
			<Button
				type="link"
				size="small"
				onClick={() => {
					setResult(undefined);
					setError("");
					setOpen(true);
				}}
			>
				查看原始值
			</Button>
			<Modal
				title={`核对原始值 · ${variable} · 第 ${sourceLine} 行`}
				open={open}
				onCancel={() => setOpen(false)}
				footer={null}
			>
				{error ? (
					<Alert type="warning" message={error} />
				) : result ? (
					<>
						<Descriptions size="small" bordered column={1}>
							<Descriptions.Item label="物理位置">
								第 {result.sourceLine} 行，第 {result.sourceColumn} 列
							</Descriptions.Item>
							<Descriptions.Item label="时间">{result.timeS} s</Descriptions.Item>
							<Descriptions.Item label="变量">
								{result.variable} {result.unit}
							</Descriptions.Item>
							<Descriptions.Item label="原始字符串">
								<OriginalValue value={result.raw} />
							</Descriptions.Item>
							<Descriptions.Item label="入库解析值">{result.parsed}</Descriptions.Item>
							<Descriptions.Item label="来源">
								任务 {taskId} · 执行 {result.executionId} · 修订 {revisionId}
							</Descriptions.Item>
						</Descriptions>
						<Typography.Text type="secondary">显示原始文件和受管表的解析值，不包含清洗副本。</Typography.Text>
					</>
				) : (
					<Spin />
				)}
			</Modal>
		</>
	);
}
