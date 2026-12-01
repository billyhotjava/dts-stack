import { createContext, useContext } from "react";
import { useSearchParams, type SetURLSearchParams } from "react-router";
import type {
	ModelWorkbenchCatalogContext,
	ModelWorkbenchContext,
	ModelCreateKind,
} from "./services/modelWorkbenchService";

export type WorkbenchEditorHandle = {
	title: string;
	dirty: boolean;
	saving: boolean;
	save: () => Promise<boolean>;
	discard: () => void;
};
export type WorkbenchTabScopeValue = {
	active: boolean;
	params: URLSearchParams;
	setParams: SetURLSearchParams;
	openModel: (id: string, revision?: number) => void;
	openDimension: (id: string) => void;
	create: (kind: ModelCreateKind, category?: string) => void;
	directory: () => void;
	closeToDirectory: () => void;
	register: (handle: WorkbenchEditorHandle) => void;
	unregister: () => void;
	loadContext: (onCatalog?: (context: ModelWorkbenchCatalogContext) => void) => Promise<ModelWorkbenchContext>;
	invalidateContext: () => void;
	catalogVersion?: number;
};
export const ModelWorkbenchTabScope = createContext<WorkbenchTabScopeValue | null>(null);
export const useWorkbenchTabScope = () => useContext(ModelWorkbenchTabScope);
export function useWorkbenchSearchParams(): ReturnType<typeof useSearchParams> {
	const router = useSearchParams(),
		scope = useWorkbenchTabScope();
	return scope ? [scope.params, scope.setParams] : router;
}
