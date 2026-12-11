import { Alert, Button, Modal, Table } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel } from "@/utils/classification";
import { analyticsApi, HttpError, type ScreenDetail, type ScreenImportRecord } from "../../../api/analyticsApi";
import { describeImportClassification } from "../hooks/useImportNewRevision";

/** 版本历史 → 导入记录: every import of this screen, reverted from the latest one backwards (sprint108 F1-T05). */
interface ImportRecordsTabProps {
	screenId: string;
	hasUnsavedChanges: boolean;
	canRevert?: boolean;
	/** The header's save; it reports its own errors. */
	onSave: () => Promise<unknown>;
	/** Reload the editor from the reverted screen: resets the baseline and the undo history. */
	onLoadScreen: (screen: ScreenDetail) => void;
	api?: Pick<typeof analyticsApi, "listScreenImports" | "revertScreenImport">;
	confirm?: (options: { title: string; content: string; okText: string; onOk: () => Promise<void> | void }) => void;
}

const BASE_SOURCE_LABELS: Record<ScreenImportRecord["baseSource"], string> = {
	create: "新建",
	stored: "合并",
	file: "指定底稿",
	none: "无底稿",
};

function levelName(level?: string | null): string {
	return (level && CLASSIFICATION_LABELS_ZH[level as ClassificationLevel]) || level || "-";
}

export function classificationCell(record: ScreenImportRecord): string {
	const summary = record.summary?.classification;
	if (!summary) return "-";
	if (summary.status !== "OK") return "受阻";
	if (summary.effectiveBefore && summary.effectiveBefore !== summary.effectiveAfter) {
		return `${levelName(summary.effectiveBefore)} → ${levelName(summary.effectiveAfter)}`;
	}
	return levelName(summary.effectiveAfter);
}

export function countsCell(record: ScreenImportRecord): string {
	const summary = record.summary ?? {};
	if (record.baseSource === "create") return `新建 ${summary.added ?? 0} 个组件`;
	return `自动 ${summary.takeIncoming ?? 0} / 保留 ${summary.keepLocal ?? 0} / 确认 ${summary.conflicts ?? 0}`;
}

/** Message for a refused revert; `refresh` when the list is out of date. */
export function revertErrorOf(err: unknown): { message: string; refresh: boolean } {
	if (err instanceof HttpError) {
		let reason: string | undefined;
		try {
			reason = (JSON.parse(err.bodyText) as { reason?: string }).reason;
		} catch {
			reason = undefined;
		}
		if (err.code === "SCREEN_CHANGED") {
			return { message: "导入后草稿又改过，不能直接撤回，请用版本历史回滚", refresh: true };
		}
		if (err.code === "NOT_LATEST") return { message: "这条不是最新的导入，或者已经撤回过", refresh: true };
		if (err.code === "NOT_REVERTIBLE" && reason === "CREATE_RECORD") {
			return { message: "这是新建时的导入记录，不能撤回", refresh: false };
		}
		if (err.code === "NOT_REVERTIBLE") {
			return { message: "导入前的草稿已清理（只保留最近 20 次），请用版本历史回滚", refresh: true };
		}
		if (err.code === "SCREEN_EDIT_LOCKED") {
			try {
				const lock = (JSON.parse(err.bodyText) as { lock?: { ownerName?: string } }).lock;
				return { message: `当前由 ${lock?.ownerName || "其他用户"} 持有编辑锁，请稍后重试`, refresh: false };
			} catch {
				return { message: "当前由其他用户持有编辑锁，请稍后重试", refresh: false };
			}
		}
		return { message: err.message || "撤回失败", refresh: false };
	}
	return { message: err instanceof Error && err.message ? err.message : "撤回失败", refresh: false };
}

function formatTime(value?: string): string {
	if (!value) return "-";
	const date = new Date(value);
	return Number.isNaN(date.getTime()) ? value : date.toLocaleString("zh-CN", { hour12: false });
}

