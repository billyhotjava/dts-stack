import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import { ModelProgressStatusLine } from "./ModelProgressStatusLine";
import {
	ModelWorkbenchDangerActions,
	ModelWorkbenchPrimaryActions,
	ModelWorkbenchSecondaryActions,
	ModelWorkbenchStatus,
	useCloseWorkbenchMenu,
} from "./ModelWorkbenchHeader";
import { Button } from "./PrototypePrimitives";

export function ModelCompactSecondaryActions({
	persisted,
	saved = persisted,
	busy,
	canMaintain,
	readOnly,
	canonical,
	onGoToGraph,
	onDialog,
	onRefresh,
	onRemoveModel,
}: {
	persisted: boolean;
	saved?: boolean;
	busy: boolean;
	canMaintain: boolean;
	readOnly: boolean;
	canonical: boolean;
	onGoToGraph?: () => void;
	onDialog: ModelingWorkbenchEditorProps["onDialog"];
	onRefresh: () => void;
	onRemoveModel?: () => void;
}) {
	const closeMenu = useCloseWorkbenchMenu();
	const deleteDisabledReason = !persisted
		? "请先保存模型草稿"
		: busy
			? "当前有操作正在处理中"
			: !canMaintain || readOnly
				? "当前账号无该模型的删除权限"
				: !canonical
					? "历史只读模型暂不支持直接删除"
					: "永久删除模型（保留数仓物理表与数据）";
	const deleteButton = (
		<Button
			danger
			className="dmx-more-menu__item dmx-more-menu__item--danger"
			data-model-menu-close
			disabled={!persisted || busy || !canMaintain || readOnly || !canonical}
			title={deleteDisabledReason}
			onClick={() => {
				closeMenu?.();
				onRemoveModel?.();
			}}
		>
			<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
				<path
					d="M3 4.5h10M6.2 4.5V3.2c0-.4.3-.7.7-.7h2.2c.4 0 .7.3.7.7v1.3M4.5 4.5l.6 8.3c0 .6.5 1 1.1 1h3.6c.6 0 1.1-.4 1.1-1l.6-8.3"
					stroke="currentColor"
					strokeWidth="1.3"
					strokeLinecap="round"
					strokeLinejoin="round"
				/>
			</svg>
			<span>删除</span>
		</Button>
	);
	return (
		<>
			<ModelWorkbenchSecondaryActions>
				<div className="dmx-more-menu__group">
					<span className="dmx-more-menu__label">检查与分析</span>
					<Button
						aria-label="检查已保存设计"
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!saved || busy}
						title={!persisted ? "请先保存模型草稿" : !saved ? "请先保存修改，再检查当前修订" : "检查模型规范与门禁"}
						onClick={() => {
							closeMenu?.();
							onDialog("gates");
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<path
								d="M8 2.2l4.8 1.8v3.7c0 3-2 5.2-4.8 6.1-2.8-.9-4.8-3.1-4.8-6.1V4L8 2.2Z"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinejoin="round"
							/>
							<path
								d="M5.8 8l1.5 1.5 3-3"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
								strokeLinejoin="round"
							/>
						</svg>
						<span>设计检查</span>
					</Button>
					<Button
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!persisted || busy}
						title={!persisted ? "请先保存模型草稿" : "查看上下游模型关联与血缘关系图"}
						onClick={() => {
							closeMenu?.();
							onGoToGraph?.();
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<circle cx="3.8" cy="4.5" r="1.7" stroke="currentColor" strokeWidth="1.3" />
							<circle cx="3.8" cy="11.5" r="1.7" stroke="currentColor" strokeWidth="1.3" />
							<circle cx="12.2" cy="8" r="1.7" stroke="currentColor" strokeWidth="1.3" />
							<path
								d="M5.4 5.2l5.2 2.1M5.4 10.8l5.2-2.1"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
							/>
						</svg>
						<span>查看关联</span>
					</Button>
				</div>
				<div className="dmx-more-menu__group">
					<span className="dmx-more-menu__label">版本与记录</span>
					<Button
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!persisted || busy}
						title={!persisted ? "请先保存模型草稿" : "查看设计修订历史与对比恢复"}
						onClick={() => {
							closeMenu?.();
							onDialog("versions");
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<circle cx="8" cy="8" r="5.5" stroke="currentColor" strokeWidth="1.3" />
							<path
								d="M8 5v3.2l2.2 1.3"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
								strokeLinejoin="round"
							/>
						</svg>
						<span>版本记录</span>
					</Button>
					<Button
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!persisted || busy}
						title={!persisted ? "请先保存模型草稿" : "查看模型历史发布与回退记录"}
						onClick={() => {
							closeMenu?.();
							onDialog("releases");
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<path
								d="M3.2 4.2h9.6M3.2 8h9.6M3.2 11.8h6.2"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
							/>
						</svg>
						<span>发布记录</span>
					</Button>
					<Button
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!persisted || busy}
						title={!persisted ? "请先保存模型草稿" : "查看编译、检测与运行事件日志"}
						onClick={() => {
							closeMenu?.();
							onDialog("logs");
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<rect x="2.8" y="2.6" width="10.4" height="10.8" rx="1.6" stroke="currentColor" strokeWidth="1.3" />
							<path
								d="M5.2 6h5.6M5.2 8.6h5.6M5.2 11.1h3.4"
								stroke="currentColor"
								strokeWidth="1.25"
								strokeLinecap="round"
							/>
						</svg>
						<span>生命周期日志</span>
					</Button>
					<Button
						className="dmx-more-menu__item"
						data-model-menu-close
						disabled={!persisted || busy}
						title={!persisted ? "请先保存模型草稿" : "重新读取服务端最新模型状态"}
						onClick={() => {
							closeMenu?.();
							onRefresh();
						}}
					>
						<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
							<path
								d="M13 8a5 5 0 1 1-1.3-3.4M13 3.2v2.4h-2.4"
								stroke="currentColor"
								strokeWidth="1.3"
								strokeLinecap="round"
								strokeLinejoin="round"
							/>
						</svg>
						<span>刷新模型</span>
					</Button>
				</div>
				{!closeMenu ? deleteButton : null}
			</ModelWorkbenchSecondaryActions>
			{closeMenu ? <ModelWorkbenchDangerActions>{deleteButton}</ModelWorkbenchDangerActions> : null}
		</>
	);
}

/** Stage-focused primary actions: Design -> Processing (Visual/SQL unified) -> Structure & Run. */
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
	return (
		<ModelWorkbenchPrimaryActions>
			<div className="dmx-editor-toolbar" role="toolbar" aria-label="当前模型操作">
				{published ? (
					<Button
						primary
						disabled={busy || !props.canMaintain || !context?.allowedActions.includes("FORK_DRAFT")}
						onClick={props.onForkPublished}
					>
						创建新草稿版本
					</Button>
				) : props.definitionOnly ? (
					<>
						<Button
							primary={Boolean(!persisted || props.dirty)}
							disabled={!writable || (persisted && !props.dirty)}
							onClick={props.onSave}
						>
							保存草稿
						</Button>
						{props.onEditImplementation ? (
							<Button
								primary={saved}
								disabled={!persisted || busy}
								title={!persisted ? "请先保存模型设计草稿" : "进入加工配置阶段"}
								onClick={props.onEditImplementation}
							>
								进入加工配置
							</Button>
						) : null}
					</>
				) : (
					<>
						<Button
							disabled={!writable || (persisted && !props.dirty)}
							title={persisted && !props.dirty ? "当前无未保存修改" : "暂存当前加工草稿"}
							onClick={props.onStash}
						>
							保存草稿
						</Button>
						<Button
							disabled={!writable || !persisted}
							title={!persisted ? "请先保存模型设计草稿" : "校验当前加工配置与依赖"}
							onClick={props.onValidateAuthoring}
						>
							校验
						</Button>
						<Button
							primary
							disabled={!writable || !persisted}
							title={!persisted ? "请先保存模型设计草稿" : "保存、校验并提交加工配置，随后进入结构与运行"}
							onClick={props.onSubmitImplementation}
						>
							提交加工配置
						</Button>
					</>
				)}
				<ModelCompactSecondaryActions
					persisted={persisted}
					saved={saved}
					busy={busy}
					canMaintain={props.canMaintain}
					readOnly={readOnly}
					canonical={props.selectedModel?.compatibilityMode === "CANONICAL"}
					onGoToGraph={props.onGoToGraph}
					onDialog={props.onDialog}
					onRefresh={props.onRefresh}
					onRemoveModel={props.onRemoveModel}
				/>
				{!persisted ? (
					<ModelWorkbenchStatus>
						<ModelProgressStatusLine
							canMaintain={props.canMaintain}
							dirty={props.dirty}
							implementationRevision={context?.implementation?.implementationRevision}
							key="new"
							model={null}
							onOpenRelease={props.onNext}
							refreshKey={props.materializationRefreshKey}
							showInlineCheck={false}
							uncommittedDraft={false}
						/>
					</ModelWorkbenchStatus>
				) : null}
			</div>
		</ModelWorkbenchPrimaryActions>
	);
}
