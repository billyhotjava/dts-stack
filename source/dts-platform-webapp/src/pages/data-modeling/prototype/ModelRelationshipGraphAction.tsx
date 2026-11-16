import { useNavigate } from "react-router";
import {
	modelingRelationshipNodePath,
	type ModelingRelationshipGraphNode,
} from "@/api/services/modelingRelationshipGraphService";
import { Button } from "./PrototypePrimitives";
import { useModelingAuthorization } from "./useModelingAccess";

export function ModelRelationshipGraphAction({ node }: { node: ModelingRelationshipGraphNode | undefined }) {
	const navigate = useNavigate();
	const authorization = useModelingAuthorization();
	if (node?.kind !== "MODEL") return null;
	const path = modelingRelationshipNodePath(node);
	if (!path) return null;
	return (
		<Button
			disabled={authorization.data?.canModel !== true}
			onClick={() => {
				const url = new URL(path, window.location.origin);
				url.searchParams.delete("revision");
				url.searchParams.set("step", "definition");
				url.searchParams.set("section", "upstream");
				navigate(`${url.pathname}?${url.searchParams}`);
			}}
		>
			打开当前模型关系草稿
		</Button>
	);
}
