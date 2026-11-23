import { Modal } from "antd";
import { forwardRef, useEffect, useImperativeHandle, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { toast } from "sonner";
import { analyticsApi, type ScreenDetail } from "../../../../api/analyticsApi";
import { describeImportClassification, useImportNewRevision } from "../../hooks/useImportNewRevision";
import { takePendingImport } from "../../importSameSource";
import type { ScreenConfig } from "../../types";
import { ImportMergeDrawer } from "../ImportMergeDrawer";

export interface ImportNewRevisionHandle {
	open: () => void;
}

interface ImportNewRevisionActionProps {
	screenId?: string;
	/** The editor's draft as it is saved (current page committed). */
	config: ScreenConfig;
	hasUnsavedChanges: boolean;
	/** The header's save; it reports its own errors. */
	onSave: () => Promise<unknown>;
	/** Reload the editor from a screen the server returned: resets the baseline and the undo history. */
	onLoadScreen: (screen: ScreenDetail) => void;
}

/** "更多 → 导入新版": merge a new revision of this screen's JSON over the on-site draft (sprint108 F1-T03). */
export const ImportNewRevisionAction = forwardRef<ImportNewRevisionHandle, ImportNewRevisionActionProps>(
	function ImportNewRevisionAction({ screenId, config, hasUnsavedChanges, onSave, onLoadScreen }, ref) {
		const configRef = useRef(config);
		const dirtyRef = useRef(hasUnsavedChanges);
		configRef.current = config;
		dirtyRef.current = hasUnsavedChanges;
		const fileInput = useRef<HTMLInputElement>(null);
		const baseInput = useRef<HTMLInputElement>(null);
		const [manualFloor, setManualFloor] = useState<string | null>(null);
		const floorRef = useRef<string | null>(null);

		const flow = useImportNewRevision({
			screenId,
			// The merge compares the file's classification with the manual floor, never with the effective level.
			getLocal: () => ({
				...configRef.current,
				classification: (floorRef.current ?? configRef.current.classification) as ScreenConfig["classification"],
			}),
			onMerged: (saved) => {
				onLoadScreen(saved.screen);
				const summary = saved.import.summary;
				const counts = `自动 ${summary?.takeIncoming ?? 0}、保留 ${summary?.keepLocal ?? 0}、确认 ${summary?.conflicts ?? 0}`;
				const classification = describeImportClassification(summary?.classification);
				const text = `已合并到草稿（${counts}）。可在 版本历史 → 导入记录 撤回。${classification.text}`;
				if (classification.blocked) toast.warning(text, { duration: 10000 });
				else toast.success(text, { duration: 8000 });
			},
		});

		const start = (): Promise<void> => {
			flow.open();
			if (!screenId) return Promise.resolve();
			return analyticsApi
				.getScreen(screenId)
				.then((screen) => {
					const floor = screen.manualClassificationFloor || screen.classification || null;
					floorRef.current = floor ? floor.toUpperCase() : null;
					setManualFloor(floorRef.current);
				})
				.catch(() => undefined);
		};

		// F1-T04: the list page handed a file over (?import=pending); start once this screen's draft is loaded.
		const [searchParams, setSearchParams] = useSearchParams();
		const pendingTaken = useRef(false);
		// biome-ignore lint/correctness/useExhaustiveDependencies: runs once per hand-over; start and flow are new every render
		useEffect(() => {
			if (pendingTaken.current || !screenId || searchParams.get("import") !== "pending") return;
			if (String(config.id) !== String(screenId) || !config.updatedAt) return;
			pendingTaken.current = true;
			const next = new URLSearchParams(searchParams);
			next.delete("import");
			setSearchParams(next, { replace: true });
			const pending = takePendingImport(screenId);
			void start().then(() => {
				if (pending) {
					void flow.chooseFile(new File([pending.text], pending.fileName, { type: "application/json" }));
				} else {
					toast.warning("没有拿到列表页选择的文件，请重新选择文件");
				}
			});
		}, [config.id, config.updatedAt, screenId, searchParams]);

		useImperativeHandle(ref, () => ({
			open: () => {
				if (!dirtyRef.current) {
					start();
					return;
				}
				Modal.confirm({
					title: "请先保存当前改动",
					content: "导入新版会和已保存的草稿比较，未保存的改动需要先保存。",
					okText: "保存并继续",
					cancelText: "取消",
					onOk: async () => {
						await onSave();
						// Let the save's state updates render before checking that the draft is clean.
						await new Promise((resolve) => setTimeout(resolve, 0));
						if (!dirtyRef.current) start();
					},
				});
			},
		}));

		const readFile = (handle: (file: File) => void) => (event: React.ChangeEvent<HTMLInputElement>) => {
			const file = event.target.files?.[0];
			event.target.value = "";
			if (file) handle(file);
		};

		return (
			<>
				<input
					ref={fileInput}
					type="file"
					accept=".json,.zip,.html,.htm,application/json,application/zip,text/html"
					hidden
					onChange={readFile((file) => void flow.chooseFile(file))}
				/>
				<input
					ref={baseInput}
					type="file"
					accept=".json,.zip,.html,.htm,application/json,application/zip,text/html"
					hidden
					onChange={readFile((file) => void flow.changeBase(file))}
				/>
				<ImportMergeDrawer
					stage={flow.stage}
					fileName={flow.incoming?.fileName}
					result={flow.result}
					local={flow.local}
					incoming={flow.incoming?.normalized ?? null}
					baseInfo={flow.baseInfo}
					error={flow.error}
					manualFloor={manualFloor}
					onPickFile={() => fileInput.current?.click()}
					onPickBase={() => baseInput.current?.click()}
					onUseNoBase={() => void flow.changeBase(null)}
					onReload={() => {
						flow.close();
						if (!screenId) return;
						void analyticsApi
							.getScreen(screenId, { mode: "draft", fallbackDraft: true })
							.then(onLoadScreen)
							.catch(() => toast.error("刷新失败，请重新打开编辑器"));
					}}
					onConfirm={(choices, databaseId) => void flow.confirm(choices, databaseId)}
					onCancel={flow.close}
				/>
			</>
		);
	},
);
