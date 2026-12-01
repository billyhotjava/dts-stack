import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { createSearchParams, useSearchParams, type SetURLSearchParams } from "react-router";
import type { DataModelingRoute } from "../types";
import { ModelingWorkbenchBody } from "./ModelingWorkbenchBody";
import { ModelWorkbenchTabScope, type WorkbenchEditorHandle } from "./ModelWorkbenchTabScope";
import { ModelWorkbenchNavigationGuard } from "./ModelWorkbenchNavigationGuard";
import { ModelUnsavedChangesDialog } from "./ModelUnsavedChangesDialog";
import { ModelWorkbenchObjectDirectory } from "./ModelWorkbenchObjectDirectory";
import { Button } from "./PrototypePrimitives";
import {
	openWorkbenchTab,
	persistedWorkbenchTabs,
	restoreWorkbenchTabs,
	safeWorkbenchQuery,
	workbenchObjectKey,
	type WorkbenchTab,
} from "./workbenchTabState";
import {
	loadModelWorkbenchContext,
	type ModelCreateKind,
	type ModelWorkbenchContext,
	type ModelWorkbenchCatalogContext,
} from "./services/modelWorkbenchService";
import "./modelWorkbenchTabs.css";

function tabDirectoryEntryKey(query: string): string {
	const p = new URLSearchParams(query);
	const dimensionId = p.get("dimensionDefinitionId");
	if (dimensionId) return `DIMENSION_DEFINITION:${dimensionId}`;
	const modelId = p.get("modelSpecId");
	if (modelId) return `MODEL_SPEC:${modelId}`;
	return "";
}

