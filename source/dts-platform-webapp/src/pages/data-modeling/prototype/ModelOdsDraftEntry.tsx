import { useNavigate } from "react-router";
import type { ModelStructureFact } from "@/api/modelModuleFactsApi";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { Button } from "./PrototypePrimitives";
import { useModelingAuthorization } from "./useModelingAccess";

export function ModelOdsDraftEntry({
	model,
	structure,
	environment,
}: {
	model: ModelSpecView;
	structure: ModelStructureFact | null;
	environment: string;
}) {
	const navigate = useNavigate();
	const authorization = useModelingAuthorization();
	if (model.modelType !== "SOURCE" || model.layer !== "ODS") return null;
	const deployed = structure?.verified && structure.relationExists && structure.physicalTarget != null;
	const source = deployed
		? structure.model
		: { modelSpecId: model.id, revision: model.revision, checksum: model.checksum };
	return (
		<div>
			<Button
				disabled={authorization.data?.canModel !== true || model.status === "ARCHIVED"}
				onClick={() => {
					const query = new URLSearchParams({
						createKind: "fact",
						fromOdsModelId: source.modelSpecId,
						fromOdsRevision: String(source.revision),
						fromOdsChecksum: source.checksum,
						environment,
						draftIntentId: crypto.randomUUID(),
						step: "definition",
						view: "visual",
					});
					navigate(`/data-modeling/dimensions/workbench?${query}`);
				}}
			>
				{deployed ? `基于已部署来源 r${source.revision} 新建明细草稿` : `基于来源定义 r${source.revision} 新建明细草稿`}
			</Button>
			{authorization.data && !authorization.data.canModel ? <p role="status">当前账号没有模型设计权限。</p> : null}
			{deployed && !structure.matchesRequestedDefinition ? (
				<p role="status">实际来源对应历史设计修订，新草稿保留该修订；后续保存加工和数据运行时分别核对版本。</p>
			) : null}
		</div>
	);
}
