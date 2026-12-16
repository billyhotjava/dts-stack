import { Alert, Button, Empty, Input, Select, Space, Spin, Table, Typography } from "antd";
import { useCallback, useEffect, useRef, useState } from "react";
import type { IngestionTaskDTO } from "@/api/ingestion";
import { type ResPoint, ResSeriesCharts } from "./ResSeriesCharts";
import { ResSourceLookup } from "./ResSourceLookup";
import { type ResCatalogItem, resCatalog } from "./resCatalog";
import {
	type ResChannel,
	type ResCursor,
	type ResDetail,
	type ResPage,
	type ResSeriesRequest,
	type ResSeriesResult,
	type ResStats,
	resSeries,
} from "./resSeries";

type ResAnalysisSelection = Pick<ResSeriesRequest, "revisionIds" | "variables" | "timeFrom" | "timeTo">;
type Scope = {
	targetDataSourceId: string;
	targetTable: string;
	caseId?: string;
	projectName?: string;
	initialSelection?: ResAnalysisSelection;
};
const defaultVariables = ["Wind1VelX", "RtSpeed", "GenPwr"];
const decimal = /^[+-]?\d+(?:\.\d+)?$/;
const denied = (error: unknown) => (error as { response?: { status?: number } })?.response?.status === 403;
const metric = (value: number | null) => (value == null ? "—" : value.toFixed(6));
const options = (values: string[]) => [...new Set(values.filter(Boolean))].map((value) => ({ value, label: value }));

export function ResAnalysisPanel({
	task,
	initialSelection,
}: {
	task: Pick<IngestionTaskDTO, "sourceConfig">;
	initialSelection?: ResAnalysisSelection;
}) {
	const [epoch, setEpoch] = useState(0);
	const { _fileLanding: target, _resCase: spec } = task.sourceConfig;
	if (!target?.targetDataSourceId || !target.targetTable)
		return <Alert type="warning" message="请选择已授权的 RES 模型。" />;
	const scope: Scope = {
		targetDataSourceId: target.targetDataSourceId,
		targetTable: target.targetTable,
		caseId: spec?.caseId,
		projectName: spec?.projectName,
		initialSelection,
	};
	return <ResAnalysisQuery key={JSON.stringify([epoch, scope])} {...scope} onReload={() => setEpoch(epoch + 1)} />;
}

