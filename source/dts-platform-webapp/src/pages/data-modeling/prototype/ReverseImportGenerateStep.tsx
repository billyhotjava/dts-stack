import { useState } from "react";
import type {
	ModelSpecImportConflictResolution,
	ModelSpecImportFieldResolution,
	ModelSpecImportPreview,
} from "@/api/modelSpecImportApi";
import { Button, Status } from "./PrototypePrimitives";
import { type FieldResolutions, fieldResolutionsChanged } from "./ReverseImportChangeSummary";
import { PreviewItemsTable } from "./ReverseImportPreviewItemsTable";
import type { PreviewDomain } from "./ReverseImportPreviewScope";
import { ReverseImportRetirements } from "./ReverseImportRetirements";
import { ReverseImportSection } from "./ReverseImportSection";

function countDomainIssueItems(preview: ModelSpecImportPreview): number {
	return preview.items.filter(
		(item) =>
			item.issues.some(
				(issue) =>
					issue.code === "MODEL_SPEC_DOMAIN_REQUIRED" ||
					issue.code === "MODEL_IMPORT_DOMAIN_KEY_UNMAPPED" ||
					(issue.code === "MODEL_IMPORT_CONVERSION_BLOCKED" &&
						(issue.fieldPath?.includes("domainMappings") || issue.message?.includes("数据域"))),
			) ||
			(item.proposedModelSpec != null && !String(item.proposedModelSpec.domainId || "").trim()),
	).length;
}

export function GenerateStep({
	preview,
	domains = [],
	conflictResolutions,
	onConflictResolution,
	fieldResolutions,
	onFieldResolution,
	onRepreview,
	onApplyDomainAndRepreview,
	canRepreviewWithDomain = false,
	repreviewing,
	requestedSelection,
	selected,
	planId,
	projectKey,
	canMaintain,
}: {
	preview: ModelSpecImportPreview;
	domains?: readonly PreviewDomain[];
	conflictResolutions: Record<string, ModelSpecImportConflictResolution>;
	onConflictResolution: (id: string, value: ModelSpecImportConflictResolution) => void;
	fieldResolutions: FieldResolutions;
	onFieldResolution: (id: string, path: string, value: ModelSpecImportFieldResolution) => void;
	onRepreview?: () => void;
	onApplyDomainAndRepreview?: (domainId: string) => void;
	canRepreviewWithDomain?: boolean;
	repreviewing: boolean;
	requestedSelection: string[];
	selected: string[];
	planId: string;
	projectKey: string;
	canMaintain: boolean;
}) {
	const [quickDomainId, setQuickDomainId] = useState("");
	const domainIssueCount = countDomainIssueItems(preview);
	const effectiveQuickDomainId = domains.some((domain) => domain.domainId === quickDomainId) ? quickDomainId : "";
	return (
		<>
			<div className="dmx-wizard-heading">
				<div>
					<h3>导入预览</h3>
				</div>
				<Status tone={preview.summary.blocked ? "danger" : "success"}>
					可处理 {preview.summary.ready} / {preview.summary.total}
				</Status>
			</div>
			<div className="dmx-summary-line">
				<Status tone="success">新建 {preview.summary.create}</Status>
				<Status tone="info">更新 {preview.summary.update}</Status>
				<Status>跳过 {preview.summary.skip}</Status>
				<Status tone={preview.summary.conflict ? "warning" : "neutral"}>冲突 {preview.summary.conflict}</Status>
				<Status tone={preview.summary.blocked ? "danger" : "neutral"}>阻断 {preview.summary.blocked}</Status>
			</div>
			{domainIssueCount > 0 && canMaintain && onApplyDomainAndRepreview ? (
				<section aria-label="补充数据域并重新预览" className="dmx-import-batch-settings">
					<h4>补充数据域并重新预览</h4>
					{canRepreviewWithDomain ? (
						<>
							<p>当前预览中有 {domainIssueCount} 个模型缺少有效数据域，可直接选择目标数据域并重新生成预览。</p>
							<div className="dmx-mapping-grid">
								<label>
									<span>目标数据域</span>
									<select
										aria-label="指定数据域并重新预览"
										disabled={repreviewing || !domains.length}
										value={effectiveQuickDomainId}
										onChange={(event) => setQuickDomainId(event.target.value)}
									>
										<option value="">{domains.length ? "请选择数据域" : "暂无可用数据域"}</option>
										{domains.map((domain) => (
											<option key={domain.domainId} value={domain.domainId}>
												{domain.name || domain.code || domain.domainId}
											</option>
										))}
									</select>
								</label>
							</div>
							<Button
								disabled={!effectiveQuickDomainId || repreviewing}
								primary
								onClick={() => onApplyDomainAndRepreview(effectiveQuickDomainId)}
							>
								{repreviewing ? "正在预览…" : "应用数据域并重新预览"}
							</Button>
							{!domains.length ? (
								<output>当前未读取到可用数据域，请先在数据架构中维护并启用数据域后重试。</output>
							) : null}
						</>
					) : (
						<output>
							当前预览中有 {domainIssueCount} 个模型缺少有效数据域，请重新上传 dbt 包并在“确认模型信息”中选择有效数据域后生成预览。
						</output>
					)}
				</section>
			) : null}
			{preview.summary.notIncluded?.length ? (
				// Imported earlier from the same dbt project; they stay as they are unless dts_retire.yml retires them.
				<ReverseImportSection
					title={`本包未包含的已导入模型（${preview.summary.notIncluded.length} 个）`}
					summary="保持不变，不会下线"
					defaultOpen={false}
				>
					<pre className="dmx-table-issues">{preview.summary.notIncluded.join("\n")}</pre>
				</ReverseImportSection>
			) : null}
			<ReverseImportRetirements
				canMaintain={canMaintain}
				declared={preview.summary.retireDeclared || []}
				planId={planId}
				projectKey={projectKey}
			/>
			{fieldResolutionsChanged(preview, fieldResolutions) ? (
				<p role="alert">
					治理字段的选择已修改，重新预览后生效。{" "}
					{onRepreview ? (
						<Button disabled={repreviewing} onClick={onRepreview}>
							{repreviewing ? "预览中…" : "按所选重新预览"}
						</Button>
					) : null}
				</p>
			) : null}
			<PreviewItemsTable
				key={preview.runId}
				domains={domains}
				conflictResolutions={conflictResolutions}
				onConflictResolution={onConflictResolution}
				fieldResolutions={fieldResolutions}
				onFieldResolution={onFieldResolution}
				preview={preview}
				requestedSelection={requestedSelection}
				selected={selected}
			/>
		</>
	);
}
