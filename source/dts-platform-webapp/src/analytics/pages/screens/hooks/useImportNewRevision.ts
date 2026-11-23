import { useCallback, useState } from "react";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel } from "@/utils/classification";
import {
	analyticsApi,
	HttpError,
	type ScreenImportClassificationSummary,
	type ScreenImportResult,
} from "../../../api/analyticsApi";
import {
	applyMergeChoices,
	type MergeChoice,
	MergeInputError,
	type MergeResult,
	mergeScreenConfigs,
} from "../screenConfigMerge";
import { normalizeImportText, type ParsedScreenImport, readScreenImportFile } from "../screenImportFile";
import { buildScreenPayload } from "../screenSpec";
import type { ScreenConfig } from "../types";

/** closed → picking → parsing → loading-base → reviewing → saving → closed (sprint108 F1-T03). */
export type ImportStage = "closed" | "picking" | "parsing" | "loading-base" | "reviewing" | "saving";

export interface ImportBaseInfo {
	source: "stored" | "file" | "none";
	importId: number | null;
	revision?: string | null;
	importedAt?: string;
	importedBy?: string;
	fileName?: string;
	/** Why there is no stored base: no import record, or its file was cleared (merge rules §10.3). */
	missing?: "none" | "cleared";
}

export interface ImportError {
	message: string;
	code?: string;
	/** The screen or its base changed on the server: reload before importing again. */
	reload?: boolean;
}

type ImportApi = Pick<typeof analyticsApi, "getLatestScreenImport" | "mergeScreenImport">;

interface Options {
	screenId?: string;
	/** The saved draft; the caller makes sure there are no unsaved changes before opening. */
	getLocal: () => ScreenConfig;
	onMerged: (result: ScreenImportResult) => void;
	api?: ImportApi;
}

export function useImportNewRevision({ screenId, getLocal, onMerged, api = analyticsApi }: Options) {
	const [stage, setStage] = useState<ImportStage>("closed");
	const [incoming, setIncoming] = useState<ParsedScreenImport | null>(null);
	const [local, setLocal] = useState<ScreenConfig | null>(null);
	const [baseInfo, setBaseInfo] = useState<ImportBaseInfo | null>(null);
	const [result, setResult] = useState<MergeResult | null>(null);
	const [error, setError] = useState<ImportError | null>(null);

	const reset = useCallback(() => {
		setIncoming(null);
		setLocal(null);
		setBaseInfo(null);
		setResult(null);
		setError(null);
	}, []);

	const open = useCallback(() => {
		reset();
		setStage("picking");
	}, [reset]);

	const close = useCallback(() => {
		reset();
		setStage("closed");
	}, [reset]);

	const compare = useCallback(
		(file: ParsedScreenImport, base: ScreenConfig | null, info: ImportBaseInfo) => {
			const current = getLocal();
			try {
				setResult(mergeScreenConfigs(base, current, file.normalized));
				setLocal(current);
				setBaseInfo(info);
				setError(null);
				setStage("reviewing");
			} catch (err) {
				setError({ message: err instanceof MergeInputError ? err.message : "比较失败，请检查文件" });
				setStage("picking");
			}
		},
		[getLocal],
	);

	const chooseFile = useCallback(
		async (file: File) => {
			if (!screenId) return;
			setError(null);
			setStage("parsing");
			let parsed: ParsedScreenImport;
			try {
				parsed = await readScreenImportFile(file);
			} catch {
				setError({ message: "文件不是有效的大屏 JSON、大屏包或 HTML 文件" });
				setStage("picking");
				return;
			}
			if (parsed.validation.errors.length > 0) {
				setError({ message: `文件校验未通过：${parsed.validation.errors.join("；")}` });
				setStage("picking");
				return;
			}
			setIncoming(parsed);
			setStage("loading-base");
			try {
				const latest = await api.getLatestScreenImport(screenId);
				const info = {
					importId: latest.id,
					revision: latest.revision,
					importedAt: latest.importedAt,
					importedBy: latest.importedBy?.name,
				};
				if (latest.packageAvailable && latest.packageText) {
					compare(parsed, normalizeImportText(latest.packageText), { ...info, source: "stored" });
				} else {
					compare(parsed, null, { ...info, importId: null, source: "none", missing: "cleared" });
				}
			} catch (err) {
				if (err instanceof HttpError && err.status === 404) {
					compare(parsed, null, { source: "none", importId: null, missing: "none" });
					return;
				}
				setError({ message: "读取上次导入的底稿失败，请重试" });
				setStage("picking");
			}
		},
		[api, compare, screenId],
	);

	/** "更换底稿": another earlier file, or null for no base at all (two-way comparison). */
	const changeBase = useCallback(
		async (file: File | null) => {
			if (!incoming) return;
			if (!file) {
				compare(incoming, null, { source: "none", importId: null });
				return;
			}
			try {
				const parsed = await readScreenImportFile(file);
				compare(incoming, parsed.normalized, { source: "file", importId: null, fileName: parsed.fileName });
			} catch {
				setError({ message: "底稿文件不是有效的大屏 JSON" });
			}
		},
		[compare, incoming],
	);

	const confirm = useCallback(
		async (choices: Record<string, MergeChoice>, databaseId?: number) => {
			if (!screenId || !incoming || !local || !result || !baseInfo) return;
			if (!local.updatedAt) {
				setError({ message: "大屏还没有保存过，请先保存" });
				return;
			}
			let merged: ScreenConfig;
			try {
				merged = applyMergeChoices(local, incoming.normalized, result, choices, databaseId);
			} catch (err) {
				setError({ message: err instanceof Error ? err.message : "合并失败" });
				return;
			}
			setStage("saving");
			setError(null);
			try {
				const saved = await api.mergeScreenImport(screenId, {
					fileName: incoming.fileName,
					packageText: incoming.text,
					baseImportId: baseInfo.source === "stored" ? baseInfo.importId : null,
					baseSource: baseInfo.source,
					expectedUpdatedAt: local.updatedAt,
					mergedConfig: buildScreenPayload(merged),
					summary: {
						...result.counts,
						choices: result.items
							.filter((item) => item.decision === "conflict")
							.map((item) => ({ key: item.key, choice: choices[item.key] ?? item.defaultChoice })),
					},
				});
				onMerged(saved);
				close();
			} catch (err) {
				setError(importErrorOf(err));
				setStage("reviewing");
			}
		},
		[api, baseInfo, close, incoming, local, onMerged, result, screenId],
	);

	return { stage, incoming, local, baseInfo, result, error, open, close, chooseFile, changeBase, confirm };
}

