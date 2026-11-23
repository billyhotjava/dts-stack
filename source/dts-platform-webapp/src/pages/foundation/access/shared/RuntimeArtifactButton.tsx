import { Alert, Button, Modal, Popconfirm, Space, Spin, Typography, message } from "antd";
import { useEffect, useRef, useState } from "react";
import {
	cleanupRuntimeArtifacts,
	previewRuntimeArtifacts,
	type RuntimeArtifactPreview,
} from "@/api/ingestionRuntimeArtifacts";
import { CompactTable } from "@/components/table";
import { useCatalogMaintainerAccess } from "@/hooks/useModuleManageAccess";
import { formatShanghaiTimestamp as formatTimestamp } from "@/utils/format";

export default function RuntimeArtifactButton({ taskId, executionId }: { taskId: number; executionId: number }) {
	// The backend uses the same data-maintainer role set; permission strings alone do not grant cleanup.
	const canMaintain = useCatalogMaintainerAccess();
	const [open, setOpen] = useState(false);
	const [busy, setBusy] = useState(false);
	const [preview, setPreview] = useState<RuntimeArtifactPreview | null>(null);
	const [error, setError] = useState<string | null>(null);
	const request = useRef(0);

	useEffect(() => {
		request.current++;
		setOpen(false);
		setPreview(null);
		setError(null);
		setBusy(false);
		return () => {
			request.current++;
		};
	}, [taskId, executionId]);
	if (!canMaintain) return null;

	const load = async () => {
		const version = ++request.current;
		setOpen(true);
		setBusy(true);
		setPreview(null);
		setError(null);
		try {
			const result = await previewRuntimeArtifacts(taskId, executionId);
			if (version === request.current) setPreview(result);
		} catch (failure) {
			if (version === request.current) setError(failure instanceof Error ? failure.message : "运行文件预览失败");
		} finally {
			if (version === request.current) setBusy(false);
		}
	};

	const cleanup = async () => {
		if (!preview?.eligible || !preview.manifestChecksum) return;
		const version = ++request.current;
		setBusy(true);
		setError(null);
		let result: RuntimeArtifactPreview;
		try {
			result = await cleanupRuntimeArtifacts(taskId, executionId, preview.manifestChecksum);
		} catch (failure) {
			if (version === request.current) {
				setPreview(null);
				setError(failure instanceof Error ? failure.message : "运行文件回收失败，请重新预览后处理");
			}
			return;
		} finally {
			if (version === request.current) setBusy(false);
		}
		if (version !== request.current) return;
		setPreview(result);
		message.success("本次运行文件已回收");
	};

	return (
		<>
			<Button size="small" onClick={() => void load()}>
				运行文件
			</Button>
			<Modal
				title="运行文件留存"
				open={open}
				width={760}
				closable={!busy}
				maskClosable={!busy}
				onCancel={() => {
					request.current++;
					setOpen(false);
				}}
				footer={
					<Space>
						<Button disabled={busy} onClick={() => void load()}>
							重新预览
						</Button>
						<Popconfirm
							title="回收本次执行生成的临时文件？"
							description="原始上传文件、日志和运行记录保留。"
							onConfirm={() => cleanup()}
							disabled={!preview?.eligible || busy}
						>
							<Button danger disabled={!preview?.eligible || busy} loading={busy && Boolean(preview)}>
								回收文件
							</Button>
						</Popconfirm>
					</Space>
				}
			>
				<Spin spinning={busy}>
					<Space direction="vertical" size="middle" style={{ width: "100%" }}>
						<Alert type="info" showIcon message="仅处理本次执行生成、已过留存期且没有其他引用的临时作业文件。" />
						{error && <Alert type="error" showIcon message={error} />}
						{preview && (
							<>
								<Typography.Text>
									留存至：{preview.retainUntil ? formatTimestamp(preview.retainUntil) : "运行结束后确定"}
								</Typography.Text>
								{preview.reason && (
									<Alert type={preview.cleanedAt ? "success" : "warning"} showIcon message={preview.reason} />
								)}
								<CompactTable
									size="small"
									pagination={false}
									scroll={{ x: 620 }}
									dataSource={preview.files}
									rowKey={(file) => `${file.kind}:${file.name}`}
									columns={[
										{ title: "文件", dataIndex: "name", width: 330, ellipsis: true },
										{
											title: "类型",
											dataIndex: "kind",
											width: 100,
											render: (kind: string) => (kind === "dag" ? "调度文件" : "采集作业"),
										},
										{
											title: "大小",
											dataIndex: "bytes",
											width: 100,
											render: (bytes: number) => `${Math.ceil(bytes / 1024)} KB`,
										},
										{
											title: "状态",
											dataIndex: "present",
											width: 90,
											render: (present: boolean) => (present ? "保留中" : "已不存在"),
										},
									]}
								/>
							</>
						)}
					</Space>
				</Spin>
			</Modal>
		</>
	);
}
