import { Check } from "lucide-react";
import { useMemo } from "react";
import type { ModelSpecImportApplyResult, ModelSpecImportPreview } from "@/api/modelSpecImportApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { ReverseImportModelContent } from "./ReverseImportModelContent";
import { Button, Status } from "./PrototypePrimitives";
import { importedModelIdsForBuild } from "./ReverseImportChangeSummary";
import { useImportListPaging } from "./ReverseImportLargeList";
import { importResultStatusLabel } from "./ReverseImportLabels";
import { issueText } from "./ReverseModelingIssueText";
import { exportApplyResultsCsv } from "./services/importResultExport";
import { importResultPresentation } from "./services/importResultPresentation";
import { isAdvancedDbtImportResult } from "./services/reverseModelingInspection";
export function CompleteStep({
	preview,
	result,
	onOpenAdvanced,
	onOpenWorkbench,
	onBuildImported,
	onCancelApply,
}: {
	preview: ModelSpecImportPreview | null;
	result: ModelSpecImportApplyResult;
	onOpenAdvanced: (modelSpecId: string) => void;
	onOpenWorkbench: () => void;
	onBuildImported?: (modelSpecIds: string[]) => void;
	onCancelApply?: () => void;
}) {
	const summary = result.overallRun?.summary || result.summary;
	const items = result.overallRun?.items || result.items;
	const presentation = importResultPresentation(result);
	return (
		<div className="dmx-complete-result">
			<span>
				<Check size={28} />
			</span>
			<h3>{presentation.title}</h3>
			{presentation.description ? <p>{presentation.description}</p> : null}
			<div className="dmx-summary-line">
				<Status tone="success">成功 {summary.succeeded}</Status>
				<Status tone="info">新建 {summary.created}</Status>
				<Status tone="info">更新 {summary.updated}</Status>
				<Status>跳过 {summary.skipped}</Status>
				<Status tone={summary.failed ? "danger" : "neutral"}>失败 {summary.failed}</Status>
				<Status tone={summary.blocked ? "danger" : "neutral"}>阻断 {summary.blocked}</Status>
			</div>
			{onCancelApply && result.status === "RUNNING" ? (
				<p>
					<Button onClick={onCancelApply} title="已开始的模型会完成，尚未开始的模型标为已取消，之后可重试继续">
						取消应用
					</Button>
				</p>
			) : null}
			{items.length ? <CompleteItemsTable items={items} onOpenAdvanced={onOpenAdvanced} preview={preview} /> : null}
			{items.length && result.status !== "RUNNING" ? (
				<Button
					onClick={() => {
						const blob = new Blob([exportApplyResultsCsv(items)], { type: "text/csv;charset=utf-8" });
						const url = URL.createObjectURL(blob);
						const link = document.createElement("a");
						link.href = url;
						link.download = `import-result-${preview?.runId || "run"}.csv`;
						document.body.appendChild(link);
						link.click();
						link.remove();
						URL.revokeObjectURL(url);
					}}
				>
					导出结果 CSV
				</Button>
			) : null}
			<Button disabled={!presentation.canOpenWorkbench} onClick={onOpenWorkbench}>
				打开模型工作台
			</Button>
			{onBuildImported && result.status !== "RUNNING" && importedModelIdsForBuild(items).length ? (
				<Button onClick={() => onBuildImported(importedModelIdsForBuild(items))} primary>
					构建本次导入的 {importedModelIdsForBuild(items).length} 个模型
				</Button>
			) : null}
		</div>
	);
}

function CompleteItemsTable({
	items,
	preview,
	onOpenAdvanced,
}: {
	items: ModelSpecImportApplyResult["items"];
	preview: ModelSpecImportPreview | null;
	onOpenAdvanced: (modelSpecId: string) => void;
}) {
	const rows = useMemo(
		() => items.map((item) => ({ key: `${item.sequence || 0}-${item.dbtUniqueId}`, item })),
		[items],
	);
	const columns = useMemo<CompactColumns<(typeof rows)[number]>>(
		() => [
			{ title: "对象", key: "object", render: (_, { item }) => item.dbtUniqueId },
			{
				title: "结果",
				key: "status",
				render: (_, { item }) => (
					<Status tone={["FAILED", "BLOCKED"].includes(item.status) ? "danger" : "success"}>
						{importResultStatusLabel(item.status)}
					</Status>
				),
			},
			{
				title: "模型",
				key: "modelSpecId",
				render: (_, { item }) => item.modelSpecId || "—",
			},
			{
				title: "版本",
				key: "revision",
				render: (_, { item }) => (item.revision ? `r${item.revision}` : "—"),
			},
			{
				title: "失败原因",
				key: "issues",
				render: (_, { item }) => <pre className="dmx-table-issues">{issueText(item.issues)}</pre>,
			},
			{
				title: "后续操作",
				key: "actions",
				render: (_, { item }) => (
					<>
						<ReverseImportModelContent
							item={preview?.items.find((candidate) => candidate.dbtUniqueId === item.dbtUniqueId)}
							failureIssues={item.issues}
						/>
						{isAdvancedDbtImportResult(preview, item) && item.modelSpecId ? (
							<Button onClick={() => item.modelSpecId && onOpenAdvanced(item.modelSpecId)}>进入模型代码模式</Button>
						) : null}
					</>
				),
			},
		],
		[onOpenAdvanced, preview],
	);
	const list = useImportListPaging(rows, ({ item }) => [
		item.dbtUniqueId,
		item.status,
		importResultStatusLabel(item.status),
		item.modelSpecId,
		...(item.issues || []).map((issue) => issue.code),
	]);
	return (
		<div className="dmx-table-scroll">
			{list.filter}
			<CompactTable columns={columns} dataSource={list.rows} pagination={list.pagination} rowKey="key" />
		</div>
	);
}
