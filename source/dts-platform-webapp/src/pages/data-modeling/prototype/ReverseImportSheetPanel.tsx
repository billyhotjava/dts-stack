import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { exportImportSheet, importImportSheet } from "./ReverseImportSpreadsheet";
import type { ImportWorksheetIdentity } from "./ReverseImportWorksheetIdentity";
import { ReverseImportWorksheetPanel } from "./ReverseImportWorksheetPanel";
/** Versioned per-model CSV. Only changed cells become overrides after an explicit review. */
export function ReverseImportSheetPanel({
	inspection,
	effective,
	context,
	onApply,
	identity,
	disabled,
}: {
	inspection: DbtArchiveInspection;
	effective: Record<string, ModelSpecImportSemanticOverride>;
	context: Pick<ModelingImportContext, "businessProcesses" | "dataMarts" | "subjectDomains"> & Partial<Pick<ModelingImportContext, "domains">>;
	onApply: (changes: Record<string, ModelSpecImportSemanticOverride>) => void;
	identity: ImportWorksheetIdentity;
	disabled?: boolean;
}) {
	return (
		<ReverseImportWorksheetPanel
			title="模型设置表"
			description="每个模型一行：类型、分层、业务名称、归属与发布密级。"
			fileName="model-settings.csv"
			version={JSON.stringify(identity)}
			disabled={disabled}
			download={() => exportImportSheet(inspection, effective, context, identity)}
			parse={(text) => {
				const result = importImportSheet(text, inspection, effective, context, identity);
				return result.ok
					? {
							ok: true,
							changes: result.changes,
							summary: `${Object.keys(result.changes).length} 个模型、${result.changedCells} 处修改`,
						}
					: result;
			}}
			onApply={onApply}
		/>
	);
}
