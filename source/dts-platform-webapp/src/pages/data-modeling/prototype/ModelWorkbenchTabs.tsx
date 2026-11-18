import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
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

const directory: WorkbenchTab = { id: "directory", query: "" };
export type WorkbenchGroupGuard = { dirty: boolean; busy: boolean; save: () => Promise<boolean>; discard: () => void };
export function ModelWorkbenchTabs({
	route,
	scopeKey,
	onGuardChange,
}: {
	route: DataModelingRoute;
	scopeKey: string;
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
		[showDirectory, setShowDirectory] = useState(false);
	const contextPromise = useRef<Promise<ModelWorkbenchContext> | null>(null);
	const loadContext = useCallback((onCatalog?: (catalog: ModelWorkbenchCatalogContext) => void) => {
		if (!contextPromise.current)
			contextPromise.current = loadModelWorkbenchContext(onCatalog).catch((error) => {
				contextPromise.current = null;
				throw error;
			});
		return contextPromise.current.then((context) => {
			onCatalog?.(context);
			return context;
		});
	}, []);
	const invalidateContext = useCallback(() => {
		contextPromise.current = null;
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
		(id: string) => {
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
				const last = next[next.length - 1] || directory;
				setActive(last.id);
				setParams(new URLSearchParams(last.query), { replace: true });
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
				{tabs.map((t) => (
					<div key={t.id} className={active === t.id ? "is-active" : ""}>
						<button
							role="tab"
							aria-selected={active === t.id}
							aria-controls={`model-tab-${t.id}`}
							title={t.id === "directory" ? "模型列表" : metadata[t.id]?.title || "正在打开模型"}
							onClick={() => activate(t.id)}
						>
							{t.id === "directory" ? "模型列表" : metadata[t.id]?.title || "正在打开模型"}
							{metadata[t.id]?.dirty ? " *" : ""}
						</button>
						{t.id !== "directory" ? (
							<button
								aria-label={`关闭 ${metadata[t.id]?.title || "模型"}`}
								disabled={metadata[t.id]?.saving}
								onClick={() => (metadata[t.id]?.dirty ? setCloseId(t.id) : remove(t.id))}
							>
								×
							</button>
						) : null}
					</div>
				))}
				{active !== "directory" ? (
					<Button className="dmx-directory-toggle" aria-expanded={showDirectory} onClick={() => setShowDirectory((v) => !v)}>{showDirectory ? "收起目录" : "展开目录"}</Button>
				) : null}
			</div>
			{error ? <p role="alert">{error}</p> : null}
			<div className={active !== "directory" && showDirectory ? "dmx-workspace-with-directory" : ""}>
				{active !== "directory" && showDirectory ? (
					<ModelWorkbenchObjectDirectory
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
							route={route}
							active={active === t.id}
							update={update}
							open={open}
							register={register}
							unregister={unregister}
							loadContext={loadContext}
							invalidateContext={invalidateContext}
							directory={() => activate("directory")}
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
	route,
	active,
	update,
	open,
	register,
	unregister,
	loadContext,
	invalidateContext,
	directory: goDirectory,
}: {
	tab: WorkbenchTab;
	route: DataModelingRoute;
	active: boolean;
	update: (id: string, next: Parameters<SetURLSearchParams>[0]) => void;
	open: (query: string) => void;
	register: (id: string, handle: WorkbenchEditorHandle) => void;
	unregister: (id: string) => void;
	directory: () => void;
	loadContext: (onCatalog?: (catalog: ModelWorkbenchCatalogContext) => void) => Promise<ModelWorkbenchContext>;
	invalidateContext: () => void;
}) {
	const params = useMemo(() => new URLSearchParams(tab.query), [tab.query]);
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
			register: (handle: WorkbenchEditorHandle) => register(tab.id, handle),
			unregister: () => unregister(tab.id),
		}),
		[tab.id, update, open, register, unregister, goDirectory, loadContext, invalidateContext],
	);
	const value = useMemo(() => ({ ...operations, params, active }), [operations, params, active]);
	return (
		<div id={`model-tab-${tab.id}`} role="tabpanel" hidden={!active} style={{ display: active ? undefined : "none" }}>
			<ModelWorkbenchTabScope.Provider value={value}>
				<ModelingWorkbenchBody route={route} />
			</ModelWorkbenchTabScope.Provider>
		</div>
	);
}
