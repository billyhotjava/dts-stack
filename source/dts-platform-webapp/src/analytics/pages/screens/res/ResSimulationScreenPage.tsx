import { Alert, Button, ConfigProvider, Drawer, Empty, Input, Select, Spin, theme } from "antd";
import EChartsReact from "echarts-for-react";
import { type ComponentProps, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router";
import dataSourcesService, { type DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { ResAnalysisPanel } from "@/pages/foundation/access/ResAnalysisPanel";
import { ResProjectPicker } from "@/pages/foundation/access/ResCaseSelector";
import { resTargets } from "@/pages/foundation/access/ResLandingPanel";
import { ResSourceLookup } from "@/pages/foundation/access/ResSourceLookup";
import type { BoundProject } from "@/pages/foundation/access/resCases";
import { type ResCatalogItem, resCatalog } from "@/pages/foundation/access/resCatalog";
import { qualityError } from "@/pages/foundation/access/resQuality";
import { type ResSeriesRequest, type ResSeriesResult, resSeries } from "@/pages/foundation/access/resSeries";
import { useUserRoles } from "@/store/userStore";
import { canBrowseResScreen } from "./resScreenAccess";
import { CASE_COLORS, LOAD_CHANNELS, RESPONSE_CHANNELS, responseOption, scatterOption } from "./resScreenCharts";
import "./ResSimulationScreenPage.css";

type Interval = Pick<ResSeriesRequest, "timeFrom" | "timeTo">;
const format = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 3 });
const decimal = /^[+-]?\d+(?:\.\d+)?$/;

export default function ResSimulationScreenPage() {
	const roles = useUserRoles();
	if (!canBrowseResScreen(roles)) return <Alert type="warning" message="当前角色无法访问风电设计仿真分析。" />;
	return <ResSimulationWorkspace />;
}

function ResSimulationWorkspace() {
	const [targets, setTargets] = useState<DataSourceSelectionItem[]>();
	const [project, setProject] = useState<BoundProject>();
	const [version, setVersion] = useState(0);
	const [error, setError] = useState("");

	useEffect(() => {
		let active = true;
		dataSourcesService.selections({ capability: "DBT_TARGET" }).then(
			(data) => {
				if (active) setTargets(resTargets(data.items));
			},
			(reason) => {
				if (active) setError(qualityError(reason, "无法读取模型目标库，请重试。"));
			},
		);
		return () => {
			active = false;
		};
	}, [version]);

	return (
		<ConfigProvider
			theme={{
				algorithm: theme.darkAlgorithm,
				token: {
					colorBgContainer: "#101d2b",
					colorBgElevated: "#172837",
					colorText: "#edf5fc",
					colorTextSecondary: "#adc0d5",
					colorBorder: "#42566d",
					colorLink: "#82dbe8",
				},
			}}
		>
			<main className="res-screen">
				<header className="res-screen-header">
					<div>
						<Link to="/bi/screens">返回数据大屏</Link>
						<h1>风电设计仿真分析</h1>
					</div>
					<div className="res-screen-actions">
						{targets && targets.length > 0 && (
							<ResProjectPicker
								targets={targets}
								value={project}
								disabled={false}
								purpose="read"
								onChange={setProject}
							/>
						)}
						{document.fullscreenEnabled && (
							<Button
								onClick={async () => {
									try {
										if (document.fullscreenElement) await document.exitFullscreen();
										else await document.body.requestFullscreen();
									} catch {
										setError("当前浏览器无法切换全屏。");
									}
								}}
							>
								切换全屏
							</Button>
						)}
					</div>
				</header>
				{error && (
					<Alert
						type="error"
						message={error}
						action={
							<Button
								size="small"
								onClick={() => {
									setError("");
									setVersion((value) => value + 1);
								}}
							>
								重试
							</Button>
						}
					/>
				)}
				{!targets && !error && <Spin />}
				{targets?.length === 0 && <Empty description="暂无可访问的 PostgreSQL 目标库" />}
				{project && <ProjectScreen key={project.projectId} project={project} />}
			</main>
		</ConfigProvider>
	);
}

