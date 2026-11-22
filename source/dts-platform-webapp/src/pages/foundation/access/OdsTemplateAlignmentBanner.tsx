import { Alert, Button, Space, Tag, Typography } from "antd";
import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { type IngestionTaskDTO, ingestionTaskAPI } from "@/api/ingestion";
import { getOdsTemplate, type OdsTemplate, type OdsTemplateRef } from "@/api/odsTemplateApi";
import { extractTaskFileColumns } from "./accessTargetSummary";
import { diffOdsTemplateColumns } from "./shared/odsTemplateColumns";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

type Props = {
	taskId: number;
	task: IngestionTaskDTO;
	odsTemplateRef: OdsTemplateRef | null;
	disabled?: boolean;
	onAligned: () => void;
};

export function OdsTemplateAlignmentBanner({ taskId, task, odsTemplateRef, disabled, onAligned }: Props) {
	const [latestTemplate, setLatestTemplate] = useState<OdsTemplate | null>(null);
	const [loadFailed, setLoadFailed] = useState(false);
	const [aligning, setAligning] = useState(false);

	useEffect(() => {
		if (!odsTemplateRef?.templateId) {
			setLatestTemplate(null);
			setLoadFailed(false);
			return;
		}
		let active = true;
		setLoadFailed(false);
		void getOdsTemplate(odsTemplateRef.templateId)
			.then((tpl) => {
				if (active) setLatestTemplate(tpl);
			})
			.catch(() => {
				if (active) {
					setLatestTemplate(null);
					setLoadFailed(true);
				}
			});
		return () => {
			active = false;
		};
	}, [odsTemplateRef?.templateId, odsTemplateRef?.revision]);

	const currentColumns = useMemo(() => extractTaskFileColumns(task), [task]);
	const diff = useMemo(
		() => (latestTemplate ? diffOdsTemplateColumns(currentColumns, latestTemplate) : null),
		[currentColumns, latestTemplate],
	);

	if (!odsTemplateRef) return null;

	const hasNewerRevision = Boolean(latestTemplate && latestTemplate.revision > odsTemplateRef.revision);
	const canAlign = Boolean(latestTemplate && (hasNewerRevision || diff?.hasApplicableChanges));

	const handleAlign = async () => {
		if (!latestTemplate) return;
		setAligning(true);
		try {
			await ingestionTaskAPI.alignTaskTemplate(taskId, {
				templateId: latestTemplate.id,
				templateCode: latestTemplate.code,
				tableName: latestTemplate.tableName,
				revision: latestTemplate.revision,
				columns: latestTemplate.columns,
			});
			toast.success(`已按 ODS 模板 ${latestTemplate.code}（v${latestTemplate.revision}）补齐表结构`);
			onAligned();
		} catch (error) {
			toast.error(safeAccessPlanErrorMessage(error, "按模板补齐失败，请稍后重试"));
		} finally {
			setAligning(false);
		}
	};

	if (loadFailed) {
		return (
			<Alert
				type="info"
				showIcon
				message={`参考 ODS 模板：${odsTemplateRef.templateCode}（v${odsTemplateRef.revision}）`}
				description="模板最新版本暂未核实，不影响当前任务正常运行。"
			/>
		);
	}

	if (!canAlign) {
		return (
			<Alert
				type="info"
				showIcon
				message={`参考 ODS 模板：${odsTemplateRef.templateCode}（${odsTemplateRef.tableName} · v${odsTemplateRef.revision}）`}
				description="当前已与最新模板版本一致；模板仅作建表与补齐参考，运行时不依赖模型状态。"
			/>
		);
	}

	return (
		<Alert
			type="warning"
			showIcon
			message={
				<Space wrap size={6}>
					<span>
						参考的 ODS 模板 {odsTemplateRef.templateCode} 已更新至 v{latestTemplate?.revision}（当前参考 v
						{odsTemplateRef.revision}）
					</span>
					{diff?.addedColumns.length ? <Tag color="blue">新增 {diff.addedColumns.length} 列</Tag> : null}
					{diff?.widenedColumns.length ? <Tag color="orange">放宽 {diff.widenedColumns.length} 列类型</Tag> : null}
				</Space>
			}
			description={
				<div className="space-y-1 text-sm">
					{diff?.addedColumns.length ? (
						<div>
							<Typography.Text strong>新增列：</Typography.Text>
							{diff.addedColumns
								.map((col) => `${col.name}${col.label ? `（${col.label}）` : ""} ${col.dataType}`)
								.join("、")}
						</div>
					) : null}
					{diff?.widenedColumns.length ? (
						<div>
							<Typography.Text strong>放宽类型：</Typography.Text>
							{diff.widenedColumns
								.map((col) => `${col.name}：${col.beforeType} → ${col.afterType}`)
								.join("、")}
						</div>
					) : null}
					{diff?.ignoredChanges.length ? (
						<Typography.Text type="secondary">
							注：模板中的删列或收窄变更（{diff.ignoredChanges.length} 项）不会自动执行，已有数据与列保持不变。
						</Typography.Text>
					) : null}
				</div>
			}
			action={
				<Button
					type="primary"
					size="small"
					loading={aligning}
					disabled={disabled}
					onClick={() => void handleAlign()}
				>
					按模板补齐
				</Button>
			}
		/>
	);
}
