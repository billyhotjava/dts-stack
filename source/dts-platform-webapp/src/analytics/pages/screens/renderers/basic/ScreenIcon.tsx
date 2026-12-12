import { findScreenIcon } from '../../materials/screenIcons';

export function ScreenIcon({ c, fallbackColor }: { c: Record<string, unknown>; fallbackColor: string }) {
    const entry = findScreenIcon(c.iconName);
    const color = typeof c.color === 'string' && c.color ? c.color : fallbackColor;
    if (!entry) {
        return (
            <div style={{ width: '100%', height: '100%', display: 'flex', alignItems: 'center', justifyContent: 'center', color, fontSize: 12 }}>
                请选择图标
            </div>
        );
    }
    const [, label, Icon] = entry;
    const strokeWidth = Number(c.strokeWidth);
    const rotate = Number(c.rotate) || 0;
    return (
        <Icon
            role="img"
            aria-label={label}
            width="100%"
            height="100%"
            color={color}
            strokeWidth={Number.isFinite(strokeWidth) && strokeWidth > 0 ? strokeWidth : 1.5}
            style={{ display: 'block', transform: rotate ? `rotate(${rotate}deg)` : undefined }}
        />
    );
}
