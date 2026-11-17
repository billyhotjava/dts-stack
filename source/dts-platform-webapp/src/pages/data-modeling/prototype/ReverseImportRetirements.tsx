import { useState } from "react";
import {
	type ModelSpecImportRetirementPreview,
	previewModelSpecImportRetirement,
	retireModelSpecImportModels,
} from "@/api/modelSpecImportApi";
import { Button } from "./PrototypePrimitives";

/**
 * S106 F5-T03 (Q4 = A): models the package declares in dts_retire.yml are retired only here, by a separate
 * preview and confirmation. Retirement reuses the import reset: models still referenced from outside the
 * declaration, in an unfinished or published release, or bound to execution are blocked and listed.
 */
export function ReverseImportRetirements({
	planId,
	projectKey,
	declared,
	canMaintain,
}: {
	planId: string;
	projectKey: string;
	declared: string[];
	canMaintain: boolean;
}) {
	const [preview, setPreview] = useState<ModelSpecImportRetirementPreview | null>(null);
	const [done, setDone] = useState<number | null>(null);
	const [busy, setBusy] = useState(false);
	const [failure, setFailure] = useState("");

	if (!declared.length || !projectKey) return null;

	const loadPreview = async () => {
		setBusy(true);
		setFailure("");
		try {
			setPreview(await previewModelSpecImportRetirement({ planId, projectKey, dbtUniqueIds: declared }));
		} catch {
			setFailure("下线预览失败，请稍后重试。");
		} finally {
			setBusy(false);
		}
	};

	const confirm = async () => {
		if (!preview) return;
		const reason = window.prompt("请填写下线原因（将记录审计）：", "按包内 dts_retire.yml 声明下线")?.trim();
		if (!reason) return;
		if (!window.confirm(`确认永久删除 ${preview.items.length} 个模型及其任务、运行和发布记录？数仓物理表和数据保留，操作不可恢复。`)) return;
		setBusy(true);
		setFailure("");
		try {
			const result = await retireModelSpecImportModels(
				{ planId, projectKey, dbtUniqueIds: declared, scopeChecksum: preview.scopeChecksum, reason },
				crypto.randomUUID(),
			);
			setDone(result.modelCount);
		} catch {
			setFailure("下线未执行：范围已变化或存在阻断，请重新预览。");
		} finally {
			setBusy(false);
		}
	};

	return (
		<section aria-label="包内声明下线" className="dmx-import-batch-settings">
			<h4>包内声明下线（{declared.length} 个，需单独确认）</h4>
			<pre className="dmx-table-issues">{declared.join("\n")}</pre>
			{done != null ? (
				<p role="status">已下线 {done} 个模型。</p>
			) : (
				<>
					{canMaintain ? (
						<Button
							disabled={busy}
							onClick={() => void loadPreview()}
							title="下线不随导入执行；仍被其他模型引用或已发布的模型会被阻断"
						>
							{busy && !preview ? "预览中…" : "预览下线"}
						</Button>
					) : null}
					{preview ? (
						<>
							<p>
								可下线 {preview.items.length} 个；阻断 {preview.blockers.length} 项。
							</p>
							{preview.blockers.length ? (
								<pre className="dmx-table-issues">
									{preview.blockers.map((item) => `${item.modelName || item.modelSpecId || ""}：${item.detail || item.code}`).join("\n")}
								</pre>
							) : null}
							{canMaintain ? (
								<Button
									disabled={busy || !preview.items.length || preview.blockers.length > 0}
									onClick={() => void confirm()}
									primary
								>
									{busy ? "执行中…" : "确认下线"}
								</Button>
							) : null}
						</>
					) : null}
				</>
			)}
			{failure ? <p role="alert">{failure}</p> : null}
		</section>
	);
}
