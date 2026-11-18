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
import { RequestState } from "./PrototypePrimitives";

type Selection = { path: string; directory: boolean };
type Operation = Selection & { kind: "add" | "move" | "remove" };
type TreeNode = Selection & { name: string; children: TreeNode[] };
type FileChangeStatus = "A" | "M" | "D";

const isManagedDependency = (path: string) => path.replace(/\\/g, "/").startsWith("models/.dts_dependencies/");

function extractProjectName(files: DbtDraftFile[], fallback?: string): string {
	if (fallback?.trim()) return fallback.trim();
	const projectYml = files.find((file) => file.path === "dbt_project.yml");
	if (projectYml) {
		const match = projectYml.content.match(/^\s*name\s*:\s*['"]?([a-zA-Z0-9_-]+)['"]?/m);
		if (match?.[1]) return match[1];
	}
	return "dbt_project";
}

function ChevronIcon({ open }: { open: boolean }) {
	return (
		<svg
			aria-hidden="true"
			className={`dmx-ide-icon dmx-ide-chevron${open ? " is-open" : ""}`}
			viewBox="0 0 16 16"
			width="14"
			height="14"
			fill="none"
		>
			<path d="M6 4l4 4-4 4" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" />
		</svg>
	);
}

function FolderIcon({ open, system }: { open?: boolean; system?: boolean }) {
	if (system) {
		return (
			<svg
				aria-hidden="true"
				className="dmx-ide-icon dmx-ide-icon--folder-sys"
				viewBox="0 0 16 16"
				width="15"
				height="15"
				fill="none"
			>
				<path
					d="M2 4.2A1.2 1.2 0 013.2 3h2.9l1.3 1.5h5.4A1.2 1.2 0 0114 5.7v6.1a1.2 1.2 0 01-1.2 1.2H3.2A1.2 1.2 0 012 11.8V4.2z"
					stroke="currentColor"
					strokeWidth="1.3"
				/>
				<circle cx="8" cy="8.8" r="1.3" fill="currentColor" />
			</svg>
		);
	}
	return (
		<svg
			aria-hidden="true"
			className={`dmx-ide-icon dmx-ide-icon--folder${open ? " is-open" : ""}`}
			viewBox="0 0 16 16"
			width="15"
			height="15"
			fill="none"
		>
			<path
				d={
					open
						? "M2 4.2A1.2 1.2 0 013.2 3h2.9l1.3 1.5h5.4A1.2 1.2 0 0114 5.7v1.1H3.6L2.2 12A1.2 1.2 0 012 11.4V4.2zM3.6 6.8h10.8l-1.3 5.2a1.1 1.1 0 01-1.1.8H2.5l1.1-6z"
						: "M2 4.2A1.2 1.2 0 013.2 3h2.9l1.3 1.5h5.4A1.2 1.2 0 0114 5.7v6.1a1.2 1.2 0 01-1.2 1.2H3.2A1.2 1.2 0 012 11.8V4.2z"
				}
				stroke="currentColor"
				strokeWidth="1.25"
				strokeLinejoin="round"
			/>
		</svg>
	);
}

export function DbtFileTypeIcon({ path, primary }: { path: string; primary?: boolean }) {
	const lower = path.toLowerCase();
	if (lower.endsWith(".sql")) {
		const dep = isManagedDependency(path);
		return (
			<svg
				aria-hidden="true"
				className={`dmx-ide-icon ${dep ? "dmx-ide-icon--sql-dep" : primary ? "dmx-ide-icon--sql-primary" : "dmx-ide-icon--sql"}`}
				viewBox="0 0 16 16"
				width="15"
				height="15"
				fill="none"
			>
				<path d="M8 2L13.2 5v6L8 14 2.8 11V5L8 2z" stroke="currentColor" strokeWidth="1.3" strokeLinejoin="round" />
				<path d="M2.8 5L8 8l5.2-3M8 8v6" stroke="currentColor" strokeWidth="1.2" strokeLinejoin="round" />
			</svg>
		);
	}
	if (lower.endsWith(".yml") || lower.endsWith(".yaml")) {
		return (
			<svg
				aria-hidden="true"
				className="dmx-ide-icon dmx-ide-icon--yml"
				viewBox="0 0 16 16"
				width="15"
				height="15"
				fill="none"
			>
				<rect x="2.5" y="2" width="11" height="12" rx="1.5" stroke="currentColor" strokeWidth="1.25" />
				<path d="M5 5.5h6M5 8h4.5M5 10.5h5.5" stroke="currentColor" strokeWidth="1.2" strokeLinecap="round" />
			</svg>
		);
	}
	return (
		<svg
			aria-hidden="true"
			className="dmx-ide-icon dmx-ide-icon--doc"
			viewBox="0 0 16 16"
			width="15"
			height="15"
			fill="none"
		>
			<path
				d="M4 2h5.5L13 5.5V13a1 1 0 01-1 1H4a1 1 0 01-1-1V3a1 1 0 011-1z"
				stroke="currentColor"
				strokeWidth="1.25"
				strokeLinejoin="round"
			/>
			<path d="M9.2 2v3.8H13" stroke="currentColor" strokeWidth="1.2" strokeLinejoin="round" />
		</svg>
	);
}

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
			.slice()
			.sort((a, b) => Number(b.directory) - Number(a.directory) || (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
			.map((node) => ({ ...node, children: sort(node.children) }));
	return sort(root.children);
}

function ProjectTreeNode({
	node,
	depth,
	activePath,
	primaryModelPath,
	selection,
	editable,
	policyReady,
	collapseEpoch,
	choose,
	onQuickAction,
	statusByPath,
	prefixes,
}: {
	node: TreeNode;
	depth: number;
	activePath: string;
	primaryModelPath?: string;
	selection: Selection | null;
	editable: boolean;
	policyReady: boolean;
	collapseEpoch: number;
	choose: (entry: Selection) => void;
	onQuickAction: (kind: Operation["kind"], entry: Selection) => void;
	statusByPath: Map<string, FileChangeStatus>;
	prefixes: readonly string[];
}) {
	const defaultExpanded = node.name !== ".dts_dependencies" && (depth === 0 || activePath.startsWith(`${node.path}/`));
	const [expanded, setExpanded] = useState(defaultExpanded);

	useEffect(() => {
		if (collapseEpoch > 0) setExpanded(false);
	}, [collapseEpoch]);

	useEffect(() => {
		if (activePath.startsWith(`${node.path}/`) || (selection?.directory && selection.path === node.path)) {
			setExpanded(true);
		}
	}, [activePath, node.path, selection]);

	const indentStyle = { paddingLeft: `${10 + depth * 14}px` };

	if (node.directory) {
		const isSystemDir = node.name === ".dts_dependencies" || isReadOnlyProjectPath(node.path, prefixes);
		const isSelectedDir = Boolean(selection?.directory && selection.path === node.path);
		let folderDirty = false;
		statusByPath.forEach((_status, changedPath) => {
			if (changedPath.startsWith(`${node.path}/`)) folderDirty = true;
		});
		return (
			<li className="dmx-ide-tree__group">
				<div className={`dmx-ide-tree__row dmx-ide-tree__row--dir${isSelectedDir ? " is-selected-dir" : ""}`}>
					<button
						type="button"
						className="dmx-ide-tree__item"
						aria-label={`选择目录 ${node.path}`}
						aria-expanded={expanded}
						style={indentStyle}
						onClick={() => {
							setExpanded((prev) => !prev);
							choose(node);
						}}
						title={node.path}
					>
						<ChevronIcon open={expanded} />
						<FolderIcon open={expanded} system={isSystemDir} />
						<span className="dmx-ide-tree__name">{node.name}</span>
						{isSystemDir ? <span className="dmx-ide-pill dmx-ide-pill--readonly">只读</span> : null}
					</button>
					{editable && policyReady && !isSystemDir ? (
						<span className="dmx-ide-tree__hover-actions">
							<button
								type="button"
								title={`在 ${node.path} 下新建文件`}
								aria-label={`在 ${node.path} 下新建文件`}
								onClick={(event) => {
									event.stopPropagation();
									onQuickAction("add", node);
								}}
							>
								+
							</button>
							<button
								type="button"
								title={`重命名或移动 ${node.path}`}
								aria-label={`改名或移动目录 ${node.path}`}
								onClick={(event) => {
									event.stopPropagation();
									onQuickAction("move", node);
								}}
							>
								✎
							</button>
						</span>
					) : null}
					{folderDirty ? <span className="dmx-ide-status-dot" title="目录内含未保存变更" /> : null}
				</div>
				{expanded ? (
					<ul className="dmx-ide-tree__children">
						{node.children.map((child) => (
							<ProjectTreeNode
								key={(child.directory ? "dir:" : "file:") + child.path}
								node={child}
								depth={depth + 1}
								activePath={activePath}
								primaryModelPath={primaryModelPath}
								selection={selection}
								editable={editable}
								policyReady={policyReady}
								collapseEpoch={collapseEpoch}
								choose={choose}
								onQuickAction={onQuickAction}
								statusByPath={statusByPath}
								prefixes={prefixes}
							/>
						))}
					</ul>
				) : null}
			</li>
		);
	}

	const fileReadOnly = isReadOnlyProjectPath(node.path, prefixes);
	const managedDep = isManagedDependency(node.path);
	const isPrimary = Boolean(primaryModelPath && node.path === primaryModelPath);
	const isActive = activePath === node.path;
	const status = statusByPath.get(node.path);

	return (
		<li className="dmx-ide-tree__leaf">
			<div className={`dmx-ide-tree__row${isActive ? " active" : ""}`}>
				<button
					type="button"
					aria-label={node.path}
					title={node.path}
					className={`dmx-ide-tree__item${isActive ? " active" : ""}`}
					aria-pressed={isActive}
					style={{ paddingLeft: `${24 + depth * 14}px` }}
					onClick={() => choose(node)}
				>
					<DbtFileTypeIcon path={node.path} primary={isPrimary} />
					<span className="dmx-ide-tree__name">{node.name}</span>
					{isPrimary ? <span className="dmx-ide-pill dmx-ide-pill--primary">当前模型</span> : null}
					{fileReadOnly ? (
						<span className="dmx-ide-pill dmx-ide-pill--readonly">{managedDep ? "系统依赖" : "只读"}</span>
					) : null}
				</button>
				{editable && policyReady && !fileReadOnly ? (
					<span className="dmx-ide-tree__hover-actions">
						<button
							type="button"
							title={`改名或移动 ${node.name}`}
							aria-label={`改名或移动 ${node.path}`}
							onClick={(event) => {
								event.stopPropagation();
								onQuickAction("move", node);
							}}
						>
							✎
						</button>
						<button
							type="button"
							title={`删除 ${node.name}`}
							aria-label={`删除 ${node.path}`}
							onClick={(event) => {
								event.stopPropagation();
								onQuickAction("remove", node);
							}}
						>
							×
						</button>
					</span>
				) : null}
				{status ? (
					<span
						className={`dmx-ide-status-badge dmx-ide-status-badge--${status.toLowerCase()}`}
						title={status === "A" ? "新增文件（未保存）" : "已修改（未保存）"}
					>
						{status}
					</span>
				) : null}
			</div>
		</li>
	);
}

export function DbtProjectFiles({
	files,
	savedFiles,
	selectedPath,
	primaryModelPath,
	projectName,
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
	primaryModelPath?: string;
	projectName?: string;
	policy: DbtFileEditingPolicy | null;
	editable: boolean;
	scopeId: string;
	onSelect: (path: string, location?: { line: number; column: number }) => void;
	onFilesChange: (files: DbtDraftFile[]) => void;
	renderEditor: (
		file: DbtDraftFile,
		actions: { requestDelete: () => void; requestRename: () => void; showChanges: () => void; canDelete: boolean },
	) => ReactNode;
}) {
	const [selection, setSelection] = useState<Selection | null>(null);
	const [search, setSearch] = useState("");
	const [includeContent, setIncludeContent] = useState(false);
	const [operation, setOperation] = useState<Operation | null>(null);
	const [destination, setDestination] = useState("");
	const [issue, setIssue] = useState("");
	const [comparison, setComparison] = useState(false);
	const [changesExpanded, setChangesExpanded] = useState(true);
	const [explorerExpanded, setExplorerExpanded] = useState(true);
	const [rootExpanded, setRootExpanded] = useState(true);
	const [collapseEpoch, setCollapseEpoch] = useState(0);
	const [tabs, setTabs] = useState<string[]>([]);

	const prefixes = policy?.immutablePathPrefixes || ["models/.dts_dependencies/"];
	const resolvedProjectName = useMemo(() => extractProjectName(files, projectName), [files, projectName]);
	const saved = useMemo(() => new Map(savedFiles.map((file) => [file.path, file.content])), [savedFiles]);
	const currentMap = useMemo(() => new Map(files.map((file) => [file.path, file.content])), [files]);

	const statusByPath = useMemo(() => {
		const result = new Map<string, FileChangeStatus>();
		for (const file of files) {
			if (!saved.has(file.path)) result.set(file.path, "A");
			else if (saved.get(file.path) !== file.content) result.set(file.path, "M");
		}
		for (const file of savedFiles) {
			if (!currentMap.has(file.path)) result.set(file.path, "D");
		}
		return result;
	}, [currentMap, files, saved, savedFiles]);

	const changeEntries = useMemo(
		() =>
			Array.from(statusByPath.entries())
				.map(([path, status]) => ({ path, status }))
				.sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0)),
		[statusByPath],
	);

	const removed = changeEntries.filter((entry) => entry.status === "D").length;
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
		!entry.path ||
		isReadOnlyProjectPath(entry.path, prefixes) ||
		affected(entry).some((file) => isReadOnlyProjectPath(file.path, prefixes));

	const openOperation = (kind: Operation["kind"], entry: Selection) => {
		if (!editable || !policy || (kind !== "add" && locked(entry))) return;
		setIssue("");
		setOperation({ ...entry, kind });
		const folder = entry.directory ? entry.path : entry.path.split("/").slice(0, -1).join("/");
		const defaultPrefix = folder ? `${folder}/` : "models/";
		setDestination(kind === "add" ? defaultPrefix : entry.path);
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
			<aside className="dmx-ide-sidebar" aria-label="dbt 工程资源管理器">
				{changeEntries.length > 0 ? (
					<div className="dmx-ide-section dmx-ide-section--changes">
						<div className="dmx-ide-section__header">
							<button
								type="button"
								className="dmx-ide-section__toggle"
								aria-expanded={changesExpanded}
								onClick={() => setChangesExpanded((prev) => !prev)}
							>
								<ChevronIcon open={changesExpanded} />
								<span>未保存变更</span>
								<span className="dmx-ide-count-pill dmx-ide-count-pill--changes">{changeEntries.length}</span>
							</button>
							<button
								type="button"
								className="dmx-ide-icon-btn"
								title="对比全部未保存变更"
								onClick={() => setComparison(true)}
							>
								对比
							</button>
						</div>
						{changesExpanded ? (
							<ul className="dmx-ide-changes-list" aria-label="待保存变更列表">
								{changeEntries.map(({ path, status }) => {
									const name = path.split("/").pop() || path;
									const dir = path.split("/").slice(0, -1).join("/");
									return (
										<li key={path}>
											<button
												type="button"
												className={`dmx-ide-tree__item${selectedPath === path ? " active" : ""}`}
												title={`${path} (${status === "A" ? "新增" : status === "D" ? "待删除" : "已修改"})`}
												onClick={() => {
													if (status === "D") setComparison(true);
													else onSelect(path);
												}}
											>
												<DbtFileTypeIcon path={path} primary={path === primaryModelPath} />
												<span className="dmx-ide-tree__name">{name}</span>
												{dir ? <small className="dmx-ide-tree__subpath">{dir}</small> : null}
												<span className={`dmx-ide-status-badge dmx-ide-status-badge--${status.toLowerCase()}`}>
													{status}
												</span>
											</button>
										</li>
									);
								})}
							</ul>
						) : null}
					</div>
				) : null}

				<div className="dmx-ide-section dmx-ide-section--explorer">
					<div className="dmx-ide-section__header">
						<button
							type="button"
							className="dmx-ide-section__toggle"
							aria-expanded={explorerExpanded}
							onClick={() => setExplorerExpanded((prev) => !prev)}
						>
							<ChevronIcon open={explorerExpanded} />
							<strong>草稿文件</strong>
							<span className="dmx-ide-count-pill">{files.length}</span>
						</button>
						<div className="dmx-ide-explorer-actions" role="toolbar" aria-label="文件管理操作">
							<button
								type="button"
								className="dmx-ide-icon-btn"
								aria-label="新增"
								title="新建文件"
								disabled={!editable || !policy}
								onClick={() => openOperation("add", selection || { path: "models", directory: true })}
							>
								+
							</button>
							<button
								type="button"
								className="dmx-ide-icon-btn"
								aria-label="改名/移动"
								title={selection ? `重命名或移动 ${selection.path}` : "请先选择文件或目录"}
								disabled={!editable || !policy || !selection || locked(selection)}
								onClick={() => selection && openOperation("move", selection)}
							>
								✎
							</button>
							<button
								type="button"
								className="dmx-ide-icon-btn dmx-ide-icon-btn--danger"
								aria-label="删除"
								title={selection ? `删除 ${selection.path}` : "请先选择可删除的文件或目录"}
								disabled={!editable || !policy || !selection || locked(selection)}
								onClick={() => selection && openOperation("remove", selection)}
							>
								🗑
							</button>
							<button
								type="button"
								className="dmx-ide-icon-btn"
								aria-label="折叠目录"
								title="折叠全部子目录"
								onClick={() => setCollapseEpoch((value) => value + 1)}
							>
								⊟
							</button>
						</div>
					</div>

					{!policy && editable ? (
						<output className="dmx-ide-sidebar__warn">文件操作规则未取得，请刷新页面。</output>
					) : null}

					{explorerExpanded ? (
						<>
							<div className="dmx-ide-search-box">
								<svg
									aria-hidden="true"
									className="dmx-ide-search-box__icon"
									viewBox="0 0 16 16"
									width="13"
									height="13"
									fill="none"
								>
									<circle cx="7" cy="7" r="4.8" stroke="currentColor" strokeWidth="1.4" />
									<path d="M10.6 10.6L14 14" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
								</svg>
								<input
									aria-label="搜索工程文件"
									type="search"
									placeholder="搜索文件名或路径…"
									maxLength={200}
									value={search}
									onChange={(event) => setSearch(event.target.value)}
								/>
								<button
									type="button"
									className={`dmx-ide-search-box__mode${includeContent ? " is-active" : ""}`}
									aria-pressed={includeContent}
									title="同时匹配文件内容"
									onClick={() => setIncludeContent((prev) => !prev)}
								>
									全文
								</button>
							</div>

							<nav aria-label="工程文件" className="dmx-ide-tree">
								{query ? (
									<div className="dmx-ide-search-results">
										<small className="dmx-ide-search-results__count">
											匹配到 {visible.length} 个文件{includeContent ? "（含内容）" : ""}
										</small>
										{visible.map((file) => {
											const status = statusByPath.get(file.path);
											return (
												<button
													type="button"
													key={file.path}
													title={file.path}
													aria-label={file.path}
													onClick={() => selectSearchResult(file)}
													className={`dmx-ide-tree__item dmx-ide-tree__item--search${file.path === selectedPath ? " active" : ""}`}
												>
													<DbtFileTypeIcon path={file.path} primary={file.path === primaryModelPath} />
													<span className="dmx-ide-tree__search-path">
														<b>{file.path.split("/").pop()}</b>
														<small>{file.path}</small>
													</span>
													{status ? (
														<span className={`dmx-ide-status-badge dmx-ide-status-badge--${status.toLowerCase()}`}>
															{status}
														</span>
													) : null}
												</button>
											);
										})}
									</div>
								) : (
									<div className="dmx-ide-project-root">
										<button
											type="button"
											className="dmx-ide-project-root__header"
											aria-expanded={rootExpanded}
											onClick={() => {
												setRootExpanded((prev) => !prev);
												setSelection({ path: "", directory: true });
											}}
											title={`dbt 工程根目录：${resolvedProjectName}`}
										>
											<ChevronIcon open={rootExpanded} />
											<FolderIcon open={rootExpanded} />
											<span className="dmx-ide-project-root__name">{resolvedProjectName}</span>
											{changeEntries.length > 0 ? (
												<span className="dmx-ide-status-dot" title="工程包含未保存变更" />
											) : null}
										</button>
										{rootExpanded ? (
											<ul className="dmx-ide-tree__root-list">
												{tree.map((node) => (
													<ProjectTreeNode
														key={(node.directory ? "dir:" : "file:") + node.path}
														node={node}
														depth={0}
														activePath={selectedPath}
														primaryModelPath={primaryModelPath}
														selection={selection}
														editable={editable}
														policyReady={Boolean(policy)}
														collapseEpoch={collapseEpoch}
														choose={choose}
														onQuickAction={openOperation}
														statusByPath={statusByPath}
														prefixes={prefixes}
													/>
												))}
											</ul>
										) : null}
									</div>
								)}
							</nav>
						</>
					) : null}
				</div>

				<footer className="dmx-ide-sidebar__footer">
					<span>
						{files.length}
						{policy?.maxFiles ? ` / ${policy.maxFiles}` : ""} 个文件
						{removed ? ` · 待删 ${removed}` : ""}
					</span>
					<button type="button" className="dmx-ide-footer-link" onClick={() => setComparison(true)}>
						查看未保存变更{changeEntries.length ? ` (${changeEntries.length})` : ""}
					</button>
				</footer>
			</aside>

			<section className="dmx-ide-main">
				<nav aria-label="已打开文件" className="dmx-ide-tabs">
					{tabs.map((path) => {
						const active = path === selectedPath;
						const status = statusByPath.get(path);
						const basename = path.split("/").pop() || path;
						return (
							<div key={path} className={`dmx-ide-tab${active ? " is-active" : ""}`}>
								<button
									type="button"
									className={`dmx-ide-tab__trigger${active ? " active" : ""}`}
									aria-pressed={active}
									title={path}
									onClick={() => onSelect(path)}
								>
									<DbtFileTypeIcon path={path} primary={path === primaryModelPath} />
									<span className="dmx-ide-tab__name">{basename}</span>
									{status === "A" ? (
										<span className="dmx-ide-status-badge dmx-ide-status-badge--a">A</span>
									) : status === "M" ? (
										<span className="dmx-ide-tab__dirty-dot" title="未保存修改" />
									) : null}
								</button>
								<button
									type="button"
									className="dmx-ide-tab__close"
									aria-label={`关闭 ${path}`}
									disabled={tabs.length <= 1}
									onClick={() => closeTab(path)}
									title={tabs.length <= 1 ? "至少保留一个打开的文件" : `关闭 ${basename}`}
								>
									×
								</button>
							</div>
						);
					})}
				</nav>
				{currentFile ? (
					renderEditor(currentFile, {
						requestDelete: () => openOperation("remove", { path: currentFile.path, directory: false }),
						requestRename: () => openOperation("move", { path: currentFile.path, directory: false }),
						showChanges: () => setComparison(true),
						canDelete: Boolean(editable && policy && !isReadOnlyProjectPath(currentFile.path, prefixes)),
					})
				) : (
					<RequestState description="从左侧工程目录选择文件，或点击「+」新建文件。" kind="empty" title="暂无选中文件" />
				)}
			</section>

			<Modal
				open={Boolean(operation)}
				title={
					operation?.kind === "add"
						? "新建工程文件"
						: operation?.kind === "move"
							? "重命名或移动路径"
							: operation?.directory
								? "删除目录"
								: "删除文件"
				}
				onCancel={() => setOperation(null)}
				onOk={confirmOperation}
				destroyOnClose
				okText={operation?.kind === "remove" ? "确认删除" : "确定"}
				cancelText="取消"
				okButtonProps={{
					danger: operation?.kind === "remove",
					disabled: !editable || !policy || (operation?.kind !== "remove" && Boolean(pathIssue)),
				}}
			>
				{operation?.kind === "remove" ? (
					<p style={{ margin: "8px 0", color: "#334155" }}>
						将从当前草稿移除 <b>{affected(operation).length}</b> 个文件：<code>{operation.path}</code>
					</p>
				) : (
					<label style={{ display: "grid", gap: 6, fontSize: 13 }}>
						<span>工程内相对路径（如 models/ads/my_model.sql）</span>
						<input
							aria-label="完整文件路径"
							value={destination}
							maxLength={policy?.maxPathLength}
							onChange={(event) => {
								setDestination(event.target.value);
								setIssue("");
							}}
							style={{
								width: "100%",
								height: 34,
								padding: "4px 10px",
								border: "1px solid #cbd5e1",
								borderRadius: 6,
								font: "inherit",
							}}
						/>
					</label>
				)}
				{issue || pathIssue ? (
					<p role="alert" style={{ margin: "8px 0 0", color: "#cf3f3f", fontSize: 12 }}>
						{issue || pathIssue}
					</p>
				) : null}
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
