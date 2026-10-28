import { Alert, Button, Checkbox, Drawer, Empty, Radio, Select, Spin } from "antd";
import { useMemo, useState } from "react";
import { CLASSIFICATION_LABELS_ZH, type ClassificationLevel } from "@/utils/classification";
import type { ImportBaseInfo, ImportError, ImportStage } from "../hooks/useImportNewRevision";
import { CATEGORY_LABELS, mergeItemLabel } from "../importMergeLabels";
import { formatDiffValue } from "../screenConfigDiff";
import {
	chooseCategory,
	type MergeCategory,
	type MergeChoice,
	type MergeItem,
	type MergeResult,
} from "../screenConfigMerge";
import type { ScreenConfig } from "../types";
import { DatabaseIdPicker } from "./DatabaseIdPicker";

/** Merge confirmation for "导入新版" (sprint108 F1-T03). Shows the result and collects choices; calls no API. */
export interface ImportMergeDrawerProps {
	stage: ImportStage;
	fileName?: string;
	result: MergeResult | null;
	local: ScreenConfig | null;
	incoming: ScreenConfig | null;
	baseInfo: ImportBaseInfo | null;
	error: ImportError | null;
	manualFloor?: string | null;
	onPickFile: () => void;
	onPickBase: () => void;
	onUseNoBase: () => void;
	onReload: () => void;
	onConfirm: (choices: Record<string, MergeChoice>, databaseId?: number) => void;
	onCancel: () => void;
}

const BUSY_TEXT: Partial<Record<ImportStage, string>> = {
	parsing: "读取文件…",
	"loading-base": "读取底稿…",
	saving: "保存中…",
};
const CATEGORY_ORDER: MergeCategory[] = ["layout", "look", "data", "interaction", "other"];

function levelName(level?: string | null): string {
	return (level && CLASSIFICATION_LABELS_ZH[level as ClassificationLevel]) || level || "未设置";
}

