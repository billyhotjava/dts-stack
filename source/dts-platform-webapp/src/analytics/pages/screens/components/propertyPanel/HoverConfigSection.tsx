import type { ScreenComponent } from '../../types';
import { CURSOR_STYLE_OPTIONS, TOOLTIP_PLACEMENT_OPTIONS } from '../../componentHover';
import { SectionToggle } from './SectionToggle';

interface HoverConfigSectionOptions {
    selectedComponent: ScreenComponent;
    handleConfigChange: (key: string, value: unknown) => void;
    isSectionCollapsed: (sectionKey: string) => boolean;
    toggleSection: (sectionKey: string) => void;
}

const inputClass = 'property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand';

export function renderHoverConfig({ selectedComponent, handleConfigChange, isSectionCollapsed, toggleSection }: HoverConfigSectionOptions) {
    const config = selectedComponent.config;
    const isCollapsed = isSectionCollapsed('hover');
    const tooltipEnabled = config.tooltipEnabled === true;
    return (
        <div className="property-section py-3 border-b border-border-default" data-testid="analytics-screen-hover-config">
            <div className="property-section-title property-section-title-collapsible text-xs font-semibold text-text-secondary uppercase tracking-wide mb-2 flex items-center justify-between cursor-pointer select-none">
                <SectionToggle collapsed={isCollapsed} label="鼠标与提示框" onToggle={() => toggleSection('hover')} />
            </div>
            {!isCollapsed ? (
                <>
                    <div className="property-row flex items-center mb-3">
                        <label className="property-label w-20 text-xs text-text-secondary" htmlFor="screen-cursor-style">鼠标样式</label>
                        <select
                            id="screen-cursor-style"
                            className={inputClass}
                            value={typeof config.cursorStyle === 'string' ? config.cursorStyle : ''}
                            onChange={(e) => handleConfigChange('cursorStyle', e.target.value || undefined)}
                        >
                            {CURSOR_STYLE_OPTIONS.map((option) => (
                                <option key={option.value} value={option.value}>{option.label}</option>
                            ))}
                        </select>
                    </div>
                    <label className="property-row flex items-center mb-3 gap-2 text-xs text-text-secondary">
                        <input
                            type="checkbox"
                            checked={tooltipEnabled}
                            onChange={(e) => handleConfigChange('tooltipEnabled', e.target.checked || undefined)}
                        />
                        悬停时显示提示框
                    </label>
                    {tooltipEnabled && (
                        <>
                            <div className="property-row flex items-start mb-3">
                                <label className="property-label w-20 pt-1 text-xs text-text-secondary" htmlFor="screen-tooltip-text">提示内容</label>
                                <textarea
                                    id="screen-tooltip-text"
                                    className={`${inputClass} min-h-[56px]`}
                                    value={typeof config.tooltipText === 'string' ? config.tooltipText : ''}
                                    placeholder="例如：{{region}} 本月完成情况"
                                    onChange={(e) => handleConfigChange('tooltipText', e.target.value)}
                                />
                            </div>
                            <div className="property-row flex items-center mb-1">
                                <label className="property-label w-20 text-xs text-text-secondary" htmlFor="screen-tooltip-placement">提示位置</label>
                                <select
                                    id="screen-tooltip-placement"
                                    className={inputClass}
                                    value={typeof config.tooltipPlacement === 'string' ? config.tooltipPlacement : 'top'}
                                    onChange={(e) => handleConfigChange('tooltipPlacement', e.target.value)}
                                >
                                    {TOOLTIP_PLACEMENT_OPTIONS.map((option) => (
                                        <option key={option.value} value={option.value}>{option.label}</option>
                                    ))}
                                </select>
                            </div>
                            <p className="text-[11px] leading-5 text-text-secondary">用 {'{{变量Key}}'} 引用全局变量，预览和发布后生效。</p>
                        </>
                    )}
                </>
            ) : null}
        </div>
    );
}
