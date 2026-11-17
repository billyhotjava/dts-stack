import { useRef, useState } from "react";
import { Button } from "./PrototypePrimitives";
export type WorksheetResult<T> = { ok: true; changes: T; summary: string } | { ok: false; errors: string[] };
export function ReverseImportWorksheetPanel<T>({
	title,
	fileName,
	version,
	download,
	parse,
	onApply,
	disabled = false,
}: {
	title: string;
	fileName: string;
	version: string;
	download: () => string;
	parse: (text: string) => WorksheetResult<T>;
	onApply: (changes: T) => void;
	disabled?: boolean;
}) {
	const input = useRef<HTMLInputElement>(null);
	const uploadEpoch = useRef(0);
	const currentVersion = useRef(version);
	currentVersion.current = version;
	const [errors, setErrors] = useState<string[]>([]);
	const [message, setMessage] = useState("");
	const [pending, setPending] = useState<{ changes: T; summary: string; version: string } | null>(null);
	const rejectStale = () => setErrors(["配置或预览已变化，请重新导出后填写并上传"]);
	const upload = async (file?: File) => {
		if (!file) return;
		setErrors([]);
		setMessage("");
		setPending(null);
		const attempt = ++uploadEpoch.current;
		if (file.size > 20 * 1024 * 1024) {
			setErrors(["文件超过 20 MiB"]);
			return;
		}
		const captured = version;
		try {
			const text = await file.text();
			if (attempt !== uploadEpoch.current) return;
			if (currentVersion.current !== captured) {
				rejectStale();
				return;
			}
			const result = parse(text);
			if (!result.ok) {
				setErrors(result.errors);
				return;
			}
			setPending({ changes: result.changes, summary: result.summary, version: captured });
		} catch {
			if (attempt === uploadEpoch.current) setErrors(["文件读取或解析失败，请检查 CSV 格式"]);
		}
	};
	const save = () => {
		if (!pending) return;
		if (currentVersion.current !== pending.version) {
			rejectStale();
			setPending(null);
			return;
		}
		onApply(pending.changes);
		setMessage(`已应用：${pending.summary}`);
		setPending(null);
		setErrors([]);
	};
	const exportFile = () => {
		setErrors([]);
		try {
			const blob = new Blob([download()], { type: "text/csv;charset=utf-8" });
			const url = URL.createObjectURL(blob),
				link = document.createElement("a");
			link.href = url;
			link.download = fileName;
			document.body.appendChild(link);
			link.click();
			link.remove();
			URL.revokeObjectURL(url);
		} catch (failure) {
			setErrors([failure instanceof Error ? failure.message : "导出未完成"]);
		}
	};
	return (
		<section aria-label={title} className="dmx-import-sheet">
			<div className="mb-2 flex items-center justify-center gap-2 rounded-md border border-dashed border-red-200 bg-red-50 px-3 py-1.5 text-center text-xs font-medium text-red-700">
				<span className="text-red-500">★</span>
				<span className="text-center">非密模块禁止处理涉密数据</span>
			</div>
			<div className="dmx-import-sheet-row">
				<strong>{title}</strong>
				<span className="dmx-import-actions">
					<Button disabled={disabled} onClick={exportFile}>
						导出{title}
					</Button>
					<Button disabled={disabled} onClick={() => input.current?.click()}>
						上传{title}
					</Button>
				</span>
			</div>
			<input
				accept=".csv,text/csv"
				aria-label={`上传${title} CSV`}
				hidden
				ref={input}
				type="file"
				onChange={(event) => {
					void upload(event.target.files?.[0]);
					event.target.value = "";
				}}
			/>
			{pending ? (
				<div className="dmx-import-pending">
					<p>{pending.summary}</p>
					<span className="dmx-import-actions">
						<Button disabled={disabled} onClick={save}>
							确认应用表格修改
						</Button>
						<Button onClick={() => setPending(null)}>放弃本次修改</Button>
					</span>
				</div>
			) : null}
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
