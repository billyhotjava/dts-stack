import { DATABASE_PLACEHOLDER } from "./screenConfigMerge";
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from "./screenSpec";
import type { ScreenConfig } from "./types";
import { parseScreenImportFile, readScreenSource, type ScreenImportFileResult } from "./utils/screenPackage";

const SOURCE_KEY_PATTERN = /^[a-z0-9][a-z0-9._-]{0,127}$/;

/** A screen JSON chosen for import, read the way the list page reads it (sprint108 F1). */
export interface ParsedScreenImport {
	fileName: string;
	/** The file text; the backend hashes it and keeps it as the base of the next import. */
	text: string;
	raw: ScreenImportFileResult;
	normalized: ScreenConfig;
	validation: { errors: string[]; warnings: string[] };
	/** Top-level `id` of the file when it is a valid source key, else null. */
	sourceKey: string | null;
	/** File name without `.json`. */
	revision: string | null;
	/** Database ids still set to {{DATABASE_ID}}, counted on the parsed object. */
	placeholderCount: number;
}

export async function readScreenImportFile(file: File): Promise<ParsedScreenImport> {
	const raw = await parseScreenImportFile(file);
	const text = raw.kind === "json" ? await file.text() : JSON.stringify(raw.payload);
	const normalized = normalizeScreenConfig(raw.source, { id: "" }).config;
	const validation = validateScreenPayload(buildScreenPayload(normalized));
	const id = raw.payload.id;
	return {
		fileName: file.name,
		text,
		raw,
		normalized,
		validation: { errors: validation.errors, warnings: [...validation.warnings, ...raw.warnings] },
		sourceKey: typeof id === "string" && SOURCE_KEY_PATTERN.test(id.trim()) ? id.trim() : null,
		revision: file.name.replace(/\.json$/i, "") || null,
		placeholderCount: countDatabasePlaceholders(normalized),
	};
}

/** {{DATABASE_ID}} count of a chosen file, for the create dialog; never uploads a package's images. */
export async function countFilePlaceholders(file: File): Promise<number> {
	const raw = await parseScreenImportFile(file, { uploadImage: async () => "" });
	return countDatabasePlaceholders(raw.source);
}

/** The stored base text of the last import, normalized like a fresh file. */
export function normalizeImportText(text: string): ScreenConfig {
	const payload = JSON.parse(text) as Record<string, unknown>;
	return normalizeScreenConfig(readScreenSource(payload), { id: "" }).config;
}

export function countDatabasePlaceholders(value: unknown): number {
	if (Array.isArray(value)) return value.reduce<number>((sum, item) => sum + countDatabasePlaceholders(item), 0);
	if (!value || typeof value !== "object") return 0;
	return Object.entries(value as Record<string, unknown>).reduce<number>(
		(sum, [key, child]) =>
			sum + (key === "databaseId" && child === DATABASE_PLACEHOLDER ? 1 : countDatabasePlaceholders(child)),
		0,
	);
}
