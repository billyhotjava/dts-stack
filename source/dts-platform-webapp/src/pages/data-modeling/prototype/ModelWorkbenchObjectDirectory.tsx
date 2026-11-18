import { useEffect, useMemo, useRef, useState } from "react";
import {
	listModelWorkbenchCatalogPage,
	type ModelWorkbenchCatalogEntry,
	type ModelWorkbenchCatalogPage,
} from "@/api/modelSpecApi";
import { Button } from "./PrototypePrimitives";
import { normalizeModelingRequestFailure } from "./services/planningProjectionService";

const TYPES: [string, string][] = [
	["", "全部对象"],
	["SOURCE", "贴源表 (ODS)"],
	["DIMENSION", "维度表 (DIM)"],
	["FACT", "明细表 (DWD)"],
	["SUMMARY", "汇总表 (DWS)"],
	["APPLICATION", "应用表 (ADS)"],
	["DIMENSION_DEFINITION", "概念维度"],
];

type DirectoryGroupKey = "ODS" | "DIM" | "DWD" | "DWS" | "ADS" | "OTHER";

type DirectoryGroupMeta = {
	key: DirectoryGroupKey;
	badge: string;
	title: string;
	tone: "ods" | "dim" | "dwd" | "dws" | "ads" | "other";
};

const DIRECTORY_GROUPS: DirectoryGroupMeta[] = [
	{ key: "ODS", badge: "ODS", title: "贴源层", tone: "ods" },
	{ key: "DIM", badge: "DIM", title: "公共维度", tone: "dim" },
	{ key: "DWD", badge: "DWD", title: "明细事实层", tone: "dwd" },
	{ key: "DWS", badge: "DWS", title: "汇总层", tone: "dws" },
	{ key: "ADS", badge: "ADS", title: "应用层", tone: "ads" },
	{ key: "OTHER", badge: "未分层", title: "待归类对象", tone: "other" },
];

const OBJECT_TYPE_LABELS: Record<ModelWorkbenchCatalogEntry["objectType"], string> = {
	SOURCE: "贴源表",
	DIMENSION: "维度表",
	FACT: "明细表",
	SUMMARY: "汇总表",
	APPLICATION: "应用表",
	DIMENSION_DEFINITION: "概念维度",
};

export function directoryEntryKey(entry: Pick<ModelWorkbenchCatalogEntry, "kind" | "id">): string {
	return `${entry.kind}:${entry.id}`;
}

export function resolveDirectoryGroupKey(entry: ModelWorkbenchCatalogEntry): DirectoryGroupKey {
	if (entry.kind === "DIMENSION_DEFINITION" || entry.objectType === "DIMENSION") return "DIM";
	if (entry.layer === "ODS" || entry.objectType === "SOURCE") return "ODS";
	if (entry.layer === "DWD" || entry.objectType === "FACT") return "DWD";
	if (entry.layer === "DWS" || entry.objectType === "SUMMARY") return "DWS";
	if (entry.layer === "ADS" || entry.objectType === "APPLICATION") return "ADS";
	return "OTHER";
}

export function UnifiedModelIcon() {
	return (
		<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
			<path
				d="M8 1.9L13.4 4.9v6.2L8 14.1 2.6 11.1V4.9L8 1.9Z"
				stroke="currentColor"
				strokeWidth="1.35"
				strokeLinejoin="round"
			/>
			<path d="M2.6 4.9L8 8l5.4-3.1M8 8v6.1" stroke="currentColor" strokeWidth="1.25" />
		</svg>
	);
}

