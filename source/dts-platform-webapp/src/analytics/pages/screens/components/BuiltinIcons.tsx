import { useCallback, useState } from 'react';
import { useDrag } from 'react-dnd';
import { generateId, useScreen } from '../ScreenContext';
import { getThemeTokens } from '../screenThemes';
import { SCREEN_ICON_CATEGORIES, searchScreenIcons, type ScreenIconEntry } from '../materials/screenIcons';
import type { ComponentItem } from '../types';

const ICON_SIZE = 64;

function IconCard({ entry }: { entry: ScreenIconEntry }) {
    const { state, editorReadonly, addComponent, updateComponent } = useScreen();
    const [name, label, Icon] = entry;
    const { width: canvasWidth, height: canvasHeight, components, theme, customTheme } = state.config;
    const color = getThemeTokens(theme, theme === 'brand-custom' ? customTheme : undefined).textPrimary;
    const config = { iconName: name, color, strokeWidth: 1.5 };
    const selected = state.selectedIds.length === 1 ? components.find((c) => c.id === state.selectedIds[0]) : undefined;
    const replaces = selected?.type === 'icon' && !selected.locked;
    const [, drag] = useDrag(() => ({
        type: 'COMPONENT',
        canDrag: !editorReadonly,
        item: {
            type: 'icon', name: label, icon: '', defaultWidth: ICON_SIZE, defaultHeight: ICON_SIZE, defaultConfig: config,
        } satisfies ComponentItem,
    }), [editorReadonly, label, name, color]);
    const attach = useCallback((node: HTMLButtonElement | null) => { drag(node); }, [drag]);

    function apply() {
        if (replaces && selected) {
            updateComponent(selected.id, { name: label, config: { ...selected.config, iconName: name } });
            return;
        }
        addComponent({
            id: generateId(), type: 'icon', name: label, width: ICON_SIZE, height: ICON_SIZE,
            x: Math.round((canvasWidth - ICON_SIZE) / 2), y: Math.round((canvasHeight - ICON_SIZE) / 2),
            zIndex: Math.max(0, ...components.map((component) => component.zIndex)) + 1,
            visible: true, locked: false, config,
        });
    }

    return (
        <button
            ref={attach}
            type="button"
            className="screen-material-card screen-icon-card"
            aria-label={`${replaces ? '替换为' : '添加'} ${label}`}
            title={`${label} · ${name}${replaces ? ' · 点击替换所选图标' : ' · 点击添加或拖到画布'}`}
            disabled={editorReadonly}
            onClick={apply}
        >
            <Icon size={26} strokeWidth={1.5} aria-hidden="true" />
            <span className="component-library-card__label">{label}</span>
        </button>
    );
}

export function BuiltinIcons({ query }: { query: string }) {
    const [category, setCategory] = useState(SCREEN_ICON_CATEGORIES[0].name);
    const keyword = query.trim();
    const groups = keyword ? searchScreenIcons(keyword) : SCREEN_ICON_CATEGORIES.filter((group) => group.name === category);
    return (
        <>
            {!keyword && (
                <nav aria-label="图标分类" className="screen-material-tabs">
                    {SCREEN_ICON_CATEGORIES.map((group) => (
                        <button key={group.name} type="button" className="component-library-scope-btn"
                            aria-pressed={category === group.name} onClick={() => setCategory(group.name)}>
                            {group.name}
                        </button>
                    ))}
                </nav>
            )}
            {groups.length === 0 && <small>没有匹配的图标</small>}
            {groups.map((group) => (
                <section className="component-library-group" key={group.name}>
                    {keyword && <h4 className="component-library-group-title">{group.name}</h4>}
                    <div className="component-library-preview-grid">
                        {group.icons.map((entry) => <IconCard key={entry[0]} entry={entry} />)}
                    </div>
                </section>
            ))}
            <small className="screen-icon-library-hint">图标为矢量图形，添加后可在“样式”中更换图标、修改颜色和线条粗细。</small>
        </>
    );
}