function ResAnalysisQuery({
	targetDataSourceId,
	targetTable,
	caseId,
	projectName,
	initialSelection,
	onReload,
}: Scope & { onReload: () => void }) {
	const [catalog, setCatalog] = useState<ResCatalogItem[]>();
	const [channels, setChannels] = useState<ResChannel[]>([]);
	const [selected, setSelected] = useState<string[]>([]);
	const [variables, setVariables] = useState(defaultVariables);
	const [condition, setCondition] = useState<string>();
	const [component, setComponent] = useState<string>();
	const [discipline, setDiscipline] = useState<string>();
	const [from, setFrom] = useState("");
	const [to, setTo] = useState("");
	const [error, setError] = useState("");
	const onDenied = useCallback(() => setError("无权执行本次操作或所选修订已失效，请刷新算例并核对授权。"), []);

	useEffect(() => {
		let active = true;
		async function load() {
			const items = await resCatalog.list(targetDataSourceId, targetTable);
			if (!active) return;
			if (!items.length) {
				setCatalog([]);
				return;
			}
			const item = items.find((c) => c.caseId === caseId) ?? items[0];
			const revisionIds = initialSelection?.revisionIds ?? [item.revisionId];
			if (revisionIds.some((id) => !items.some((c) => c.revisionId === id))) {
				setError("所选修订已失效或无权访问，请返回大屏刷新算例。");
				return;
			}
			const channels = await resSeries.channels({
				targetDataSourceId,
				targetTable,
				taskIds: [item.taskId],
				revisionIds: [item.revisionId],
				variables: defaultVariables,
				timeFrom: item.startTime,
				timeTo: item.endTime,
			});
			if (!active) return;
			setCatalog(items);
			setChannels(channels);
			setSelected(revisionIds);
			setVariables(initialSelection?.variables ?? defaultVariables);
			setFrom(initialSelection?.timeFrom ?? item.startTime);
			setTo(initialSelection?.timeTo ?? item.endTime);
		}
		load().catch((reason) => {
			if (active) setError(denied(reason) ? "无权查看模型算例，请核对授权。" : "无法读取有效算例或变量字典，请重试。");
		});
		return () => {
			active = false;
		};
	}, [targetDataSourceId, targetTable, caseId, initialSelection]);

	const retry = (
		<Button size="small" onClick={onReload}>
			刷新算例
		</Button>
	);
	if (error) return <Alert type="error" message={error} action={retry} />;
	if (!catalog) return <Spin />;
	if (!catalog.length) return <Alert type="info" message="当前模型暂无可查看的有效算例。" action={retry} />;
	if (!channels.length) return <Alert type="warning" message="没有可分析的变量，请核对模板。" action={retry} />;
	const annotations = catalog.flatMap((c) => Object.values(c.annotations ?? {}));
	const matches = (note?: { component: string; discipline: string }) =>
		(!component || note?.component === component) && (!discipline || note?.discipline === discipline);
	const candidates = catalog.filter(
		(item) =>
			(!condition || item.condition === condition) &&
			(!(component || discipline) || Object.values(item.annotations ?? {}).some(matches)),
	);
	const chosen = candidates.filter((item) => selected.includes(item.revisionId));
	const available = channels.filter(
		(v) => !(component || discipline) || chosen.every((c) => matches(c.annotations?.[v.code])),
	);
	const codes = variables.filter((code) => available.some((v) => v.code === code));
	const request: ResSeriesRequest = {
		targetDataSourceId,
		targetTable,
		variables: codes,
		taskIds: chosen.map((c) => c.taskId),
		revisionIds: chosen.map((c) => c.revisionId),
		timeFrom: from,
		timeTo: to,
	};
	const valid = decimal.test(from) && decimal.test(to) && Number(from) <= Number(to);
	const clearCases = () => {
		setSelected([]);
		setVariables([]);
	};
	return (
		<Space direction="vertical" className="w-full" size="middle">
			<Space wrap>
				<Typography.Text strong>
					{projectName || targetTable} · 有效算例 {catalog.length} 个
				</Typography.Text>
				{retry}
			</Space>
			<Space wrap>
				<Select
					allowClear
					showSearch
					style={{ width: 180 }}
					aria-label="工况"
					placeholder="全部工况"
					value={condition}
					options={options(catalog.map((c) => c.condition))}
					onChange={(value) => {
						setCondition(value);
						clearCases();
					}}
				/>
				<Select
					allowClear
					showSearch
					style={{ width: 150 }}
					aria-label="部件"
					placeholder="全部部件"
					value={component}
					options={options(annotations.map((a) => a.component))}
					onChange={(value) => {
						setComponent(value);
						clearCases();
					}}
				/>
				<Select
					allowClear
					showSearch
					style={{ width: 150 }}
					aria-label="专业"
					placeholder="全部专业"
					value={discipline}
					options={options(annotations.map((a) => a.discipline))}
					onChange={(value) => {
						setDiscipline(value);
						clearCases();
					}}
				/>
			</Space>
			<Select
				mode="multiple"
				className="w-full"
				maxCount={10}
				showSearch
				optionFilterProp="label"
				aria-label="选择有效算例"
				placeholder="按算例、工况或文件名检索，可选择 1～10 个算例"
				notFoundContent="没有符合条件的有效算例"
				value={request.revisionIds}
				options={candidates.map((c) => ({
					value: c.revisionId,
					label: [c.caseKey, `V${c.version}`, c.condition, c.fileName].filter(Boolean).join(" · "),
				}))}
				onChange={setSelected}
			/>
			{chosen.length > 0 && (
				<Table<ResCatalogItem>
					size="small"
					rowKey="revisionId"
					pagination={false}
					dataSource={chosen}
					scroll={{ x: 910 }}
					columns={[
						{
							title: "算例 / 工况",
							render: (_, c) => (
								<>
									{c.caseKey} · V{c.version}
									<br />
									{c.condition || "待确认"}
								</>
							),
						},
						{
							title: "文件 / 文件名原始分段",
							render: (_, c) => (
								<>
									{c.fileName}
									<br />
									{c.segments?.join(" ｜ ")}
								</>
							),
						},
						{
							title: "任务 / 模板 / 字典",
							render: (_, c) => (
								<>
									{c.taskId}
									<br />
									{c.templateVersion} · {c.dictionaryVersion}
								</>
							),
						},
						{ title: "相对时间（秒）", render: (_, c) => `${c.startTime} ～ ${c.endTime}` },
						{ title: "总点数", dataIndex: "rows" },
					]}
				/>
			)}
			<Select
				mode="multiple"
				className="w-full"
				maxCount={12}
				disabled={!chosen.length}
				aria-label="分析变量"
				showSearch
				optionFilterProp="label"
				placeholder="按变量、释义、分组或单位搜索，最多 12 项"
				value={codes}
				options={available.map((v) => ({
					value: v.code,
					label: `${v.code} ${v.unit} · ${v.description} · ${v.group}`,
				}))}
				onChange={setVariables}
			/>
			<Space wrap>
				<span>时间闭区间（秒）</span>
				<Input
					aria-label="开始秒"
					style={{ width: 125 }}
					value={from}
					onChange={(event) => setFrom(event.target.value)}
				/>
				<span>至</span>
				<Input aria-label="结束秒" style={{ width: 125 }} value={to} onChange={(event) => setTo(event.target.value)} />
				<Button
					disabled={!chosen.length}
					onClick={() => {
						setFrom(chosen.reduce((a, b) => (Number(a.startTime) < Number(b.startTime) ? a : b)).startTime);
						setTo(chosen.reduce((a, b) => (Number(a.endTime) > Number(b.endTime) ? a : b)).endTime);
					}}
				>
					所选算例全时段
				</Button>
			</Space>
			{!chosen.length ? (
				<Empty description="请选择有效算例" />
			) : !codes.length ? (
				<Empty description={available.length ? "请选择分析变量" : "所选算例没有符合筛选条件的共同变量"} />
			) : !valid ? (
				<Alert type="warning" message="请输入有效的起止秒数，开始时间不能晚于结束时间。" />
			) : (
				<ResSeriesQueryData
					key={JSON.stringify(request)}
					request={request}
					chosen={chosen}
					channels={available}
					onDenied={onDenied}
				/>
			)}
		</Space>
	);
}

