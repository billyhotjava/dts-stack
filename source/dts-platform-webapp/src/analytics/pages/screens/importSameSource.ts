import { analyticsApi } from "../../api/analyticsApi";

/**
 * List page → editor hand-over for "合并到该大屏" (sprint108 F1-T04). The chosen file travels in sessionStorage
 * because a File cannot cross a navigation; the editor takes it once and removes it.
 */
export const PENDING_IMPORT_KEY = "dts.screen.pendingImport";

export interface PendingImport {
	screenId: string;
	fileName: string;
	text: string;
}

export type SameSourceScreen = { screenId: number; screenName: string; revision?: string | null; importedAt: string };

export function savePendingImport(pending: PendingImport): boolean {
	try {
		window.sessionStorage.setItem(PENDING_IMPORT_KEY, JSON.stringify(pending));
		return true;
	} catch {
		return false;
	}
}

/** The file handed over for this screen, removed on read; null when missing, unreadable or for another screen. */
export function takePendingImport(screenId: string): PendingImport | null {
	let raw: string | null;
	try {
		raw = window.sessionStorage.getItem(PENDING_IMPORT_KEY);
		window.sessionStorage.removeItem(PENDING_IMPORT_KEY);
	} catch {
		return null;
	}
	if (!raw) return null;
	try {
		const pending = JSON.parse(raw) as Partial<PendingImport>;
		if (String(pending.screenId) !== String(screenId)) return null;
		if (typeof pending.fileName !== "string" || typeof pending.text !== "string") return null;
		return { screenId: String(pending.screenId), fileName: pending.fileName, text: pending.text };
	} catch {
		return null;
	}
}

/** Screens whose current base came from this source; a failed lookup only hides the hint. */
export async function findSameSourceScreens(
	sourceKey: string | null,
	api: Pick<typeof analyticsApi, "findScreenImportSources"> = analyticsApi,
): Promise<SameSourceScreen[]> {
	if (!sourceKey) return [];
	try {
		return await api.findScreenImportSources(sourceKey);
	} catch (err) {
		console.warn("[screens-import] same-source lookup failed:", err);
		return [];
	}
}
