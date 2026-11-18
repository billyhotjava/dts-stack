import type { AdvancedDbtWorkspaceProps } from "./AdvancedDbtWorkspace";
import { ModelWorkbenchPrimaryActions } from "./ModelWorkbenchHeader";
import { hasCurrentAuthoringValidation } from "./modelWorkflowAction";
import { Button } from "./PrototypePrimitives";

export function ModelCodeEditorActions(p: AdvancedDbtWorkspaceProps) {
	const allowed = p.context?.allowedActions || [],
		locked = Boolean(p.busy) || p.conflict || !p.canMaintain;
	const hasBlockingIssues = Boolean(
		p.validation?.modelIssues.some((issue) => issue.severity === "ERROR") ||
			p.validation?.implementationValidation?.diagnostics.some((diag) => diag.severity === "ERROR"),
	);
	const canSave = !locked && allowed.includes("SAVE") && (!p.context?.openDraft || p.dirty);
	const canValidate = !locked && (allowed.includes("VALIDATE") || allowed.includes("SAVE"));
	const canCommit = p.onSubmit
		? !locked &&
			(p.dirty || !hasBlockingIssues) &&
			(allowed.includes("COMMIT") || allowed.includes("SAVE") || allowed.includes("VALIDATE"))
		: !locked && !p.dirty && allowed.includes("COMMIT") && hasCurrentAuthoringValidation(p.context, p.validation);
	const commitHint = canCommit
		? "自动保存、静态校验并提交加工配置，完成后进入结构与运行"
		: hasBlockingIssues
			? "请先修复下方校验阻断项后再提交"
			: "请先保存并通过当前草稿的校验";
	return (
		<ModelWorkbenchPrimaryActions>
			<div className="dmx-editor-toolbar" aria-label="代码编辑操作" role="toolbar">
				{p.context?.publishedForkRequired ? (
					<Button
						primary
						disabled={locked || !allowed.includes("FORK_DRAFT")}
						onClick={() => p.onCreate(p.initialTargetPhysicalName || "")}
					>
						创建新草稿版本
					</Button>
				) : (
					<>
						<Button
							disabled={!canSave}
							title={!p.dirty && p.context?.openDraft ? "当前草稿无未保存变更" : "保存当前工程文件草稿"}
							onClick={p.onSave}
						>
							保存草稿
						</Button>
						<Button disabled={!canValidate} title="执行 dbt 工程静态语法与依赖校验" onClick={p.onValidate}>
							校验
						</Button>
						<Button primary disabled={!canCommit} title={commitHint} onClick={p.onSubmit || p.onCommit}>
							提交加工配置
						</Button>
					</>
				)}
			</div>
		</ModelWorkbenchPrimaryActions>
	);
}
