import { Modal } from "antd";
import { type ReactNode, useEffect, useMemo, useState } from "react";
import type { DbtDraftFile, DbtFileEditingPolicy } from "@/api/dbtImplementationDraftApi";
import { DbtProjectChanges } from "./DbtProjectChanges";
import {
	addProjectFile,
	isReadOnlyProjectPath,
	moveProjectPath,
	projectPathIssue,
	removeProjectPath,
} from "./dbtProjectFileOperations";
import { Button, RequestState } from "./PrototypePrimitives";

type Selection = { path: string; directory: boolean };
type Operation = Selection & { kind: "add" | "move" | "remove" };
type TreeNode = Selection & { name: string; children: TreeNode[] };

function projectTree(files: DbtDraftFile[]): TreeNode[] {
	const root: TreeNode = { path: "", name: "", directory: true, children: [] };
	const directories = new Map<string, TreeNode>([["", root]]);
	for (const file of files) {
		const parts = file.path.split("/");
		let parent = root;
		let path = "";
		for (const part of parts.slice(0, -1)) {
			path = path ? `${path}/${part}` : part;
			let directory = directories.get(path);
			if (!directory) {
				directory = { path, name: part, directory: true, children: [] };
				directories.set(path, directory);
				parent.children.push(directory);
			}
			parent = directory;
		}
		parent.children.push({ path: file.path, name: parts[parts.length - 1], directory: false, children: [] });
	}
	const sort = (nodes: TreeNode[]): TreeNode[] =>
		nodes
			.sort((a, b) => Number(b.directory) - Number(a.directory) || (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
			.map((node) => ({ ...node, children: sort(node.children) }));
	return sort(root.children);
}

function ProjectTreeNode({
	node,
	activePath,
	selection,
	choose,
	changed,
	prefixes,
}: {
	node: TreeNode;
	activePath: string;
	selection: Selection | null;
	choose: (entry: Selection) => void;
	changed: Set<string>;
	prefixes: readonly string[];
}) {
	const [expanded, setExpanded] = useState(node.path.split("/").length === 1 || activePath.startsWith(`${node.path}/`));
	useEffect(() => {
		if (activePath.startsWith(`${node.path}/`) || (selection?.directory && selection.path === node.path))
			setExpanded(true);
	}, [activePath, node.path, selection]);
	if (node.directory)
		return (
			<li>
				<details open={expanded} onToggle={(event) => setExpanded(event.currentTarget.open)}>
					<summary style={{ cursor: "pointer", overflowWrap: "anywhere" }}>
						<button
							type="button"
							onClick={() => choose(node)}
							aria-label={`选择目录 ${node.path}`}
							style={{
								display: "inline",
								width: "auto",
								padding: 0,
								border: 0,
								background: "transparent",
								color: "inherit",
								font: "inherit",
								cursor: "pointer",
							}}
						>
							{node.name}
							{selection?.directory && selection.path === node.path ? " · 已选" : ""}
						</button>
					</summary>
					<ul style={{ listStyle: "none", paddingLeft: 12, margin: 0 }}>
						{node.children.map((child) => (
							<ProjectTreeNode
								key={(child.directory ? "dir:" : "file:") + child.path}
								node={child}
								activePath={activePath}
								selection={selection}
								choose={choose}
								changed={changed}
								prefixes={prefixes}
							/>
						))}
					</ul>
				</details>
			</li>
		);
	return (
		<li>
			<Button
				type="text"
				aria-label={node.path}
				title={node.path}
				className={activePath === node.path ? "active" : ""}
				aria-pressed={activePath === node.path}
				onClick={() => choose(node)}
				style={{ textAlign: "left", width: "100%", overflowWrap: "anywhere" }}
			>
				{node.name}
				{changed.has(node.path) ? " *" : ""}
				{isReadOnlyProjectPath(node.path, prefixes) ? " · 只读" : ""}
			</Button>
		</li>
	);
}

export function DbtProjectFiles({
	files,
	savedFiles,
	selectedPath,
	policy,
	editable,
	scopeId,
	onSelect,
	onFilesChange,
	renderEditor,
}: {
	files: DbtDraftFile[];
	savedFiles: DbtDraftFile[];
	selectedPath: string;
	policy: DbtFileEditingPolicy | null;
	editable: boolean;
	scopeId: string;
	onSelect: (path: string, location?: { line: number; column: number }) => void;
	onFilesChange: (files: DbtDraftFile[]) => void;
	renderEditor: (
		file: DbtDraftFile,
		actions: { requestDelete: () => void; showChanges: () => void; canDelete: boolean },
	) => ReactNode;
}) {
	const [selection, setSelection] = useState<Selection | null>(null);
	const [search, setSearch] = useState("");
	const [includeContent, setIncludeContent] = useState(false);
	const [operation, setOperation] = useState<Operation | null>(null);
	const [destination, setDestination] = useState("");
	const [issue, setIssue] = useState("");
	const [comparison, setComparison] = useState(false);
	const [tabs, setTabs] = useState<string[]>([]);
	const prefixes = policy?.immutablePathPrefixes || ["models/.dts_dependencies/"];
	const saved = useMemo(() => new Map(savedFiles.map((file) => [file.path, file.content])), [savedFiles]);
	const changed = useMemo(
		() =>
			new Set(
				files.filter((file) => !saved.has(file.path) || saved.get(file.path) !== file.content).map((file) => file.path),
			),
		[files, saved],
	);
	const removed = savedFiles.filter((file) => !files.some((current) => current.path === file.path)).length;
	const query = search.trim().toLowerCase();
	const visible = useMemo(
		() =>
			files.filter(
				(file) =>
					!query ||
					file.path.toLowerCase().includes(query) ||
					(includeContent && file.content.toLowerCase().includes(query)),
			),
		[files, query, includeContent],
	);
	const tree = useMemo(() => projectTree(files), [files]);
	const currentFile = files.find((file) => file.path === selectedPath);
	useEffect(() => {
		if (selectedPath) setSelection({ path: selectedPath, directory: false });
	}, [selectedPath]);
	useEffect(() => {
		setTabs((current) => {
			const next = current.filter((path) => files.some((file) => file.path === path));
			if (files.some((file) => file.path === selectedPath) && !next.includes(selectedPath)) next.push(selectedPath);
			return next.length === current.length && next.every((path, index) => path === current[index]) ? current : next;
		});
	}, [files, selectedPath]);
	const choose = (entry: Selection) => {
		setSelection(entry);
		if (!entry.directory) onSelect(entry.path);
	};
	const affected = (entry: Selection) =>
		files.filter((file) => (entry.directory ? file.path.startsWith(`${entry.path}/`) : file.path === entry.path));
	const locked = (entry: Selection) =>
		isReadOnlyProjectPath(entry.path, prefixes) ||
		affected(entry).some((file) => isReadOnlyProjectPath(file.path, prefixes));
	const openOperation = (kind: Operation["kind"], entry: Selection) => {
		if (!editable || !policy || (kind !== "add" && locked(entry))) return;
		setIssue("");
		setOperation({ ...entry, kind });
		const folder = entry.directory ? entry.path : entry.path.split("/").slice(0, -1).join("/");
		setDestination(kind === "add" ? (folder ? `${folder}/` : "") : entry.path);
	};
	const confirmOperation = () => {
		if (!operation || !editable || !policy) return;
		const result =
			operation.kind === "add"
				? addProjectFile(files, destination, policy)
				: operation.kind === "move"
					? moveProjectPath(files, operation.path, destination, policy, operation.directory, selectedPath)
					: removeProjectPath(files, operation.path, policy, operation.directory, selectedPath);
		if (!result.ok) {
			setIssue(result.error);
			return;
		}
		if (result.files !== files) {
			onFilesChange(result.files);
			onSelect(result.activePath);
		}
		setSelection(
			operation.kind === "move"
				? { path: result.targetPath, directory: operation.directory }
				: result.activePath
					? { path: result.activePath, directory: false }
					: null,
		);
		setOperation(null);
	};
	const pathIssue =
		operation && operation.kind !== "remove" && policy ? projectPathIssue(destination, policy.maxPathLength) : null;
	const selectSearchResult = (file: DbtDraftFile) => {
		setSelection({ path: file.path, directory: false });
		const position = includeContent && query ? file.content.toLowerCase().indexOf(query) : -1;
		if (position < 0) {
			onSelect(file.path);
			return;
		}
		const preceding = file.content.slice(0, position);
		onSelect(file.path, { line: preceding.split("\n").length, column: position - preceding.lastIndexOf("\n") });
	};
	const closeTab = (path: string) => {
		if (tabs.length <= 1) return;
		const next = tabs.filter((item) => item !== path);
		setTabs(next);
		if (path === selectedPath) onSelect(next[Math.max(0, tabs.indexOf(path) - 1)] || next[0]);
	};
	return (
		<>
			<aside>
				<strong>草稿文件</strong>
				<div style={{ display: "flex", flexWrap: "wrap", gap: 4 }}>
					<Button
						disabled={!editable || !policy}
						onClick={() => openOperation("add", selection || { path: "", directory: true })}
					>
						新增
					</Button>
					<Button
						disabled={!editable || !policy || !selection || locked(selection)}
						onClick={() => selection && openOperation("move", selection)}
					>
						改名/移动
					</Button>
					<Button
						danger
						disabled={!editable || !policy || !selection || locked(selection)}
						onClick={() => selection && openOperation("remove", selection)}
					>
						删除
					</Button>
				</div>
				{!policy ? <output>文件操作规则未取得，请刷新页面。</output> : null}
				<input
					aria-label="搜索工程文件"
					type="search"
					placeholder="搜索文件路径"
					maxLength={200}
					value={search}
					onChange={(event) => setSearch(event.target.value)}
				/>
				<label>
					<input
						type="checkbox"
						style={{ width: "auto" }}
						checked={includeContent}
						onChange={(event) => setIncludeContent(event.target.checked)}
					/>{" "}
					包含文件内容
				</label>
				<p>{selection ? (selection.directory ? "目录：" : "文件：") + selection.path : "选择文件或目录"}</p>
				<nav aria-label="工程文件" style={{ maxHeight: 440, overflow: "auto", overflowWrap: "anywhere" }}>
					{query ? (
						<>
							<small>找到 {visible.length} 个文件</small>
							{visible.map((file) => (
								<Button
									type="text"
									key={file.path}
									title={file.path}
									aria-label={file.path}
									onClick={() => selectSearchResult(file)}
									className={file.path === selectedPath ? "active" : ""}
								>
									{file.path}
									{changed.has(file.path) ? " *" : ""}
								</Button>
							))}
						</>
					) : (
						<ul style={{ listStyle: "none", paddingLeft: 0, margin: 0 }}>
							{tree.map((node) => (
								<ProjectTreeNode
									key={(node.directory ? "dir:" : "file:") + node.path}
									node={node}
									activePath={selectedPath}
									selection={selection}
									choose={choose}
									changed={changed}
									prefixes={prefixes}
								/>
							))}
						</ul>
					)}
				</nav>
				<small>
					{files.length}/{policy?.maxFiles ?? "—"} 个文件{removed ? ` · 待删除 ${removed} 个文件` : ""}
				</small>
				<Button type="text" onClick={() => setComparison(true)}>
					查看未保存变更
				</Button>
			</aside>
			<section>
				<nav aria-label="已打开文件" style={{ display: "flex", gap: 4, overflowX: "auto", maxWidth: "100%" }}>
					{tabs.map((path) => (
						<div key={path} style={{ display: "flex", flexShrink: 0, alignItems: "center" }}>
							<Button
								type="text"
								className={path === selectedPath ? "active" : ""}
								aria-pressed={path === selectedPath}
								title={path}
								onClick={() => onSelect(path)}
							>
								{path.split("/").pop()}
								{changed.has(path) ? " *" : ""}
							</Button>
							<Button
								type="text"
								aria-label={`关闭 ${path}`}
								disabled={tabs.length <= 1}
								onClick={() => closeTab(path)}
							>
								×
							</Button>
						</div>
					))}
				</nav>
				{currentFile ? (
					renderEditor(currentFile, {
						requestDelete: () => openOperation("remove", { path: currentFile.path, directory: false }),
						showChanges: () => setComparison(true),
						canDelete: Boolean(editable && policy && !isReadOnlyProjectPath(currentFile.path, prefixes)),
					})
				) : (
					<RequestState description="选择已有文件或新增文件。" kind="empty" title="暂无选中文件" />
				)}
			</section>
			<Modal
				open={Boolean(operation)}
				title={
					operation?.kind === "add"
						? "新增文件"
						: operation?.kind === "move"
							? "改名或移动"
							: operation?.directory
								? "删除目录"
								: "删除文件"
				}
				onCancel={() => setOperation(null)}
				onOk={confirmOperation}
				destroyOnClose
				okText={operation?.kind === "remove" ? "删除" : "确定"}
				okButtonProps={{
					danger: operation?.kind === "remove",
					disabled: !editable || !policy || (operation?.kind !== "remove" && Boolean(pathIssue)),
				}}
			>
				{operation?.kind === "remove" ? (
					<p>
						从当前草稿删除 {affected(operation).length} 个文件：{operation.path}
					</p>
				) : (
					<label>
						完整路径
						<input
							aria-label="完整文件路径"
							value={destination}
							maxLength={policy?.maxPathLength}
							onChange={(event) => {
								setDestination(event.target.value);
								setIssue("");
							}}
						/>
					</label>
				)}
				{issue || pathIssue ? <p role="alert">{issue || pathIssue}</p> : null}
			</Modal>
			{comparison ? (
				<DbtProjectChanges
					scopeId={scopeId}
					files={files}
					savedFiles={savedFiles}
					initialPath={selectedPath}
					onClose={() => setComparison(false)}
				/>
			) : null}
		</>
	);
}
