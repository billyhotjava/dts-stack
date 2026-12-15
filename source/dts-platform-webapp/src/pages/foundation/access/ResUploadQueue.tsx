import { Alert, Button, Card, Empty, Space, Table, Tag, Typography, Upload } from "antd";
import { useEffect, useRef, useState } from "react";
import { ingestionTaskAPI, type ManagedFileUploadResult } from "@/api/ingestion";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { Upload as SecureUpload } from "@/components/upload";
import { type ClassificationLevel, classificationRank } from "@/utils/classification";
import { toAdmissionFile } from "./accessManagedFile";
import { FileSourceRowLookup } from "./FileSourceRowLookup";
import { ResFilePreview, type ResReview } from "./ResFilePreview";
import { initialLanding, type ResLandingDraft, ResLandingPanel } from "./ResLandingPanel";
import { resolveFileAdmissionState } from "./shared/fileClassificationAdmission.helpers";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

type Entry = {
	id: string;
	file: File;
	status: "待上传" | "解析中" | "已预览" | "失败" | "不支持";
	error?: string;
	result?: ManagedFileUploadResult;
	review: ResReview;
	landing: ResLandingDraft;
};
type Props = {
	targets: DataSourceSelectionItem[];
	level?: ClassificationLevel;
	userRank?: number;
	validateFile: (file: File) => string | null;
};

function uploadFailure(error: unknown) {
	// Only expose the parser's physical location, never a raw server response or path.
	const location =
		error instanceof Error &&
		error.message.match(/第\s*\d+\s*行(?:[：:]\s*第\s*\d+\s*列(?:\s+[A-Za-z][A-Za-z0-9_]*)?)?/);
	return location
		? `${location[0]}，请检查源文件的列数、单位和数值`
		: safeAccessPlanErrorMessage(error, "上传或解析失败，请核对文件后重试");
}

