import { Alert, Descriptions, Space, Tag, Typography } from "antd";
import type { ApiConnectionTestResultDTO, ManagedFileUploadResult } from "@/api/ingestion";
import { CLASSIFICATION_LABELS_ZH, normalizeClassification } from "@/utils/classification";
import { ACCESS_KIND_LABELS, type AccessKind, type AccessPlanFormValues } from "./accessPlan.types";

type Props = {
	kind: AccessKind;
	editing: boolean;
	values: AccessPlanFormValues;
	sourceName?: string;
	targetName?: string;
	fileUploadResult: ManagedFileUploadResult | null;
	apiPreview: ApiConnectionTestResultDTO | null;
};

const scheduleText = (values: AccessPlanFormValues) => {
	if (values.scheduleType === "cron") return values.scheduleCron || "Cron 未填写";
	if (values.scheduleType === "interval") return `每 ${values.scheduleIntervalMinutes || "-"} 分钟`;
	return "手动触发";
};

export function AccessPlanReviewStep({
	kind,
	editing,
	values,
	sourceName,
	targetName,
	fileUploadResult,
	apiPreview,
}: Props) {
	const resource =
		kind === "database"
			? values.tableSelectionMode === "all"
				? "全部表"
				: `${values.selectedTables.length} 张表`
			: kind === "api"
				? `${values.apiMethod} ${values.apiResourcePath || "-"}`
				: fileUploadResult?.originalName || "尚未上传";
	const level = normalizeClassification(fileUploadResult?.classification, undefined);

	return (
		<div className="space-y-5">
			<div>
				<Typography.Title level={4}>确认接入计划</Typography.Title>
				<Typography.Text type="secondary">
					{kind === "file"
						? "保存后立即生效，可按调度策略运行；质量检测为可选项，可在计划详情中按需执行。"
						: "保存后立即生效，可按调度策略运行，但不会立即执行；运行结果和异常数据将在任务运行记录中呈现。"}
				</Typography.Text>
			</div>
			<Descriptions bordered size="small" column={{ xs: 1, sm: 1, md: 2 }}>
				<Descriptions.Item label="任务">{values.name}</Descriptions.Item>
				<Descriptions.Item label="方式">
					<Tag color="blue">{ACCESS_KIND_LABELS[kind]}</Tag>
				</Descriptions.Item>
				<Descriptions.Item label="来源">
					{kind === "file" ? fileUploadResult?.originalName || "-" : sourceName || "-"}
				</Descriptions.Item>
				<Descriptions.Item label="资源">{resource}</Descriptions.Item>
				<Descriptions.Item label="目标">{targetName || "平台默认数据湖"}</Descriptions.Item>
				{kind === "file" ? (
					<Descriptions.Item label="目标表">
						{values.modelTarget
							? `${values.modelTarget.schemaName}.${values.modelTarget.tableName}`
							: values.fileTargetTable || "未填写（将按文件名生成）"}
					</Descriptions.Item>
				) : null}
				<Descriptions.Item label="调度">{scheduleText(values)}</Descriptions.Item>
				<Descriptions.Item label="同步">
					{kind === "file"
						? values.fileLoadMode === "append"
							? "追加：保留以前的文件，同一文件重跑不重复"
							: "替换：只替换本任务以前导入的数据"
						: values.syncMode === "incremental"
							? "增量同步"
							: "全量同步"}
				</Descriptions.Item>
				<Descriptions.Item label="提交后">{editing ? "更新配置并立即生效" : "保存并立即生效"}</Descriptions.Item>
			</Descriptions>
			{kind === "file" ? (
				<Alert
					type={fileUploadResult?.classificationSeal ? "success" : "warning"}
					showIcon
					message={
						<Space>
							<span>数据密级确认</span>
							{level ? <Tag>{CLASSIFICATION_LABELS_ZH[level]}</Tag> : null}
						</Space>
					}
					description={
						fileUploadResult?.classificationSeal
							? "数据密级已记录；质量检测可按需执行，不影响计划生效和数据接入。"
							: "尚未完成数据密级确认。"
					}
				/>
			) : null}
			{kind === "api" && apiPreview ? (
				<Alert
					type={apiPreview.connected ? "success" : "warning"}
					showIcon
					message={apiPreview.connected ? "API 小样本验证通过" : "API 小样本验证未通过"}
					description={apiPreview.connected ? "已完成受限小样本验证。" : "请检查托管连接与资源定义后重试。"}
				/>
			) : null}
		</div>
	);
}