export function ObjectTypeIcon({ objectType }: { objectType: ModelWorkbenchCatalogEntry["objectType"] }) {
	switch (objectType) {
		case "SOURCE":
			return (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<ellipse cx="8" cy="4" rx="4.8" ry="1.9" stroke="currentColor" strokeWidth="1.35" />
					<path d="M3.2 4v8c0 1.05 2.15 1.9 4.8 1.9s4.8-.85 4.8-1.9V4" stroke="currentColor" strokeWidth="1.35" />
					<path d="M3.2 8c0 1.05 2.15 1.9 4.8 1.9s4.8-.85 4.8-1.9" stroke="currentColor" strokeWidth="1.25" />
				</svg>
			);
		case "DIMENSION":
		case "DIMENSION_DEFINITION":
			return (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<path d="M8 2.1L13.9 8 8 13.9 2.1 8 8 2.1Z" stroke="currentColor" strokeWidth="1.35" strokeLinejoin="round" />
					<circle cx="8" cy="8" r="1.6" stroke="currentColor" strokeWidth="1.25" />
				</svg>
			);
		case "SUMMARY":
			return (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<path d="M8 2.2L13.6 5 8 7.8 2.4 5 8 2.2Z" stroke="currentColor" strokeWidth="1.35" strokeLinejoin="round" />
					<path
						d="M2.4 8.2L8 11l5.6-2.8M2.4 11.2L8 14l5.6-2.8"
						stroke="currentColor"
						strokeWidth="1.35"
						strokeLinecap="round"
						strokeLinejoin="round"
					/>
				</svg>
			);
		case "APPLICATION":
			return (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<rect x="2.2" y="2.5" width="11.6" height="11" rx="2" stroke="currentColor" strokeWidth="1.35" />
					<path
						d="M5.2 10.6V7.8M8 10.6V5.4M10.8 10.6V6.8"
						stroke="currentColor"
						strokeWidth="1.4"
						strokeLinecap="round"
					/>
				</svg>
			);
		default:
			return (
				<svg aria-hidden="true" viewBox="0 0 16 16" width="14" height="14" fill="none">
					<path
						d="M8 1.9L13.4 4.9v6.2L8 14.1 2.6 11.1V4.9L8 1.9Z"
						stroke="currentColor"
						strokeWidth="1.35"
						strokeLinejoin="round"
					/>
					<path d="M2.6 4.9L8 8l5.4-3.1M8 8v6.1" stroke="currentColor" strokeWidth="1.25" />
				</svg>
			);
	}
}

export function objectTypeTone(objectType: ModelWorkbenchCatalogEntry["objectType"]): string {
	switch (objectType) {
		case "SOURCE":
			return "ods";
		case "DIMENSION":
		case "DIMENSION_DEFINITION":
			return "dim";
		case "SUMMARY":
			return "dws";
		case "APPLICATION":
			return "ads";
		default:
			return "dwd";
	}
}

