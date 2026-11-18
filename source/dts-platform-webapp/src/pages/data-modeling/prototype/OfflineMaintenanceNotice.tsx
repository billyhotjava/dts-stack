import type { ImplementationMaintainer } from "@/api/modelImplementationTransitionApi";

/**
 * Displays calm, non-blocking provenance guidance for models imported from an offline dbt package.
 * Online SQL editing is directly enabled, and committing processing changes atomically transitions
 * `maintained_by` to `PLATFORM` in the same transaction without needing a separate manual switch
 * that could conflict with or discard in-progress draft edits.
 */
export function OfflineMaintenanceNotice({
	maintainedBy,
}: {
	modelSpecId?: string;
	maintainedBy?: ImplementationMaintainer;
	canMaintain?: boolean;
	onTransferred?: () => void;
}) {
	if (maintainedBy !== "OFFLINE_DBT") return null;

	return (
		<output className="dmx-provenance-banner">
			<span className="dmx-provenance-banner__badge">dbt 工程导入</span>
			<span className="dmx-provenance-banner__text">
				当前 SQL 导入自离线 dbt
				工程，可直接在线修改；提交加工配置后将自动转为平台维护（后续重新导入同名包时自动提示冲突保护）。
			</span>
		</output>
	);
}
