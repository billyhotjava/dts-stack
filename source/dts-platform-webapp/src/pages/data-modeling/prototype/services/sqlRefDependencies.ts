import type { DbtDraftFile } from "@/api/dbtImplementationDraftApi";
import {
	isModelSpecReferenceTargetAllowed,
	type ModelSpecRevisionRef,
	type ModelSpecView,
} from "@/features/modeling/contracts/modelSpecV2Contract";
import { MODEL_KIND_CONFIG, type ModelSpecDraft } from "./modelWorkbenchService";

const isDependencyStubPath = (path: string): boolean => {
	const normalized = path.replace(/\\/g, "/").replace(/^\/+/, "");
	return (
		normalized.startsWith("models/.dts_dependencies/") ||
		normalized.startsWith("models/dts_dependencies/")
	);
};

const sqlModelBasename = (path: string): string | null => {
	const normalized = path.replace(/\\/g, "/").trim();
	if (!normalized.toLowerCase().endsWith(".sql")) return null;
	const slash = normalized.lastIndexOf("/");
	const fileName = slash >= 0 ? normalized.slice(slash + 1) : normalized;
	const base = fileName.slice(0, -4).trim();
	return base ? base.toLowerCase() : null;
};

const stripSqlAndJinjaComments = (sql: string): string =>
	sql
		.replace(/\{#[\s\S]*?#\}/g, " ")
		.replace(/\/\*[\s\S]*?\*\//g, " ")
		.replace(/--[^\r\n]*/g, " ");

const REF_PATTERN = /\{\{\s*ref\(\s*(?:['"][^'"]+['"]\s*,\s*)?['"]([A-Za-z_][A-Za-z0-9_]*)['"]\s*\)\s*\}\}/g;

export const modelProxyRefName = (modelSpecId: string): string =>
	`dts_ref_${modelSpecId.replace(/-/g, "").slice(0, 12).toLowerCase()}`;

export function extractExternalSqlRefNames(files: DbtDraftFile[]): string[] {
	const userSqlFiles = files.filter(
		(file) => file.path.toLowerCase().endsWith(".sql") && !isDependencyStubPath(file.path),
	);
	if (!userSqlFiles.length) return [];
	const internalNames = new Set<string>();
	for (const file of userSqlFiles) {
		const base = sqlModelBasename(file.path);
		if (base) internalNames.add(base);
	}
	const refs = new Set<string>();
	for (const file of userSqlFiles) {
		const cleaned = stripSqlAndJinjaComments(file.content || "");
		for (const match of cleaned.matchAll(REF_PATTERN)) {
			const target = match[1]?.trim().toLowerCase();
			if (target && !internalNames.has(target)) {
				refs.add(target);
			}
		}
	}
	return Array.from(refs);
}

/**
 * Synchronizes `draft.dependsOn` from `{{ ref(...) }}` calls in user SQL files when saving/validating in Code Mode.
 * Models whose SQL ref uses a backend-only dbtUniqueId alias (e.g. Chinese display name vs physical table name)
 * are authoritatively resolved by the backend authoring service on save.
 */
export function syncSqlRefDependencies(
	draft: ModelSpecDraft,
	files: DbtDraftFile[],
	models: ModelSpecView[],
): ModelSpecDraft {
	const modelType = MODEL_KIND_CONFIG[draft.createKind]?.modelType;
	if (!modelType || modelType === "SOURCE" || modelType === "DIMENSION") {
		return draft;
	}
	const userSqlFiles = files.filter(
		(file) => file.path.toLowerCase().endsWith(".sql") && !isDependencyStubPath(file.path),
	);
	if (!userSqlFiles.length) return draft;

	const refNames = extractExternalSqlRefNames(files);
	if (!refNames.length) {
		return draft.dependsOn.length ? { ...draft, dependsOn: [] } : draft;
	}

	const owner = { modelType, planId: draft.planId };
	const existingById = new Map(draft.dependsOn.map((ref) => [ref.modelSpecId, ref.revision]));
	const dimensionIds = new Set(draft.dimensionRefs.map((ref) => ref.modelSpecId));
	const candidates = models.filter(
		(candidate) =>
			candidate.id !== draft.base?.id &&
			!dimensionIds.has(candidate.id) &&
			isModelSpecReferenceTargetAllowed(owner, candidate, "UPSTREAM"),
	);

	const resolved: ModelSpecRevisionRef[] = [];
	const resolvedIds = new Set<string>();
	let unmatchedCount = 0;

	for (const refName of refNames) {
		const samePlanMatch = candidates.find(
			(candidate) =>
				candidate.planId === draft.planId &&
				(modelProxyRefName(candidate.id) === refName || candidate.name.trim().toLowerCase() === refName),
		);
		const match =
			samePlanMatch ||
			candidates.find(
				(candidate) =>
					modelProxyRefName(candidate.id) === refName || candidate.name.trim().toLowerCase() === refName,
			);
		if (match) {
			if (!resolvedIds.has(match.id)) {
				resolvedIds.add(match.id);
				resolved.push({
					modelSpecId: match.id,
					revision: existingById.get(match.id) ?? match.revision,
				});
			}
		} else {
			unmatchedCount += 1;
		}
	}

	if (unmatchedCount > 0) {
		for (const existing of draft.dependsOn) {
			if (!resolvedIds.has(existing.modelSpecId)) {
				resolvedIds.add(existing.modelSpecId);
				resolved.push(existing);
			}
		}
	}

	const unchanged =
		resolved.length === draft.dependsOn.length &&
		resolved.every(
			(item, index) =>
				item.modelSpecId === draft.dependsOn[index]?.modelSpecId &&
				item.revision === draft.dependsOn[index]?.revision,
		);
	return unchanged ? draft : { ...draft, dependsOn: resolved };
}
