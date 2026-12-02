import '../ScreenRuntimeShell.css';
import type { ScaleMode } from '../renderers/ScaleAdapter';

type PreviewScaleControlProps = {
    scalePercent: number;
    scaleMode?: ScaleMode | 'manual';
    onSelectScaleMode?: (mode: ScaleMode) => void;
    onFit: () => void;
    onReset100: () => void;
    onZoomOut: () => void;
    onZoomIn: () => void;
    onSetScalePercent: (percent: number) => void;
};

const SCALE_MODE_OPTIONS: Array<{ value: ScaleMode; label: string; title: string }> = [
    { value: 'fit', label: '等比适配', title: '按原始比例完整显示画布 (fit)' },
    { value: 'fill', label: '铺满裁剪', title: '按原始比例铺满视口并裁剪溢出区域 (fill)' },
    { value: 'stretch', label: '全屏拉伸', title: '拉伸铺满整个视口，可能改变宽高比 (stretch)' },
];

export function PreviewScaleControl({
    scalePercent,
    scaleMode,
    onSelectScaleMode,
    onFit,
    onReset100,
    onZoomOut,
    onZoomIn,
    onSetScalePercent,
}: PreviewScaleControlProps) {
    return (
        <div className="grid gap-2" title="快捷键: F 适配, 0 重置, +/- 缩放, Ctrl/Cmd+滚轮 连续缩放">
            {onSelectScaleMode && (
                <div className="runtime-control-row" role="group" aria-label="画布适配模式">
                    {SCALE_MODE_OPTIONS.map((option) => {
                        const active = scaleMode === option.value;
                        return (
                            <button
                                key={option.value}
                                type="button"
                                data-testid={`scale-mode-${option.value}`}
                                aria-pressed={active}
                                className={`runtime-control-btn flex-1 ${active ? 'is-active' : ''}`}
                                style={{ padding: '0 8px', minHeight: 34 }}
                                title={option.title}
                                onClick={() => onSelectScaleMode(option.value)}
                            >
                                {option.label}
                            </button>
                        );
                    })}
                </div>
            )}
            <div className="runtime-control-row">
                <button
                    type="button"
                    data-testid="scale-fit-btn"
                    className={`runtime-control-btn ${scaleMode === 'fit' ? 'is-active' : ''}`}
                    onClick={onFit}
                >
                    适配
                </button>
                <button
                    type="button"
                    data-testid="scale-reset-100-btn"
                    className={`runtime-control-btn ${scaleMode === 'manual' && scalePercent === 100 ? 'is-active' : ''}`}
                    onClick={onReset100}
                >
                    100%
                </button>
                <button type="button" className="runtime-control-btn" onClick={onZoomOut}>-</button>
                <input
                    type="number"
                    min={20}
                    max={200}
                    value={scalePercent}
                    onChange={(event) => onSetScalePercent(Number(event.target.value))}
                    className="runtime-control-input preview-scale-control__value"
                    title="输入 20-200 之间的缩放百分比"
                />
                <span className="preview-scale-control__suffix">%</span>
                <button type="button" className="runtime-control-btn" onClick={onZoomIn}>+</button>
            </div>
        </div>
    );
}
