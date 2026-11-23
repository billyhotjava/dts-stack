import { Alert, Button, Space, Tag, Typography } from "antd";
import { useEffect, useMemo, useRef, useState } from "react";
import { type IngestionTaskAlignTemplateResult, type IngestionTaskDTO, ingestionTaskAPI } from "@/api/ingestion";
import { getIngestionFacts } from "@/api/ingestionFacts";
import { getOdsTemplate, type OdsTemplate, type OdsTemplateRef } from "@/api/odsTemplateApi";
import { type ColumnInfo, listColumns } from "@/api/sql-workbench";
import { inferAccessKind } from "./accessPlanPayload";
import { acquireSingleFlight, releaseSingleFlight } from "./accessSingleFlight";
import { extractTaskFileColumns } from "./accessTargetSummary";
import { diffOdsTemplateColumns, odsTemplateBusinessColumns } from "./shared/odsTemplateColumns";
import { safeAccessPlanErrorMessage } from "./useAccessPlanWizard";

export type OdsTemplateAlignmentOutcome = {
	taskId: number;
	templateId: string;
	revision: number;
	checked: boolean;
	message: string;
	description?: string;
};

type Props = {
	taskId: number;
	task: IngestionTaskDTO;
	odsTemplateRef: OdsTemplateRef | null;
	disabled?: boolean;
	result?: OdsTemplateAlignmentOutcome | null;
	onAligned: (result: OdsTemplateAlignmentOutcome) => void;
	onEdit?: () => void;
};

function describeAlignmentResult(
	result: IngestionTaskAlignTemplateResult,
): Pick<OdsTemplateAlignmentOutcome, "checked" | "message" | "description"> {
	const added = result?.addedColumns;
	const widened = result?.widenedColumns;
	const skipped = result?.skippedNarrowingColumns?.length ?? 0;
	if (
		!Array.isArray(added) ||
		!added.every((column) => typeof column === "string" && column.trim()) ||
		!Array.isArray(widened) ||
		!widened.every((column) => typeof column?.name === "string" && column.name.trim())
	) {
		return {
			checked: false,
			message: "模板补齐请求已完成",
			description: "结果未返回具体的结构变更，请核对目标表结构。",
		};
	}
	const description = [
		added.length ? `新增 ${added.length} 列` : "",
		widened.length ? `放宽 ${widened.length} 列类型` : "",
		skipped ? `保留 ${skipped} 列原有类型，未自动收窄或变更不兼容类型` : "",
	]
		.filter(Boolean)
		.join("，");
	const message = result.tableCreated
		? "已按模板创建目标表"
		: added.length || widened.length
			? "已按模板补齐目标表结构"
			: "目标表已核对，未新增字段或放宽类型";
	return { checked: true, message, description: description || undefined };
}

