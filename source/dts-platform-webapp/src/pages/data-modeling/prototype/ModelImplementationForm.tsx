import { ModelDimensionHistoryFields } from "./ModelDimensionHistoryFields";
import { ModelImplementationBindingFields } from "./ModelImplementationBindingFields";
import { ModelImplementationExecutionFields } from "./ModelImplementationExecutionFields";
import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { ModelProcessingFlow } from "./ModelProcessingFlow";
import { Button } from "./PrototypePrimitives";
import type { ModelSpecDraft } from "./services/modelWorkbenchService";

export function ModelImplementationForm(props: ModelingWorkbenchEditorProps & { draft: ModelSpecDraft }) {
	const { draft, context, validationErrors, onChange } = props;
	const patch = (next: Partial<ModelSpecDraft>) => onChange({ ...draft, ...next });
	if (draft.implementationBase?.ownership === "DBT_MANAGED" && !draft.implementationInputMode) {
		const implementation = draft.implementationBase;
		const resourcePaths = implementation.inputs
			.map((input) =>
				"generatorType" in input && typeof input.config?.resourcePath === "string" ? input.config.resourcePath : "",
			)
			.filter(Boolean);
		return (
			<section className="dmx-editor-panel dmx-imported-sql-panel" aria-label="已导入的模型代码">
				<div className="dmx-imported-sql-panel__header">
					<div className="dmx-imported-sql-panel__title">
						<h3>已导入的模型代码</h3>
						<span className="dmx-imported-sql-panel__badge">dbt SQL 驱动</span>
					</div>
					<Button primary onClick={() => props.onViewChange("code")}>
						编辑 SQL 代码
					</Button>
				</div>
				<div className="dmx-workbench-editor__basic-grid">
					<label>
						产出表英文名
						<input aria-label="产出表英文名" value={draft.physicalName} readOnly />
					</label>
					<label>
						存储方式
						<input
							aria-label="存储方式"
							value={
								draft.materialization === "table"
									? "表"
									: draft.materialization === "view"
										? "视图"
										: draft.materialization
							}
							readOnly
						/>
					</label>
					<label>
						加载策略
						<input aria-label="加载策略" value={draft.loadStrategy === "FULL" ? "全量" : draft.loadStrategy} readOnly />
					</label>
					<label>
						分区字段
						<input aria-label="分区字段" value={draft.partitionFields || "未设置"} readOnly />
					</label>
					<label>
						数据来源与加工方式
						<input aria-label="数据来源与加工方式" value="导入的 SQL 定义" readOnly />
					</label>
					{resourcePaths.length ? (
						<div className="dmx-imported-sql-panel__file-field">
							<span>主模型 SQL 文件</span>
							<div className="dmx-imported-sql-panel__file-box">
								{resourcePaths.map((resourcePath) => (
									<button
										key={resourcePath}
										type="button"
										className="dmx-imported-sql-panel__file-link"
										onClick={() => props.onViewChange("code")}
										title="点击在代码模式中打开并编辑"
									>
										<code>{resourcePath}</code>
										<span>打开代码 →</span>
									</button>
								))}
							</div>
						</div>
					) : null}
				</div>
			</section>
		);
	}
	return (
		<>
			<ModelProcessingFlow draft={draft} />

			<ModelImplementationBindingFields
				implementationOnly
				context={context}
				draft={draft}
				onChange={onChange}
				onSourcesChanged={props.onSourcesChanged}
				validationErrors={validationErrors}
			/>
			<section className="dmx-editor-panel" data-processing-section="output">
				<h3>目标与加载</h3>
				<div className="dmx-workbench-editor__basic-grid">
					<label>
						<span className="required">产出表英文名</span>
						<input
							aria-label="产出表英文名"
							value={draft.physicalName}
							onChange={(event) => patch({ physicalName: event.target.value })}
						/>
						{validationErrors.physicalName ? <small role="alert">{validationErrors.physicalName}</small> : null}
					</label>
					<ModelImplementationExecutionFields
						capabilities={context.implementationCapabilities}
						dimensionMode={draft.createKind === "dimension-table"}
						draft={draft}
						onChange={patch}
						partitionError={validationErrors.partitionFields}
					/>
				</div>
			</section>
			{draft.createKind === "dimension-table" ? <ModelDimensionHistoryFields draft={draft} onChange={patch} /> : null}
		</>
	);
}
