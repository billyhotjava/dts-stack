import { Button, InputNumber, Modal } from "antd";
import { useState } from "react";
import { buildComponentMap, isComponentEffectivelyVisible } from "../componentHierarchy";
import { isVisibleForDevice, type DeviceMode } from "../deviceMode";
import { useScreen } from "../ScreenContext";
import {
	MAX_CANVAS_GUIDES,
	PREVIEW_DEVICE_WIDTHS,
	projectResponsiveCanvas,
	readResponsiveGridItem,
	withScreenCanvasLayout,
	type CanvasGuide,
	type ScreenCanvasLayout,
} from "../screenCanvasLayout";

const DEVICES = { pc: "桌面", tablet: "平板", mobile: "手机" } as const;
const DEVICE_MODES = Object.keys(DEVICES) as DeviceMode[];

export function CanvasLayoutControl({ layout, addGuide, removeGuide }: {
	layout: ScreenCanvasLayout;
	addGuide: (axis: CanvasGuide["axis"], position: number) => void;
	removeGuide: (id: string) => void;
}) {
	const { state, editorReadonly, updateConfig, updateComponent } = useScreen();
	const { config, selectedIds } = state;
	const [open, setOpen] = useState(false);
	const [device, setDevice] = useState<DeviceMode>("pc");
	const [guideAxis, setGuideAxis] = useState<CanvasGuide["axis"]>("x");
	const [position, setPosition] = useState<number | null>(null);
	const selected = config.components.find(component => component.id === selectedIds[0]);
	const selectedGrid = selected ? readResponsiveGridItem(selected) : {};
	const gridView = open && layout.canvasMode === "responsive" ? (() => {
		const byId = buildComponentMap(config.components);
		return projectResponsiveCanvas(config, config.components.filter(
			item => isVisibleForDevice(item, device) && isComponentEffectivelyVisible(item, byId),
		), device, PREVIEW_DEVICE_WIDTHS[device]);
	})() : undefined;
	const patchLayout = (changes: Partial<ScreenCanvasLayout>) => updateConfig({ v2Spec: withScreenCanvasLayout(config, changes) });
	const patchGridItem = (changes: Partial<typeof selectedGrid>) => {
		if (!selected || selected.locked) return;
		updateComponent(selected.id, previous => ({ config: { ...previous.config, responsiveGrid: { ...selectedGrid, ...changes } } }));
	};
	const guideMax = guideAxis === "x" ? config.width : config.height;
	const canAddGuide = !editorReadonly && layout.guides.length < MAX_CANVAS_GUIDES && position !== null
		&& Number.isInteger(position) && position >= 0 && position <= guideMax
		&& !layout.guides.some(guide => guide.axis === guideAxis && guide.position === position);

	return <>
		<button type="button" className="component-library-scope-btn" onClick={() => setOpen(true)}>画布布局</button>
		<Modal open={open} title="画布布局" width={620} centered footer={null} onCancel={() => setOpen(false)}
			styles={{ body: { maxHeight: "calc(100vh - 135px)", overflowY: "auto" } }}>
			<div className="grid gap-4">
				<section className="grid gap-2" aria-label="布局方式">
					<label className="grid gap-1">
						布局方式
						<select className="property-input canvas-layout-select" value={layout.canvasMode} disabled={editorReadonly}
							onChange={event => patchLayout({ canvasMode: event.target.value === "responsive" ? "responsive" : "fixed" })}>
							<option value="fixed">固定画布</option>
							<option value="responsive">响应式栅格</option>
						</select>
					</label>
					{layout.canvasMode === "responsive" && <>
						<div className="grid grid-cols-2 gap-2">
							{DEVICE_MODES.map(mode => <label key={mode} className="grid gap-1">
								{DEVICES[mode]}列数
								<InputNumber aria-label={`${DEVICES[mode]}列数`} className="w-full" min={1} max={24} precision={0}
									value={layout.grid[mode]} disabled={editorReadonly}
									onChange={value => value !== null && patchLayout({ grid: { ...layout.grid, [mode]: value } })} />
							</label>)}
							<label className="grid gap-1">间距（px）
								<InputNumber aria-label="间距" className="w-full" min={0} max={80} precision={0} value={layout.grid.gap}
									disabled={editorReadonly} onChange={value => value !== null && patchLayout({ grid: { ...layout.grid, gap: value } })} />
							</label>
						</div>
						{selected && <fieldset className="grid gap-2 rounded border border-border-default p-2" disabled={editorReadonly || selected.locked}>
							<legend>选中组件「{selected.name}」的栅格设置</legend>
							<div className="grid grid-cols-2 gap-2">
								{DEVICE_MODES.map(mode => <label key={mode} className="grid gap-1">
									{DEVICES[mode]}占列
									<InputNumber aria-label={`${DEVICES[mode]}占列`} className="w-full" min={1} max={layout.grid[mode]} precision={0}
										placeholder="自动" value={selectedGrid[mode] ?? null} onChange={value => patchGridItem({ [mode]: value ?? undefined })} />
								</label>)}
								<label className="grid gap-1">排列序号
									<InputNumber aria-label="排列序号" className="w-full" min={1} max={10000} precision={0} placeholder="按画布位置"
										value={selectedGrid.order ?? null} onChange={value => patchGridItem({ order: value ?? undefined })} />
								</label>
							</div>
							{!selected.groupId && !selected.parentContainerId && selected.type !== "container"
								&& !selected.config._screenBlock && <label className="flex items-center gap-2">
									<input type="checkbox" checked={selectedGrid.background === true} onChange={event => patchGridItem({ background: event.target.checked })} />
									作为整页背景层
								</label>}
						</fieldset>}
						<p className="m-0 text-text-secondary">按设备宽度自动换行。组合、区块和容器内组件一起排列。</p>
						<label className="grid gap-1">查看布局示意
							<select className="property-input canvas-layout-select" value={device} onChange={event => setDevice(event.target.value as DeviceMode)}>
								{DEVICE_MODES.map(mode => <option value={mode} key={mode}>{DEVICES[mode]}</option>)}
							</select>
						</label>
						{gridView && <div className="max-h-60 overflow-auto rounded border border-border-default">
							<div className="relative w-full" style={{ paddingBottom: `${100 * gridView.height / gridView.width}%` }}>
								{gridView.components.map(component => <div className="canvas-layout-preview-item absolute overflow-hidden text-ellipsis whitespace-nowrap rounded px-1 text-xs"
									key={component.id} title={component.name} style={{
										left: `${100 * component.x / gridView.width}%`, top: `${100 * component.y / gridView.height}%`,
										width: `${100 * component.width / gridView.width}%`, height: `${100 * component.height / gridView.height}%`,
										zIndex: Math.max(0, component.zIndex + 100),
									}}>{component.name}</div>)}
							</div>
						</div>}
					</>}
				</section>
				<section className="grid gap-2" aria-label="画布参考线">
					<h3 className="m-0 text-sm font-semibold">画布参考线</h3>
					<p className="m-0 text-text-secondary">从标尺拖入画布即可添加，也可以输入坐标。</p>
					<div className="flex flex-wrap items-center gap-2">
						<select aria-label="参考线方向" className="property-input canvas-layout-select" value={guideAxis} disabled={editorReadonly}
							onChange={event => { setGuideAxis(event.target.value === "y" ? "y" : "x"); setPosition(null); }}>
							<option value="x">纵向</option><option value="y">横向</option>
						</select>
						<InputNumber aria-label="参考线坐标" min={0} max={guideMax} precision={0} value={position} disabled={editorReadonly} onChange={setPosition} />
						<Button disabled={!canAddGuide} onClick={() => { if (position !== null) addGuide(guideAxis, position); setPosition(null); }}>添加</Button>
					</div>
					{!!layout.guides.length && <ul className="m-0 grid max-h-36 gap-1 overflow-y-auto p-0">
						{layout.guides.map(guide => <li className="flex items-center justify-between gap-2" key={guide.id}>
							<span>{guide.axis === "x" ? "纵向" : "横向"} {guide.position} px</span>
							<Button size="small" disabled={editorReadonly} aria-label={`删除参考线 ${guide.position}`} onClick={() => removeGuide(guide.id)}>删除</Button>
						</li>)}
					</ul>}
				</section>
			</div>
		</Modal>
	</>;
}