export function importErrorOf(err: unknown): ImportError {
	if (err instanceof HttpError) {
		if (err.code === "SCREEN_CHANGED") {
			return {
				code: err.code,
				reload: true,
				message: "大屏刚被修改过（可能是别人保存、发布或改了密级），请刷新后重新导入",
			};
		}
		if (err.code === "BASE_CHANGED") {
			return { code: err.code, reload: true, message: "有人刚导入过新版，请刷新后重新导入" };
		}
		if (err.code === "SCREEN_EDIT_LOCKED") {
			let owner = "其他用户";
			try {
				const body = JSON.parse(err.bodyText) as { lock?: { ownerName?: string; ownerId?: number } };
				owner = String(body.lock?.ownerName || body.lock?.ownerId || owner);
			} catch {
				// keep the generic owner
			}
			return { code: err.code, message: `当前由 ${owner} 持有编辑锁，请稍后重试` };
		}
		if (err.status === 413) {
			return { code: err.code, message: "文件超过 2 MB，不能导入" };
		}
		return { code: err.code, message: err.message || "导入失败，请重试" };
	}
	return { message: err instanceof Error && err.message ? err.message : "网络错误，请重试" };
}

function levelName(level?: string | null): string {
	return (level && CLASSIFICATION_LABELS_ZH[level as ClassificationLevel]) || level || "未定";
}

/** The success notice's classification line (F1 README, success state). */
export function describeImportClassification(summary?: ScreenImportClassificationSummary): {
	text: string;
	blocked: boolean;
} {
	if (!summary) return { text: "", blocked: false };
	if (summary.status !== "OK") {
		return { text: `密级未能确定：${summary.reason || summary.status}，导出已暂停，请补全数据来源`, blocked: true };
	}
	if (!summary.effectiveBefore || summary.effectiveBefore === summary.effectiveAfter) {
		return { text: `实际密级：${levelName(summary.effectiveAfter)}（未变）`, blocked: false };
	}
	return {
		text: `实际密级：${levelName(summary.effectiveBefore)} → ${levelName(summary.effectiveAfter)}（按新的数据来源重新计算）`,
		blocked: false,
	};
}
