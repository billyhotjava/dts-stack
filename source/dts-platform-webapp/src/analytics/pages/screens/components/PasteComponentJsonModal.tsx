import { Alert, Button, Checkbox, Modal } from "antd";
import { useEffect, useMemo, useState } from "react";
import { toast } from "sonner";
import {
	type ComponentSnippet,
	finishPaste,
	parseComponentSnippet,
	preparePaste,
	SNIPPET_FORMATS,
} from "../crossScreenPaste";
import { useScreen } from "../ScreenContext";
import { DatabaseIdPicker } from "./DatabaseIdPicker";

/**
 * "粘贴组件 JSON…" and pasting what was copied in another screen (sprint108 F2-T03): invalid components are listed
 * and skipped, missing variables can be added, unbound databases are bound before PASTE_COMPONENTS.
 */
export function PasteComponentJsonModal() {
	const { state, dispatch, updateConfig, pasteDialog, setPasteDialog, editorReadonly } = useScreen();
	const [text, setText] = useState("");
	const [error, setError] = useState<string | null>(null);
	const [snippet, setSnippet] = useState<ComponentSnippet | null>(null);
	const [addVariables, setAddVariables] = useState(true);
	const [databaseId, setDatabaseId] = useState<number | undefined>(undefined);
	const fromText = !pasteDialog?.snippet;

	useEffect(() => {
		if (!pasteDialog) return;
		setSnippet(pasteDialog.snippet);
		setText("");
		setError(null);
		setAddVariables(true);
		setDatabaseId(undefined);
	}, [pasteDialog]);

	const prepared = useMemo(() => (snippet ? preparePaste(snippet, state.config) : null), [snippet, state.config]);
	const close = () => setPasteDialog(null);

	const read = () => {
		const parsed = parseComponentSnippet(text);
		if ("error" in parsed) {
			setError(parsed.error);
			return;
		}
		setError(null);
		setSnippet(parsed);
	};

	const paste = () => {
		if (!prepared || !snippet) return;
		const components = finishPaste(prepared, state.config, databaseId);
		if (addVariables && prepared.missingVariables.length > 0) {
			updateConfig({ globalVariables: [...(state.config.globalVariables ?? []), ...prepared.missingVariables] });
		}
		dispatch({ type: "PASTE_COMPONENTS", payload: { components } });
		toast.success(
			snippet.sourceScreenName
				? `已从《${snippet.sourceScreenName}》粘贴 ${components.length} 个组件`
				: `已粘贴 ${components.length} 个组件`,
		);
		close();
	};

	const canPaste =
		!editorReadonly &&
		!!prepared &&
		prepared.components.length > 0 &&
		(prepared.pendingDatabase.length === 0 || !!databaseId);

	const footer = snippet
		? [
				fromText && (
					<Button key="back" onClick={() => setSnippet(null)}>
						返回修改
					</Button>
				),
				<Button key="cancel" onClick={close}>
					取消
				</Button>,
				<Button key="paste" type="primary" disabled={!canPaste} onClick={paste}>
					粘贴
				</Button>,
			]
		: [
				<Button key="cancel" onClick={close}>
					取消
				</Button>,
				<Button key="read" type="primary" disabled={!text.trim()} onClick={read}>
					识别
				</Button>,
			];

	return (
		<Modal
			open={!!pasteDialog}
			title="粘贴组件"
			width={640}
			onCancel={close}
			maskClosable={false}
			destroyOnClose
			footer={footer}
		>
			{!snippet ? (
				<div className="flex flex-col gap-2 text-xs">
					<div>把组件 JSON 粘贴到下面。{SNIPPET_FORMATS}。</div>
					<textarea
						aria-label="组件 JSON"
						className="h-64 w-full resize-none rounded border border-border-default p-2 font-mono text-xs"
						spellCheck={false}
						value={text}
						onChange={(event) => setText(event.target.value)}
					/>
					{error && <Alert type="error" showIcon message={error} />}
				</div>
			) : (
				<div className="flex flex-col gap-2 text-[13px]" data-testid="paste-review">
					<div>
						{snippet.sourceScreenName ? `来自《${snippet.sourceScreenName}》，` : ""}可以粘贴{" "}
						{prepared?.components.length ?? 0} 个组件，粘贴后会生成新的组件 ID。
					</div>
					{prepared?.invalid.map((item) => (
						<Alert key={item} type="warning" showIcon message={item} />
					))}
					{prepared && prepared.missingVariables.length > 0 && (
						<Checkbox checked={addVariables} onChange={(event) => setAddVariables(event.target.checked)}>
							缺少变量 {prepared.missingVariables.map((variable) => variable.key).join("、")}，一并添加
						</Checkbox>
					)}
					{prepared?.autoDatabase !== undefined && <div>数据库占位已按本屏的数据库绑定。</div>}
					{prepared && prepared.pendingDatabase.length > 0 && (
						<div>
							<div className="mb-1">有 {prepared.pendingDatabase.length} 个组件需要选择查询数据库：</div>
							<DatabaseIdPicker value={databaseId ?? 0} onChange={setDatabaseId} />
						</div>
					)}
				</div>
			)}
		</Modal>
	);
}
