import { ReverseImportCheckerDownload } from "./ReverseImportCheckerDownload";
import { useState } from "react";
import { downloadModelImportOfflineKit } from "@/api/modelSpecImportApi";
import type { ModelingImportContextHeader } from "@/api/services/modelingImportContextService";
import { Button } from "./PrototypePrimitives";
import { ReverseImportSection } from "./ReverseImportSection";

/**
 * S106 F1-T01: offline developers start from the plan's confirmed ODS sources in their landed structure,
 * so source() names match the platform and the import can match sources without guessing.
 */
export function ReverseImportOfflineKit({
	plans,
	initialPlanId,
	canMaintain,
}: {
	plans: ModelingImportContextHeader[];
	initialPlanId: string;
	canMaintain: boolean;
}) {
	const [planId, setPlanId] = useState(initialPlanId);
	const [busy, setBusy] = useState(false);
	const [message, setMessage] = useState("");
	const selected = plans.some((plan) => plan.id === planId)
		? planId
		: plans.some((plan) => plan.id === initialPlanId)
			? initialPlanId
			: "";

	if (!canMaintain || !plans.length) return null;

	const download = async () => {
		if (!selected) return;
		setBusy(true);
		setMessage("");
		try {
			const blob = await downloadModelImportOfflineKit(selected);
			const url = URL.createObjectURL(blob);
			const link = document.createElement("a");
			link.href = url;
			link.download = `dts-offline-kit-${selected}.zip`;
			document.body.appendChild(link);
			link.click();
			link.remove();
			URL.revokeObjectURL(url);
			setMessage("离线开发包已下载。");
		} catch {
			setMessage("离线开发包下载失败，请确认对该数仓规划有维护权限后重试。");
		} finally {
			setBusy(false);
		}
	};

	return (
		<ReverseImportSection title="离线开发包与校验工具" defaultOpen={false}>
			<section aria-label="离线开发包" className="dmx-import-batch-settings">
				<div className="dmx-import-inline">
					<label>
						<span>部门公共层</span>
						<select
							aria-label="离线开发包部门公共层"
							disabled={busy}
							onChange={(event) => setPlanId(event.target.value)}
							value={selected}
						>
							{plans.map((plan) => (
								<option key={plan.id} value={plan.id}>
									{plan.name || plan.id}
								</option>
							))}
						</select>
					</label>
					<Button
						disabled={busy || !selected}
						onClick={() => void download()}
						title="包含当前公共层已确认 ODS 来源（平台落地后的实际字段结构）、建表 DDL、工程模板与 meta.dts 规范 Schema"
					>
						{busy ? "下载中…" : "下载离线开发包"}
					</Button>
					<ReverseImportCheckerDownload planId={selected} />
				</div>
				{message ? <p role="status">{message}</p> : null}
			</section>
		</ReverseImportSection>
	);
}
