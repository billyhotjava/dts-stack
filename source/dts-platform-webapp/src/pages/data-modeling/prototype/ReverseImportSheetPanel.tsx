import { useRef, useState } from "react";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { Button } from "./PrototypePrimitives";
import { exportImportSheet, importImportSheet } from "./ReverseImportSpreadsheet";

/** S106 F2-T03: export the per-model settings to Excel-compatible CSV, edit in bulk, and upload them back. */
export function ReverseImportSheetPanel({
	inspection,
	effective,
	context,
	onApply,
}: {
	inspection: DbtArchiveInspection;
	effective: Record<string, ModelSpecImportSemanticOverride>;
	context: Pick<ModelingImportContext, "businessProcesses" | "dataMarts" | "subjectDomains">;
	onApply: (changes: Record<string, ModelSpecImportSemanticOverride>) => void;
}) {
	const input = useRef<HTMLInputElement>(null);
	const [errors, setErrors] = useState<string[]>([]);
	const [message, setMessage] = useState("");

	const download = () => {
		const blob = new Blob([exportImportSheet(inspection, effective, context)], { type: "text/csv;charset=utf-8" });
		const url = URL.createObjectURL(blob);
		const link = document.createElement("a");
		link.href = url;
		link.download = `${inspection.package.dbt?.projectName || "dbt"}-import-settings.csv`;
		document.body.appendChild(link);
		link.click();
		link.remove();
		URL.revokeObjectURL(url);
	};

	const upload = async (file: File | undefined) => {
		if (!file) return;
		setErrors([]);
		setMessage("");
		if (file.size > 20 * 1024 * 1024) {
			setErrors(["文件超过 20 MiB"]);
			return;
		}
		const result = importImportSheet(await file.text(), inspection, effective, context);
		if (!result.ok) {
			setErrors(result.errors);
			return;
		}
		onApply(result.changes);
		setMessage(`已应用 ${Object.keys(result.changes).length} 个模型的 ${result.changedCells} 处修改，这些模型已改为单项设置。`);
	};

	return (
		<section aria-label="表格批量修改" className="dmx-import-batch-settings">
			<h4>表格批量修改</h4>
			<p>导出当前设置为 CSV（可用 Excel 编辑），修改后上传：只有与当前值不同的单元格生效；任一行有误时整份不生效并逐行列出原因。</p>
			<Button onClick={download}>导出 CSV</Button>
			<Button onClick={() => input.current?.click()}>上传修改后的 CSV</Button>
			<input
				accept=".csv,text/csv"
				aria-label="上传导入设置 CSV"
				hidden
				onChange={(event) => {
					void upload(event.target.files?.[0]);
					event.target.value = "";
				}}
				ref={input}
				type="file"
			/>
			{message ? <p role="status">{message}</p> : null}
			{errors.length ? (
				<pre className="dmx-table-issues" role="alert">
					{errors.slice(0, 50).join("\n")}
					{errors.length > 50 ? `\n……共 ${errors.length} 处错误` : ""}
				</pre>
			) : null}
		</section>
	);
}
