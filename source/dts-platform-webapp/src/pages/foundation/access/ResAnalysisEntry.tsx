import { Alert, Space } from "antd";
import { useState } from "react";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { ResAnalysisPanel } from "./ResAnalysisPanel";
import { ResProjectPicker } from "./ResCaseSelector";
import type { BoundProject } from "./resCases";

export function ResAnalysisEntry({ targets }: { targets: DataSourceSelectionItem[] }) {
	const [project, setProject] = useState<BoundProject>();
	const source = targets.find((target) => target.id === project?.sourceId)?.id;
	if (!targets.length) return <Alert type="info" message="暂无可访问的 PostgreSQL 目标库" />;
	return (
		<Space direction="vertical" className="w-full">
			<ResProjectPicker targets={targets} value={project} disabled={false} purpose="read" onChange={setProject} />
			{source && project && (
				<ResAnalysisPanel
					key={project.projectId}
					task={{
						sourceConfig: {
							_fileLanding: { targetDataSourceId: source, targetTable: project.table },
							_resCase: { projectName: project.name },
						},
					}}
				/>
			)}
		</Space>
	);
}