export function ModelWorkbenchObjectDirectory({
	onOpen,
	activeEntryKey = "",
	openEntryKeys,
	dirtyEntryKeys,
}: {
	onOpen: (entry: ModelWorkbenchCatalogEntry) => void;
	activeEntryKey?: string;
	openEntryKeys?: ReadonlySet<string>;
	dirtyEntryKeys?: ReadonlySet<string>;
}) {
	const [query, setQuery] = useState(""),
		[type, setType] = useState(""),
		[page, setPage] = useState(0),
		[retry, setRetry] = useState(0);
	const [collapsedGroups, setCollapsedGroups] = useState<Record<string, boolean>>({});
	const [view, setView] = useState<ModelWorkbenchCatalogPage | null>(null),
		[loading, setLoading] = useState(false),
		[failure, setFailure] = useState("");
	const epoch = useRef(0);

	useEffect(() => {
		void retry;
		const current = ++epoch.current;
		setLoading(true);
		setFailure("");
		const timer = setTimeout(
			() =>
				void listModelWorkbenchCatalogPage({
					page,
					size: 50,
					query,
					objectType: (type || undefined) as ModelWorkbenchCatalogEntry["objectType"] | undefined,
				})
					.then((next) => {
						if (current === epoch.current) setView(next);
					})
					.catch((error) => {
						if (current === epoch.current) {
							setView(null);
							setFailure(normalizeModelingRequestFailure(error, "对象目录读取失败。").message);
						}
					})
					.finally(() => {
						if (current === epoch.current) setLoading(false);
					}),
			query.trim() ? 200 : 0,
		);
		return () => {
			clearTimeout(timer);
			epoch.current++;
		};
	}, [query, type, page, retry]);

	const groupedSections = useMemo(() => {
		const items = view?.content || [];
		const buckets = new Map<DirectoryGroupKey, ModelWorkbenchCatalogEntry[]>();
		for (const entry of items) {
			const groupKey = resolveDirectoryGroupKey(entry);
			const list = buckets.get(groupKey);
			if (list) list.push(entry);
			else buckets.set(groupKey, [entry]);
		}
		return DIRECTORY_GROUPS.filter((meta) => (buckets.get(meta.key)?.length || 0) > 0).map((meta) => ({
			...meta,
			entries: buckets.get(meta.key) || [],
		}));
	}, [view]);

	const allCollapsed =
		groupedSections.length > 0 && groupedSections.every((section) => Boolean(collapsedGroups[section.key]));

	const toggleAllGroups = () => {
		const nextState = !allCollapsed;
		const nextMap: Record<string, boolean> = {};
		for (const section of groupedSections) {
			nextMap[section.key] = nextState;
		}
		setCollapsedGroups(nextMap);
	};

	const toggleGroup = (key: DirectoryGroupKey) => {
		setCollapsedGroups((current) => ({ ...current, [key]: !current[key] }));
	};

	return (
		<aside className="dmx-object-directory" aria-label="模型对象目录">
			<header className="dmx-dir-header">
				<div className="dmx-dir-header__title">
					<svg aria-hidden="true" viewBox="0 0 16 16" width="15" height="15" fill="none">
						<path
							d="M2.2 3.6c0-.6.5-1.1 1.1-1.1h2.8l1.3 1.5h5.3c.6 0 1.1.5 1.1 1.1v6.8c0 .6-.5 1.1-1.1 1.1H3.3c-.6 0-1.1-.5-1.1-1.1V3.6Z"
							stroke="currentColor"
							strokeWidth="1.35"
							strokeLinejoin="round"
						/>
					</svg>
					<h3>对象目录</h3>
					{view ? <span className="dmx-dir-header__count">{view.totalElements}</span> : null}
				</div>
				{groupedSections.length > 1 ? (
					<button
						type="button"
						className="dmx-dir-header__collapse"
						title={allCollapsed ? "展开全部分层" : "折叠全部分层"}
						onClick={toggleAllGroups}
					>
						{allCollapsed ? "展开" : "折叠"}
					</button>
				) : null}
			</header>

			<div className="dmx-dir-controls">
				<div className="dmx-dir-search">
					<svg
						className="dmx-dir-search__icon"
						aria-hidden="true"
						viewBox="0 0 16 16"
						width="13"
						height="13"
						fill="none"
					>
						<circle cx="7.2" cy="7.2" r="4.6" stroke="currentColor" strokeWidth="1.4" />
						<path d="M10.7 10.7L13.6 13.6" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
					</svg>
					<input
						aria-label="搜索模型对象"
						placeholder="搜索名称或编码"
						value={query}
						onChange={(e) => {
							setQuery(e.target.value);
							setPage(0);
						}}
					/>
					{query ? (
						<button
							type="button"
							className="dmx-dir-search__clear"
							aria-label="清空目录搜索"
							onClick={() => {
								setQuery("");
								setPage(0);
							}}
						>
							×
						</button>
					) : null}
				</div>
				<select
					aria-label="目录对象类型"
					value={type}
					onChange={(e) => {
						setType(e.target.value);
						setPage(0);
					}}
				>
					{TYPES.map(([value, label]) => (
						<option key={value} value={value}>
							{label}
						</option>
					))}
				</select>
			</div>

			<div className="dmx-dir-body">
				{loading ? (
					<output className="dmx-dir-state">加载中…</output>
				) : failure ? (
					<div className="dmx-dir-state dmx-dir-state--error">
						<p role="alert">{failure}</p>
						<Button onClick={() => setRetry((v) => v + 1)}>重试</Button>
					</div>
				) : !groupedSections.length ? (
					<p className="dmx-dir-state">当前范围暂无对象。</p>
				) : (
					<div className="dmx-dir-tree">
						{groupedSections.map((section) => {
							const collapsed = Boolean(collapsedGroups[section.key]);
							return (
								<section key={section.key} className="dmx-dir-group" aria-label={`${section.badge} ${section.title}`}>
									<button
										type="button"
										className="dmx-dir-group__header"
										aria-expanded={!collapsed}
										onClick={() => toggleGroup(section.key)}
									>
										<svg
											className={`dmx-dir-group__chevron${collapsed ? " is-collapsed" : ""}`}
											aria-hidden="true"
											viewBox="0 0 12 12"
											width="11"
											height="11"
											fill="none"
										>
											<path
												d="M3 4.5L6 7.5 9 4.5"
												stroke="currentColor"
												strokeWidth="1.4"
												strokeLinecap="round"
												strokeLinejoin="round"
											/>
										</svg>
										<span className={`dmx-dir-group__badge dmx-dir-group__badge--${section.tone}`}>
											{section.badge}
										</span>
										<span className="dmx-dir-group__title">{section.title}</span>
										<span className="dmx-dir-group__count">{section.entries.length}</span>
									</button>
									{!collapsed ? (
										<ul className="dmx-dir-group__list">
											{section.entries.map((entry) => {
												const key = directoryEntryKey(entry);
												const isActive = activeEntryKey === key;
												const isOpen = Boolean(openEntryKeys?.has(key));
												const isDirty = Boolean(dirtyEntryKeys?.has(key));
												const displayTitle = entry.name || entry.code;
												const statusText = entry.status === "PUBLISHED" ? "已发布" : "草稿";
												const subtitleParts = [
													OBJECT_TYPE_LABELS[entry.objectType] || "模型",
													entry.revision > 0 ? `r${entry.revision}` : "",
													!entry.domainId ? "未归属" : statusText,
												].filter(Boolean);
												return (
													<li key={entry.id} className="dmx-dir-item">
														<button
															type="button"
															className={[
																"dmx-dir-item__btn",
																isActive ? "is-active" : "",
																!isActive && isOpen ? "is-open" : "",
															]
																.filter(Boolean)
																.join(" ")}
															aria-current={isActive ? "true" : undefined}
															onClick={() => onOpen(entry)}
															title={`${displayTitle}${entry.code && entry.code !== "—" && entry.code !== displayTitle ? ` (${entry.code})` : ""} · ${subtitleParts.join(" · ")}`}
														>
															<span
																className={`dmx-dir-item__icon dmx-dir-item__icon--${objectTypeTone(entry.objectType)}`}
															>
																<ObjectTypeIcon objectType={entry.objectType} />
															</span>
															<span className="dmx-dir-item__title">{displayTitle}</span>
															{isDirty ? (
																<span className="dmx-dir-item__dot dmx-dir-item__dot--dirty" title="存在未保存修改" />
															) : isActive || isOpen ? (
																<span className="dmx-dir-item__dot dmx-dir-item__dot--open" title="已在工作区打开" />
															) : entry.status === "PUBLISHED" ? (
																<span className="dmx-dir-item__dot dmx-dir-item__dot--published" title="已发布" />
															) : null}
														</button>
													</li>
												);
											})}
										</ul>
									) : null}
								</section>
							);
						})}
					</div>
				)}
			</div>

			{(view?.totalPages || 0) > 1 || page > 0 ? (
				<footer className="dmx-dir-pagination">
					<Button disabled={loading || !page} onClick={() => setPage((v) => v - 1)}>
						上一页
					</Button>
					<span>
						{page + 1} / {view?.totalPages || 1}
					</span>
					<Button disabled={loading || !view || page + 1 >= view.totalPages} onClick={() => setPage((v) => v + 1)}>
						下一页
					</Button>
				</footer>
			) : null}
		</aside>
	);
}
