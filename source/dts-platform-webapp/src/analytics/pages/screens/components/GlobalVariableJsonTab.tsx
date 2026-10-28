import { Alert, Button } from "antd";
import { useEffect, useMemo, useState } from "react";
import { checkVariablesJson, variablesJsonText } from "../globalVariableJson";
import type { ScreenComponent, ScreenGlobalVariable } from "../types";

interface GlobalVariableJsonTabProps {
	variables: ScreenGlobalVariable[];
	components: ScreenComponent[];
	onApply: (next: ScreenGlobalVariable[]) => void;
}

/** The variable list as JSON, for fields the form does not offer such as dependsOn (sprint108 F2-T02). */
export function GlobalVariableJsonTab({ variables, components, onApply }: GlobalVariableJsonTabProps) {
	const original = useMemo(() => variablesJsonText(variables), [variables]);
	const [text, setText] = useState(original);
	const [checkedText, setCheckedText] = useState(original);

	useEffect(() => {
		setText(original);
		setCheckedText(original);
	}, [original]);

	useEffect(() => {
		const timer = window.setTimeout(() => setCheckedText(text), 300);
		return () => window.clearTimeout(timer);
	}, [text]);

	const check = useMemo(
		() => checkVariablesJson(variables, checkedText, components),
		[checkedText, components, variables],
	);
	const canApply = text === checkedText && !!check.next && check.changes.length > 0;

	return (
		<div className="grid grid-cols-[3fr_2fr] gap-3">
			<textarea
				aria-label="全局变量 JSON"
				className="h-[420px] w-full resize-none rounded border border-border-default p-2 font-mono text-xs"
				spellCheck={false}
				value={text}
				onChange={(event) => setText(event.target.value)}
			/>
			<div className="flex h-[420px] flex-col gap-2 overflow-auto text-xs">
				{check.errors.map((error) => (
					<Alert key={error} type="error" showIcon message={error} />
				))}
				{check.warnings.map((warning) => (
					<Alert key={warning} type="warning" showIcon message={warning} />
				))}
				<div className="font-semibold">改动预览</div>
				{check.changes.length === 0 ? (
					<div className="text-text-muted">没有改动</div>
				) : (
					check.changes.map((change) => <div key={change}>{change}</div>)
				)}
				<div className="mt-auto flex gap-2">
					<Button size="small" onClick={() => setText(original)}>
						恢复原值
					</Button>
					<Button size="small" type="primary" disabled={!canApply} onClick={() => check.next && onApply(check.next)}>
						应用
					</Button>
				</div>
			</div>
		</div>
	);
}
