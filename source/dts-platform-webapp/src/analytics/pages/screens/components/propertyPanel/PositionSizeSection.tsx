import type { ScreenComponent } from '../../types';
import { isAspectRatioLocked } from '../../utils/aspectRatio';
import { SectionToggle } from './SectionToggle';

interface PositionSizeSectionOptions {
    selectedComponent: ScreenComponent;
    handleChange: (key: string, value: unknown) => void;
    /** Writes width and height together, so a ratio-locked edit is one history step. */
    handleSizeChange: (size: { width: number; height: number }) => void;
    handleConfigChange: (key: string, value: unknown) => void;
    isSectionCollapsed: (sectionKey: string) => boolean;
    toggleSection: (sectionKey: string) => void;
}

function parseIntegerInput(value: string, fallback: number, min?: number): number {
    const n = Number(value);
    if (!Number.isFinite(n)) {
        return Math.round(fallback);
    }
    const rounded = Math.round(n);
    return typeof min === 'number' ? Math.max(min, rounded) : rounded;
}

export function renderPositionSizeConfig({
    selectedComponent,
    handleChange,
    handleSizeChange,
    handleConfigChange,
    isSectionCollapsed,
    toggleSection,
}: PositionSizeSectionOptions) {
    const isCollapsed = isSectionCollapsed('position-size');
    const locked = isAspectRatioLocked(selectedComponent.config);
    const ratio = selectedComponent.height > 0 ? selectedComponent.width / selectedComponent.height : 1;
    const resize = (key: 'width' | 'height', raw: string) => {
        const value = parseIntegerInput(raw, selectedComponent[key], 1);
        if (!locked) {
            handleChange(key, value);
            return;
        }
        handleSizeChange(key === 'width'
            ? { width: value, height: Math.max(1, Math.round(value / ratio)) }
            : { width: Math.max(1, Math.round(value * ratio)), height: value });
    };

    return (
        <div className="property-section py-3 border-b border-border-default">
            <div className="property-section-title property-section-title-collapsible text-xs font-semibold text-text-secondary uppercase tracking-wide mb-2 flex items-center justify-between cursor-pointer select-none">
                <SectionToggle collapsed={isCollapsed} label="位置与尺寸" onToggle={() => toggleSection('position-size')} />
            </div>
            {!isCollapsed ? (
                <>
                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">X</label>
                        <input
                            type="number"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            step={1}
                            value={Math.round(selectedComponent.x)}
                            onChange={(e) => handleChange('x', parseIntegerInput(e.target.value, selectedComponent.x))}
                        />
                    </div>

                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">Y</label>
                        <input
                            type="number"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            step={1}
                            value={Math.round(selectedComponent.y)}
                            onChange={(e) => handleChange('y', parseIntegerInput(e.target.value, selectedComponent.y))}
                        />
                    </div>

                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">宽度</label>
                        <input
                            type="number"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            min={1}
                            step={1}
                            value={Math.round(selectedComponent.width)}
                            onChange={(e) => resize('width', e.target.value)}
                        />
                    </div>

                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary">高度</label>
                        <input
                            type="number"
                            className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                            min={1}
                            step={1}
                            value={Math.round(selectedComponent.height)}
                            onChange={(e) => resize('height', e.target.value)}
                        />
                    </div>

                    <label
                        className="property-row flex items-center mb-1 gap-2 text-xs text-text-secondary"
                        title="锁定后，修改宽度或高度、在画布上拖拽缩放都会保持当前比例"
                    >
                        <input
                            type="checkbox"
                            checked={locked}
                            onChange={(e) => handleConfigChange('lockAspectRatio', e.target.checked || undefined)}
                        />
                        锁定宽高比
                    </label>
                </>
            ) : null}
        </div>
    );
}