export function ImportRecordsTab({
	screenId,
	hasUnsavedChanges,
	canRevert = true,
	onSave,
	onLoadScreen,
	api = analyticsApi,
	confirm = (options) => Modal.confirm({ ...options, cancelText: "取消" }),
}: ImportRecordsTabProps) {
	const [page, setPage] = useState(1);
	const [size, setSize] = useState(10);
	const [data, setData] = useState<{ items: ScreenImportRecord[]; total: number }>({ items: [], total: 0 });
	const [loading, setLoading] = useState(false);
	const [error, setError] = useState<string | null>(null);
	const dirtyRef = useRef(hasUnsavedChanges);
	dirtyRef.current = hasUnsavedChanges;

	const load = useCallback(async () => {
		setLoading(true);
		setError(null);
		try {
			setData(await api.listScreenImports(screenId, page - 1, size));
		} catch (err) {
			setError(err instanceof Error && err.message ? err.message : "读取导入记录失败");
		} finally {
			setLoading(false);
		}
	}, [api, page, screenId, size]);

	useEffect(() => {
		void load();
	}, [load]);

	const revert = (record: ScreenImportRecord) =>
		confirm({
			title: "撤回导入",
			content: `撤回后草稿回到导入 ${record.revision || record.fileName} 之前的内容，已发布的版本不受影响。确定撤回？`,
			okText: "撤回",
			onOk: async () => {
				try {
					const result = await api.revertScreenImport(screenId, record.id);
					onLoadScreen(result.screen);
					const classification = describeImportClassification(result.import.revertClassification);
					const text = `已撤回到导入前的草稿。${classification.text}`;
					if (classification.blocked) toast.warning(text);
					else toast.success(text);
					await load();
				} catch (err) {
					const refused = revertErrorOf(err);
					toast.error(refused.message);
					if (refused.refresh) await load();
				}
			},
		});

	const requestRevert = (record: ScreenImportRecord) => {
		if (!dirtyRef.current) {
			revert(record);
			return;
		}
		confirm({
			title: "请先保存当前改动",
			content: "撤回会核对草稿内容，未保存的改动需要先保存。",
			okText: "保存并继续",
			onOk: async () => {
				await onSave();
				await new Promise((resolve) => setTimeout(resolve, 0));
				if (!dirtyRef.current) revert(record);
			},
		});
	};

	const currentId = page === 1 ? data.items.find((item) => !item.revertedAt)?.id : undefined;
	const status = (record: ScreenImportRecord) =>
		[
			record.revertedAt ? "已撤回" : record.id === currentId ? "当前底稿" : "",
			record.packageAvailable || record.revertedAt ? "" : "原始文件已清理",
		]
			.filter(Boolean)
			.join("，") || "-";

	return (
		<div className="flex flex-col gap-2" data-testid="import-records">
			{error && (
				<Alert
					type="error"
					showIcon
					message={error}
					action={
						<Button size="small" onClick={() => void load()}>
							重试
						</Button>
					}
				/>
			)}
			<Table<ScreenImportRecord>
				size="small"
				rowKey="id"
				loading={loading}
				dataSource={data.items}
				scroll={{ x: 760 }}
				locale={{ emptyText: "这张大屏没有导入记录（在本功能上线前导入的大屏没有记录）" }}
				pagination={{
					current: page,
					pageSize: size,
					total: data.total,
					showSizeChanger: true,
					size: "small",
					onChange: (nextPage, nextSize) => {
						// Changing the page size starts again from page 1 (B4).
						if (nextSize !== size) {
							setSize(nextSize);
							setPage(1);
						} else {
							setPage(nextPage);
						}
					},
				}}
				columns={[
					{ title: "时间", dataIndex: "importedAt", width: 150, render: (value: string) => formatTime(value) },
					{
						title: "文件",
						dataIndex: "fileName",
						width: 180,
						render: (_: string, record) => <span title={record.fileName}>{record.revision || record.fileName}</span>,
					},
					{
						title: "方式",
						dataIndex: "baseSource",
						width: 80,
						render: (value: ScreenImportRecord["baseSource"]) => BASE_SOURCE_LABELS[value],
					},
					{ title: "计数", key: "counts", width: 160, render: (_: unknown, record) => countsCell(record) },
					{
						title: "实际密级",
						key: "classification",
						width: 110,
						render: (_: unknown, record) => classificationCell(record),
					},
					{
						title: "操作人",
						key: "importedBy",
						width: 90,
						render: (_: unknown, record) => record.importedBy?.name ?? "-",
					},
					{ title: "状态", key: "status", width: 120, render: (_: unknown, record) => status(record) },
					{
						title: "操作",
						key: "actions",
						width: 70,
						fixed: "right",
						render: (_: unknown, record) =>
							canRevert && record.revertible ? (
								<Button size="small" danger data-revert-id={record.id} onClick={() => requestRevert(record)}>
									撤回
								</Button>
							) : null,
					},
				]}
			/>
		</div>
	);
}