export function ResUploadQueue({ level, userRank, validateFile, targets }: Props) {
	const [items, setItems] = useState<Entry[]>([]);
	const [selected, setSelected] = useState<string>();
	const [busy, setBusy] = useState(false);
	const [stopping, setStopping] = useState(false);
	const running = useRef(false);
	const stopped = useRef(false);
	const mounted = useRef(true);
	useEffect(() => {
		mounted.current = true;
		return () => {
			mounted.current = false;
			stopped.current = true;
		};
	}, []);
	const rank = classificationRank(level);
	const allowed = rank !== undefined && userRank !== undefined && rank <= userRank;
	const submitting = items.some((i) => i.landing.busy);
	const pending = items.filter((entry) => entry.status === "待上传");
	const previews = items.filter((entry) => entry.result);
	const active = previews.find((entry) => entry.id === selected) ?? previews[0];
	const update = (id: string, patch: Partial<Entry>) =>
		setItems((entries) => entries.map((item) => (item.id === id ? { ...item, ...patch } : item)));

	async function run(files: Entry[]) {
		if (!allowed || !level || running.current || !files.length) return;
		running.current = true;
		stopped.current = false;
		setBusy(true);
		try {
			for (const item of files) {
				if (stopped.current) break;
				update(item.id, { status: "解析中", error: undefined });
				let result: ManagedFileUploadResult;
				try {
					result = await ingestionTaskAPI.uploadAndParseFile(item.file, { classification: level, previewLimit: 20 });
				} catch (error) {
					if (mounted.current) update(item.id, { status: "失败", error: uploadFailure(error) });
					continue;
				}
				if (!mounted.current) break;
				const seal = resolveFileAdmissionState(toAdmissionFile(result));
				if (
					result.fileType !== "res" ||
					!result.resProfile ||
					!result.fileHash ||
					!result.encrypted ||
					result.classificationSeal?.fileId !== result.fileId ||
					result.classificationSeal?.fileChecksum !== result.fileHash ||
					!seal.ready ||
					(result.classificationSeal?.fileFloor ?? result.classification) !== level
				) {
					update(item.id, {
						status: "失败",
						error: seal.ready ? "文件摘要、加密或密级封存不匹配，请重新核对" : seal.reason,
					});
					continue;
				}
				update(item.id, { status: "已预览", result });
			}
		} finally {
			running.current = false;
			if (mounted.current) {
				setBusy(false);
				setStopping(false);
			}
		}
	}

	return (
		<div style={{ display: "grid", gap: 16, gridTemplateColumns: "minmax(0, 1fr)" }}>
			<Alert
				type="info"
				showIcon
				message="上传解析后，逐份核对并确认入库"
				description="选择同一密级的 RES 文件后，点击上传并解析。每份最大 50 MiB，预览不会入库。切换文件类型、密级或离开页面会清空本地队列和核对草稿。"
			/>
			{!allowed ? <Alert type="warning" showIcon message="请先选择权限范围内的数据密级" /> : null}
			<Space wrap>
				<SecureUpload
					secretModule
					userClassificationRank={userRank}
					dragger={false}
					multiple
					accept=".res,.RES"
					showUploadList={false}
					disabled={submitting || !allowed || busy}
					beforeUpload={(file) => {
						if (!allowed || running.current) return Upload.LIST_IGNORE;
						const error = /\.res$/i.test(file.name) ? validateFile(file) : "仅支持 RES 文件";
						const entry: Entry = {
							file,
							id: file.uid,
							status: error ? "不支持" : "待上传",
							error: error ?? undefined,
							landing: initialLanding(file.name),
							review: { condition: "", annotations: {} },
						};
						setItems((previous) => [...previous, entry]);
						return Upload.LIST_IGNORE;
					}}
				>
					<Button disabled={submitting || !allowed || busy}>选择 RES 文件</Button>
				</SecureUpload>
				<Button
					type="primary"
					disabled={submitting || !allowed || busy || !pending.length}
					onClick={() => void run(pending)}
				>
					上传并解析（{pending.length}）
				</Button>
				{busy ? (
					<Button
						disabled={stopping}
						onClick={() => {
							stopped.current = true;
							setStopping(true);
						}}
					>
						{stopping ? "等待当前文件完成" : "停止后续上传"}
					</Button>
				) : null}
				<Button
					disabled={submitting || busy || !items.length}
					onClick={() => {
						setSelected(undefined);
						setItems([]);
					}}
				>
					清空队列
				</Button>
				<Typography.Text type="secondary" aria-live="polite">
					共 {items.length} 份 · 已预览 {previews.length} 份 · 异常 {items.filter((i) => i.error).length} 份
				</Typography.Text>
			</Space>
			{items.length ? (
				<Table<Entry>
					rowKey="id"
					dataSource={items}
					size="small"
					scroll={{ x: 700, y: 280 }}
					pagination={false}
					columns={[
						{
							title: "来源文件",
							render: (_, item) => (
								<Typography.Text strong={item.id === active?.id} style={{ overflowWrap: "anywhere" }}>
									{item.file.name}
								</Typography.Text>
							),
						},
						{
							title: "大小",
							width: 110,
							render: (_, item) =>
								item.file.size < 1024
									? `${item.file.size} B`
									: item.file.size < 1048576
										? `${(item.file.size / 1024).toFixed(1)} KiB`
										: `${(item.file.size / 1048576).toFixed(2)} MiB`,
						},
						{
							title: "解析状态",
							width: 230,
							render: (_, item) => (
								<div>
									<Tag
										color={
											item.error
												? "error"
												: item.result
													? "success"
													: item.status === "解析中"
														? "processing"
														: "default"
										}
									>
										{item.landing.taskId ? `任务 #${item.landing.taskId}` : item.status}
									</Tag>
									{item.error ? <Typography.Text type="danger">{item.error}</Typography.Text> : null}
									{item.result?.resProfile
										? `${item.result.resProfile.rowCount} 行 · ${item.result.columns.length} 列`
										: null}
								</div>
							),
						},
						{
							title: "操作",
							width: 155,
							render: (_, item) => (
								<Space>
									{item.result ? (
										<Button type="link" size="small" disabled={submitting} onClick={() => setSelected(item.id)}>
											{active?.id === item.id ? "当前预览" : "查看"}
										</Button>
									) : null}
									{item.status === "失败" ? (
										<Button size="small" disabled={submitting || busy} onClick={() => void run([item])}>
											重试
										</Button>
									) : null}
									<Button
										type="text"
										size="small"
										disabled={submitting || busy}
										onClick={() => setItems((prev) => prev.filter((i) => i.id !== item.id))}
									>
										移除
									</Button>
								</Space>
							),
						},
					]}
				/>
			) : (
				<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="尚未选择文件，可一次选择多份设计仿真结果" />
			)}
			{active?.result ? (
				<Card
					key={active.id}
					size="small"
					title={<Typography.Text ellipsis={{ tooltip: active.file.name }}>{active.file.name}</Typography.Text>}
					styles={{ body: { padding: 16 } }}
				>
					<div style={{ display: "grid", gap: 20, gridTemplateColumns: "minmax(0, 1fr)" }}>
						<ResFilePreview
							file={active.result}
							review={active.review}
							locked={!!active.landing.taskId || active.landing.busy}
							onReview={(review) => update(active.id, { review, landing: { ...active.landing, confirmed: false } })}
						/>
						<FileSourceRowLookup file={active.result} disabled={submitting || busy} />
						<ResLandingPanel
							file={active.result}
							draft={active.landing}
							review={active.review}
							targets={targets}
							disabled={busy || !allowed}
							patch={(change) =>
								setItems((prev) =>
									prev.map((item) =>
										item.id === active.id ? { ...item, landing: { ...item.landing, ...change } } : item,
									),
								)
							}
						/>
					</div>
				</Card>
			) : null}
		</div>
	);
}
