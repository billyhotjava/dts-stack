import { Alert, Button, Checkbox, Form, Input, InputNumber, Select, Space, Switch, Tag, Typography } from "antd";
import type { FormInstance } from "antd/es/form";
import type { DefaultDestinationStatus } from "@/api/ingestion";
import type { ModelIngestionTarget } from "@/api/modelIngestionTargetApi";
import type { InfraDataSource } from "@/api/services/dataSourcesService";
import type { AccessKind, AccessPlanFormValues } from "./accessPlan.types";
import { ModelTargetBindingPicker } from "./ModelTargetBindingPicker";

type Props = {
	form: FormInstance<AccessPlanFormValues>;
	kind: AccessKind;
	editing: boolean;
	targetDataSources: InfraDataSource[];
	defaultDestination: DefaultDestinationStatus | null;
	onModelTargetBound?: (target: ModelIngestionTarget) => void;
	/** File kind: the model table is chosen with the field mapping, so this returns to that step. */
	onChangeModelTarget?: () => void;
};

export function LandingScheduleStep({
	form,
	kind,
	targetDataSources,
	defaultDestination,
	onModelTargetBound,
	onChangeModelTarget,
}: Props) {
	const modelTarget = Form.useWatch("modelTarget", { form, preserve: true }) as AccessPlanFormValues["modelTarget"];
	const scheduleType = Form.useWatch("scheduleType", form) || "manual";
	const syncMode = Form.useWatch("syncMode", form) || "full_refresh";
	const incrementalType = Form.useWatch("incrementalType", form) || "datetime";
	const incrementalStrategy = Form.useWatch("incrementalStrategy", form);
	const available = Boolean(
		defaultDestination?.available && defaultDestination.writerTypeReady && defaultDestination.writerConfigReady,
	);

	return (
		<div className="space-y-5">
			<Typography.Title level={4} className="!mb-0">
				目标与调度
			</Typography.Title>
			<Alert
				showIcon
				type={available ? "success" : "warning"}
				message={available ? "平台默认数据湖可用" : "平台默认数据湖不可用"}
				description={[defaultDestination?.destinationName, defaultDestination?.writerType, defaultDestination?.message]
					.filter(Boolean)
					.join(" · ")}
			/>
			{kind !== "file" ? (
				<ModelTargetBindingPicker form={form} onBound={onModelTargetBound} />
			) : modelTarget ? (
				<Alert
					type="info"
					showIcon
					message={`写入模型表 ${modelTarget.databaseName}.${modelTarget.schemaName}.${modelTarget.tableName}（r${modelTarget.modelRevision}）`}
					action={
						onChangeModelTarget ? (
							<Button size="small" type="link" onClick={onChangeModelTarget}>
								更换
							</Button>
						) : null
					}
				/>
			) : null}
			{kind !== "file" ? (
				<Form.Item
					name="targetDataSourceId"
					label="目标数据源"
					rules={[{ required: true, message: "请选择目标数据源" }]}
				>
					<Select
						disabled={Boolean(modelTarget)}
						showSearch
						optionFilterProp="label"
						options={targetDataSources.map((item) => ({
							label: `${item.name}${item.recommended ? " · 推荐" : ""} · ${item.type}`,
							value: item.id,
						}))}
					/>
				</Form.Item>
			) : null}
			{kind === "file" ? (
				<Space>
					<Typography.Text>同步模式</Typography.Text>
					<Tag color="blue">{modelTarget ? "完整文件导入，按所选方式写入模型表" : "完整文件导入"}</Tag>
				</Space>
			) : (
				<Form.Item name="syncMode" label="采集方式">
					<Select
						options={[
							{ label: "全量采集", value: "full_refresh" },
							{ label: kind === "api" ? "按接口变更游标采集" : "按增量列采集", value: "incremental" },
						]}
					/>
				</Form.Item>
			)}
			{kind === "database" && syncMode === "incremental" ? (
				<div className="grid gap-4 md:grid-cols-3">
					<Form.Item name="incrementalColumn" label="增量列" rules={[{ required: true, message: "请输入增量列" }]}>
						<Input />
					</Form.Item>
					<Form.Item name="incrementalType" label="增量类型">
						<Select
							options={[
								{ label: "本地日期时间", value: "datetime" },
								{ label: "带时区日期时间", value: "timestamptz" },
								{ label: "日期", value: "date" },
								{ label: "数值", value: "number" },
								{ label: "字符串", value: "string" },
							]}
						/>
					</Form.Item>
					<Form.Item name="sourceTimeZone" label="源字段时区" extra="时间范围补数按此时区换算源字段的本地时间">
						<Input placeholder="例如 Asia/Shanghai 或 UTC" maxLength={100} />
					</Form.Item>
					<Form.Item
						name="incrementalStrategy"
						label="增量策略"
						rules={[{ required: true, message: "请选择增量策略" }]}
					>
						<Select
							onChange={() => form.setFieldValue("incrementalSourceContractConfirmed", false)}
							options={[
								{ label: "严格追加", value: "append_only" },
								{
									label: "回看并按主键更新",
									value: "bounded_replay",
									disabled: !["datetime", "timestamptz", "number"].includes(incrementalType),
								},
							]}
						/>
					</Form.Item>
					{incrementalStrategy === "bounded_replay" ? (
						<>
							<Form.Item
								name="incrementalKeyColumns"
								label="源表主键字段"
								rules={[{ required: true, message: "请填写真实源主键" }]}
								extra="源和目标字段须同名，多个字段用逗号分隔"
							>
								<Input maxLength={1024} />
							</Form.Item>
							{incrementalType === "number" ? (
								<Form.Item name="replayNumericLookback" label="数值回看范围" rules={[{ required: true }]}>
									<Input maxLength={100} />
								</Form.Item>
							) : (
								<Form.Item name="replayLookbackSeconds" label="回看秒数" rules={[{ required: true }]}>
									<InputNumber min={1} max={2592000} precision={0} />
								</Form.Item>
							)}
						</>
					) : null}
					<Form.Item
						name="incrementalSourceContractConfirmed"
						valuePropName="checked"
						rules={[
							{
								validator: async (_, confirmed) => {
									if (!confirmed) throw new Error("请确认源数据条件");
								},
							},
						]}
					>
						<Checkbox>
							{incrementalStrategy === "bounded_replay"
								? "确认主键稳定、变更推进增量字段，迟提交不超过回看范围"
								: "确认源数据只新增，增量值按实际提交顺序严格递增"}
						</Checkbox>
					</Form.Item>
					{incrementalStrategy ? (
						<Alert type="info" showIcon message="源记录的物理删除需要变更日志或明确删除事件，水位采集不会推断删除。" />
					) : null}
					<Form.Item name="initialWatermark" label="初始水位">
						<Input />
					</Form.Item>
				</div>
			) : null}
			{kind === "api" && syncMode === "incremental" ? (
				<Alert
					showIcon
					type="info"
					message="按接口变更游标采集"
					description="使用资源定义中的响应游标字段和请求参数，不需要数据库增量列。分页只用于取完一次查询；删除同步取决于接口是否提供明确的删除信息。"
				/>
			) : null}
			<Form.Item name="scheduleType" label="调度策略">
				<Select
					options={[
						{ label: "手动触发", value: "manual" },
						{ label: "固定间隔", value: "interval" },
						{ label: "Cron", value: "cron" },
					]}
				/>
			</Form.Item>
			{scheduleType === "interval" ? (
				<Form.Item name="scheduleIntervalMinutes" label="间隔分钟">
					<InputNumber min={1} className="w-full" />
				</Form.Item>
			) : null}
			{scheduleType === "cron" ? (
				<Form.Item name="scheduleCron" label="Cron 表达式" rules={[{ required: true }]}>
					<Input placeholder="0 0 3 * * *" />
				</Form.Item>
			) : null}
			<div>
				<Form.Item
					name="airflowEnabled"
					label="启用调度编排"
					valuePropName="checked"
					extra={
						kind === "api"
							? "关闭后仍可手动执行 API 采集，定时任务不生效。"
							: "数据库和文件采集需要开启调度编排；仅手动执行时，将调度策略设为手动触发即可。"
					}
				>
					<Switch />
				</Form.Item>
			</div>
		</div>
	);
}
