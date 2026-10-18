import Papa from "papaparse";
import type { ModelSpecImportApplyResult } from "@/api/modelSpecImportApi";
import { protect } from "../ReverseImportSpreadsheet";

export const RESULT_COLUMNS = [
	"unique_id",
	"status",
	"model_spec_id",
	"revision",
	"issue_codes",
	"issue_messages",
] as const;

/** S106 F4-T03: per-model apply results as Excel-compatible CSV (UTF-8 BOM, formula cells escaped, as F2-T03). */
export function exportApplyResultsCsv(items: ModelSpecImportApplyResult["items"]): string {
	const rows = items.map((item) =>
		[
			item.dbtUniqueId,
			item.status,
			item.modelSpecId || "",
			item.revision ? String(item.revision) : "",
			(item.issues || []).map((issue) => issue.code).join(" "),
			(item.issues || []).map((issue) => issue.message).join("；"),
		].map(protect),
	);
	return `﻿${Papa.unparse({ fields: [...RESULT_COLUMNS], data: rows })}`;
}