function ProjectScreen({ project }: { project: BoundProject }) {
	const [catalog, setCatalog] = useState<ResCatalogItem[]>();
	const [error, setError] = useState("");
	const [epoch, setEpoch] = useState(0);

	useEffect(() => {
		let active = true;
		resCatalog.list(project.sourceId, project.table).then(
			(items) => {
				if (active) setCatalog(items);
			},
			(reason) => {
				if (active) setError(qualityError(reason, "无法读取有效算例，请重试。"));
			},
		);
		return () => {
			active = false;
		};
	}, [project.sourceId, project.table, epoch]);

	const refresh = () => {
		setCatalog(undefined);
		setError("");
		setEpoch((value) => value + 1);
	};
	if (error) return <Alert type="error" message={error} action={<Button onClick={refresh}>刷新算例</Button>} />;
	if (!catalog) return <Spin />;
	if (!catalog.length) return <Empty description="当前模型暂无可查看的有效算例" />;
	return <SimulationOverview project={project} catalog={catalog} refresh={refresh} />;
}

function SimulationOverview({
	project,
	catalog,
	refresh,
}: {
	project: BoundProject;
	catalog: ResCatalogItem[];
	refresh: () => void;
}) {
	const [condition, setCondition] = useState("");
	const [loadCode, setLoadCode] = useState(LOAD_CHANNELS[0].code);
	const [primary, setPrimary] = useState("");
	const [comparison, setComparison] = useState("");
	const [interval, setInterval] = useState<Interval>();
	const [detail, setDetail] = useState<ResSeriesRequest>();
	const load = LOAD_CHANNELS.find((channel) => channel.code === loadCode) ?? LOAD_CHANNELS[0];
	const cases = useMemo(
		() => catalog.filter((item) => !condition || item.condition === condition),
		[catalog, condition],
	);
	const first = cases.find((item) => item.revisionId === primary) ?? cases[0];
	const second = cases.find((item) => item.revisionId === comparison && item !== first);
	const selected = useMemo(() => (second ? [first, second] : [first]), [first, second]);
	const timeFrom =
		interval?.timeFrom ?? selected.reduce((a, b) => (Number(a.startTime) <= Number(b.startTime) ? a : b)).startTime;
	const timeTo =
		interval?.timeTo ?? selected.reduce((a, b) => (Number(a.endTime) >= Number(b.endTime) ? a : b)).endTime;
	const channels = useMemo(() => [...RESPONSE_CHANNELS, load], [load]);
	const request = useMemo<ResSeriesRequest>(
		() => ({
			targetDataSourceId: project.sourceId,
			targetTable: project.table,
			revisionIds: selected.map((item) => item.revisionId),
			taskIds: selected.map((item) => item.taskId),
			variables: channels.map((channel) => channel.code),
			timeFrom,
			timeTo,
		}),
		[project.sourceId, project.table, selected, channels, timeFrom, timeTo],
	);
	const conditions = [...new Set(catalog.map((item) => item.condition).filter(Boolean))];
	const options = cases.map((item) => ({ value: item.revisionId, label: item.caseKey }));
	const ranked = cases
		.flatMap((item) => {
			const peak = item.summary?.channels[load.code]?.absolutePeak;
			return peak == null ? [] : [{ item, peak }];
		})
		.sort((a, b) => b.peak - a.peak);
	const displayedRanks = ranked.filter(({ item }, i) => i < 5 || selected.includes(item));
	const missing = cases.filter((item) => !item.summary).length;
	const durations = cases.map((item) => Number(item.endTime) - Number(item.startTime));
	const shortest = Math.min(...durations);
	const longest = Math.max(...durations);
	const zeroCount = cases.reduce((sum, item) => sum + (item.summary?.allZeroChannels ?? 0), 0);

	return (
		<>
			<div className="res-screen-actions">
				<Select
					aria-label="已确认工况"
					value={condition}
					onChange={(value) => {
						setCondition(value);
						setInterval(undefined);
					}}
					options={[{ value: "", label: "全部工况" }, ...conditions.map((value) => ({ value, label: value }))]}
				/>
				<Button onClick={refresh}>刷新算例</Button>
			</div>
			{missing > 0 && (
				<Alert showIcon type="info" message={`${missing} 个算例的全段统计待生成，仍可选择并查看时序。`} />
			)}
			<div className="res-screen-metrics">
				<ScreenMetric label="有效算例数" value={format.format(cases.length)} />
				<ScreenMetric label="时刻数" value={format.format(cases.reduce((sum, item) => sum + item.rows, 0))} />
				<ScreenMetric
					label="算例时长"
					value={`${format.format(shortest)}${shortest === longest ? "" : `–${format.format(longest)}`} s`}
				/>
				<ScreenMetric
					label={missing ? "已统计的全零通道提示" : "全零通道提示"}
					value={missing === cases.length ? "—" : format.format(zeroCount)}
				/>
			</div>
			<div className="res-screen-grid">
				<section className="res-screen-panel">
					<h2>平均风速与平均功率</h2>
					<p>全时段 · 每个点代表一个算例</p>
					{cases.some((item) => item.summary?.channels.Wind1VelX && item.summary.channels.GenPwr) ? (
						<ResScreenChart
							option={scatterOption(cases, selected)}
							style={{ height: 345 }}
							onEvents={{
								click: ({ data }: { data?: { revisionId?: string } }) => {
									if (data?.revisionId) setPrimary(data.revisionId);
								},
							}}
						/>
					) : (
						<Empty description="暂无全段风速与功率统计" />
					)}
				</section>
				<section className="res-screen-panel">
					<h2>同窗响应</h2>
					<div className="res-screen-actions res-screen-case-picker">
						<label style={{ color: CASE_COLORS[0] }}>
							算例 A{" "}
							<Select
								aria-label="算例 A"
								showSearch
								optionFilterProp="label"
								value={first.revisionId}
								options={options}
								onChange={setPrimary}
							/>
						</label>
						<label style={{ color: CASE_COLORS[1] }}>
							算例 B{" "}
							<Select
								aria-label="算例 B"
								showSearch
								optionFilterProp="label"
								allowClear
								placeholder="选择对比算例"
								value={second?.revisionId}
								options={options.filter((item) => item.value !== first.revisionId)}
								onChange={(value) => setComparison(value ?? "")}
							/>
						</label>
					</div>
					<IntervalForm
						key={`${timeFrom}/${timeTo}`}
						interval={request}
						onApply={setInterval}
						onReset={() => setInterval(undefined)}
					/>
					<WindowResponse
						key={JSON.stringify(request)}
						request={request}
						selected={selected}
						channels={channels}
						loadCode={load.code}
						onDetail={() => setDetail(request)}
					/>
				</section>
				<section className="res-screen-panel res-screen-load">
					<h2>部件载荷峰值</h2>
					<div className="res-screen-actions">
						<Select
							aria-label="部件载荷通道"
							value={loadCode}
							onChange={setLoadCode}
							options={LOAD_CHANNELS.map(({ code, label }) => ({ value: code, label }))}
						/>
					</div>
					<p>全时段绝对峰值 · {load.unit}</p>
					{displayedRanks.length ? (
						<ol className="res-screen-ranking">
							{displayedRanks.map(({ item, peak }) => {
								const color = CASE_COLORS[selected.indexOf(item)] ?? "#86a6c2";
								return (
									<li key={item.revisionId}>
										<button
											type="button"
											title={item.caseKey}
											aria-pressed={item === first}
											onClick={() => setPrimary(item.revisionId)}
										>
											<span>
												<span className="res-screen-case-label">{item.caseKey}</span>
												<strong>{format.format(peak)}</strong>
											</span>
											<span className="res-screen-track">
												<span
													style={{
														width: ranked[0].peak > 0 ? `${(100 * peak) / ranked[0].peak}%` : "0%",
														background: color,
													}}
												/>
											</span>
										</button>
									</li>
								);
							})}
						</ol>
					) : (
						<Empty description="暂无该通道的全段统计" />
					)}
				</section>
			</div>
			<Drawer
				title="算例分析 · 区间明细与来源"
				open={Boolean(detail)}
				width="min(1100px, 100vw)"
				onClose={() => setDetail(undefined)}
			>
				{detail && (
					<ResAnalysisPanel
						task={{
							sourceConfig: {
								_fileLanding: { targetDataSourceId: project.sourceId, targetTable: project.table },
								_resCase: { projectName: project.name },
							},
						}}
						initialSelection={detail}
					/>
				)}
			</Drawer>
		</>
	);
}

