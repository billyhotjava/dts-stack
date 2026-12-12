import { resolveActionTemplateText } from './renderers/shared/actionUtils';

export const CURSOR_STYLE_OPTIONS = [
    { value: '', label: '默认' },
    { value: 'pointer', label: '手型' },
    { value: 'crosshair', label: '十字' },
    { value: 'help', label: '帮助' },
    { value: 'move', label: '移动' },
    { value: 'text', label: '文本' },
    { value: 'not-allowed', label: '禁止' },
] as const;

export const TOOLTIP_PLACEMENT_OPTIONS = [
    { value: 'top', label: '上方' },
    { value: 'bottom', label: '下方' },
    { value: 'left', label: '左侧' },
    { value: 'right', label: '右侧' },
] as const;

export type TooltipPlacement = typeof TOOLTIP_PLACEMENT_OPTIONS[number]['value'];

const CURSORS = new Set<string>(CURSOR_STYLE_OPTIONS.map((option) => option.value).filter(Boolean));
const PLACEMENTS = new Set<string>(TOOLTIP_PLACEMENT_OPTIONS.map((option) => option.value));

export interface ComponentHover {
    cursor?: string;
    tooltip?: { text: string; placement: TooltipPlacement };
}

/** Cursor and hover tooltip a component shows at runtime; the tooltip text resolves `{{variable}}` placeholders. */
export function resolveComponentHover(config: Record<string, unknown>, variables: Record<string, string>): ComponentHover {
    const cursor = typeof config.cursorStyle === 'string' && CURSORS.has(config.cursorStyle) ? config.cursorStyle : undefined;
    const text = config.tooltipEnabled === true && typeof config.tooltipText === 'string'
        ? resolveActionTemplateText(config.tooltipText, variables).trim()
        : '';
    const placement = typeof config.tooltipPlacement === 'string' && PLACEMENTS.has(config.tooltipPlacement)
        ? config.tooltipPlacement as TooltipPlacement
        : 'top';
    return { cursor, tooltip: text ? { text, placement } : undefined };
}
