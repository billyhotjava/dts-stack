import { Alert, Button, Card, Popconfirm, Space, Table, Tag, Typography } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import { type ResBatchItem, resBatchApi, resStates } from "./resBatchApi";

function explain(row: ResBatchItem) {
	if (row.state === "ISOLATED") return "行数、时间或来源不一致，已停止重写，请人工核对";
	if (row.state === "VERIFYING") return "先核对目标数据，禁止重复提交";
	if (row.state === "FAILED")
		return row.reason === "RES_NO_ROWS"
			? "已核对目标无数据"
			: row.reason === "RES_WRITE_FAILED"
				? "写入失败，事务未提交"
				: "执行未完成，详见原任务";
	if (row.state === "ACCEPTED") return "请核对存储审批，再继续原任务";
	if (row.state === "DRAFT") return "请核对准入信息";
	return "";
}

export function ResBatchProgress({ batchId, onRows }: { batchId: string; onRows?: (rows: ResBatchItem[]) => void }) {
	const [rows, setRows] = useState<ResBatchItem[]>([]);
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const [notice, setNotice] = useState("");
	const inFlight = useRef(false);
	const mounted = useRef(true);
	const refresh = useCallback(async () => {
		setBusy(true);
		setError("");
		let items: ResBatchItem[];
		try {
			items = await resBatchApi.read(batchId);
		} catch {
			setRows([]);
			setError("批次状态暂不可查，请保留批次编号并刷新。请勿重复提交。");
			return;
		} finally {
			setBusy(false);
		}
		if (mounted.current) {
			setRows(items);
			onRows?.(items);
		}
	}, [batchId, onRows]);
	useEffect(() => {
		mounted.current = true;
		void refresh();
		return () => {
			mounted.current = false;
		};
	}, [refresh]);

	async function act(items: ResBatchItem[], action: "retry" | "resume" | "reconcile") {
		if (inFlight.current || busy) return;
		inFlight.current = true;
		setBusy(true);
		setNotice("");
		const blocked: number[] = [];
		try {
			for (const item of items) {
				if (!mounted.current) break;
				try {
					if (action === "retry") await resBatchApi.retry(item);
					else if (action === "resume") await resBatchApi.resume(item);
					else if (item.executionId) {
						const result = await resBatchApi.reconcile(item.taskId, item.executionId);
						if (result.state === "VERIFYING") setNotice("执行尚未结束或结果暂不明确，请稍后刷新批次。");
					}
				} catch {
					blocked.push(item.taskId);
				}
			}
			if (mounted.current) {
				if (blocked.length)
					setNotice(`任务 ${blocked.map((id) => `#${id}`).join("、")} 的操作未确认，请查看原任务的审批和执行记录。`);
				await refresh();
			}
		} finally {
			inFlight.current = false;
			setBusy(false);
		}
	}
	const failed = rows.filter((row) => row.state === "FAILED" && row.executionId);
	const counts = new Map<ResBatchItem["state"], number>();
	for (const row of rows) counts.set(row.state, (counts.get(row.state) ?? 0) + 1);
	const summary = (
		["VERIFIED", "FAILED", "QUEUED", "RUNNING", "VERIFYING", "ISOLATED", "DRAFT", "ACCEPTED", "CANCELLED"] as const
	)
		.filter((state) => counts.has(state))
		.map((state) => `${resStates[state]} ${counts.get(state)} 份`)
		.join(" · ");
	return (
		<Card
			size="small"
			title="批次入库进度"
			extra={
				<Button loading={busy} onClick={() => void refresh()}>
					刷新批次
				</Button>
			}
		>
			<div style={{ display: "grid", gap: 12, gridTemplateColumns: "minmax(0,1fr)" }}>
				<Typography.Text style={{ overflowWrap: "anywhere" }} type="secondary" copyable={{ text: batchId }}>
					批次编号　{batchId}
				</Typography.Text>
				{error && <Alert showIcon type="error" message={error} />}
				{notice && <Alert showIcon type="warning" message={notice} />}
				{!error && rows.length > 0 && (
					<Space wrap>
						<Typography.Text aria-live="polite">
							已登记 {rows.length} 份 · {summary}
						</Typography.Text>
						{failed.length > 1 && (
							<Popconfirm
								title={`仅重试这 ${failed.length} 个失败任务？`}
								okText="确认重试"
								cancelText="取消"
								onConfirm={() => act(failed, "retry")}
							>
								<Button disabled={busy}>重试全部失败项（{failed.length}）</Button>
							</Popconfirm>
						)}
					</Space>
				)}
				{!error && (
					<Table<ResBatchItem>
						rowKey="taskId"
						dataSource={rows}
						size="small"
						pagination={false}
						scroll={{ x: 850, y: 330 }}
						locale={{ emptyText: busy ? "正在查询批次" : "暂无可见的已登记任务" }}
						columns={[
							{
								title: "文件 / 算例",
								render: (_, row) => (
									<div style={{ overflowWrap: "anywhere" }}>
										{row.fileName}
										<br />
										<Typography.Text type="secondary">{row.caseKey}</Typography.Text>
									</div>
								),
							},
							{
								title: "任务 / 执行",
								width: 135,
								render: (_, row) => (
									<>
										<a href={`/foundation/data-sources/access/${row.taskId}`} target="_blank" rel="noreferrer">
											#{row.taskId}
										</a>
										{row.executionId ? ` / #${row.executionId}` : ""}
									</>
								),
							},
							{
								title: "入库状态",
								width: 110,
								render: (_, row) => (
									<Tag
										color={
											row.state === "VERIFIED"
												? "success"
												: row.state === "FAILED" || row.state === "ISOLATED"
													? "error"
													: "default"
										}
									>
										{resStates[row.state]}
									</Tag>
								),
							},
							{ title: "核验行数", width: 94, render: (_, row) => (row.state === "VERIFIED" ? row.rows : "—") },
							{ title: "说明", width: 190, render: (_, row) => explain(row) },
							{
								title: "操作",
								width: 140,
								render: (_, row) => {
									if (row.state === "VERIFYING" || row.state === "RUNNING" || row.state === "ISOLATED")
										return (
											<Button
												size="small"
												disabled={busy || !row.executionId}
												onClick={() => void act([row], "reconcile")}
											>
												核对实写
											</Button>
										);
									const retry = row.state === "FAILED" && row.executionId;
									if (!retry && row.state !== "ACCEPTED" && row.state !== "DRAFT") return null;
									return (
										<Space direction="vertical" size={2}>
											{retry && row.reason && (
												<Button type="link" size="small" disabled={busy} onClick={() => void act([row], "reconcile")}>
													核对实写
												</Button>
											)}
											<Popconfirm
												title={retry ? "只重试此失败文件？" : "按原确认信息继续准入和执行？"}
												okText="确认"
												cancelText="取消"
												onConfirm={() => act([row], retry ? "retry" : "resume")}
											>
												<Button size="small" disabled={busy}>
													{retry ? "重试此项" : "继续原任务"}
												</Button>
											</Popconfirm>
										</Space>
									);
								},
							},
						]}
					/>
				)}
			</div>
		</Card>
	);
}