function ResScreenChart(props: ComponentProps<typeof EChartsReact>) {
	const host = useRef<HTMLDivElement>(null);
	const chart = useRef<EChartsReact>(null);
	useEffect(() => {
		const element = host.current;
		if (!element) return;
		const observer = new ResizeObserver(() => {
			if (element.clientWidth) chart.current?.getEchartsInstance()?.resize({ width: element.clientWidth });
		});
		observer.observe(element);
		return () => observer.disconnect();
	}, []);

	return (
		<div className="res-screen-chart" ref={host}>
			<EChartsReact
				{...props}
				ref={chart}
				autoResize={false}
				onChartReady={(instance) => {
					const width = host.current?.clientWidth;
					if (width) instance.resize({ width });
				}}
			/>
		</div>
	);
}

function ScreenMetric({ label, value }: { label: string; value: string }) {
	return (
		<div className="res-screen-metric">
			<span>{label}</span>
			<strong>{value}</strong>
		</div>
	);
}

function IntervalForm({
	interval,
	onApply,
	onReset,
}: {
	interval: Interval;
	onApply: (interval: Interval) => void;
	onReset: () => void;
}) {
	const [from, setFrom] = useState(interval.timeFrom);
	const [to, setTo] = useState(interval.timeTo);
	const valid =
		decimal.test(from) &&
		decimal.test(to) &&
		Number.isFinite(Number(from)) &&
		Number.isFinite(Number(to)) &&
		from.length <= 512 &&
		to.length <= 512 &&
		Number(from) <= Number(to);
	return (
		<form
			className="res-screen-actions res-screen-time-window"
			onSubmit={(event) => {
				event.preventDefault();
				if (valid) onApply({ timeFrom: from, timeTo: to });
			}}
		>
			<span>相对秒</span>
			<Input
				aria-label="开始秒"
				value={from}
				status={!valid ? "error" : undefined}
				onChange={(event) => setFrom(event.target.value)}
			/>
			<span>至</span>
			<Input
				aria-label="结束秒"
				value={to}
				status={!valid ? "error" : undefined}
				onChange={(event) => setTo(event.target.value)}
			/>
			<Button htmlType="submit" size="small" disabled={!valid}>
				应用区间
			</Button>
			<Button
				size="small"
				onClick={() => {
					onReset();
					setFrom(interval.timeFrom);
					setTo(interval.timeTo);
				}}
			>
				全时段
			</Button>
		</form>
	);
}

