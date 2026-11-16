import { useState } from "react";
import type { ReleaseCandidateEntryEvidence } from "@/api/modelSpecApi";
import { CompactTable } from "@/components/table";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelModuleFactsPanel } from "./ModelModuleFactsPanel";
import { ModelOdsConsumptionPanel } from "./ModelOdsConsumptionPanel";
import { useModelMaterializationColumns } from "./useModelMaterializationColumns";

export function ModelBuildEvidencePanel({
	models,
	batch,
	historical,
	candidateSummary,
	blocker,
	evidence,
}: {
	models: ModelSpecView[];
	batch: boolean;
	historical: boolean;
	candidateSummary: string;
	blocker: string;
	evidence: ReleaseCandidateEntryEvidence[];
}) {
	const { evidenceColumns } = useModelMaterializationColumns();
	const [selectedId, setSelectedId] = useState("");
	const selected = models.find((model) => model.id === selectedId) || models[0];
	return (
		<>
			<dl className="dmx-summary-list">
				<dt>模型范围</dt>
				<dd>{models.map((model) => `${model.name} · r${model.revision}`).join("；")}</dd>
				<dt>存储方式</dt>
				<dd>{batch ? "按各模型代码策略" : models[0]?.materialization || "由加工策略决定"}</dd>
				<dt>{historical ? "历史发布单" : "当前发布单"}</dt>
				<dd>{candidateSummary}</dd>
				<dt>主要阻断</dt>
				<dd>{blocker}</dd>
			</dl>
			{evidence.length && historical ? (
				<p className="dmx-capability-note">以下为历史运行结果，不代表当前模型修订的核验结果。</p>
			) : null}
			{evidence.length ? (
				<div className="dmx-table-scroll dmx-materialization-evidence">
					<CompactTable<ReleaseCandidateEntryEvidence>
						columns={evidenceColumns}
						dataSource={evidence}
						pagination={false}
						rowKey="candidateEntryId"
					/>
				</div>
			) : (
				<p className="dmx-capability-note">当前发布单尚无逐表执行记录。</p>
			)}
			{models.length > 1 ? (
				<label>
					状态记录对应模型{" "}
					<select value={selected?.id || ""} onChange={(event) => setSelectedId(event.target.value)}>
						{models.map((model) => (
							<option key={model.id} value={model.id}>
								{model.name} · r{model.revision}
							</option>
						))}
					</select>
				</label>
			) : null}
			{selected?.compatibilityMode === "CANONICAL" && selected.contractVersion === 2 ? (
				<>
					<ModelOdsConsumptionPanel
						key={`ods:${selected.id}:${selected.revision}:${selected.checksum}`}
						model={selected}
					/>
					<ModelModuleFactsPanel key={`${selected.id}:${selected.revision}:${selected.checksum}`} model={selected} />
				</>
			) : null}
		</>
	);
}
