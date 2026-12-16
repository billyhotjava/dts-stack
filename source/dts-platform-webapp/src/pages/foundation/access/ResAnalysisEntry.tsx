import { Alert, Select, Space } from "antd";
import { useState } from "react";
import type { DataSourceSelectionItem } from "@/api/services/dataSourcesService";
import { ResAnalysisPanel } from "./ResAnalysisPanel";
import { ResProjectPicker } from "./ResCaseSelector";
import type { ResProject } from "./resCases";

export function ResAnalysisEntry({ targets }: { targets: DataSourceSelectionItem[] }) {
	const [selected, setSelected] = useState<string>();
	const [project, setProject] = useState<ResProject>();
	const source = targets.find((target) => target.id === selected)?.id;
	if (!targets.length) return <Alert type="info" message="暂无可访问的 PostgreSQL 目标库" />;
	return (
		<Space direction="vertical" className="w-full">
			<Select
				aria-label="分析目标库"
				placeholder="选择已入库算例所在的目标库"
				style={{ width: "100%" }}
				options={targets.map(({ name, id }) => ({ label: name, value: id }))}
				value={source}
				onChange={(id) => {
					setSelected(id);
					setProject(undefined);
				}}
			/>
			{source && (
				<ResProjectPicker key={source} source={source} value={project} disabled={false} onChange={setProject} />
			)}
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
