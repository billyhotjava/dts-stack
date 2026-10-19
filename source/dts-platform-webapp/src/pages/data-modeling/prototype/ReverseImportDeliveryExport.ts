import type { ImportDeliveryRow } from "@/api/modelImportDeliveryApi";

export function exportImportDelivery(rows: ImportDeliveryRow[]) {
	const cell = (raw: unknown) => {
		const text = String(raw ?? "");
		const safe = /^[=+@\-\t\r]/.test(text) ? `'${text}` : text;
		return `"${safe.replace(/"/g, '""')}"`;
	};
	const columns: (keyof ImportDeliveryRow)[] = [
		"uniqueId",
		"name",
		"layer",
		"domainId",
		"classification",
		"importStatus",
		"currentRevision",
		"buildStatus",
		"builtRevision",
		"publishedRevision",
		"excluded",
		"buildMessage",
	];
	const csv = [columns, ...rows.map((row) => columns.map((column) => row[column]))]
		.map((row) => row.map(cell).join(","))
		.join("\r\n");
	const url = URL.createObjectURL(new Blob([`\uFEFF${csv}`], { type: "text/csv;charset=utf-8" }));
	const anchor = document.createElement("a");
	anchor.href = url;
	anchor.download = "模型批次进度.csv";
	anchor.click();
	setTimeout(() => URL.revokeObjectURL(url), 0);
}