const directory: WorkbenchTab = { id: "directory", query: "" };
export type WorkbenchGroupGuard = { dirty: boolean; busy: boolean; save: () => Promise<boolean>; discard: () => void };
export function ModelWorkbenchTabs({
	route,
	scopeKey,
	onGuardChange,
	hasCreationDepartment = true,
	departmentField,
}: {
	route: DataModelingRoute;
	scopeKey: string;
	hasCreationDepartment?: boolean;
	departmentField?: ReactNode;
	onGuardChange?: (guard: WorkbenchGroupGuard | null) => void;
}) {
	const workspaceRef=useRef<HTMLElement|null>(null);
	const [params, setParams] = useSearchParams();
	const storageKey = `dts.modeling.tabs.v1:${scopeKey}`;
	const [tabs, setTabs] = useState<WorkbenchTab[]>(() => {
		let restored: WorkbenchTab[] = [];
		try {
			restored = restoreWorkbenchTabs(localStorage.getItem(storageKey));
		} catch {}
		const list = [directory, ...restored];
		const query = safeWorkbenchQuery(params);
		return workbenchObjectKey(query) === "directory" ? list : openWorkbenchTab(list, query, crypto.randomUUID()).tabs;
	});
	const [active, setActive] = useState(
		() =>
			tabs.find((t) => workbenchObjectKey(t.query) === workbenchObjectKey(safeWorkbenchQuery(params)))?.id ||
			tabs[tabs.length - 1].id,
	);
	const [metadata, setMetadata] = useState<Record<string, Pick<WorkbenchEditorHandle, "title" | "dirty" | "saving">>>(
		{},
	);
	const handles = useRef(new Map<string, WorkbenchEditorHandle>());
	const [closeId, setCloseId] = useState<string | null>(null),
		[error, setError] = useState(""),
		[showDirectory, setShowDirectory] = useState(false),
		[catalogVersion, setCatalogVersion] = useState(0);
	const contextPromise = useRef<Promise<ModelWorkbenchContext> | null>(null);
	const loadContext = useCallback((onCatalog?: (catalog: ModelWorkbenchCatalogContext) => void) => {
		if (!contextPromise.current)
			contextPromise.current = loadModelWorkbenchContext(onCatalog, hasCreationDepartment).catch((error) => {
				contextPromise.current = null;
				throw error;
			});
		return contextPromise.current.then((context) => {
			onCatalog?.(context);
			return context;
		});
	}, [hasCreationDepartment]);
	const invalidateContext = useCallback(() => {
		contextPromise.current = null;
		setCatalogVersion((version) => version + 1);
	}, []);
	const unregister = useCallback((id: string) => {
		handles.current.delete(id);
	}, []);
	const tabsRef = useRef(tabs),
		activeRef = useRef(active);
	tabsRef.current = tabs;
	activeRef.current = active;
	const savingRef = useRef(false);
	savingRef.current = Object.values(metadata).some((m) => m.saving);
	const anyDirty = Object.values(metadata).some((m) => m.dirty);
	const activate = useCallback(
		(id: string) => {
			const tab = tabsRef.current.find((t) => t.id === id);
			if (!tab) return;
			setActive(id);
			setParams(new URLSearchParams(tab.query), { replace: true });
			setError("");
		},
		[setParams],
	);
	const open = useCallback(
		(query: string) => {
			const result = openWorkbenchTab(tabsRef.current, query, crypto.randomUUID());
			if (result.error) {
				setError(result.error);
				return;
			}
			setTabs(result.tabs);
			setActive(result.activeId);
			const selected = result.tabs.find((t) => t.id === result.activeId)!;
			setParams(new URLSearchParams(selected.query), { replace: true });
			setError("");
		},
		[setParams],
	);
	const remove = useCallback(
		(id: string, nextActiveTab?: WorkbenchTab) => {
			if (id === "directory") return;
			const next = tabsRef.current.filter((t) => t.id !== id);
			handles.current.delete(id);
			setTabs(next);
			setMetadata((old) => {
				const n = { ...old };
				delete n[id];
				return n;
			});
			setCloseId(null);
			if (activeRef.current === id) {
				const nextActive = nextActiveTab ?? next[next.length - 1] ?? directory;
				setActive(nextActive.id);
				setParams(new URLSearchParams(nextActive.query), { replace: true });
			}
		},
		[setParams],
	);
	const update = useCallback(
		(id: string, next: Parameters<SetURLSearchParams>[0]) => {
			const tab = tabsRef.current.find((t) => t.id === id);
			if (!tab) return;
			const changed = createSearchParams(typeof next === "function" ? next(new URLSearchParams(tab.query)) : next);
			const query = safeWorkbenchQuery(changed);
			if (
				id !== "directory" &&
				workbenchObjectKey(tab.query) !== "directory" &&
				workbenchObjectKey(query) === "directory" &&
				!(new URLSearchParams(tab.query).has("createKind") && (changed.has("step") || changed.has("view")))
			) {
				remove(id);
				return;
			}
			setTabs((current) => current.map((t) => (t.id === id ? { ...t, query } : t)));
			if (activeRef.current === id) setParams(new URLSearchParams(query), { replace: true });
		},
		[remove, setParams],
	);
	const register = useCallback((id: string, handle: WorkbenchEditorHandle) => {
		handles.current.set(id, handle);
		setMetadata((current) => {
			const old = current[id];
			if (old?.title === handle.title && old?.dirty === handle.dirty && old?.saving === handle.saving) return current;
			return { ...current, [id]: { title: handle.title, dirty: handle.dirty, saving: handle.saving } };
		});
	}, []);
	const saveAll = async () => {
		for (const handle of handles.current.values()) if (handle.dirty && !(await handle.save())) return false;
		return true;
	};
	const discardAll = () => {
		for (const handle of handles.current.values()) if (handle.dirty) handle.discard();
	};
	useLayoutEffect(() => {
		onGuardChange?.({ dirty: anyDirty, busy: savingRef.current, save: saveAll, discard: discardAll });
	});
	const guardCallbackRef = useRef(onGuardChange);
	guardCallbackRef.current = onGuardChange;
	useEffect(() => () => guardCallbackRef.current?.(null), []);
	const globalQuery = safeWorkbenchQuery(params);
	useEffect(() => {
		const tab = tabsRef.current.find((t) => t.id === activeRef.current);
		if (tab?.query === globalQuery) return;
		if (
			tab &&
			workbenchObjectKey(globalQuery) !== "directory" &&
			workbenchObjectKey(tab.query) === workbenchObjectKey(globalQuery)
		) {
			setTabs((current) => current.map((t) => (t.id === tab.id ? { ...t, query: globalQuery } : t)));
			return;
		}
		if (
			tab &&
			new URLSearchParams(tab.query).has("createKind") &&
			workbenchObjectKey(globalQuery) === "directory" &&
			(new URLSearchParams(globalQuery).has("step") || new URLSearchParams(globalQuery).has("view"))
		) {
			const next = new URLSearchParams(globalQuery),
				old = new URLSearchParams(tab.query);
			next.set("createKind", old.get("createKind")!);
			if (old.has("categoryId")) next.set("categoryId", old.get("categoryId")!);
			update(tab.id, next);
			return;
		}
		open(globalQuery);
	}, [globalQuery, open, update]);
	useEffect(() => {
		try {
			localStorage.setItem(storageKey, JSON.stringify(persistedWorkbenchTabs(tabs)));
		} catch {}
	}, [tabs, storageKey]);
    useLayoutEffect(()=>{
        const workspace=workspaceRef.current;
        const main=workspace?.closest<HTMLElement>('[data-slot="slash-layout-main"]');
        if(!workspace || !main)return;
        const previousX=main.style.overflowX,previousY=main.style.overflowY;
        main.style.overflowX="visible";main.style.overflowY="visible";
        const offset=()=>{
            const host=main.parentElement;
            const header=host?.querySelector<HTMLElement>('[data-slot="slash-layout-header"]');
            const nav=host?.querySelector<HTMLElement>('[data-slot="slash-layout-nav"]');
            workspace.style.setProperty("--dmx-workbench-sticky-top",`${(header?.getBoundingClientRect().height || 0)+(nav?.getBoundingClientRect().height || 0)}px`);
        };
        offset();window.addEventListener("resize",offset);
        return ()=>{main.style.overflowX=previousX;main.style.overflowY=previousY;window.removeEventListener("resize",offset);};
    },[]);
	return (
		<section ref={workspaceRef} className="dmx-tab-workspace" aria-label="建模工作区">
			<div className="dmx-workspace-tabbar" role="tablist" aria-label="打开的模型">
				{tabs.map((t, index) => {
					const isDirectory = t.id === "directory";
					const isActive = active === t.id;
					const isDirty = Boolean(metadata[t.id]?.dirty);
					const tabTitle = isDirectory ? "模型列表" : metadata[t.id]?.title || (new URLSearchParams(t.query).has("createKind") ? "新建模型" : "正在打开模型");
					return (
						<div
							key={t.id}
							className={[
								"dmx-workspace-tab",
								isDirectory ? "is-directory" : "is-model",
								isActive ? "is-active" : "",
								isDirty ? "is-dirty" : "",
								isDirectory && tabs.length > 1 ? "has-divider" : "",
							]
								.filter(Boolean)
								.join(" ")}
							data-index={index}
						>
							<button
								role="tab"
								aria-selected={isActive}
								aria-controls={`model-tab-${t.id}`}
								title={tabTitle}
								onClick={() => activate(t.id)}
							>
								<span className="dmx-workspace-tab__icon" aria-hidden="true">
									{isDirectory ? (
										<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
											<rect x="2" y="2" width="5" height="5" rx="1.2" stroke="currentColor" strokeWidth="1.4" />
											<rect x="9" y="2" width="5" height="5" rx="1.2" stroke="currentColor" strokeWidth="1.4" />
											<rect x="2" y="9" width="5" height="5" rx="1.2" stroke="currentColor" strokeWidth="1.4" />
											<rect x="9" y="9" width="5" height="5" rx="1.2" stroke="currentColor" strokeWidth="1.4" />
										</svg>
									) : (
										<svg viewBox="0 0 16 16" width="14" height="14" fill="none">
											<path
												d="M8 1.8L13.5 4.9v6.2L8 14.2 2.5 11.1V4.9L8 1.8Z"
												stroke="currentColor"
												strokeWidth="1.4"
												strokeLinejoin="round"
											/>
											<path d="M2.5 4.9L8 8l5.5-3.1M8 8v6.2" stroke="currentColor" strokeWidth="1.3" />
										</svg>
									)}
								</span>
								<span className="dmx-workspace-tab__label">
									{tabTitle}
									{isDirty ? <i className="dmx-workspace-tab__dirty"> *</i> : null}
								</span>
							</button>
							{!isDirectory ? (
								<button
									className="dmx-workspace-tab__close"
									aria-label={`关闭 ${metadata[t.id]?.title || "模型"}`}
									disabled={metadata[t.id]?.saving}
									onClick={() => (isDirty ? setCloseId(t.id) : remove(t.id))}
								>
									×
								</button>
							) : null}
						</div>
					);
				})}
				{active !== "directory" ? (
					<Button className="dmx-directory-toggle" aria-expanded={showDirectory} onClick={() => setShowDirectory((v) => !v)}>{showDirectory ? "收起目录" : "展开目录"}</Button>
				) : null}
			</div>
			{error ? <p role="alert">{error}</p> : null}
			<div className={active !== "directory" && showDirectory ? "dmx-workspace-with-directory" : ""}>
				{active !== "directory" && showDirectory ? (
					<ModelWorkbenchObjectDirectory
						activeEntryKey={tabDirectoryEntryKey(tabs.find((t) => t.id === active)?.query || "")}
						openEntryKeys={new Set(tabs.map((t) => tabDirectoryEntryKey(t.query)).filter(Boolean))}
						dirtyEntryKeys={
							new Set(
								tabs
									.filter((t) => metadata[t.id]?.dirty)
									.map((t) => tabDirectoryEntryKey(t.query))
									.filter(Boolean),
							)
						}
						onOpen={(e) =>
							open(
								new URLSearchParams({
									[e.kind === "DIMENSION_DEFINITION" ? "dimensionDefinitionId" : "modelSpecId"]: e.id,
								}).toString(),
							)
						}
					/>
				) : null}
				<div className="dmx-workspace-tabpanes">
					{tabs.map((t) => (
						<TabPane
							key={t.id}
							tab={t}
							hasCreationDepartment={hasCreationDepartment}
							departmentField={departmentField}
							route={route}
							active={active === t.id}
							update={update}
							open={open}
							register={register}
							unregister={unregister}
							loadContext={loadContext}
							invalidateContext={invalidateContext}
							catalogVersion={catalogVersion}
							directory={() => activate("directory")}
							closeToDirectory={() => remove(t.id, directory)}
						/>
					))}
				</div>
			</div>
			<ModelWorkbenchNavigationGuard
				allowSamePath
				dirty={anyDirty}
				savingRef={savingRef}
				onSave={saveAll}
				onDiscard={discardAll}
			/>
			{closeId ? (
				<ModelUnsavedChangesDialog
					onStay={() => setCloseId(null)}
					onSave={() => handles.current.get(closeId)?.save() || Promise.resolve(false)}
					onSaved={() => remove(closeId)}
					onDiscard={() => {
						handles.current.get(closeId)?.discard();
						remove(closeId);
					}}
				/>
			) : null}
		</section>
	);
}
function TabPane({
	tab,
	hasCreationDepartment,
	departmentField,
	route,
	active,
	update,
	open,
	register,
	unregister,
	loadContext,
	invalidateContext,
	catalogVersion,
	directory: goDirectory,
	closeToDirectory,
}: {
	tab: WorkbenchTab;
	hasCreationDepartment: boolean;
	departmentField?: ReactNode;
	route: DataModelingRoute;
	active: boolean;
	update: (id: string, next: Parameters<SetURLSearchParams>[0]) => void;
	open: (query: string) => void;
	register: (id: string, handle: WorkbenchEditorHandle) => void;
	unregister: (id: string) => void;
	directory: () => void;
	closeToDirectory: () => void;
	loadContext: (onCatalog?: (catalog: ModelWorkbenchCatalogContext) => void) => Promise<ModelWorkbenchContext>;
	invalidateContext: () => void;
	catalogVersion: number;
}) {
	const params = useMemo(() => new URLSearchParams(tab.query), [tab.query]);
	const creating = params.has("createKind") && !params.has("modelSpecId") && !params.has("dimensionDefinitionId");
	const operations = useMemo(
		() => ({
			setParams: ((next) => update(tab.id, next)) as SetURLSearchParams,
			openModel: (id: string, revision?: number) =>
				open(new URLSearchParams({ modelSpecId: id, ...(revision ? { revision: String(revision) } : {}) }).toString()),
			openDimension: (id: string) => open(new URLSearchParams({ dimensionDefinitionId: id }).toString()),
			create: (kind: ModelCreateKind, category = "") =>
				open(
					new URLSearchParams({
						createKind: kind,
						categoryId: category,
						step: "definition",
						view: "visual",
					}).toString(),
				),
			loadContext,
			invalidateContext,
			directory: goDirectory,
			closeToDirectory,
			register: (handle: WorkbenchEditorHandle) => register(tab.id, handle),
			unregister: () => unregister(tab.id),
		}),
		[tab.id, update, open, register, unregister, goDirectory, closeToDirectory, loadContext, invalidateContext],
	);
	const value = useMemo(
		() => ({ ...operations, params, active, catalogVersion }),
		[operations, params, active, catalogVersion],
	);
	return (
		<div id={`model-tab-${tab.id}`} role="tabpanel" hidden={!active} style={{ display: active ? undefined : "none" }}>
			{active && creating && departmentField}
			{(!creating || hasCreationDepartment) && (
				<ModelWorkbenchTabScope.Provider value={value}>
					<ModelingWorkbenchBody route={route} />
				</ModelWorkbenchTabScope.Provider>
			)}
		</div>
	);
}
