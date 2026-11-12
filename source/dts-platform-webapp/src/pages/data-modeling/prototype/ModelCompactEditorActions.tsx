import { ModelWorkbenchPrimaryActions, ModelWorkbenchSecondaryActions, ModelWorkbenchStatus, useCloseWorkbenchMenu } from "./ModelWorkbenchHeader";
import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { ModelProgressStatusLine } from "./ModelProgressStatusLine";
import { Button } from "./PrototypePrimitives";

/** Short commands retain their existing server-side boundaries: save, inspect, build and publish. */
export function ModelCompactEditorActions({
	props,
	published,
	context,
	busy,
	readOnly,
}: {
	props: ModelingWorkbenchEditorProps;
	published: boolean;
	context: ModelingWorkbenchEditorProps["authoringContext"];
	busy: boolean;
	readOnly: boolean;
}) {
	const closeMenu=useCloseWorkbenchMenu();
	const persisted = Boolean(props.selectedModel),
		saved = persisted && !props.dirty;
	const writable = props.canMaintain && !busy && !readOnly;
	const inspectReason = !persisted ? "请先保存模型草稿" : props.dirty ? "请先保存修改，再检查当前修订" : undefined;
	return (
		<ModelWorkbenchPrimaryActions><div className="dmx-editor-toolbar" role="toolbar" aria-label="当前模型操作">
			{published ? (
				<Button
					primary
					disabled={busy || !props.canMaintain || !context?.allowedActions.includes("FORK_DRAFT")}
					onClick={props.onForkPublished}
				>
					创建新草稿版本
				</Button>
			) : (
				<Button
					primary
					disabled={!writable || (persisted && !props.dirty)}
					onClick={props.definitionOnly ? props.onSave : props.onStash}
				>
					保存草稿
				</Button>
			)}
			{!props.definitionOnly && !published ? (
				<Button disabled={!writable} onClick={props.onSubmitImplementation}>
					提交加工配置
				</Button>
			) : null}
			<Button aria-label="检查已保存设计" disabled={!saved || busy} title={inspectReason || "检查已保存设计"} onClick={() => props.onDialog("gates")}>
				检查
			</Button>
			<Button
				disabled={!saved || busy || !props.canMaintain}
				title={inspectReason || (!props.canMaintain ? "无模型维护权限" : undefined)}
				onClick={() => props.onDialog("build")}
			>
				构建
			</Button>
			<ModelWorkbenchSecondaryActions>
			<Button data-model-menu-close
				disabled={!saved || busy || !props.canMaintain}
				title={inspectReason || (!props.canMaintain ? "无版本维护权限" : undefined)}
				onClick={() => {closeMenu?.();props.onDialog("release");}}
			>
				发布版本
			</Button>
			<Button data-model-menu-close disabled={!persisted || busy} onClick={() => {closeMenu?.();props.onDialog("versions");}}>
				版本记录
			</Button>
			<Button data-model-menu-close disabled={!persisted || busy} onClick={() => {closeMenu?.();props.onDialog("logs");}}>
				操作记录
			</Button>
			<Button data-model-menu-close disabled={!persisted || busy} onClick={() => {closeMenu?.();props.onDialog("releases");}}>发布记录</Button>
			<Button data-model-menu-close disabled={!persisted || busy} onClick={()=>{closeMenu?.();props.onRefresh();}}>刷新模型</Button>
			</ModelWorkbenchSecondaryActions>
			<ModelWorkbenchStatus><ModelProgressStatusLine
				canMaintain={props.canMaintain}
				dirty={props.dirty}
				implementationRevision={context?.implementation?.implementationRevision}
				key={props.selectedModel?.id || "new"}
				model={props.selectedModel}
				onOpenRelease={() => props.onDialog(published ? "release" : "build")}
				refreshKey={props.materializationRefreshKey}
				uncommittedDraft={Boolean(context?.openDraft && context.openDraft.state !== "COMMITTED")}
			/></ModelWorkbenchStatus>
		</div></ModelWorkbenchPrimaryActions>
	);
}
