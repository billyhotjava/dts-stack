import { useState } from "react";
import { Button } from "./PrototypePrimitives";

export function ReverseImportCheckerDownload({ planId }: { planId: string }) {
	const [busy, setBusy] = useState(false);
	const [error, setError] = useState("");
	const download = async () => {
		if (!planId || busy) return;
		setBusy(true);
		setError("");
		try {
			const { downloadModelImportOfflineChecker } = await import("@/api/modelSpecImportApi");
			const data = await downloadModelImportOfflineChecker(planId);
			const url = URL.createObjectURL(data),
				link = document.createElement("a");
			link.href = url;
			link.download = "dts-dbt-check.zip";
			document.body.appendChild(link);
			link.click();
			link.remove();
			URL.revokeObjectURL(url);
		} catch {
			setError("离线校验工具下载失败，请稍后重试或联系管理员确认交付版本。");
		} finally {
			setBusy(false);
		}
	};
	return (
		<div>
			<Button disabled={!planId || busy} onClick={() => void download()}>
				{busy ? "正在下载校验工具…" : "下载离线校验工具"}
			</Button>
			<small>需要 Java 21；可在离线环境校验工程并生成导入包。请使用目标平台提供的版本。</small>
			{error ? <p role="alert">{error}</p> : null}
		</div>
	);
}
