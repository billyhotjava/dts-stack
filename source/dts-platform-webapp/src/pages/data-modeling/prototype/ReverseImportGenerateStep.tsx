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
					<p>这是服务端预检查结果；应用后只生成或更新草稿，不自动发布和构建。</p>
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
				<section className="dmx-import-batch-settings" aria-label="本包未包含的模型">
					<h4>本包未包含（{preview.summary.notIncluded.length} 个）</h4>
					<p>
						这些模型此前由同一 dbt 项目导入到当前规划，本次包中没有。它们不会被修改或下线；如需下线，请在包内用
						dts_retire.yml 显式声明。
					</p>
					<pre className="dmx-table-issues">{preview.summary.notIncluded.join("\n")}</pre>
				</section>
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
