import type { ScreenComponent, ScreenConfig, ScreenGlobalVariable } from "./types";
import { findVariableReferences } from "./variableReferences";

/**
 * Components copied in one screen and pasted in another (sprint108 F2-T03). The page clipboard is lost on
 * navigation, so a copy is also kept in localStorage; Chrome 95 over HTTP has no system clipboard API.
 */
export const CLIPBOARD_KEY = "dts.screen.clipboard.v1";

export interface ScreenClipboard {
	version: 1;
	copiedAt: string;
	sourceScreenId: string;
	sourceScreenName: string;
	components: ScreenComponent[];
	/** Only the variables the copied components use. */
	variables: ScreenGlobalVariable[];
}

export function buildScreenClipboard(
	config: ScreenConfig,
	components: ScreenComponent[],
	now = new Date(),
): ScreenClipboard {
	const used = findVariableReferences(components);
	return {
		version: 1,
		copiedAt: now.toISOString(),
		sourceScreenId: String(config.id ?? ""),
		sourceScreenName: config.name ?? "",
		components,
		variables: (config.globalVariables ?? []).filter((variable) => used.has(variable.key)),
	};
}

export function writeScreenClipboard(clipboard: ScreenClipboard): void {
	const text = JSON.stringify(clipboard);
	try {
		window.localStorage.setItem(CLIPBOARD_KEY, text);
	} catch {
		// storage unavailable or full: the page clipboard still works
	}
	try {
		void navigator.clipboard?.writeText(text).catch(() => undefined);
	} catch {
		// no system clipboard over HTTP
	}
}

export function readScreenClipboard(): ScreenClipboard | null {
	try {
		const raw = window.localStorage.getItem(CLIPBOARD_KEY);
		if (!raw) return null;
		const parsed = JSON.parse(raw) as ScreenClipboard;
		return parsed?.version === 1 && Array.isArray(parsed.components) ? parsed : null;
	} catch {
		return null;
	}
}

export function hasScreenClipboard(): boolean {
	return (readScreenClipboard()?.components.length ?? 0) > 0;
}
