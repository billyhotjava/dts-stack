import type { IngestionTaskDTO } from "@/api/ingestion";
import type { OdsTemplateRef } from "@/api/odsTemplateApi";

export function isModelBoundAccess(task: IngestionTaskDTO): boolean {
	return Boolean(task.destinationConfig?.modelTarget);
}

/** Extract informational ODS template reference stored on destinationConfig without exposing raw config in detail pages. */
export function extractOdsTemplateRef(task?: IngestionTaskDTO | null): OdsTemplateRef | null {
	const raw = task?.destinationConfig?.odsTemplateRef;
	if (!raw || typeof raw !== "object") return null;
	const ref = raw as Record<string, unknown>;
	const templateId = typeof ref.templateId === "string" ? ref.templateId.trim() : "";
	const templateCode = typeof ref.templateCode === "string" ? ref.templateCode.trim() : "";
	const tableName = typeof ref.tableName === "string" ? ref.tableName.trim() : "";
	const revision = Number(ref.revision);
	if (!templateId || !tableName) return null;
	return {
		templateId,
		templateCode: templateCode || tableName,
		tableName,
		revision: Number.isFinite(revision) && revision > 0 ? revision : 1,
	};
}

/** Extract saved writer fields for the file mapping summary. */
export function extractTaskFileColumns(
	task?: IngestionTaskDTO | null,
): Array<{ name: string; type?: string; length?: number; precision?: number; scale?: number }> {
	const savedColumns = task?.sourceConfig?._fileColumns;
	const cols = Array.isArray(savedColumns) ? savedColumns : task?.sourceConfig?._fileLanding?.columns;
	if (!Array.isArray(cols)) return [];
	return cols
		.filter((col): col is Record<string, unknown> => Boolean(col && typeof col === "object"))
		.map((col) => ({
			name: [col.safeName, col.name, col.label].find((value): value is string => typeof value === "string" && Boolean(value.trim()))?.trim() || "",
			type: typeof col.type === "string" ? col.type.trim() : undefined,
			length: typeof col.length === "number" ? col.length : undefined,
			precision: typeof col.precision === "number" ? col.precision : undefined,
			scale: typeof col.scale === "number" ? col.scale : undefined,
		}))
		.filter((col) => Boolean(col.name));
}

/** Only project business identifiers; never return connection configuration. */
export function accessTargetMappings(task?: IngestionTaskDTO | null) {
	if (!task) return [];
	const bound = task.destinationConfig?.modelTarget;
	if (bound?.tableName && bound?.schemaName) {
		return [{ key: "model", source: String(task.sourceConfig?._originalName || "接入资源"), target: `${bound.schemaName}.${bound.tableName}` }];
	}
	if (task.tableMapping?.length) {
		return task.tableMapping.map((mapping, index) => ({
			key: `${mapping.source || "source"}-${mapping.target || "target"}-${index}`,
			source: mapping.source || "未记录",
			target: mapping.target || "未记录",
		}));
	}
	const fileTarget = task.sourceConfig?._fileLanding?.targetTable;
	return fileTarget ? [{ key: "file", source: String(task.sourceConfig?._originalName || "文件"), target: String(fileTarget) }] : [];
}
