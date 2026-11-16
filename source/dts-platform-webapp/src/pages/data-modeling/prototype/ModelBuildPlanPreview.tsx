import type { MaterializationPlanEntry, MaterializationPlanPreview, MaterializationPlanStrategy, ModelCheckResult } from "@/api/modelSpecApi";
import { ModelCheckSummary } from "./ModelCheckSummary";
import { CompactTable } from "@/components/table";
import { OdsPreparationPanel } from "./OdsPreparationPanel";
import { Button } from "./PrototypePrimitives";
import { useModelMaterializationColumns } from "./useModelMaterializationColumns";

export function ModelBuildPlanPreview({ check = null, strategy, setStrategy, currentOnlyAvailable, planState, busy, refreshMaterializationPlan, planFailure, materializationPlan, canMaintain = false, onPrepareStructures }: {
    strategy: MaterializationPlanStrategy; setStrategy: (value: MaterializationPlanStrategy) => void;
    currentOnlyAvailable: boolean; planState: string; busy: boolean; refreshMaterializationPlan: () => Promise<unknown>;
    canMaintain?: boolean; onPrepareStructures?: (ids:string[])=>void;
    planFailure: string; materializationPlan: MaterializationPlanPreview | null; check?: ModelCheckResult | null;
}) {
    const { materializationPlanColumns } = useModelMaterializationColumns();
    const structures = (materializationPlan?.odsPreparation || []).filter(p=>!p.blockers.length && ["CREATE","MIGRATE","REUSE"].includes(p.action));
    return <>
			<label>
				<span>依赖策略</span>
				<select
					onChange={(event) => setStrategy(event.target.value as MaterializationPlanStrategy)}
					value={strategy}
				>
					<option disabled={!currentOnlyAvailable} value="CURRENT_ONLY">
						仅构建所选模型，复用已验证上游（默认）
					</option>
					<option value="WITH_MISSING_UPSTREAMS">明确包含缺失上游，一并构建</option>
				</select>
			</label>
			<div className="dmx-materialization-plan-toolbar">
				<strong>检查</strong>
				<Button
					disabled={planState === "loading" || Boolean(busy)}
					onClick={() => void refreshMaterializationPlan()}
				>
					{planState === "loading" ? "检查中…" : "重新检查"}
				</Button>
			</div>
			{planState === "error" ? (
				<div className="dmx-inline-error" role="alert">
					{planFailure}
				</div>
			) : null}
			{materializationPlan ? (
				<>
                    <OdsPreparationPanel key={materializationPlan.planChecksum} preparations={materializationPlan.odsPreparation || []} canMaintain={canMaintain} busy={busy} onChanged={refreshMaterializationPlan}/>
                    {!materializationPlan.canStart && structures.length && onPrepareStructures ? <Button disabled={busy || !canMaintain} onClick={()=>onPrepareStructures(structures.map(p=>p.modelSpecId))}>仅预览贴源表结构（重新确认范围）</Button> : null}
					<div className="dmx-table-scroll dmx-materialization-plan-table">
						<CompactTable<MaterializationPlanEntry>
							columns={materializationPlanColumns}
							dataSource={materializationPlan.orderedEntries}
							pagination={false}
							rowKey="modelSpecId"
						/>
					</div>
					{check ? <ModelCheckSummary check={check} /> : materializationPlan.blockers.length ? (
						<ul className="dmx-materialization-plan-blockers">
							{materializationPlan.blockers.map((blocker) => (
								<li key={`${blocker.code}:${blocker.modelSpecId || "plan"}`}>
									<strong>{blocker.code}</strong>：{blocker.message}
								</li>
							))}
						</ul>
					) : null}
					<p className="dmx-materialization-plan-checksum">
						计划校验码：{materializationPlan.planChecksum.slice(0, 12)}…
					</p>
				</>
			) : planState === "loading" ? (
				<p className="dmx-capability-note">正在编译并检查所选模型…</p>
			) : null}
    </>;
}
