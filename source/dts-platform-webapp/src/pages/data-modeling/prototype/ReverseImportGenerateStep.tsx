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
export function GenerateStep({
	preview,
	domains,
	conflictResolutions,
	onConflictResolution,
	fieldResolutions,
	onFieldResolution,
	onRepreview,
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
	repreviewing: boolean;
	requestedSelection: string[];
	selected: string[];
	planId: string;
	projectKey: string;
	canMaintain: boolean;
}) {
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
