import { useEffect, useMemo, useState } from "react";
import type {
	DbtArchiveInspection,
	ImportSourceClassification,
	ModelSpecImportSemanticOverride,
} from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { Button } from "./PrototypePrimitives";
import { importClassificationFloors } from "./ReverseImportClassificationFloors";
import { classificationGroups, classificationScope } from "./ReverseImportClassificationScope";
import { ReverseImportFieldConfirmation } from "./ReverseImportFieldConfirmation";
import { exportFieldLevelSheet, importFieldLevelSheet } from "./ReverseImportFieldLevelSheet";
import { exportKeyMappingSheet, importKeyMappingSheet } from "./ReverseImportKeyMappingSheet";
import type { ImportKeyMappings } from "./ReverseImportKeyMappings";
import { ReverseImportSheetPanel } from "./ReverseImportSheetPanel";
import type { ImportField } from "./ReverseImportValueSources";
import { ReverseImportWorksheetPanel } from "./ReverseImportWorksheetPanel";
import { requiredImportSources } from "./services/importSourceMapping";

export function ReverseImportWorksheets({
	inspection,
	effective,
	context,
	onApply,
	keyMappings,
	onKeyMappings,
	sourceMappings,
	selected,
	planId,
	runId = "",
	previewHash = "",
}: {
	inspection: DbtArchiveInspection;
	effective: Record<string, ModelSpecImportSemanticOverride>;
	context: ModelingImportContext;
	onApply: (changes: Record<string, ModelSpecImportSemanticOverride>, fields?: ImportField[]) => void;
	keyMappings: ImportKeyMappings;
	onKeyMappings: (mappings: ImportKeyMappings) => void;
	sourceMappings: Record<string, string>;
	selected: string[];
	planId: string;
	runId?: string;
	previewHash?: string;
}) {
	const [facts, setFacts] = useState<ImportSourceClassification[]>([]);
	const [loading, setLoading] = useState(false),
		[error, setError] = useState("");
	const [group, setGroup] = useState("");
	const [refresh, setRefresh] = useState(0);
	const fieldInspection = useMemo(
		() => classificationScope(inspection, effective, selected, group),
		[inspection, effective, selected, group],
	);
	const requested = useMemo(
		() =>
			[
				...new Set(
					requiredImportSources(inspection.package, selected)
						.map(([id]) => sourceMappings[id])
						.filter(Boolean),
				),
			].sort(),
		[inspection, selected, sourceMappings],
	);
	const request = useMemo(
		() => ({ planId, ids: requested, sources: context.sources, refresh }),
		[planId, requested, context.sources, refresh],
	);
	useEffect(() => {
		let active = true;
		setFacts([]);
		setError("");
		if (!request.planId || !request.ids.length) {
			setLoading(false);
			return;
		}
		setLoading(true);
		void (async () => {
			try {
				const { getImportSourceClassifications } = await import("@/api/modelSpecImportApi");
				const values: ImportSourceClassification[] = [];
				for (let i = 0; i < request.ids.length; i += 200) {
					if (!active) return;
					values.push(...(await getImportSourceClassifications(request.planId, request.ids.slice(i, i + 200))));
				}
				if (active) setFacts(values);
			} catch {
				if (active) setError("上游封存密级读取失败，请重试；空白不代表公开，发布时仍需通过密级校验。");
			} finally {
				if (active) setLoading(false);
			}
		})();
		return () => {
			active = false;
		};
	}, [request]);
	const floors = useMemo(
		() => importClassificationFloors(inspection, context.sources, sourceMappings, facts),
		[inspection, context.sources, sourceMappings, facts],
	);
	const snapshot = JSON.stringify([
		inspection.package.packageChecksum,
		planId,
		runId,
		previewHash,
		effective,
		keyMappings,
		sourceMappings,
		selected,
		context,
		floors,
		group,
	]);
	const revision = useMemo(
		() => ({ snapshot, value: `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}` }),
		[snapshot],
	);
	const identity = {
		packageChecksum: inspection.package.packageChecksum,
		planId,
		runId,
		previewHash,
		configurationVersion: revision.value,
	};
	const version = JSON.stringify(identity);
	const groups = useMemo(() => classificationGroups(inspection, effective), [inspection, effective]);
	// Rendered inside the confirm step's collapsed 高级选项 section.
	return (
		<>
			<ReverseImportFieldConfirmation
				inspection={fieldInspection}
				effective={effective}
				floors={floors}
				version={version}
				disabled={loading}
				onApply={onApply}
			>
				<label>
					<span>范围（{fieldInspection.package.models.length} 个模型）</span>
					<select aria-label="字段密级范围" value={group} onChange={(event) => setGroup(event.target.value)}>
						<option value="">全部已勾选模型</option>
						{group && !groups.some((option) => option.value === group) ? (
							<option value={group}>原分组已不在当前包中，请重新选择</option>
						) : null}
						{groups.map((option) => (
							<option key={option.value} value={option.value}>
								{option.label}
							</option>
						))}
					</select>
				</label>
			</ReverseImportFieldConfirmation>
			{loading ? <output>正在核对上游封存密级…</output> : null}
			{error ? (
				<div className="dmx-import-pending">
					<p role="alert">{error}</p>
					<Button onClick={() => setRefresh((current) => current + 1)}>重新读取上游密级</Button>
				</div>
			) : null}
			<section aria-label="表格批量编辑" className="dmx-import-sheets">
				<h4>表格批量编辑（CSV）</h4>
				<ReverseImportSheetPanel
					inspection={inspection}
					effective={effective}
					context={context}
					identity={identity}
					disabled={loading}
					onApply={onApply}
				/>
				<ReverseImportWorksheetPanel
					title="键映射表"
					fileName="key-mappings.csv"
					version={version}
					disabled={loading}
					download={() => exportKeyMappingSheet(inspection, keyMappings, context, identity)}
					parse={(text) => {
						const result = importKeyMappingSheet(text, inspection, keyMappings, context, identity);
						return result.ok
							? { ok: true, changes: result.mappings, summary: `${result.changedKeys} 个键映射修改` }
							: result;
					}}
					onApply={onKeyMappings}
				/>
				<ReverseImportWorksheetPanel
					title="字段密级表"
					fileName="field-classifications.csv"
					version={version}
					disabled={loading}
					download={() => exportFieldLevelSheet(fieldInspection, effective, floors, identity)}
					parse={(text) => {
						const result = importFieldLevelSheet(text, fieldInspection, effective, floors, identity);
						return result.ok
							? {
									ok: true,
									changes: result.changes,
									summary: `${Object.keys(result.changes).length} 个模型、${result.changedFields} 个字段密级修改`,
								}
							: result;
					}}
					onApply={onApply}
				/>
			</section>
		</>
	);
}
