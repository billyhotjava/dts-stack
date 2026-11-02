import {ModelMetadataActions} from "./ModelMetadataActions";
import {ModelMetadataExportPicker} from "./ModelMetadataExportPicker";
import {useDataModelingMenuGrant} from "./useDataModelingMenuGrant";
import { FileArchive, GitBranch, ListChecks, ScrollText } from "lucide-react";
import { useNavigate } from "react-router";
import {
	type DataModelingToolWorkflow,
	getDataModelingToolWorkflows,
} from "@/features/modeling/navigation/dataModelingToolWorkflows";
import type { DataModelingRoute } from "../types";
import { Button, PageHeader, RequestState, Status } from "./PrototypePrimitives";

const iconFor = (workflow: DataModelingToolWorkflow) => {
	if (workflow.key.includes("dbt") || workflow.key.includes("import")) return FileArchive;
	if (workflow.key.includes("lineage")) return GitBranch;
	if (workflow.key.includes("audit")) return ScrollText;
	return ListChecks;
};

export function ToolsPage({ route }: { route: DataModelingRoute }) {
	const navigate = useNavigate();
 const canMaintain=useDataModelingMenuGrant();
	const workflows =
		route.view === "exports" ? [] : getDataModelingToolWorkflows(route.view === "imports" ? "import" : undefined);
	return (
		<main className="dmx-page dmx-tools-page">
			<PageHeader description={route.description} title={route.title} trail="数据建模 / 通用工具" />
            {route.view!=="exports"?<ModelMetadataActions mode="MODELS" canMaintain={canMaintain}/>:null}
            {route.view!=="imports"?<ModelMetadataExportPicker canMaintain={canMaintain}/>:null}
			{workflows.length ? (
				<section className="dmx-tool-grid">
					{workflows.map((workflow) => {
						const Icon = iconFor(workflow);
						return (
							<article key={workflow.key}>
								<span>
									<Icon size={20} />
								</span>
								<div>
									<h2>{workflow.title}</h2>
									<p>{workflow.description}</p>
									<small>{workflow.owner}</small>
								</div>
								<div className="dmx-tool-card__footer">
									<Status tone="success">真实流程</Status>
									<Button onClick={() => navigate(workflow.path)}>进入流程</Button>
								</div>
							</article>
						);
					})}
				</section>
            ) : route.view==="exports"?null:(
                <RequestState
					description="当前没有其他可用的建模工具入口。"
					kind="empty"
					title="暂无其他工具"
				/>
			)}
			<section className="dmx-panel dmx-tools-records">
				<header>
					<h2>操作记录</h2>
				</header>
				<p>模型导入结果可在模型工作区查看；文件检查与导出可在平台操作记录中按操作类型查询。</p>
			</section>
		</main>
	);
}
