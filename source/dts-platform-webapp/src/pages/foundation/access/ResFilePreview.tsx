import { Alert, Input, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import type { ManagedFileUploadResult, ResChannel } from "@/api/ingestion";

const previewCodes = ["Time", "Wind1VelX", "RtSpeed", "GenPwr"];
const isPending = (channel: ResChannel) =>
	channel.variable.status ? channel.variable.status === "PENDING" : channel.variable.description === "待释义";
const isZero = (channel: ResChannel) => channel.zeros === channel.count;
const isConstant = (channel: ResChannel) => channel.min === channel.max;
const formatValue = (value: number) => <span title={String(value)}>{Number(value.toPrecision(7))}</span>;

export function ResFilePreview({ file }: { file: ManagedFileUploadResult }) {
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
		const { code, description, group } = channel.variable;
		return [code, description, group].some((text) => text.toLowerCase().includes(keyword));
	});
	const segments = file.originalName.replace(/\.res$/i, "").split("_");
	const sample = previewCodes.flatMap((code) => channels.filter((c) => c.variable.code === code));
	return (
		<Space direction="vertical" size={12} style={{ width: "100%" }}>
			<Space wrap>
				<Typography.Text strong>设计仿真数据 · {profile.templateVersion}</Typography.Text>
				<Tag color="blue">解析预览，尚未入库</Tag>
				<Typography.Text type="secondary">字典 {profile.dictionaryVersion}</Typography.Text>
			</Space>
			<Space wrap size="large">
				<span>
					{rowCount} 行 × {channels.length} 列
				</span>
				<span>
					时间 {startTime}～{endTime} s
				</span>
				<span>首个步长 {firstStep == null ? "无法计算" : firstStep + " s"}</span>
				<span>数据始于原文件第 {firstDataLine} 行</span>
			</Space>
			{segments.length === 6 ? (
				<Typography.Text type="secondary">文件名分段（含义待确认） {segments.join(" / ")}</Typography.Text>
			) : null}
			{stepMismatchCount > 0 ? (
				<Alert
					showIcon
					type="warning"
					message={`有 ${stepMismatchCount} 处步长偏离 0.1 s，首处在原文件第 ${firstMismatchLine} 行，请确认采样规则`}
				/>
			) : null}
			{Number.isFinite(startTime) && Number.isFinite(endTime) ? (
				<Typography.Text type="secondary">
					覆盖时长 {Number((endTime - startTime).toFixed(4))} s，共 {rowCount} 个时刻（请按来源方清单核对覆盖区间与完整性）
				</Typography.Text>
			) : null}
			<Typography.Text>
				已释义 {channels.length - pending} 列，待释义 {pending} 列。常量 {constants} 列，其中全零 {zeros} 列。
			</Typography.Text>
			{notProvided.length ? (
				<Typography.Text type="secondary">
					本模板未提供的 {notProvided.length} 个变量包括 {notProvided.map((v) => v.code).join("、")}
				</Typography.Text>
			) : null}
			<Space wrap>
				<Typography.Text strong>全文件统计</Typography.Text>
				<Input
					allowClear
					placeholder="搜索变量名、释义或分组"
					aria-label="搜索 RES 变量"
					value={search}
					onChange={(e) => setSearch(e.target.value)}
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
			<Table<ResChannel>
				rowKey="sourceColumn"
				size="small"
				scroll={{ x: 850 }}
				dataSource={filtered}
				pagination={{ pageSize: 8, showSizeChanger: false, hideOnSinglePage: true }}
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
					{ title: "单位", dataIndex: ["variable", "unit"] },
					{ title: "最小值", dataIndex: "min", render: formatValue },
					{ title: "均值", dataIndex: "mean", render: formatValue },
					{ title: "最大值", dataIndex: "max", render: formatValue },
					{ title: "零值数", dataIndex: "zeros" },
				]}
			/>
			{file.preview?.length ? (
				<>
					<Typography.Text strong>关键变量预览（前 {file.preview.length} 行）</Typography.Text>
					<Table
						size="small"
						rowKey="line"
						scroll={{ x: 620, y: 240 }}
						pagination={false}
						dataSource={file.preview.map((values, index) => ({ line: firstDataLine + index, values }))}
						columns={[
							{ title: "原文件行号", dataIndex: "line" },
							...sample.map(({ variable, sourceColumn }) => ({
								title: variable.code + " " + variable.unit,
								dataIndex: ["values", sourceColumn - 1],
								key: variable.code,
							})),
						]}
					/>
				</>
			) : null}
		</Space>
	);
}
