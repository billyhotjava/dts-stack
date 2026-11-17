import { useRef, useState } from "react";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import { Button } from "./PrototypePrimitives";
import { exportSourceMappingSheet, importSourceMappingSheet } from "./services/importSourceMappingCsv";

/** S106 F3-T01: export the required sources as a mapping sheet, fill in asset keys, and upload them back. */
export function ReverseImportSourceMappingSheet({
	fileName,
	relations,
	sources,
	mappings,
	onApply,
}: {
	fileName: string;
	relations: Array<readonly [string, string, string?]>;
	sources: WarehousePlanSourceBindingView[];
	mappings: Record<string, string>;
	onApply: (applied: Record<string, string>) => void;
}) {
	const input = useRef<HTMLInputElement>(null);
	const [errors, setErrors] = useState<string[]>([]);
	const [message, setMessage] = useState("");

	const download = () => {
		const blob = new Blob([exportSourceMappingSheet(relations, sources, mappings)], { type: "text/csv;charset=utf-8" });
		const url = URL.createObjectURL(blob);
		const link = document.createElement("a");
		link.href = url;
		link.download = `${fileName}-source-mappings.csv`;
		document.body.appendChild(link);
		link.click();
		link.remove();
		URL.revokeObjectURL(url);
	};

	const upload = async (file: File | undefined) => {
		if (!file) return;
		setErrors([]);
		setMessage("");
		if (file.size > 5 * 1024 * 1024) {
			setErrors(["文件超过 5 MiB"]);
			return;
		}
		const result = importSourceMappingSheet(await file.text(), relations, sources, mappings);
		if (!result.ok) {
			setErrors(result.errors);
			return;
		}
		onApply(result.applied);
		const applied = Object.keys(result.applied).length;
		setMessage(
			`已按映射表设置 ${applied} 个来源。` +
				(result.keptExisting.length
					? `${result.keptExisting.length} 个来源已在页面上选择了其他来源，保留页面选择：${result.keptExisting.slice(0, 20).join("、")}${result.keptExisting.length > 20 ? " 等" : ""}。`
					: ""),
		);
	};

	if (!relations.length) return null;
	return (
		<section aria-label="来源映射表" className="dmx-import-sheet">
			<div className="dmx-import-sheet-row">
				<strong>来源映射表</strong>
				<span className="dmx-import-actions">
					<Button
						onClick={download}
						title="填写 asset_key 后上传：优先于自动匹配，不覆盖页面上已选的来源；任一行有误时整份不生效。"
					>
						导出映射表
					</Button>
					<Button onClick={() => input.current?.click()}>上传映射表</Button>
				</span>
			</div>
			<div className="mt-2 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-3 py-1.5 text-center text-xs font-medium text-red-700">
				<span className="text-red-500">★</span>
				<span className="text-center">非密模块禁止处理涉密数据</span>
			</div>
			<input
				accept=".csv,text/csv"
				aria-label="上传来源映射表 CSV"
				hidden
				onChange={(event) => {
					void upload(event.target.files?.[0]);
					event.target.value = "";
				}}
				ref={input}
				type="file"
			/>
			{message ? <output>{message}</output> : null}
			{errors.length ? (
				<pre className="dmx-table-issues" role="alert">
					{errors.slice(0, 50).join("\n")}
					{errors.length > 50 ? `\n……共 ${errors.length} 处错误` : ""}
				</pre>
			) : null}
		</section>
	);
}