function ResSeriesQueryData({
	request,
	chosen,
	channels,
	onDenied,
}: {
	request: ResSeriesRequest;
	chosen: ResCatalogItem[];
	channels: ResChannel[];
	onDenied: () => void;
}) {
	const [result, setResult] = useState<ResSeriesResult>();
	const [page, setPage] = useState<ResPage>();
	const [history, setHistory] = useState<ResCursor[]>([]);
	const [point, setPoint] = useState<ResPoint>();
	const [error, setError] = useState("");
	const [exported, setExported] = useState<number>();
	const [busy, setBusy] = useState<"page" | "export">();
	const [snapshot, setSnapshot] = useState(request);
	const active = useRef(false);
	// The parent keys this view by the complete request. Unmounting invalidates pending downloads and results.
	useEffect(() => {
		active.current = true;
		const timer = window.setTimeout(() => {
			resSeries.query(snapshot).then(
				(data) => {
					if (!active.current) return;
					setResult(data);
					setPage(data);
				},
				(reason) => {
					if (!active.current) return;
					if (denied(reason)) onDenied();
					else setError("查询失败，请核对时间范围与变量后重试。");
				},
			);
		}, 300);
		return () => {
			active.current = false;
			window.clearTimeout(timer);
		};
	}, [snapshot, onDenied]);

	async function loadPage(nextHistory: ResCursor[]) {
		setError("");
		setBusy("page");
		try {
			const data = await resSeries.page(request, nextHistory[nextHistory.length - 1]);
			if (!active.current) return;
			setHistory(nextHistory);
			setPage(data);
			setPoint(undefined);
		} catch (reason) {
			if (!active.current) return;
			if (denied(reason)) onDenied();
			else setError("明细翻页失败，仍显示上次查询的页。");
		} finally {
			setBusy(undefined);
		}
	}

	async function download() {
		setError("");
		setExported(undefined);
		setBusy("export");
		try {
			const file = await resSeries.export(request);
			if (!active.current) return;
			const link = document.createElement("a");
			const href = URL.createObjectURL(new Blob(["\uFEFF", file.csv], { type: "text/csv;charset=utf-8" }));
			link.href = href;
			link.download = file.filename;
			link.click();
			window.setTimeout(() => URL.revokeObjectURL(href), 1000);
			setExported(file.rowCount);
		} catch (reason) {
			if (!active.current) return;
			if (denied(reason)) onDenied();
			else setError("导出失败，请核对所选范围和导出权限。");
		} finally {
			setBusy(undefined);
		}
	}

	if (!result || !page)
		return error ? (
			<Alert
				type="error"
				message={error}
				action={
					<Button
						size="small"
						onClick={() => {
							setError("");
							setSnapshot({ ...request });
						}}
					>
						重新查询
					</Button>
				}
			/>
		) : (
			<Spin />
		);
	if (!result.rows.length) return <Empty description="所选时间范围内没有记录" />;
	const selected = point && chosen.find((item) => item.revisionId === point.revisionId);
	return (
		<Space direction="vertical" className="w-full" size="middle">
			<Space wrap>
				<Typography.Text strong>区间统计 · 按全部原始点计算</Typography.Text>
				<Button type="primary" disabled={!!busy} loading={busy === "export"} onClick={download}>
					导出所选区间 CSV
				</Button>
				{exported && <Typography.Text>已生成 {exported} 行</Typography.Text>}
			</Space>
			{error && <Alert type="error" message={error} />}
			<Table<ResStats>
				size="small"
				dataSource={result.stats}
				rowKey={(s) => s.revisionId + s.variable}
				scroll={{ x: 975 }}
				pagination={result.stats.length > 12 ? { pageSize: 12, showSizeChanger: false } : false}
				columns={[
					{ title: "算例", dataIndex: "caseKey" },
					{ title: "变量 / 单位", render: (_, s) => `${s.variable} ${s.unit}` },
					{ title: "点数", dataIndex: "count" },
					{ title: "零值数", dataIndex: "zeros" },
					...[
						["最小值", "min"],
						["最大值", "max"],
						["均值", "mean"],
						["首值", "first"],
						["末值", "last"],
					].map(([title, dataIndex]) => ({ title, dataIndex, render: metric })),
				]}
			/>
			<ResSeriesCharts result={result} from={request.timeFrom} to={request.timeTo} onPoint={setPoint} />
			{selected && point && (
				<Alert
					type="info"
					message={`${selected.caseKey} · ${point.variable} · 原件第 ${point.sourceLine} 行`}
					action={<ResSourceLookup taskId={selected.taskId} {...point} />}
				/>
			)}
			<Space wrap>
				<Typography.Text strong>区间明细 · 点击数值可回查原件</Typography.Text>
				<Button size="small" disabled={!history.length || !!busy} onClick={() => loadPage(history.slice(0, -1))}>
					上一页
				</Button>
				<span>第 {history.length + 1} 页</span>
				<Button
					size="small"
					disabled={!page.next || !!busy}
					onClick={() => page.next && loadPage([...history, page.next])}
				>
					下一页
				</Button>
			</Space>
			<Table<ResDetail>
				size="small"
				dataSource={page.rows}
				rowKey={(r) => `${r.revisionId}:${r.timeS}`}
				pagination={false}
				loading={busy === "page"}
				scroll={{ x: "max-content", y: 370 }}
				columns={[
					{ title: "算例", render: (_, r) => chosen.find((c) => c.revisionId === r.revisionId)?.caseKey },
					{ title: "时间（秒）", dataIndex: "timeS" },
					{ title: "原始行", dataIndex: "sourceLine" },
					...request.variables.map((variable) => ({
						title: `${variable} ${channels.find((v) => v.code === variable)?.unit}`,
						render: (_: unknown, row: ResDetail) => (
							<Button
								type="link"
								size="small"
								onClick={() => setPoint({ revisionId: row.revisionId, sourceLine: row.sourceLine, variable })}
							>
								{row.values[variable]}
							</Button>
						),
					})),
				]}
			/>
		</Space>
	);
}
