import { Alert, Button, Collapse, Input, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import type { ManagedFileUploadResult, ResChannel } from "@/api/ingestion";

const previewCodes = ["Time", "Wind1VelX", "RtSpeed", "GenPwr"];
const previewLimit = 12;
const isPending = (channel: ResChannel) =>
	channel.variable.status ? channel.variable.status === "PENDING" : channel.variable.description === "待释义";
const isZero = (channel: ResChannel) => channel.zeros === channel.count;
const isConstant = (channel: ResChannel) => channel.min === channel.max;
const formatValue = (value: number) => <span title={String(value)}>{Number(value.toPrecision(7))}</span>;

type Annotation = { component: string; discipline: string };
export type ResReview = { condition: string; annotations: Record<string, Annotation> };
type Props = {
	locked?: boolean;
	file: ManagedFileUploadResult;
	review: ResReview;
	onReview: (review: ResReview) => void;
};

export function ResFilePreview({ file, review, onReview, locked }: Props) {
	const [codes, setCodes] = useState(() =>
		previewCodes.filter((code) => file.resProfile?.channels.some((c) => c.variable.code === code)),
	);
	const [group, setGroup] = useState<string>();
	const [editing, setEditing] = useState<string>();
	const current = editing ? review.annotations[editing] : undefined;
	const updateAnnotation = (key: keyof Annotation, value: string) => {
		if (!editing) return;
		onReview({
			...review,
			annotations: {
				...review.annotations,
				[editing]: { component: current?.component ?? "", discipline: current?.discipline ?? "", [key]: value },
			},
		});
	};
	const [search, setSearch] = useState("");
	const [mode, setMode] = useState("all");
	const profile = file.resProfile;
	if (!profile) return null;
	const {
		channels,
		notProvided,
		rowCount,
		startTime,
		endTime,
		firstDataLine,
		firstStep,
		stepMismatchCount,
		firstMismatchLine,
	} = profile;
	const pending = channels.filter(isPending).length;
	const zeros = channels.filter(isZero).length;
	const constants = channels.filter(isConstant).length;
	const keyword = search.trim().toLowerCase();
	const filtered = channels.filter((channel) => {
		if (mode === "zero" && !isZero(channel)) return false;
		if (mode === "constant" && !isConstant(channel)) return false;
		if (mode === "pending" && !isPending(channel)) return false;
		const { code, description, group: sourceGroup } = channel.variable;
		if (group && sourceGroup !== group) return false;
		const annotation = review.annotations[code];
		return [code, description, sourceGroup, annotation?.component, annotation?.discipline].some((text) =>
			text?.toLowerCase().includes(keyword),
		);
	});
	const segments = file.originalName.replace(/\.res$/i, "").split("_");
	const sample = codes.flatMap((code) => channels.filter((c) => c.variable.code === code));
	return (
		<Space direction="vertical" size={12} style={{ width: "100%" }}>
			<Space wrap>
				<Typography.Text strong>设计仿真数据 · {profile.templateVersion}</Typography.Text>
				<Tag color="blue">{locked ? "已确认预览" : "解析预览，尚未入库"}</Tag>
				<Typography.Text type="secondary">字典 {profile.dictionaryVersion}</Typography.Text>
			</Space>
			<Space wrap size="large">
				<span>
					{rowCount} 行 × {channels.length} 列
				</span>
				<span>
					时间 {startTime}～{endTime} s
				</span>
				<span>首个步长 {firstStep == null ? "无法计算" : `${firstStep} s`}</span>
				<span>数据始于原文件第 {firstDataLine} 行</span>
			</Space>
			{segments.length === 6 ? (
				<Typography.Text type="secondary">文件名分段（含义待确认） {segments.join(" / ")}</Typography.Text>
			) : null}
			<div style={{ display: "grid", gap: 6 }}>
				<Typography.Text strong>工况与通道归属</Typography.Text>
				<Input
					aria-label="工况说明"
					disabled={locked}
					placeholder="填写工况说明，未知时留空"
					value={review.condition}
					maxLength={200}
					onChange={(e) => onReview({ ...review, condition: e.target.value })}
				/>
				<Typography.Text type="secondary">
					{locked ? "已锁定本次核对信息。" : "可在统计表中补充通道归属，确认入库时随任务保存。"}
				</Typography.Text>
			</div>
			{stepMismatchCount > 0 ? (
				<Alert
					showIcon
					type="warning"
					message={`有 ${stepMismatchCount} 处步长偏离 0.1 s，首处在原文件第 ${firstMismatchLine} 行，请确认采样规则`}
				/>
			) : null}
			{Number.isFinite(startTime) && Number.isFinite(endTime) ? (
				<Typography.Text type="secondary">
					覆盖时长 {Number((endTime - startTime).toFixed(4))} s，共 {rowCount}{" "}
					个时刻（请按来源方清单核对覆盖区间与完整性）
				</Typography.Text>
			) : null}
			<Typography.Text>
				<strong>文件已解析 {channels.length} 列</strong>，其中已释义 {channels.length - pending} 列，待释义 {pending}{" "}
				列。 常量 {constants} 列，其中全零 {zeros} 列。
			</Typography.Text>
			{notProvided.length ? (
				<Collapse
					size="small"
					items={[
						{
							key: "absent",
							label: `字典另有 ${notProvided.length} 个预留变量，原文件中无对应列`,
							children: notProvided.map((v) => (
								<Tag key={v.code}>
									{v.code} · {v.description} {v.unit}
								</Tag>
							)),
						},
					]}
				/>
			) : null}
			<Space wrap>
				<Typography.Text strong>
					全文件统计（
					{filtered.length === channels.length
						? `共 ${channels.length} 列`
						: `匹配 ${filtered.length} / ${channels.length} 列`}
					）
				</Typography.Text>
				<Input
					allowClear
					placeholder="搜索变量、释义、部件或专业"
					style={{ width: 240 }}
					aria-label="搜索 RES 变量"
					value={search}
					onChange={(e) => setSearch(e.target.value)}
				/>
				<Select
					aria-label="源分组"
					placeholder="全部源分组"
					allowClear
					value={group}
					style={{ width: 150 }}
					onChange={setGroup}
					options={Array.from(new Set(channels.map((c) => c.variable.group).filter(Boolean))).map((value) => ({
						label: value,
						value,
					}))}
				/>
				<Select
					aria-label="筛选 RES 变量"
					style={{ width: 140 }}
					value={mode}
					onChange={setMode}
					options={[
						{ label: "全部变量", value: "all" },
						{ label: "全零", value: "zero" },
						{ label: "常量（含全零）", value: "constant" },
						{ label: "待释义", value: "pending" },
					]}
				/>
			</Space>
			{editing && !locked ? (
				<Space wrap>
					<Typography.Text strong>{editing}</Typography.Text>
					<Input
						aria-label="部件"
						placeholder="部件"
						maxLength={64}
						value={current?.component ?? ""}
						onChange={(e) => updateAnnotation("component", e.target.value)}
					/>
					<Input
						aria-label="专业"
						placeholder="专业"
						maxLength={64}
						value={current?.discipline ?? ""}
						onChange={(e) => updateAnnotation("discipline", e.target.value)}
					/>
					<Button onClick={() => setEditing(undefined)}>收起</Button>
				</Space>
			) : null}
			<Table<ResChannel>
				rowKey="sourceColumn"
				size="small"
				scroll={{ x: 1100 }}
				dataSource={filtered.sort((a, b) => Number(isPending(a)) - Number(isPending(b)))}
				pagination={{ pageSize: 20, showSizeChanger: false, hideOnSinglePage: true }}
				columns={[
					{ title: "列序", dataIndex: "sourceColumn", width: 55 },
					{
						title: "变量",
						render: (_, c) => (
							<span>
								{c.variable.code} {isConstant(c) ? <Tag color="gold">{isZero(c) ? "全零" : "常量"}</Tag> : null}
							</span>
						),
					},
					{ title: "释义", dataIndex: ["variable", "description"] },
					{ title: "源分组", dataIndex: ["variable", "group"] },
					{
						title: "部件 / 专业",
						render: (_, c) => {
							const code = c.variable.code;
							const note = review.annotations[code];
							return (
								<Button
									disabled={locked}
									type="link"
									size="small"
									aria-label={`核对 ${code} 归属`}
									onClick={() => setEditing(code)}
								>
									{note?.component || note?.discipline
										? `${note.component || "待定"} / ${note.discipline || "待定"}`
										: "补充归属"}
								</Button>
							);
						},
					},
					{ title: "单位", dataIndex: ["variable", "unit"] },
					{ title: "最小值", dataIndex: "min", render: formatValue },
					{
						title: "均值",
						dataIndex: "mean",
						render: (value: number) => <span title={String(value)}>{value.toFixed(6)}</span>,
					},
					{ title: "最大值", dataIndex: "max", render: formatValue },
					{ title: "零值数", dataIndex: "zeros" },
				]}
			/>
			{file.preview?.length ? (
				<>
					<Typography.Text strong>关键变量预览（前 {file.preview.length} 行）</Typography.Text>
					<Typography.Text type="secondary">
						已选 {sample.length} / {channels.length} 列。一次最多对比 {previewLimit} 列，选择仅影响预览。
					</Typography.Text>
					<Select
						mode="multiple"
						aria-label="预览通道"
						placeholder="选择预览通道"
						maxCount={previewLimit}
						style={{ width: "100%" }}
						value={codes}
						onChange={setCodes}
						options={channels.map(({ variable: v }) => ({
							value: v.code,
							label: `${v.code} · ${v.description} ${v.unit}`,
						}))}
						optionFilterProp="label"
					/>
					{sample.length ? (
						<Table
							size="small"
							rowKey="line"
							scroll={{ x: Math.max(620, 130 + sample.length * 180), y: 240 }}
							pagination={false}
							dataSource={file.preview.map((values, index) => ({ line: firstDataLine + index, values }))}
							columns={[
								{ title: "原文件行号", dataIndex: "line" },
								...sample.map(({ variable, sourceColumn }) => ({
									title: `${variable.code} ${variable.unit}`,
									dataIndex: ["values", sourceColumn - 1],
									key: variable.code,
								})),
							]}
						/>
					) : (
						<Typography.Text type="secondary">请至少选择一个预览通道</Typography.Text>
					)}
				</>
			) : null}
		</Space>
	);
}
