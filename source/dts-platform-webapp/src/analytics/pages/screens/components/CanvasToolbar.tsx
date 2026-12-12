import { Maximize, Minus, Plus, Redo2, Undo2 } from 'lucide-react';
import { useScreen } from '../ScreenContext';

const ZOOM_OPTIONS = [25, 50, 75, 100, 125, 150, 200, 300];
const ALIGNMENT_OPTIONS = [
    ['left', '左对齐'], ['h-center', '水平居中'], ['right', '右对齐'],
    ['top', '顶对齐'], ['v-center', '垂直居中'], ['bottom', '底对齐'],
] as const;
const ICON_SIZE = 14;

export function CanvasToolbar({ showZoom = true }: { showZoom?: boolean }) {
    const { state, undo, redo, canUndo, canRedo, editorReadonly,
        alignSelected, distributeSelected, groupSelected, ungroupSelected } = useScreen();
    const { selectedIds, config } = state;
    const canAlign = selectedIds.length >= 2;
    const canDistribute = selectedIds.length >= 3;
    const canUngroup = config.components.some(component => component.groupId && selectedIds.includes(component.id));
    return (
        <div aria-label="画布工具条" role="toolbar"
            className={showZoom
                ? 'relative z-10 flex min-h-[44px] shrink-0 flex-wrap items-center justify-between gap-x-3 gap-y-1 border-b border-[var(--color-border)] bg-[var(--color-surface-secondary)] px-2 py-1'
                : 'flex shrink-0 items-center'}>
            <div className="flex flex-wrap items-center gap-1">
                <button type="button" className="toolbar-btn" onClick={undo} disabled={editorReadonly || !canUndo}
                    aria-label="撤销" title="撤销 (Ctrl+Z)">
                    <Undo2 size={ICON_SIZE} />
                </button>
                <button type="button" className="toolbar-btn" onClick={redo} disabled={editorReadonly || !canRedo}
                    aria-label="重做" title="重做 (Ctrl+Y)">
                    <Redo2 size={ICON_SIZE} />
                </button>
                {!editorReadonly && canAlign && (
                    <>
                        <select className="zoom-select" aria-label="对齐与分布" value="" onChange={event => {
                            const mode = event.target.value;
                            if (mode === 'horizontal' || mode === 'vertical') distributeSelected(mode);
                            else {
                                const alignment = ALIGNMENT_OPTIONS.find(([key]) => key === mode);
                                if (alignment) alignSelected(alignment[0]);
                            }
                        }}>
                            <option value="" disabled>对齐与分布</option>
                            <optgroup label="对齐">
                                {ALIGNMENT_OPTIONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                            </optgroup>
                            <optgroup label="等距分布" disabled={!canDistribute}>
                                <option value="horizontal">水平等距</option>
                                <option value="vertical">垂直等距</option>
                            </optgroup>
                        </select>
                        <button type="button" className="component-library-scope-btn" onClick={groupSelected}>编组</button>
                    </>
                )}
                {!editorReadonly && canUngroup && (
                    <button type="button" className="component-library-scope-btn" onClick={ungroupSelected}>解组</button>
                )}
            </div>
            {showZoom && <CanvasZoomControls />}
        </div>
    );
}

export function CanvasZoomControls({ fillHeight = false, onFillHeightChange }: {
    fillHeight?: boolean;
    onFillHeightChange?: (fill: boolean) => void;
} = {}) {
    const { state: { zoom }, dispatch } = useScreen();
    const zoomOptions = [...new Set([...ZOOM_OPTIONS, zoom])].sort((a, b) => a - b);
    const setZoom = (value: number) => dispatch({ type: 'SET_ZOOM', payload: Math.min(300, Math.max(25, value)) });

    return (
        <div className="ml-auto flex shrink-0 items-center gap-1">
            <button type="button" className="toolbar-btn" onClick={() => {
                onFillHeightChange?.(false);
                setZoom(100);
            }} title="适配窗口" aria-label="适配窗口">
                <Maximize size={ICON_SIZE} />
            </button>
            <button type="button" className="toolbar-btn" onClick={() => setZoom(zoom - 25)} disabled={zoom <= 25}
                title="缩小 25%" aria-label="缩小">
                <Minus size={ICON_SIZE} />
            </button>
            <select className="zoom-select" aria-label="画布缩放" value={fillHeight && zoom === 100 ? 'fill-height' : zoom}
                onChange={event => {
                    const value = event.target.value;
                    if (value === 'fill-height') {
                        onFillHeightChange?.(true);
                        setZoom(100);
                    } else {
                        setZoom(Number(value));
                    }
                }}>
                {onFillHeightChange && <option value="fill-height">铺满高度</option>}
                {zoomOptions.map(value => <option key={value} value={value}>{value}%</option>)}
            </select>
            <button type="button" className="toolbar-btn" onClick={() => setZoom(zoom + 25)} disabled={zoom >= 300}
                title="放大 25%" aria-label="放大">
                <Plus size={ICON_SIZE} />
            </button>
        </div>
    );
}