export function OdsTemplateAlignmentBanner({
	taskId,
	task,
	odsTemplateRef,
	disabled,
	result,
	onAligned,
	onEdit,
}: Props) {
	const [loadedTemplate, setLoadedTemplate] = useState<OdsTemplate | null>(null);
	const latestTemplate = loadedTemplate?.id === odsTemplateRef?.templateId ? loadedTemplate : null;
	const [loadFailed, setLoadFailed] = useState(false);
	const [targetColumns, setTargetColumns] = useState<ColumnInfo[] | null>(null);
	const [checkingTarget, setCheckingTarget] = useState(false);
	const [aligning, setAligning] = useState(false);
	const [alignError, setAlignError] = useState("");
	const alignLock = useRef(false);

	useEffect(() => {
		setLoadedTemplate(null);
		setLoadFailed(false);
		if (!odsTemplateRef?.templateId) return;
		let active = true;
		void getOdsTemplate(odsTemplateRef.templateId)
			.then((tpl) => {
				if (!active) return;
				if (tpl.id === odsTemplateRef.templateId) setLoadedTemplate(tpl);
				else setLoadFailed(true);
			})
			.catch(() => {
				if (active) setLoadFailed(true);
			});
		return () => {
			active = false;
		};
	}, [odsTemplateRef?.templateId]);

	useEffect(() => {
		setTargetColumns(null);
		if (!odsTemplateRef?.templateId) return;
		let active = true;
		setCheckingTarget(true);
		void getIngestionFacts(taskId, undefined, { suppressErrorToast: true })
			.then(async (facts) => {
				const target = facts.configuredTarget;
				if (!active || facts.taskId !== taskId || !target?.dataSourceId || !target.schemaName || !target.tableName)
					return;
				const columns = await listColumns(target.dataSourceId, target.schemaName, target.tableName, {
					suppressErrorToast: true,
				});
				if (active && Array.isArray(columns)) setTargetColumns(columns);
			})
			.catch(() => {
				if (active) setTargetColumns(null);
			})
			.finally(() => {
				if (active) setCheckingTarget(false);
			});
		return () => {
			active = false;
		};
	}, [odsTemplateRef?.templateId, taskId]);

	const diff = useMemo(() => {
		if (!targetColumns || !latestTemplate) return null;
		return diffOdsTemplateColumns(
			targetColumns.map((column) => ({
				...column,
				length: column.columnSize,
				precision: column.columnSize,
				scale: column.decimalDigits,
			})),
			latestTemplate,
		);
	}, [targetColumns, latestTemplate]);
	const unmapped = useMemo(() => {
		if (inferAccessKind(task) !== "file" || !latestTemplate) return [];
		const mapped = new Set(extractTaskFileColumns(task).map((column) => column.name.toLowerCase()));
		const generated = new Set(
			targetColumns?.filter((column) => column.autoIncrement).map((column) => column.name.trim().toLowerCase()),
		);
		if (String(task.sourceConfig?._autoId).trim().toLowerCase() === "true") generated.add("id");
		return odsTemplateBusinessColumns(latestTemplate).filter((column) => {
			const name = column.name.trim().toLowerCase();
			return !generated.has(name) && !mapped.has(name);
		});
	}, [task, latestTemplate, targetColumns]);

	if (!odsTemplateRef) return null;

	const hasNewerRevision = Boolean(latestTemplate && latestTemplate.revision > odsTemplateRef.revision);
	const hasOlderRevision = Boolean(latestTemplate && latestTemplate.revision < odsTemplateRef.revision);
	const outcome = result?.taskId === taskId && result.templateId === odsTemplateRef.templateId ? result : null;
	const checkedLatest = Boolean(outcome?.checked && outcome.revision === latestTemplate?.revision);
	const canAlign = Boolean(
		latestTemplate && !hasOlderRevision && !checkedLatest && (hasNewerRevision || !diff || diff.hasApplicableChanges),
	);
	const onlyFileTextExpansion =
		canAlign &&
		inferAccessKind(task) === "file" &&
		diff !== null &&
		diff.addedColumns.length === 0 &&
		diff.ignoredChanges.length === 0 &&
		diff.widenedColumns.length > 0 &&
		diff.widenedColumns.every(
			({ beforeType, afterType }) =>
				/^(?:varchar|character\s+varying)\s*\(\s*\d+\s*\)$/i.test(beforeType.trim()) &&
				afterType.trim().toLowerCase() === "text",
		);

	const handleAlign = async () => {
		if (!latestTemplate || !canAlign || disabled || !acquireSingleFlight(alignLock)) return;
		setAligning(true);
		setAlignError("");
		let response: IngestionTaskAlignTemplateResult;
		try {
			response = await ingestionTaskAPI.alignTaskTemplate(taskId, {
				templateId: latestTemplate.id,
				templateCode: latestTemplate.code,
				tableName: latestTemplate.tableName,
				revision: latestTemplate.revision,
				columns: latestTemplate.columns,
			});
		} catch (error) {
			setAlignError(safeAccessPlanErrorMessage(error, "按模板补齐失败，请稍后重试"));
			return;
		} finally {
			setAligning(false);
			releaseSingleFlight(alignLock);
		}
		onAligned({
			taskId,
			templateId: latestTemplate.id,
			revision: latestTemplate.revision,
			...describeAlignmentResult(response),
		});
	};

	return (
		<Space direction="vertical" className="w-full" size={8}>
			{outcome && (
				<Alert
					type={outcome.checked ? "success" : "info"}
					showIcon
					message={outcome.message}
					description={outcome.description}
				/>
			)}
			{alignError && <Alert type="error" showIcon message={alignError} />}
			<Alert
				type={canAlign && !onlyFileTextExpansion ? "warning" : "info"}
				showIcon
				message={
					<Space wrap size={6}>
						<span>
							参考 ODS 模板 {odsTemplateRef.templateCode}（V{odsTemplateRef.revision}）
						</span>
						{hasNewerRevision && !checkedLatest && <Tag color="blue">有新版本 V{latestTemplate?.revision}</Tag>}
						{canAlign && Boolean(diff?.addedColumns.length) && (
							<Tag color="blue">可新增 {diff?.addedColumns.length} 列</Tag>
						)}
						{canAlign && Boolean(diff?.widenedColumns.length) && (
							<Tag color={onlyFileTextExpansion ? "blue" : "orange"}>可放宽 {diff?.widenedColumns.length} 列类型</Tag>
						)}
					</Space>
				}
				description={
					<div className="space-y-1 text-sm">
						{aligning && <output className="block">正在核对目标表并按模板补齐…</output>}
						{loadFailed && <div>暂时无法读取模板最新版本。</div>}
						{!latestTemplate && !loadFailed && <div>正在读取模板最新版本…</div>}
						{hasOlderRevision && <div>读取到的模板版本低于任务参考版本，请刷新后核对。</div>}
						{latestTemplate && !checkedLatest && !diff && (
							<div>{checkingTarget ? "正在读取目标表结构…" : "暂时无法读取目标表结构，可按模板补齐时核对。"}</div>
						)}
						{latestTemplate && !hasOlderRevision && !checkedLatest && diff && !canAlign && (
							<div>已核对目标表结构，无需自动补齐。</div>
						)}
						{canAlign && diff?.addedColumns.length ? (
							<div>
								<Typography.Text strong>新增列：</Typography.Text>
								{diff.addedColumns
									.map((col) => `${col.name}${col.label ? `（${col.label}）` : ""} ${col.dataType}`)
									.join("、")}
							</div>
						) : null}
						{canAlign && diff?.widenedColumns.length ? (
							<div>
								<Typography.Text strong>放宽类型：</Typography.Text>
								{diff.widenedColumns.map((col) => `${col.name}：${col.beforeType} → ${col.afterType}`).join("、")}
							</div>
						) : null}
						{onlyFileTextExpansion && <div>文件仍按目标表字段的现有长度上限写入，超长内容需先扩容再导入。</div>}
						{!checkedLatest && Boolean(diff?.ignoredChanges.length) && (
							<div>有 {diff?.ignoredChanges.length} 项字段差异需人工核对，补齐会保留这些字段。</div>
						)}
						{unmapped.length > 0 && (
							<div>
								<Typography.Text strong>当前文件未映射模板字段 </Typography.Text>
								{unmapped
									.slice(0, 5)
									.map((column) => column.name)
									.join("、")}
								{unmapped.length > 5 ? ` 等 ${unmapped.length} 列` : ""}。
								补齐表结构后，仍需配置文件字段映射才会写入这些列。
								{onEdit && (
									<Button type="link" size="small" disabled={disabled || aligning} onClick={onEdit}>
										编辑字段映射
									</Button>
								)}
							</div>
						)}
					</div>
				}
				action={
					canAlign && (
						<Button
							type="primary"
							size="small"
							loading={aligning}
							disabled={disabled}
							onClick={() => void handleAlign()}
						>
							按模板补齐
						</Button>
					)
				}
			/>
		</Space>
	);
}
