import {
	Alert,
	Button,
	Card,
	Descriptions,
	Input,
	InputNumber,
	Modal,
	Radio,
	Select,
	Space,
	Table,
	Tag,
	Typography,
} from "antd";
import { useEffect, useState } from "react";
import type { IngestionTaskDTO, ResChannel } from "@/api/ingestion";
import { ResSourceLookup } from "./ResSourceLookup";
import {
	type Finding,
	type QualityReport,
	qualityError,
	qualityReport,
	type Review,
	type ReviewRecord,
	type RevisionKey,
	reviewFinding,
} from "./resQuality";

const ruleNames: Record<string, string> = {
	Q01: "文件结构",
	Q02: "变量和单位",
	Q03: "数值",
	Q04: "时间步长",
	Q05: "覆盖范围",
	Q06: "常量检查",
};
const decisions = { ACKNOWLEDGED: "已核对", INVESTIGATE: "需排查" };

export function ResQualityPanel({ task }: { task: IngestionTaskDTO }) {
	const revisionId = task.sourceConfig._resCase?.revisionId;
	if (!task.id || !revisionId) return null;
	return (
		<ResQualityPanelContent key={`${task.id}/${revisionId}/${task.status}`} taskId={task.id} revisionId={revisionId} />
	);
}

export function ResQualityPanelContent({ taskId, revisionId }: RevisionKey) {
	const [refresh, setRefresh] = useState(0);
	const [report, setReport] = useState<QualityReport>();
	const [failure, setFailure] = useState("");
	// biome-ignore lint/correctness/useExhaustiveDependencies: 手动刷新时重新读取生效指针、审核历史及当前授权。
	useEffect(() => {
		let active = true;
		setReport(undefined);
		setFailure("");
		qualityReport({ taskId, revisionId }).then(
			(data) => {
				if (active) setReport(data);
			},
			(reason) => {
				if (active) setFailure(qualityError(reason, "质量统计暂不可用，入库状态请查看任务执行记录。"));
			},
		);
		return () => {
			active = false;
		};
	}, [taskId, revisionId, refresh]);
	const current = report?.taskId === taskId && report.revisionId === revisionId ? report : undefined;
	return (
		<Card
			size="small"
			title="质量报告与来源"
			extra={
				<Button loading={!current && !failure} onClick={() => setRefresh((value) => value + 1)}>
					刷新报告
				</Button>
			}
		>
			{failure && <Alert type="warning" message={failure} />}
			{current && <QualityDetails report={current} />}
		</Card>
	);
}

