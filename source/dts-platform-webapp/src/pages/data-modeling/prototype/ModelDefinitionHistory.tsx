import { useCallback, useEffect, useRef, useState } from "react";
import {
	getModelRevisionHistory,
	type ModelRevisionHistoryPage,
	type ModelRevisionSummary,
} from "@/api/modelRevisionHistoryApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { statusLabel } from "@/utils/customerDisplayLabels";
import { ModelDefinitionComparison } from "./ModelDefinitionComparison";
import { ModelDefinitionRestorePanel } from "./ModelDefinitionRestorePanel";
import { ModelDefinitionRestoreSource } from "./ModelDefinitionRestoreSource";
import { Button, RequestState } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

/** Saved definitions remain readable even when no implementation or lifecycle event exists. */
export function ModelDefinitionHistory({
	modelId,
	onOpenRevision,
	canRestore = false,
	restoreBlockedReason,
	onOpenCurrent,
}: {
	modelId: string;
	canRestore?: boolean;
	restoreBlockedReason?: string;
	onOpenCurrent?: () => void;
	onOpenRevision?: (revision: number) => void;
}) {
	const [source, setSource] = useState<ModelRevisionSummary | null>(null);
	const [restoring, setRestoring] = useState(false);
	const [page, setPage] = useState<ModelRevisionHistoryPage | null>(null);
	const [busy, setBusy] = useState(true);
	const [failure, setFailure] = useState<ReturnType<typeof normalizeModelingRequestFailure> | null>(null);
	const epoch = useRef(0);
	const requestedCursor = useRef<number | null>(null);
	const load = useCallback(
		async (before: number | null) => {
			const request = ++epoch.current;
			requestedCursor.current = before;
			setBusy(true);
			setFailure(null);
			try {
				const result = await getModelRevisionHistory(modelId, before);
				if (request === epoch.current) setPage(result);
			} catch (error) {
				if (request === epoch.current) {
					setFailure(normalizeModelingRequestFailure(error, "设计版本读取失败，请重试。"));
					const status = Number((error as { response?: { status?: number } })?.response?.status || 0);
					if ([401, 403, 404].includes(status)) {
						setPage(null);
						setSource(null);
					}
				}
			} finally {
				if (request === epoch.current) setBusy(false);
			}
		},
		[modelId],
	);

	useEffect(() => {
		setPage(null);
		setSource(null);
		setRestoring(false);
		void load(null);
		return () => {
			epoch.current++;
		};
	}, [load]);

	const columns: CompactColumns<ModelRevisionSummary> = [
		{
			title: "设计版本",
			key: "revision",
			render: (_, row) =>
				onOpenRevision ? (
					<Button type="link" onClick={() => onOpenRevision(row.revision)}>
						r{row.revision} · 查看设计
					</Button>
				) : (
					`r${row.revision}`
				),
		},
		{
			title: "设计状态",
			key: "status",
			render: (_, row) =>
				`${statusLabel(row.status)}${row.revision === page?.currentRevision && !busy && !failure ? " · 当前版本" : ""}`,
		},
		{
			title: "内容校验值",
			key: "checksum",
			render: (_, row) => <span title={row.checksum}>{row.checksum.slice(0, 12)}</span>,
		},
		{
			title: "保存时间",
			dataIndex: "savedAt",
			render: (value: string) => new Date(value).toLocaleString("zh-CN", { hour12: false }),
		},
		{
			title: "操作",
			key: "actions",
			render: (_, row) => (
				<>
					<Button disabled={!canRestore || busy || Boolean(failure) || restoring} onClick={() => setSource(row)}>
						基于此版创建草稿
					</Button>
					<ModelDefinitionRestoreSource
						key={`${modelId}:${row.revision}`}
						modelId={modelId}
						revision={row.revision}
						onOpenRevision={onOpenRevision}
					/>
				</>
			),
		},
	];
	return (
		<section aria-label="已保存的设计版本">
			<h3>已保存的设计版本</h3>
			<p>查看设计不会部署表结构或运行数据。</p>
			{busy ? <RequestState kind="loading" title="正在读取设计版本" /> : null}
			{failure ? (
				<RequestState
					kind={failure.kind === "permission" ? "permission" : "error"}
					title="设计版本读取失败"
					description={failure.message}
					onRetry={failure.kind === "request" ? () => void load(requestedCursor.current) : undefined}
				/>
			) : null}
			{source ? (
				<ModelDefinitionRestorePanel
					key={`${modelId}:${source.revision}:${source.checksum}`}
					modelId={modelId}
					source={source}
					blockedReason={
						!canRestore ? "当前仅可查看历史设计；请从可维护的当前设计打开版本记录。" : restoreBlockedReason
					}
					onCreated={() => void load(null)}
					onBack={() => setSource(null)}
					onSendingChange={setRestoring}
					onOpenRevision={onOpenRevision}
					onOpenCurrent={onOpenCurrent}
				/>
			) : null}
			{page ? (
				<>
					{!page.content.length ? <RequestState kind="empty" title="本页暂无可显示的设计版本" /> : null}
					<CompactTable<ModelRevisionSummary>
						columns={columns}
						dataSource={page.content}
						pagination={false}
						rowKey="revision"
					/>
					<div>
						<Button disabled={busy || restoring} onClick={() => void load(null)}>
							返回最新版本
						</Button>
						{page.nextBeforeRevision != null ? (
							<Button disabled={busy || restoring} onClick={() => void load(page.nextBeforeRevision)}>
								查看更早版本
							</Button>
						) : null}
					</div>
					<ModelDefinitionComparison
						key={modelId}
						modelId={modelId}
						initialFromRevision={page.content[1]?.revision ?? page.content[0]?.revision ?? page.currentRevision}
						initialToRevision={page.content[0]?.revision ?? page.currentRevision}
					/>
				</>
			) : null}
		</section>
	);
}
