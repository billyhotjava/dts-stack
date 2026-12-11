import { useEffect, useState, type ReactNode } from "react";
import { Button, Checkbox, InputNumber, Modal, Select } from "antd";
import { useUserInfo } from "@/store/userStore";

export const DEFAULT_CANVAS_PREFERENCES = {
	rulers: true, gridSpacing: 20, marquee: "intersect" as "intersect" | "contain", additive: true, step: 1,
};
type Preferences = typeof DEFAULT_CANVAS_PREFERENCES;

export function useCanvasPreferences() {
	const { username } = useUserInfo();
	const key = `dts.screen.canvasPreferences.v1:${username ?? ""}`;
	const [preferences, update] = useState<Preferences>(() => {
		try {
			return { ...DEFAULT_CANVAS_PREFERENCES, ...JSON.parse(localStorage.getItem(key) ?? "{}") };
		} catch {
			// Preferences may have been cleared or stored in an older format.
			return DEFAULT_CANVAS_PREFERENCES;
		}
	});
	return {
		preferences,
		setPreferences: (next: Preferences) => {
			localStorage.setItem(key, JSON.stringify(next));
			update(next);
		},
	};
}

export function CanvasPreferencesControl({ preferences, setPreferences, showGrid, toggleGrid, open: externalOpen, onOpenChange, children }: {
	preferences: Preferences; setPreferences: (next: Preferences) => void;
	showGrid: boolean; toggleGrid: () => void; children?: ReactNode;
	open?: boolean; onOpenChange?: (open: boolean) => void;
}) {
	const [localOpen, setLocalOpen] = useState(false);
	const open = externalOpen ?? localOpen;
	const setOpen = onOpenChange ?? setLocalOpen;
	const [draft, setDraft] = useState(preferences);
	const [draftGrid, setDraftGrid] = useState(showGrid);
	useEffect(() => {
		if (open) {
			setDraft(preferences);
			setDraftGrid(showGrid);
		}
	}, [open, preferences, showGrid]);
	return <>
		<button className="component-library-scope-btn" type="button" onClick={() => setOpen(true)}>画布偏好</button>
		<Modal open={open} title="画布偏好" onCancel={() => setOpen(false)} footer={[
			<Button key="reset" onClick={() => { setDraft(DEFAULT_CANVAS_PREFERENCES); setDraftGrid(true); }}>恢复默认</Button>,
			<Button key="ok" type="primary" onClick={() => { setPreferences(draft); if (draftGrid !== showGrid) toggleGrid(); setOpen(false); }}>应用</Button>,
		]}>
			<div className="screen-asset-form" onKeyDown={e => e.stopPropagation()}>
				<Checkbox checked={draft.rulers} onChange={e => setDraft({ ...draft, rulers: e.target.checked })}>显示标尺</Checkbox>
				<Checkbox checked={draftGrid} onChange={e => setDraftGrid(e.target.checked)}>显示网格</Checkbox>
				{children}
				<label>框选命中方式 <Select aria-label="框选命中方式" value={draft.marquee} onChange={marquee => setDraft({ ...draft, marquee })}
					options={[{ value: "intersect", label: "相交选中" }, { value: "contain", label: "完整包含" }]} /></label>
				<Checkbox checked={draft.additive} onChange={e => setDraft({ ...draft, additive: e.target.checked })}>Shift 框选累加到选区</Checkbox>
				<label>网格间距 <InputNumber aria-label="网格间距" min={2} max={200} precision={0} value={draft.gridSpacing}
					onChange={n => { if (n !== null) setDraft({ ...draft, gridSpacing: Math.min(200, Math.max(2, n)) }); }} /></label>
				<label>拖动步幅 <InputNumber aria-label="拖动步幅" min={1} max={100} precision={0} value={draft.step}
					onChange={n => { if (n !== null) setDraft({ ...draft, step: Math.min(100, Math.max(1, n)) }); }} /></label>
			</div>
		</Modal>
	</>;
}