function QualityDetails({ report }: { report: QualityReport }) {
	const [search, setSearch] = useState("");
	const [mode, setMode] = useState("all");
	const [line, setLine] = useState<number | null>(report.firstDataLine);
	const [selected, setSelected] = useState<Finding>();
	const [decision, setDecision] = useState<Review["decision"]>("ACKNOWLEDGED");
	const [comment, setComment] = useState("");
	const [saving, setSaving] = useState(false);
	const [error, setError] = useState("");
	const [reviews, setReviews] = useState(report.reviews);
	const lastLine = report.firstDataLine + report.rowCount - 1;
	const historical = report.status === "SUPERSEDED";
	const readable = report.effective || historical;
	const findings = new Map(report.findings.map((f) => [f.variable, f]));
	const zeros = report.findings.filter((f) => f.kind === "ALL_ZERO").length;
	const filtered = report.channels.filter(({ variable: v }) => {
		const finding = findings.get(v.code);
		if (mode === "unreviewed" && (!finding || reviews.some((r) => r.variable === v.code))) return false;
		if (mode === "ALL_ZERO" || mode === "CONSTANT") {
			if (finding?.kind !== mode) return false;
		}
		return [v.code, v.description, v.group, v.field].join(" ").toLowerCase().includes(search.trim().toLowerCase());
	});

	async function saveReview() {
		if (!selected || !comment.trim() || saving) return;
		setSaving(true);
		setError("");
		const { ruleCode, variable, sourceLine } = selected;
		try {
			const record = await reviewFinding(report, { ruleCode, variable, sourceLine, decision, comment: comment.trim() });
			setReviews((previous) => [record, ...previous]);
			setSelected(undefined);
		} catch (reason) {
			setError(qualityError(reason, "暂未确认复核结果，请刷新报告后核对处理记录。"));
		} finally {
			setSaving(false);
		}
	}

	return (
		<Space direction="vertical" style={{ width: "100%" }} size={12}>
			<Space wrap>
				<Tag color={report.effective ? "green" : undefined}>
					{report.effective ? "当前有效" : historical ? "历史版本" : "未发布"}
				</Tag>
				<Typography.Text strong>
					{report.caseKey} · {report.fileName}
				</Typography.Text>
				<Typography.Text>
					{report.startTime}～{report.endTime} s · {report.rowCount.toLocaleString()} 行
				</Typography.Text>
			</Space>
			<Space wrap>
				{report.checks.map((c) => (
					<Tag key={c.ruleCode} color={c.severity === "PASS" ? "green" : "gold"}>
						{c.ruleCode} {ruleNames[c.ruleCode]} · {c.severity === "PASS" ? "通过" : "提示"}
					</Tag>
				))}
			</Space>
			<details>
				<summary style={{ cursor: "pointer" }}>查看来源与版本</summary>
				<Descriptions bordered size="small" column={1} style={{ marginTop: 8 }}>
					<Descriptions.Item label="受管表">
						{report.targetTable} · 数据源 {report.targetDataSourceId}
					</Descriptions.Item>
					<Descriptions.Item label="文件摘要 SHA-256">
						<Typography.Text style={{ overflowWrap: "anywhere" }}>{report.fileSha256}</Typography.Text>
					</Descriptions.Item>
					<Descriptions.Item label="版本">
						模板 {report.templateVersion} · 字典 {report.dictionaryVersion} · 规则 {report.ruleVersion}
					</Descriptions.Item>
					<Descriptions.Item label="来源">
						任务 {report.taskId} · 执行 {report.executionId ?? "尚未开始"} · 批次 {report.batchId ?? "单文件"}
					</Descriptions.Item>
					<Descriptions.Item label="修订">
						{report.revisionId} · {report.qualityStatus === "PASSED" ? "已保存统计快照" : "历史原件重新核对"} ·{" "}
						{new Date(report.checkedAt).toLocaleString()}
					</Descriptions.Item>
					<Descriptions.Item label="未提供的变量">
						{report.notProvided.map((v) => v.code).join("、") || "无"}
					</Descriptions.Item>
				</Descriptions>
			</details>
			<Typography.Text>
				共 {report.channels.length} 个变量，全零 {zeros} 个，非零常量 {report.findings.length - zeros}{" "}
				个。每个变量只提示一次，复核保留原值。
			</Typography.Text>
			<Space wrap>
				<Input
					aria-label="搜索变量"
					placeholder="搜索变量、部件或说明"
					allowClear
					value={search}
					onChange={(e) => setSearch(e.target.value)}
					style={{ width: 220 }}
				/>
				<Select
					aria-label="筛选质量提示"
					value={mode}
					onChange={setMode}
					style={{ width: 150 }}
					options={[
						{ label: "全部变量", value: "all" },
						{ label: "全零", value: "ALL_ZERO" },
						{ label: "非零常量", value: "CONSTANT" },
						{ label: "尚未复核", value: "unreviewed" },
					]}
				/>
				{readable && (
					<Space wrap>
						<label htmlFor={`line-${report.revisionId}`}>回查物理行</label>
						<InputNumber
							id={`line-${report.revisionId}`}
							min={report.firstDataLine}
							max={lastLine}
							precision={0}
							value={line}
							onChange={setLine}
						/>
						<Button size="small" onClick={() => setLine(report.firstDataLine)}>
							首行
						</Button>
						<Button size="small" onClick={() => setLine(lastLine)}>
							末行
						</Button>
					</Space>
				)}
			</Space>
			<Table<ResChannel>
				size="small"
				rowKey={(c) => c.variable.code}
				dataSource={filtered}
				pagination={{ pageSize: 8, hideOnSinglePage: true, showSizeChanger: false }}
				scroll={{ x: 1080 }}
				columns={[
					{
						title: "变量",
						width: 160,
						render: (_, c) => (
							<span title={c.variable.description}>
								{c.variable.code} {c.variable.unit}
							</span>
						),
					},
					{ title: "原列", dataIndex: "sourceColumn", width: 60 },
					{ title: "最小值", dataIndex: "min" },
					{ title: "最大值", dataIndex: "max" },
					{ title: "均值", dataIndex: "mean" },
					{ title: "点数", dataIndex: "count" },
					{ title: "零值数", dataIndex: "zeros" },
					{
						title: "质量提示",
						width: 170,
						render: (_, c) => {
							const finding = findings.get(c.variable.code);
							const review = reviews.find((r) => r.variable === c.variable.code);
							return finding ? (
								<Space wrap>
									<Tag color="gold">{finding.kind === "ALL_ZERO" ? "全零" : "非零常量"}</Tag>
									{review && decisions[review.decision]}
								</Space>
							) : (
								"—"
							);
						},
					},
					{
						title: "操作",
						fixed: "right",
						width: 176,
						render: (_, c) => {
							const finding = findings.get(c.variable.code);
							return (
								<Space size={0}>
									{readable && line != null && line >= report.firstDataLine && line <= lastLine && (
										<ResSourceLookup
											taskId={report.taskId}
											revisionId={report.revisionId}
											sourceLine={line}
											variable={c.variable.code}
										/>
									)}
									{finding && (
										<Button
											size="small"
											type="link"
											onClick={() => {
												setSelected(finding);
												setComment("");
												setDecision("ACKNOWLEDGED");
												setError("");
											}}
										>
											复核
										</Button>
									)}
								</Space>
							);
						},
					},
				]}
			/>
			{reviews.length > 0 && (
				<Table<ReviewRecord>
					title={() => "复核记录"}
					size="small"
					rowKey="id"
					dataSource={reviews}
					scroll={{ x: 660 }}
					pagination={{ pageSize: 5, hideOnSinglePage: true }}
					columns={[
						{ title: "变量", dataIndex: "variable" },
						{ title: "处置", render: (_, r) => decisions[r.decision] },
						{ title: "说明", dataIndex: "comment" },
						{ title: "复核人", dataIndex: "reviewedBy" },
						{ title: "复核时间", render: (_, r) => new Date(r.reviewedAt).toLocaleString() },
					]}
				/>
			)}
			<Modal
				title={`复核质量提示 · ${selected?.variable ?? ""}`}
				open={!!selected}
				onCancel={() => setSelected(undefined)}
				confirmLoading={saving}
				closable={!saving}
				maskClosable={!saving}
				keyboard={!saving}
				cancelButtonProps={{ disabled: saving }}
				okText="保存复核"
				cancelText="取消"
				okButtonProps={{ disabled: !comment.trim() }}
				onOk={saveReview}
			>
				<Space direction="vertical" style={{ width: "100%" }}>
					<Radio.Group
						value={decision}
						onChange={(e) => setDecision(e.target.value)}
						options={Object.entries(decisions).map(([value, label]) => ({ value, label }))}
					/>
					<Input.TextArea
						aria-label="复核说明"
						placeholder="请填写核对依据或待排查原因"
						value={comment}
						onChange={(e) => setComment(e.target.value)}
						rows={3}
						maxLength={500}
						showCount
					/>
					{error && <Alert type="warning" message={error} />}
				</Space>
			</Modal>
		</Space>
	);
}