function formatTime(value?: string): string {
	if (!value) return "";
	const date = new Date(value);
	return Number.isNaN(date.getTime())
		? value
		: date.toLocaleString("zh-CN", { month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" });
}

function isLong(value: unknown): boolean {
	return (typeof value === "string" && value.length > 60) || (!!value && typeof value === "object");
}

function pretty(value: unknown): string {
	if (value === undefined) return "(无)";
	return typeof value === "string" ? value : JSON.stringify(value, null, 2);
}

/** The text after the ✓ of an item that needs no choice. */
function autoText(item: MergeItem): string {
	switch (item.kind) {
		case "added":
			return item.decision === "take-incoming" ? "新版新增，加入" : "现场新增，保留";
		case "removed-incoming":
			return "新版删除了，现场没改过，删除";
		case "removed-local":
			return "现场删除了，保持删除";
		case "type-changed":
			return item.decision === "take-incoming" ? "新版改了组件类型，采用新版" : "现场改了组件类型，保留";
		default:
			return item.decision === "take-incoming"
				? "新版已改，自动采用"
				: `现场已改，保留（${formatDiffValue(item.base, 24)} → ${formatDiffValue(item.local, 24)}）`;
	}
}

function conflictText(item: MergeItem): string {
	switch (item.kind) {
		case "removed-incoming":
			return "新版删除了，现场改过";
		case "removed-local":
			return "现场删除了，新版改过";
		case "type-changed":
			return "两边把组件改成了不同类型";
		case "both-added":
			return item.path ? "双方各自新增了同一个 ID" : "双方各自新增了同一个 ID，类型不同，必须选择";
		default:
			return "两边都改了";
	}
}

function choiceOptions(item: MergeItem): Array<{ label: string; value: MergeChoice }> {
	if (item.kind === "removed-incoming") {
		return [
			{ label: "保留现场", value: "local" },
			{ label: "按新版删除", value: "incoming" },
		];
	}
	if (item.kind === "removed-local") {
		return [
			{ label: "保持删除", value: "local" },
			{ label: "恢复为新版", value: "incoming" },
		];
	}
	const options: Array<{ label: string; value: MergeChoice }> = [
		{ label: "用现场", value: "local" },
		{ label: "用新版", value: "incoming" },
	];
	if (item.allowKeepBoth) options.push({ label: "两个都保留（现场的改用新 ID）", value: "both" });
	return options;
}

function ItemRow({
	item,
	componentType,
	choice,
	onChoose,
}: {
	item: MergeItem;
	componentType?: string;
	choice?: MergeChoice;
	onChoose: (value: MergeChoice) => void;
}) {
	const [showDiff, setShowDiff] = useState(false);
	const conflict = item.decision === "conflict";
	const long = isLong(item.base) || isLong(item.local) || isLong(item.incoming);
	return (
		<div
			className="py-1.5 border-b border-dashed border-[var(--color-border)] last:border-b-0"
			data-merge-key={item.key}
		>
			<div className="flex items-start gap-2">
				<span className={conflict ? "text-amber-600" : "text-green-600"}>{conflict ? "⚠" : "✓"}</span>
				<span className="w-40 shrink-0 font-medium">{mergeItemLabel(item, componentType)}</span>
				<span className="flex-1 min-w-0 text-[var(--color-text-secondary)]">
					{conflict && item.path && item.kind !== "both-added"
						? `底稿：${formatDiffValue(item.base, 24)}  现场：${formatDiffValue(item.local, 24)}  新版：${formatDiffValue(item.incoming, 24)}`
						: conflict
							? conflictText(item)
							: autoText(item)}
				</span>
				{long && (
					<Button size="small" type="link" onClick={() => setShowDiff((value) => !value)}>
						{showDiff ? "收起" : "看差异"}
					</Button>
				)}
			</div>
			{conflict && (
				<Radio.Group
					className="ml-6 mt-1"
					value={choice}
					options={choiceOptions(item)}
					onChange={(event) => onChoose(event.target.value as MergeChoice)}
				/>
			)}
			{showDiff && (
				<div className="ml-6 mt-1 grid grid-cols-3 gap-2">
					{(["底稿", "现场", "新版"] as const).map((title, index) => (
						<div key={title} className="min-w-0">
							<div className="text-xs text-[var(--color-text-secondary)]">{title}</div>
							<pre className="m-0 max-h-48 overflow-auto whitespace-pre-wrap break-all text-xs bg-[var(--color-surface)] p-1.5 rounded">
								{pretty([item.base, item.local, item.incoming][index])}
							</pre>
						</div>
					))}
				</div>
			)}
		</div>
	);
}

function BaseLine({
	baseInfo,
	onPickBase,
	onUseNoBase,
}: {
	baseInfo: ImportBaseInfo;
	onPickBase: () => void;
	onUseNoBase: () => void;
}) {
	if (baseInfo.source === "stored") {
		return (
			<div className="flex items-center gap-2">
				<span className="flex-1">
					底稿：上次导入 {baseInfo.revision || "（未命名）"}（{formatTime(baseInfo.importedAt)}，{baseInfo.importedBy}）
				</span>
				<Button size="small" onClick={onPickBase}>
					更换底稿
				</Button>
				<Button size="small" onClick={onUseNoBase}>
					不用底稿
				</Button>
			</div>
		);
	}
	if (baseInfo.source === "file") {
		return (
			<div className="flex items-center gap-2">
				<span className="flex-1">底稿：另选的文件 {baseInfo.fileName}</span>
				<Button size="small" onClick={onPickBase}>
					更换底稿
				</Button>
				<Button size="small" onClick={onUseNoBase}>
					不用底稿
				</Button>
			</div>
		);
	}
	const lead =
		baseInfo.missing === "cleared"
			? `上次导入 ${baseInfo.revision || ""} 的原始文件已清理。`
			: baseInfo.missing === "none"
				? "没有找到上次导入记录。"
				: "不用底稿：所有差异都按两边比较。";
	return (
		<div>
			{lead}
			<Button size="small" type="link" onClick={onPickBase}>
				{baseInfo.missing === "cleared"
					? `选择 ${baseInfo.revision || "上一版"} 文件作为底稿`
					: "选择上一版 JSON 作为底稿"}
			</Button>
			或直接逐项确认。
		</div>
	);
}

export function ImportMergeDrawer({
	stage,
	fileName,
	result,
	local,
	incoming,
	baseInfo,
	error,
	manualFloor,
	onPickFile,
	onPickBase,
	onUseNoBase,
	onReload,
	onConfirm,
	onCancel,
}: ImportMergeDrawerProps) {
	const [choices, setChoices] = useState<Record<string, MergeChoice>>({});
	const [onlyConflicts, setOnlyConflicts] = useState(true);
	const [checked, setChecked] = useState(false);
	const [databaseId, setDatabaseId] = useState<number | undefined>(undefined);
	const [resultSeen, setResultSeen] = useState<MergeResult | null>(null);

	// A new comparison (another file or base) starts the choices over.
	if (result !== resultSeen) {
		setResultSeen(result);
		setChoices({});
		setChecked(false);
		setDatabaseId(undefined);
	}

	const conflicts = useMemo(() => result?.items.filter((item) => item.decision === "conflict") ?? [], [result]);
	const groups = useMemo(() => {
		const map = new Map<string, MergeItem[]>();
		for (const item of result?.items ?? []) {
			if (onlyConflicts && item.decision !== "conflict") continue;
			const key = `${item.scope}:${item.targetId}`;
			map.set(key, [...(map.get(key) ?? []), item]);
		}
		return [...map.values()];
	}, [onlyConflicts, result]);
	const typeOf = (id: string) =>
		[...(local?.components ?? []), ...(incoming?.components ?? [])].find((item) => item.id === id)?.type;
	const conflictCategories = CATEGORY_ORDER.filter((category) =>
		conflicts.some((item) => item.category === category && item.defaultChoice),
	);
	const unresolved = conflicts.filter((item) => !choices[item.key] && !item.defaultChoice);
	const needsDatabase = (result?.pendingDatabaseBindings.length ?? 0) > 0 && !databaseId;
	const empty = !!result && result.items.length === 0;
	const canConfirm =
		stage === "reviewing" &&
		!!result &&
		!empty &&
		unresolved.length === 0 &&
		(conflicts.length === 0 || checked) &&
		!needsDatabase;
	const busy = BUSY_TEXT[stage];

	const footer = (
		<div className="flex justify-end gap-2">
			<Button onClick={onCancel} disabled={stage === "saving"}>
				取消
			</Button>
			<Button
				type="primary"
				disabled={!canConfirm}
				loading={stage === "saving"}
				onClick={() => onConfirm(choices, databaseId)}
			>
				合并到草稿
			</Button>
		</div>
	);

	return (
		<Drawer
			title={fileName ? `导入新版：${fileName}` : "导入新版"}
			width={720}
			open={stage !== "closed"}
			onClose={onCancel}
			maskClosable={false}
			keyboard={false}
			footer={stage === "reviewing" || stage === "saving" ? footer : undefined}
		>
			{error && (
				<Alert
					className="mb-3"
					type="error"
					showIcon
					message={error.message}
					action={
						error.reload ? (
							<Button size="small" onClick={onReload}>
								刷新后重新导入
							</Button>
						) : undefined
					}
				/>
			)}
			{stage === "picking" && (
				<div className="flex flex-col items-start gap-3">
					<div>
						选择这张大屏的新版 JSON 文件（或大屏包）。系统会和上次导入的文件、现场的草稿比较，自动保留现场的调整。
					</div>
					<Button type="primary" onClick={onPickFile}>
						选择新版文件
					</Button>
				</div>
			)}
			{busy && stage !== "saving" && <Spin tip={busy}>{<div className="h-24" />}</Spin>}
			{result && baseInfo && (stage === "reviewing" || stage === "saving") && (
				<div className="flex flex-col gap-3 text-[13px]">
					<BaseLine baseInfo={baseInfo} onPickBase={onPickBase} onUseNoBase={onUseNoBase} />
					<div className="text-[var(--color-text-secondary)]">
						合并保留本屏的人工最低密级（{levelName(manualFloor)}
						）；保存后会按新的数据来源重新计算实际密级，结果可能变化。
					</div>
					{result.classificationNotice && (
						<Alert
							type="warning"
							showIcon
							message={`新版文件标注的密级为 ${levelName(result.classificationNotice.incoming)}，高于本屏人工最低密级 ${levelName(result.classificationNotice.floor)}。合并不会自动提高，如需调整请到密级设置。`}
						/>
					)}
					{empty ? (
						<Empty description="没有需要合并的变化" />
					) : (
						<>
							<div className="rounded border border-[var(--color-border)] p-2">
								<div>
									自动用新版 {result.counts.takeIncoming} 处 · 保留现场 {result.counts.keepLocal} 处 · 需确认{" "}
									{result.counts.conflicts} 处
								</div>
								<div>
									新增组件 {result.counts.added} 个
									{result.autoDatabaseBinding
										? `（已按本屏数据库绑定 ${result.autoDatabaseBinding.componentIds.length} 个）`
										: ""}{" "}
									· 新版删除 {result.counts.removedIncoming} 个 · 现场新增 {result.counts.localOnly} 个
								</div>
								{result.pendingDatabaseBindings.length > 0 && (
									<div className="mt-2">
										<div className="mb-1">
											有 {result.pendingDatabaseBindings.length} 个组件需要选择查询数据库：
											{result.pendingDatabaseBindings.join("、")}
										</div>
										<DatabaseIdPicker value={databaseId ?? 0} onChange={setDatabaseId} />
									</div>
								)}
							</div>
							<div className="flex flex-wrap items-center gap-2">
								<Checkbox checked={onlyConflicts} onChange={(event) => setOnlyConflicts(event.target.checked)}>
									只看需确认
								</Checkbox>
								{conflictCategories.map((category) => (
									<span key={category} className="flex items-center gap-1">
										批量 {CATEGORY_LABELS[category]}
										<Select
											size="small"
											className="w-24"
											placeholder="选择"
											options={[
												{ label: "用现场", value: "local" },
												{ label: "用新版", value: "incoming" },
											]}
											onChange={(value: "local" | "incoming") =>
												setChoices((current) => ({ ...current, ...chooseCategory(result, category, value) }))
											}
										/>
									</span>
								))}
							</div>
							{groups.length === 0 && <div className="text-[var(--color-text-secondary)]">没有需要确认的地方。</div>}
							{groups.map((items) => (
								<div
									key={`${items[0].scope}:${items[0].targetId}`}
									className="rounded border border-[var(--color-border)] p-2"
								>
									<div className="mb-1 font-semibold">
										{items[0].targetName}
										{items[0].targetId && (
											<span className="ml-2 font-normal text-[var(--color-text-secondary)]">{items[0].targetId}</span>
										)}
									</div>
									{items.map((item) => (
										<ItemRow
											key={item.key}
											item={item}
											componentType={item.scope === "component" ? typeOf(item.targetId) : undefined}
											choice={choices[item.key] ?? item.defaultChoice}
											onChoose={(value) => setChoices((current) => ({ ...current, [item.key]: value }))}
										/>
									))}
								</div>
							))}
							{conflicts.length > 0 && (
								<Checkbox checked={checked} onChange={(event) => setChecked(event.target.checked)}>
									我已检查需确认的 {conflicts.length} 处
									{unresolved.length > 0 ? `（还有 ${unresolved.length} 处没有选择）` : ""}
								</Checkbox>
							)}
						</>
					)}
				</div>
			)}
		</Drawer>
	);
}
