import { Alert, Button, Modal } from "antd";
import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import { formatDiffValue } from "../../screenConfigDiff";
import type { ScreenComponent } from "../../types";
import { checkComponentJson, componentJsonText, componentUpdates } from "./componentJsonDraft";

interface ComponentJsonEditorProps {
	component: ScreenComponent;
	readonly?: boolean;
	onApply: (updates: Partial<ScreenComponent>) => void;
}

/** 属性面板 → 高级 → “编辑配置 JSON” (sprint108 F2-T01); applying goes through UPDATE_COMPONENT, so Ctrl+Z undoes it. */
export function ComponentJsonEditor({ component, readonly, onApply }: ComponentJsonEditorProps) {
	const [open, setOpen] = useState(false);
	const original = useMemo(() => componentJsonText(component), [component]);
	const [text, setText] = useState(original);
	const [checkedText, setCheckedText] = useState(original);

	useEffect(() => {
		if (!open) return;
		const timer = window.setTimeout(() => setCheckedText(text), 300);
		return () => window.clearTimeout(timer);
	}, [open, text]);

	const check = useMemo(() => checkComponentJson(component, checkedText), [component, checkedText]);
	const pending = text !== checkedText;
	const canApply = !pending && !!check.next && check.errors.length === 0 && check.changes.length > 0;

	const openEditor = () => {
		setText(original);
		setCheckedText(original);
		setOpen(true);
	};

	const format = () => {
		try {
			setText(JSON.stringify(JSON.parse(text), null, 2));
		} catch {
			// leave the text as it is; the check shows where it breaks
		}
	};

	const apply = () => {
		if (!check.next) return;
		onApply(componentUpdates(component, check.next));
		setOpen(false);
		toast.success("已应用，可撤销（Ctrl+Z）");
	};

	return (
		<div className="property-section py-3">
			<Button size="small" block disabled={readonly} onClick={openEditor}>
				编辑配置 JSON
			</Button>
			<div className="mt-1 text-[11px] text-text-muted">表单里没有的配置项，可以在这里直接改。</div>
			<Modal
				open={open}
				title={`编辑配置 JSON：${component.name || component.id}（${component.id} · ${component.type}）`}
				width={960}
				onCancel={() => setOpen(false)}
				maskClosable={false}
				destroyOnClose
				footer={[
					<Button key="format" onClick={format}>
						格式化
					</Button>,
					<Button key="reset" onClick={() => setText(original)}>
						恢复原值
					</Button>,
					<Button key="cancel" onClick={() => setOpen(false)}>
						取消
					</Button>,
					<Button key="apply" type="primary" disabled={!canApply} onClick={apply}>
						应用
					</Button>,
				]}
			>
				<div className="grid grid-cols-[3fr_2fr] gap-3">
					<textarea
						aria-label="组件配置 JSON"
						className="h-[460px] w-full resize-none rounded border border-border-default p-2 font-mono text-xs"
						spellCheck={false}
						value={text}
						onChange={(event) => setText(event.target.value)}
					/>
					<div className="flex h-[460px] flex-col gap-2 overflow-auto text-xs">
						{check.errors.map((error) => (
							<Alert key={error} type="error" showIcon message={error} />
						))}
						{check.warnings.map((warning) => (
							<Alert key={warning} type="warning" showIcon message={warning} />
						))}
						{check.unknownKeys.length > 0 && (
							<Alert
								type="warning"
								showIcon
								message={`未知配置项：${check.unknownKeys.join("、")}（编辑器不认识，可能无效）`}
							/>
						)}
						<div className="font-semibold">改动预览{pending ? "（检查中…）" : ""}</div>
						{check.changes.length === 0 ? (
							<div className="text-text-muted">没有改动</div>
						) : (
							check.changes.map((change) => (
								<div key={change.path} className="break-all" data-change-path={change.path}>
									<span className="font-medium">{change.path}</span>{" "}
									{change.oldValue === undefined
										? `（新增）${formatDiffValue(change.newValue, 40)}`
										: change.newValue === undefined
											? `（删除）${formatDiffValue(change.oldValue, 40)}`
											: `${formatDiffValue(change.oldValue, 40)} → ${formatDiffValue(change.newValue, 40)}`}
								</div>
							))
						)}
					</div>
				</div>
			</Modal>
		</div>
	);
}
