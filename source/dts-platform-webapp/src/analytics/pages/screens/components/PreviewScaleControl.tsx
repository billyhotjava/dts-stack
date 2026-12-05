import '../ScreenRuntimeShell.css';
import type { ScaleMode } from '../renderers/ScaleAdapter';
import type { DeviceMode } from '../deviceMode';

export type RuntimeTerminalPreset = 'auto' | 'pc' | 'tv' | 'ultrawide' | 'tablet' | 'mobile';

type PreviewScaleControlProps = {
    scalePercent: number;
    scaleMode?: ScaleMode | 'manual';
    onSelectScaleMode?: (mode: ScaleMode) => void;
    deviceMode?: DeviceMode;
    terminalPreset?: RuntimeTerminalPreset;
    onSelectTerminalPreset?: (preset: RuntimeTerminalPreset) => void;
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

const TERMINAL_PRESET_OPTIONS: Array<{ value: RuntimeTerminalPreset; label: string; title: string }> = [
    { value: 'auto', label: '自动终端', title: '按当前窗口分辨率自动匹配终端布局与等比适配' },
    { value: 'pc', label: 'PC 桌面', title: 'PC 显示器常规比例等比适配' },
    { value: 'tv', label: '电视/大屏', title: '大屏/电视 16:9 铺满展示' },
    { value: 'ultrawide', label: '超宽屏', title: '超宽拼接屏拉伸全屏展示' },
    { value: 'tablet', label: '平板', title: '平板视口组件过滤与适配' },
    { value: 'mobile', label: '移动端', title: '移动终端视口组件过滤与适配' },
];

export function PreviewScaleControl({
    scalePercent,
    scaleMode,
    onSelectScaleMode,
    terminalPreset,
    onSelectTerminalPreset,
    onFit,
    onReset100,
    onZoomOut,
    onZoomIn,
    onSetScalePercent,
}: PreviewScaleControlProps) {
    return (
        <div className="grid gap-2" title="快捷键: F 适配, 0 重置, +/- 缩放, Ctrl/Cmd+滚轮 连续缩放">
            {onSelectTerminalPreset && (
                <div className="grid grid-cols-3 gap-1" role="group" aria-label="多终端适配预设">
                    {TERMINAL_PRESET_OPTIONS.map((option) => {
                        const active = (terminalPreset ?? 'auto') === option.value;
                        return (
                            <button
                                key={option.value}
                                type="button"
                                data-testid={`terminal-preset-${option.value}`}
                                aria-pressed={active}
                                className={`runtime-control-btn ${active ? 'is-active' : ''}`}
                                style={{ padding: '0 6px', minHeight: 30, fontSize: 11 }}
                                title={option.title}
                                onClick={() => onSelectTerminalPreset(option.value)}
                            >
                                {option.label}
                            </button>
                        );
                    })}
                </div>
            )}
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