function WindowResponse({
	request,
	selected,
	channels,
	loadCode,
	onDetail,
}: {
	request: ResSeriesRequest;
	selected: ResCatalogItem[];
	channels: typeof RESPONSE_CHANNELS;
	loadCode: string;
	onDetail: () => void;
}) {
	const [result, setResult] = useState<ResSeriesResult>();
	const [error, setError] = useState("");
	const [retry, setRetry] = useState(0);
	useEffect(() => {
		let active = true;
		resSeries.query(request).then(
			(value) => {
				if (active) setResult(value);
			},
			(reason) => {
				if (active) setError(qualityError(reason, "无法查询所选时段，请重试。"));
			},
		);
		return () => {
			active = false;
		};
	}, [request, retry]);

	if (error)
		return (
			<Alert
				type="error"
				message={error}
				action={
					<Button
						size="small"
						onClick={() => {
							setError("");
							setRetry((value) => value + 1);
						}}
					>
						重试
					</Button>
				}
			/>
		);
	if (!result) return <Spin />;
	if (!result.series.some((trace) => trace.totalPoints > 0)) return <Empty description="所选时间区间暂无数据" />;
	return (
		<>
			<ResScreenChart
				option={responseOption(result, selected, channels, request.timeFrom, request.timeTo)}
				notMerge
				style={{ height: 106 * channels.length + 26 }}
			/>
			<p>按 Ctrl 并滚动可缩放曲线。区间峰值按完整原始点计算。</p>
			{selected.map((item, index) => {
				const stat = result.stats.find((value) => value.revisionId === item.revisionId && value.variable === loadCode);
				return (
					<div className="res-screen-peak" key={item.revisionId}>
						<strong style={{ color: CASE_COLORS[index] }}>
							{item.caseKey} · 修订 {item.version}
						</strong>
						{stat?.peak ? (
							<>
								<span>
									{format.format(stat.peak.value)} {stat.unit} · {stat.peak.timeS} s
								</span>
								<ResSourceLookup
									taskId={item.taskId}
									revisionId={item.revisionId}
									sourceLine={stat.peak.sourceLine}
									variable={loadCode}
								/>
							</>
						) : (
							<span>所选区间暂无该通道数据</span>
						)}
					</div>
				);
			})}
			<Button onClick={onDetail}>查看区间明细与导出</Button>
		</>
	);
}
