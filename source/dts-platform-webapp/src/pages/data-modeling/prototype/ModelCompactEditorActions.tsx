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
	const persisted = Boolean(props.selectedModel),
		saved = persisted && !props.dirty;
	const writable = props.canMaintain && !busy && !readOnly;
	const inspectReason = !persisted ? "请先保存模型草稿" : props.dirty ? "请先保存修改，再检查当前修订" : undefined;
	return (
		<div className="dmx-editor-toolbar" role="toolbar" aria-label="当前模型操作">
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
			<Button disabled={!saved || busy} title={inspectReason} onClick={() => props.onDialog("gates")}>
				检查已保存设计
			</Button>
			<Button
				disabled={!saved || busy || !props.canMaintain}
				title={inspectReason || (!props.canMaintain ? "无模型维护权限" : undefined)}
				onClick={() => props.onDialog("build")}
			>
				构建
			</Button>
			<Button
				disabled={!saved || busy || !props.canMaintain}
				title={inspectReason || (!props.canMaintain ? "无版本维护权限" : undefined)}
				onClick={() => props.onDialog("release")}
			>
				发布版本
			</Button>
			<Button disabled={!persisted || busy} onClick={() => props.onDialog("versions")}>
				版本记录
			</Button>
			<Button disabled={!persisted || busy} onClick={() => props.onDialog("logs")}>
				操作记录
			</Button>
			<ModelProgressStatusLine
				canMaintain={props.canMaintain}
				dirty={props.dirty}
				implementationRevision={context?.implementation?.implementationRevision}
				key={props.selectedModel?.id || "new"}
				model={props.selectedModel}
				onOpenRelease={() => props.onDialog(published ? "release" : "build")}
				refreshKey={props.materializationRefreshKey}
				uncommittedDraft={Boolean(context?.openDraft && context.openDraft.state !== "COMMITTED")}
			/>
		</div>
	);
}
