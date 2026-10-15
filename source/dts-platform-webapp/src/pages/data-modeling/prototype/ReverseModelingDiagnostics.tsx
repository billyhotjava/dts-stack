import type { DbtInspectionReport } from "@/api/modelSpecImportApi";
import { Status } from "./PrototypePrimitives";

type DiagnosticGroup = {
	title: string;
	blocking: boolean;
	items: DbtInspectionReport["diagnostics"];
};

export function ReverseModelingDiagnostics({
	groups,
	modelNames,
}: {
	groups: DiagnosticGroup[];
	modelNames: Record<string, string>;
}) {
	return (
		<>
			{groups
				.filter((group) => group.items.length > 0)
				.map((group) => (
					<section key={group.title}>
						<h4>{group.title}</h4>
						<div className="dmx-inspection-diagnostics">
							{group.items.map((diagnostic, index) => {
								const affected = Array.from(
									new Set([
										...(diagnostic.modelUniqueId ? [diagnostic.modelUniqueId] : []),
										...diagnostic.affectedUniqueIds,
									]),
								);
								return (
									<div key={`${diagnostic.code}-${diagnostic.modelUniqueId || index}`}>
										<Status tone={group.blocking ? "danger" : "info"}>{group.blocking ? "需处理" : "提示"}</Status>
										<span>
											{diagnostic.code === "CATALOG_MISSING"
												? "包中缺少运行时字段类型信息。请在构建检查前确认字段类型，或补充 catalog.json。"
												: diagnostic.code === "DBT_RUNTIME_NOT_CERTIFIED"
													? "当前运行环境尚未通过对应认证。请在构建与检查阶段由管理员确认环境。"
													: diagnostic.message}
											{affected.length ? (
												<ul className="dmx-diagnostic-objects" aria-label="涉及对象">
													{affected.map((id) => (
														<li key={id}>{modelNames[id] ? `${modelNames[id]}（${id}）` : id}</li>
													))}
												</ul>
											) : (
												<small>检查结果未标明具体对象，请查看技术诊断详情。</small>
											)}
										</span>
										<small>
											{["CATALOG_MISSING", "DBT_RUNTIME_NOT_CERTIFIED"].includes(diagnostic.code)
												? ""
												: diagnostic.recoveryAction === "REUPLOAD"
													? group.blocking
														? "处理建议：修正受影响模型后重新上传"
														: "如需消除此提示，可调整包内容后重新上传"
													: diagnostic.recoveryAction === "CONTACT_ADMIN"
														? "处理建议：联系管理员确认"
														: diagnostic.recoveryAction
															? `处理建议：${diagnostic.recoveryAction}`
															: ""}
										</small>
									</div>
								);
							})}
						</div>
					</section>
				))}
		</>
	);
}
