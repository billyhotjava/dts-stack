import { useMemo, useState } from "react";
import type {
	ModelSpecImportConflictResolution,
	ModelSpecImportFieldResolution,
	ModelSpecImportPreview,
} from "@/api/modelSpecImportApi";
import { type CompactColumns, CompactTable } from "@/components/table";
import { ReverseImportModelContent } from "./ReverseImportModelContent";
import { Button, Status } from "./PrototypePrimitives";
import {
	changeSummaryLines,
	type FieldResolutions,
	governanceConflictLabel,
	governanceValue,
} from "./ReverseImportChangeSummary";
import { useImportListPaging } from "./ReverseImportLargeList";
import {
	EMPTY_PREVIEW_SCOPE,
	filterPreviewScope,
	type PreviewDomain,
	previewScopeLabels,
	previewScopeOptions,
} from "./ReverseImportPreviewScope";
import { ReverseImportSqlComparison } from "./ReverseImportSqlComparison";
import { importActionLabel, importConversionModeLabel } from "./ReverseImportLabels";
import { issueText } from "./ReverseModelingIssueText";
import { SuggestedIngestionActionButton } from "./SuggestedIngestionActionButton";
import { extractSuggestedIngestionRouteFromText } from "./services/planningProjectionService";

export function PreviewItemsTable({
	preview,
	domains = [],
	selected,
	requestedSelection,
	conflictResolutions,
	onConflictResolution,
	fieldResolutions,
	onFieldResolution,
}: {
	preview: ModelSpecImportPreview;
	domains?: readonly PreviewDomain[];
	selected: string[];
	requestedSelection: string[];
	conflictResolutions: Record<string, ModelSpecImportConflictResolution>;
	onConflictResolution: (id: string, value: ModelSpecImportConflictResolution) => void;
	fieldResolutions: FieldResolutions;
	onFieldResolution: (id: string, path: string, value: ModelSpecImportFieldResolution) => void;
}) {
	const [scope, setScope] = useState(EMPTY_PREVIEW_SCOPE);
	const options = useMemo(() => previewScopeOptions(preview.items, domains), [preview.items, domains]);
	const [sqlItem, setSqlItem] = useState("");
	const rows = useMemo(
		() => filterPreviewScope(preview.items, scope).map((item) => ({ key: item.dbtUniqueId, item })),
		[preview.items, scope],
	);
	const columns = useMemo<CompactColumns<(typeof rows)[number]>>(
		() => [
			{ title: "对象", key: "object", render: (_, { item }) => item.dbtUniqueId },
			{ title: "数据域", key: "domain", render: (_, { item }) => previewScopeLabels(item, domains).domain },
			{ title: "目标分层", key: "layer", render: (_, { item }) => previewScopeLabels(item, domains).layer },
			{
				title: "选择来源",
				key: "selection",
				render: (_, { item }) => (
					<Status
						tone={
							!selected.includes(item.dbtUniqueId)
								? "danger"
								: requestedSelection.includes(item.dbtUniqueId)
									? "info"
									: "warning"
						}
					>
						{!selected.includes(item.dbtUniqueId)
							? "不可应用"
							: requestedSelection.includes(item.dbtUniqueId)
								? "用户选择"
								: "依赖闭包补充"}
					</Status>
				),
			},
			{
				title: "动作",
				key: "action",
				render: (_, { item }) => (
					<Status tone={item.action === "BLOCKED" ? "danger" : item.action === "CONFLICT" ? "warning" : "info"}>
						{importActionLabel(item.action)}
					</Status>
				),
			},
			{
				title: "转换模式",
				key: "conversionMode",
				render: (_, { item }) => importConversionModeLabel(item.conversionMode),
			},
			{
				title: "变化",
				key: "changes",
				render: (_, { item }) => {
					const lines = changeSummaryLines(item.changeSummary);
					const conflicts = item.changeSummary?.governanceConflicts || [];
					if (!lines.length && !conflicts.length) return "—";
					return (
						<>
							{lines.length ? <pre className="dmx-table-issues">{lines.join("\n")}</pre> : null}
							{item.changeSummary?.implementationChanged ? (
								<Button onClick={() => setSqlItem(item.dbtUniqueId)}>SQL 对比</Button>
							) : null}
							{conflicts.map((conflict) => (
								<label className="dmx-governance-conflict" key={conflict.path}>
									<span>
										{governanceConflictLabel(conflict.path)}：平台 {governanceValue(conflict.current)}，包{" "}
										{governanceValue(conflict.incoming)}
									</span>
									<select
										aria-label={`${item.dbtUniqueId} ${governanceConflictLabel(conflict.path)}`}
										onChange={(event) =>
											onFieldResolution(
												item.dbtUniqueId,
												conflict.path,
												event.target.value as ModelSpecImportFieldResolution,
											)
										}
										value={fieldResolutions[item.dbtUniqueId]?.[conflict.path] || conflict.resolution}
									>
										<option value="KEEP_CURRENT">保留平台值</option>
										<option value="ACCEPT_INCOMING">采用包值</option>
									</select>
								</label>
							))}
						</>
					);
				},
			},
			{
				title: "冲突处理",
				key: "conflict",
				render: (_, { item }) =>
					item.action === "CONFLICT" ? (
						<select
							onChange={(event) => {
								const value = event.target.value as ModelSpecImportConflictResolution;
								// S106 F5-T02: overwriting a platform-maintained model and returning it offline is confirmed and audited.
								if (
									value === "ACCEPT_INCOMING" &&
									item.issues.some((issue) => issue.code === "MODEL_IMPORT_PLATFORM_MAINTAINED") &&
									!window.confirm(
										"该模型已转为平台维护。采用导入版本会以包内容覆盖平台修改，并恢复为离线维护；该操作会记录审计。是否继续？",
									)
								) {
									return;
								}
								onConflictResolution(item.dbtUniqueId, value);
							}}
							value={conflictResolutions[item.dbtUniqueId] || "KEEP_CURRENT"}
						>
							<option value="KEEP_CURRENT">保留当前</option>
							<option value="ACCEPT_INCOMING">采用导入版本</option>
							<option value="CANCEL">取消该对象</option>
						</select>
					) : (
						"—"
					),
			},
			{
				title: "导入内容",
				key: "content",
				render: (_, { item }) => <ReverseImportModelContent item={item} />,
			},
			{
				title: "原因与处理建议",
				key: "issues",
				render: (_, { item }) => {
					const outsideTargetRoute = (item.issues || [])
						.filter((issue) => issue.code === "MODEL_IMPORT_SOURCE_OUTSIDE_EXECUTION_TARGET")
						.map((issue) => extractSuggestedIngestionRouteFromText(issue.recoveryAction))
						.find((route): route is string => Boolean(route));
					return (
						<>
							<pre className="dmx-table-issues">{issueText(item.issues)}</pre>
							{outsideTargetRoute ? (
								<div style={{ marginTop: 6 }}>
									<SuggestedIngestionActionButton recommendedRoute={outsideTargetRoute} />
								</div>
							) : null}
						</>
					);
				},
			},
		],
		[
			conflictResolutions,
			fieldResolutions,
			onConflictResolution,
			onFieldResolution,
			requestedSelection,
			selected,
			domains,
		],
	);
	const list = useImportListPaging(
		rows,
		({ item }) => [
			item.dbtUniqueId,
			item.action,
			importActionLabel(item.action),
			item.conversionMode,
			importConversionModeLabel(item.conversionMode),
			typeof item.proposedModelSpec?.businessName === "string" ? item.proposedModelSpec.businessName : "",
			previewScopeLabels(item, domains).domain,
			previewScopeLabels(item, domains).layer,
			...(item.issues || []).map((issue) => issue.code),
		],
		{
			alwaysFilter: true,
			resetKey: [preview.runId, scope.domain, scope.layer, scope.changedOnly].join(":"),
		},
	);
	return (
		<>
			<div className="dmx-mapping-grid">
				<label>
					<span>数据域</span>
					<select
						aria-label="按数据域筛选预览"
						value={scope.domain}
						onChange={(event) => setScope((current) => ({ ...current, domain: event.target.value }))}
					>
						<option value="">全部数据域</option>
						{options.domains.map((option) => (
							<option key={option.value} value={option.value}>
								{option.label}
							</option>
						))}
					</select>
				</label>
				<label>
					<span>目标分层</span>
					<select
						aria-label="按分层筛选预览"
						value={scope.layer}
						onChange={(event) => setScope((current) => ({ ...current, layer: event.target.value }))}
					>
						<option value="">全部分层</option>
						{options.layers.map((option) => (
							<option key={option.value} value={option.value}>
								{option.label}
							</option>
						))}
					</select>
				</label>
			</div>
			<label>
				<input
					checked={scope.changedOnly}
					onChange={(event) => setScope((current) => ({ ...current, changedOnly: event.target.checked }))}
					type="checkbox"
				/>{" "}
				只看有变化的模型（隐藏未变化的 SKIP）
			</label>
			<p>
				显示 {list.rows.length} / {preview.items.length} 个模型
			</p>
			{list.filter}
			<CompactTable columns={columns} dataSource={list.rows} pagination={list.pagination} rowKey="key" />
			{sqlItem ? (
				<ReverseImportSqlComparison dbtUniqueId={sqlItem} onClose={() => setSqlItem("")} runId={preview.runId} />
			) : null}
		</>
	);
}
