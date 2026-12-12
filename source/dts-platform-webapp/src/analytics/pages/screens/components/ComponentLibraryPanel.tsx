import { MaterialLibrary } from "./MaterialLibrary";
import { BlockLibrary } from "./BlockLibrary";
import { libraryPreviewStyle } from "./LibraryPreview";
import { Dropdown } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useDrag } from 'react-dnd';
import {
    Box,
    ChartColumn,
    ChartLine,
    ChartPie,
    ChevronDown,
    CircleDot,
    Clock3,
    Container,
    Gauge,
    Image,
    Layers,
    ListFilter,
    LayoutGrid,
    Map as MapIcon,
    Maximize2,
    Minimize2,
    MoreHorizontal,
    Plug,
    Star,
    Table2,
    Type,
    Video,
} from 'lucide-react';
import { componentLibrary } from '../componentLibrary';
import { useScreen } from '../ScreenContext';
import type { ScreenPluginManifest } from '../../../api/analyticsApi';
import { mapPluginManifestToCategory } from '../componentLibraryPlugins';
import type { ComponentCategory, ComponentItem } from '../types';
import { loadScreenPluginManifests, SCREEN_PLUGIN_MANIFESTS_UPDATED_EVENT } from '../plugins/manifestLoader';

const LIBRARY_ICON_SIZE = 14;
const ITEM_ICON_SIZE = 18;

const PRIMARY_SCOPES = [
    { value: 'all', label: '组件' },
    { value: 'blocks', label: '区块库' },
    { value: 'materials', label: '素材库' },
] as const;
type LibraryScope = typeof PRIMARY_SCOPES[number]['value'] | 'favorites' | 'recent' | 'plugin';

const MAP_COMPONENT_TYPES = new Set<ComponentItem['type']>(['map-chart', 'lines-chart']);
const BUILTIN_CATEGORIES = componentLibrary.flatMap((category) => category.name !== '图表' ? [category] : [
    { ...category, items: category.items.filter((item) => !MAP_COMPONENT_TYPES.has(item.type)) },
    { name: '地图', icon: '', items: category.items.filter((item) => MAP_COMPONENT_TYPES.has(item.type)) },
]);

const CHART_FAMILIES: Array<{ name: string; types: ComponentItem['type'][] }> = [
    { name: '折线与面积', types: ['line-chart', 'polar-line-chart'] },
    { name: '柱状与条形', types: ['bar-chart', 'polar-bar-chart', 'bar-racing-chart', 'pictorialBar-chart', 'range-bar-chart', 'combo-chart'] },
    { name: '饼图与环图', types: ['pie-chart'] },
    { name: '仪表与进度', types: ['gauge-chart', 'liquidFill-chart', 'bullet-chart'] },
];

function groupChartItems(items: ComponentItem[]): ComponentCategory[] {
    const groups: ComponentCategory[] = CHART_FAMILIES.map(({ name }) => ({ name, icon: '', items: [] }));
    const otherCharts: ComponentCategory = { name: '其他图表', icon: '', items: [] };
    for (const item of items) {
        const familyIndex = CHART_FAMILIES.findIndex(({ types }) => types.includes(item.type));
        const group = groups[familyIndex] ?? otherCharts;
        group.items.push(item);
    }
    return [...groups, otherCharts].filter((group) => group.items.length > 0);
}

interface DraggableComponentItemProps {
    item: ComponentItem;
    favorite: boolean;
    disabled?: boolean;
    onToggleFavorite: (item: ComponentItem) => void;
    onUse: (item: ComponentItem) => void;
}

function renderLibraryIcon(item: Pick<ComponentItem, 'type' | 'name'> | ComponentCategory, size = LIBRARY_ICON_SIZE) {
    const type = 'type' in item ? String(item.type || '') : '';
    const name = String(item.name || '');
    const props = { size, strokeWidth: 1.8 };
    if (type.includes('line')) return <ChartLine {...props} />;
    if (type.includes('bar') || type.includes('gantt') || type.includes('ranking')) return <ChartColumn {...props} />;
    if (type.includes('pie') || type.includes('funnel')) return <ChartPie {...props} />;
    if (type.includes('gauge') || type.includes('progress') || type.includes('water') || type.includes('digital')) return <Gauge {...props} />;
    if (type.includes('map') || type.includes('flyline') || name.includes('地图') || name.includes('3D')) return <MapIcon {...props} />;
    if (type.includes('table') || type.includes('board') || name.includes('数据展示')) return <Table2 {...props} />;
    if (type.includes('filter') || name.includes('筛选')) return <ListFilter {...props} />;
    if (type.includes('text') || type.includes('title') || type.includes('datetime') || name.includes('文本')) return <Type {...props} />;
    if (type.includes('image') || name.includes('媒体')) return <Image {...props} />;
    if (type.includes('video')) return <Video {...props} />;
    if (type.includes('container') || name.includes('边框')) return <Container {...props} />;
    if (type.includes('shape') || type.includes('decoration') || name.includes('装饰')) return <Layers {...props} />;
    if (name.includes('图表')) return <ChartColumn {...props} />;
    return type ? <CircleDot {...props} /> : <Box {...props} />;
}

function DraggableComponentItem({ item, favorite, disabled, onToggleFavorite, onUse }: DraggableComponentItemProps) {
    const [{ isDragging }, drag] = useDrag(() => ({
        type: 'COMPONENT',
        canDrag: !disabled,
        item,
        end: (usedItem, monitor) => {
            if (monitor.didDrop()) onUse(usedItem);
        },
        collect: (monitor) => ({
            isDragging: monitor.isDragging(),
        }),
    }), [disabled, item, onUse]);

    const preview = !item.defaultConfig?.__plugin && libraryPreviewStyle(String(item.type), item.name);
    const attachDragSource = useCallback((node: HTMLDivElement | null) => {
        drag(node);
    }, [drag]);

    return (
        <div
            ref={attachDragSource}
            data-testid={`analytics-screen-library-item-${String(item.type)}`}
            aria-disabled={disabled}
            className={`component-library-card relative flex min-w-0 flex-col items-center gap-1 px-1.5 pt-1.5 pb-2 bg-[var(--color-surface)] border border-[var(--color-border)] rounded-md transition-colors ${disabled ? 'cursor-not-allowed' : 'cursor-grab hover:border-[var(--color-primary)] active:cursor-grabbing'}`}
            style={{ opacity: disabled ? 0.45 : (isDragging ? 0.5 : 1) }}
        >
            <button
                type="button"
                className="component-library-card__favorite absolute top-0.5 right-0.5 border-none bg-transparent text-amber-400 cursor-pointer leading-none p-0.5 z-[1]"
                onClick={(e) => {
                    e.stopPropagation();
                    e.preventDefault();
                    onToggleFavorite(item);
                }}
                title={favorite ? '取消常用' : '加入常用'}
                aria-label={favorite ? '取消常用' : '加入常用'}
                aria-pressed={favorite}
            >
                <Star size={12} strokeWidth={1.8} fill={favorite ? 'currentColor' : 'none'} />
            </button>
            {preview ? <div className="component-library-sample" aria-hidden="true" style={preview} /> : <div className="component-library-sample flex items-center justify-center text-[var(--color-primary)] bg-[var(--color-surface-secondary)]" aria-hidden="true">
                {renderLibraryIcon(item, ITEM_ICON_SIZE)}
            </div>}
            <span title={item.name} className="component-library-card__label max-w-full text-center text-[11px] leading-tight text-[var(--color-text-primary)]">{item.name}</span>
        </div>
    );
}

const FAVORITE_STORAGE_KEY = 'dts.analytics.screen.component-favorites.v1';
const RECENT_STORAGE_KEY = 'dts.analytics.screen.component-recent.v1';
const COLLAPSED_STORAGE_KEY = 'dts.analytics.screen.component-collapsed-categories.v1';

function toComponentKey(item: ComponentItem): string {
    const cfg = item.defaultConfig as Record<string, unknown> | undefined;
    const plugin = (cfg?.__plugin && typeof cfg.__plugin === 'object')
        ? (cfg.__plugin as Record<string, unknown>)
        : null;
    const pluginId = plugin ? String(plugin.pluginId || '').trim() : '';
    const componentId = plugin ? String(plugin.componentId || '').trim() : '';
    const version = plugin ? String(plugin.version || '').trim() : '';
    if (pluginId && componentId) {
        return `plugin:${pluginId}:${componentId}@${version || 'dev'}`;
    }
    return `builtin:${item.type}::${item.name}`;
}

export function ComponentLibraryPanel({ blockEditing = false }: { blockEditing?: boolean } = {}) {
    const { editorReadonly } = useScreen();
    const searchInputRef = useRef<HTMLInputElement | null>(null);
    const contentRef = useRef<HTMLDivElement | null>(null);
    const [plugins, setPlugins] = useState<ScreenPluginManifest[]>([]);
    const [pluginError, setPluginError] = useState<string | null>(null);
    const [query, setQuery] = useState('');
    const [favorites, setFavorites] = useState<string[]>([]);
    const [recent, setRecent] = useState<string[]>([]);
    const [activeScope, setActiveScope] = useState<LibraryScope>('all');
    const [activeCategory, setActiveCategory] = useState<string | null>('图表');
    const [collapsedCategories, setCollapsedCategories] = useState<string[]>([]);

    useEffect(() => {
        const loadPlugins = (force = false) => {
            loadScreenPluginManifests(force)
                .then((data) => {
                    setPlugins(data);
                    setPluginError(null);
                })
                .catch((error) => {
                    console.error('Failed to load screen plugins:', error);
                    setPluginError('插件清单加载失败');
                    setPlugins([]);
                });
        };

        loadPlugins();
        const handlePluginCatalogUpdated = () => {
            loadPlugins(true);
        };
        window.addEventListener(SCREEN_PLUGIN_MANIFESTS_UPDATED_EVENT, handlePluginCatalogUpdated);
        return () => {
            window.removeEventListener(SCREEN_PLUGIN_MANIFESTS_UPDATED_EVENT, handlePluginCatalogUpdated);
        };
    }, []);

    useEffect(() => {
        try {
            const raw = localStorage.getItem(FAVORITE_STORAGE_KEY);
            if (!raw) return;
            const parsed = JSON.parse(raw) as unknown;
            if (Array.isArray(parsed)) {
                setFavorites(parsed.filter((item) => typeof item === 'string'));
            }
        } catch {
            // ignore invalid local cache
        }
    }, []);

    useEffect(() => {
        try {
            const raw = localStorage.getItem(RECENT_STORAGE_KEY);
            if (!raw) return;
            const parsed = JSON.parse(raw) as unknown;
            if (Array.isArray(parsed)) {
                setRecent(parsed.filter((item) => typeof item === 'string'));
            }
        } catch {
            // ignore invalid local cache
        }
    }, []);
    useEffect(() => {
        try {
            const raw = localStorage.getItem(COLLAPSED_STORAGE_KEY);
            if (!raw) return;
            const parsed = JSON.parse(raw) as unknown;
            if (Array.isArray(parsed)) {
                setCollapsedCategories(parsed.filter((item) => typeof item === 'string'));
            }
        } catch {
            // ignore invalid local cache
        }
    }, []);
    useEffect(() => {
        try {
            localStorage.setItem(COLLAPSED_STORAGE_KEY, JSON.stringify(collapsedCategories));
        } catch {
            // ignore localStorage failure
        }
    }, [collapsedCategories]);
    useEffect(() => {
        const isTypingTarget = (target: EventTarget | null): boolean => {
            const node = target as HTMLElement | null;
            if (!node) return false;
            const tag = node.tagName;
            if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
            return node.isContentEditable;
        };
        const handleKeyDown = (event: KeyboardEvent) => {
            if (event.key !== '/') return;
            if (event.ctrlKey || event.metaKey || event.altKey) return;
            if (isTypingTarget(event.target)) return;
            event.preventDefault();
            searchInputRef.current?.focus();
            searchInputRef.current?.select();
        };
        window.addEventListener('keydown', handleKeyDown);
        return () => window.removeEventListener('keydown', handleKeyDown);
    }, []);

    const persistFavorites = (next: string[]) => {
        setFavorites(next);
        try {
            localStorage.setItem(FAVORITE_STORAGE_KEY, JSON.stringify(next));
        } catch {
            // ignore localStorage failure
        }
    };

    const persistRecent = (next: string[]) => {
        setRecent(next);
        try {
            localStorage.setItem(RECENT_STORAGE_KEY, JSON.stringify(next));
        } catch {
            // ignore localStorage failure
        }
    };

    const mergedCategories = useMemo(() => {
        const pluginCategories = plugins
            .map(mapPluginManifestToCategory)
            .filter((item): item is ComponentCategory => item !== null);
        return [...BUILTIN_CATEGORIES, ...pluginCategories];
    }, [plugins]);

    const componentIndex = useMemo(() => {
        const map = new Map<string, ComponentItem>();
        for (const category of mergedCategories) {
            for (const item of category.items) {
                map.set(toComponentKey(item), item);
            }
        }
        return map;
    }, [mergedCategories]);

    const favoriteSet = useMemo(() => new Set(favorites), [favorites]);
    const favoriteCategory = useMemo<ComponentCategory | null>(() => {
        const items = favorites
            .map((key) => componentIndex.get(key))
            .filter((item): item is ComponentItem => Boolean(item));
        if (items.length === 0) {
            return null;
        }
        return { name: '常用组件', icon: '', items };
    }, [componentIndex, favorites]);

    const recentCategory = useMemo<ComponentCategory | null>(() => {
        const items = recent
            .slice(0, 5)
            .map((key) => componentIndex.get(key))
            .filter((item): item is ComponentItem => Boolean(item));
        if (items.length === 0) {
            return null;
        }
        return { name: '最近使用', icon: '', items };
    }, [componentIndex, recent]);

    const handleToggleFavorite = (item: ComponentItem) => {
        const key = toComponentKey(item);
        if (favoriteSet.has(key)) {
            persistFavorites(favorites.filter((entry) => entry !== key));
            return;
        }
        persistFavorites([key, ...favorites].slice(0, 24));
    };

    const handleUse = (item: ComponentItem) => {
        const key = toComponentKey(item);
        const next = [key, ...recent.filter((entry) => entry !== key)].slice(0, 16);
        persistRecent(next);
    };

    const queryText = query.trim().toLowerCase();
    const isComponentScope = activeScope !== 'blocks' && activeScope !== 'materials';
    const showCategoryNavigation = activeScope === 'all' && !queryText;
    const showAllCategories = showCategoryNavigation && activeCategory === null;
    const showPluginError = pluginError && (activeScope === 'plugin'
        || (activeScope === 'all' && (showAllCategories || Boolean(queryText))));
    const primaryScope = isComponentScope ? 'all' : activeScope;
    const searchLabel = activeScope === 'blocks' ? '搜索区块' : activeScope === 'materials' ? '搜索素材' : '搜索组件';

    const availableCategories = (() => {
        switch (activeScope) {
            case 'favorites':
                return favoriteCategory ? [favoriteCategory] : [];
            case 'recent':
                return recentCategory ? [recentCategory] : [];
            case 'plugin':
                return mergedCategories.slice(BUILTIN_CATEGORIES.length);
            case 'all': {
                if (queryText) return mergedCategories;
                if (activeCategory === null) {
                    return [favoriteCategory, recentCategory, ...mergedCategories]
                        .filter((category): category is ComponentCategory => category !== null);
                }
                const selected = BUILTIN_CATEGORIES.find((category) => category.name === activeCategory);
                if (!selected) return [];
                return selected.name === '图表' ? groupChartItems(selected.items) : [selected];
            }
            default:
                return [];
        }
    })();

    const visibleCategories = queryText ? availableCategories.flatMap((category) => {
        if (category.name.toLowerCase().includes(queryText)) return [category];
        const items = category.items.filter((item) =>
            item.name.toLowerCase().includes(queryText) || String(item.type).toLowerCase().includes(queryText),
        );
        return items.length > 0 ? [{ ...category, items }] : [];
    }) : availableCategories;

    const scrollToStart = () => contentRef.current?.scrollTo(0, 0);
    const selectScope = (scope: LibraryScope) => {
        setActiveScope(scope);
        scrollToStart();
    };
    const selectCategory = (category: string | null) => {
        setActiveCategory(category);
        scrollToStart();
    };

    const toggleCategory = (name: string) => {
        setCollapsedCategories((prev) => prev.includes(name)
            ? prev.filter((item) => item !== name)
            : [...prev, name]);
    };

    const showCategoryOverview = (collapsed: boolean) => {
        const categoryNames = [favoriteCategory, recentCategory, ...mergedCategories]
            .filter((category): category is ComponentCategory => category !== null)
            .map((category) => category.name);
        setCollapsedCategories(collapsed ? categoryNames : []);
        setQuery('');
        setActiveScope('all');
        selectCategory(null);
    };
    const emptyMessage = queryText ? '未找到匹配组件'
        : activeScope === 'favorites' ? '暂无常用组件'
        : activeScope === 'recent' ? '暂无最近使用的组件'
        : '暂无插件组件';

    return (
        <div className="flex min-w-0 w-full flex-col overflow-hidden bg-[var(--color-surface-secondary)]">
            <div className="shrink-0 border-b border-[var(--color-border)] px-2.5 pb-2.5">
                <div role="group" aria-label="组件库入口" className="flex min-w-0 items-center gap-1">
                    {PRIMARY_SCOPES.map(({ value, label }) => value === 'blocks' && blockEditing ? null : (
                        <button
                            key={value}
                            type="button"
                            className="component-library-section-btn"
                            aria-pressed={primaryScope === value}
                            onClick={() => selectScope(value)}
                        >
                            {label}
                        </button>
                    ))}
                    <Dropdown
                        trigger={['click']}
                        placement="bottomRight"
                        menu={{ items: [
                            { key: 'favorites', label: '常用组件', icon: <Star size={LIBRARY_ICON_SIZE} />, onClick: () => selectScope('favorites') },
                            { key: 'recent', label: '最近使用', icon: <Clock3 size={LIBRARY_ICON_SIZE} />, onClick: () => selectScope('recent') },
                            { key: 'plugin', label: '插件组件', icon: <Plug size={LIBRARY_ICON_SIZE} />, onClick: () => selectScope('plugin') },
                            { type: 'divider' },
                            { key: 'expand', label: '展开全部分类', icon: <Maximize2 size={LIBRARY_ICON_SIZE} />, onClick: () => showCategoryOverview(false) },
                            { key: 'collapse', label: '收起全部分类', icon: <Minimize2 size={LIBRARY_ICON_SIZE} />, onClick: () => showCategoryOverview(true) },
                        ] }}
                    >
                        <button
                            type="button"
                            className="component-library-section-btn component-library-section-btn--more"
                            aria-label="更多组件选项"
                            title="更多组件选项"
                        >
                            <MoreHorizontal size={LIBRARY_ICON_SIZE} />
                        </button>
                    </Dropdown>
                </div>
                {editorReadonly && (
                    <div
                        data-testid="analytics-screen-library-readonly-note"
                        className="mt-1.5 rounded border px-2 py-1 text-[11px]"
                        style={{
                            color: '#fbbf24',
                            borderColor: 'rgba(251,191,36,0.28)',
                            background: 'rgba(251,191,36,0.08)',
                        }}
                    >
                        只读模式下不可拖入新组件。
                    </div>
                )}
                <input
                    ref={searchInputRef}
                    type="text"
                    className="property-input mt-2 w-full"
                    value={query}
                    onChange={(event) => {
                        setQuery(event.target.value);
                        scrollToStart();
                    }}
                    aria-label={searchLabel}
                    placeholder={searchLabel}
                    title="按 / 聚焦搜索"
                />
            </div>
            <div className="flex min-h-0 flex-1">
                {showCategoryNavigation && (
                    <nav aria-label="组件分类" className="component-library-category-rail">
                        <button
                            type="button"
                            className="component-library-category-btn"
                            aria-pressed={activeCategory === null}
                            onClick={() => selectCategory(null)}
                        >
                            <LayoutGrid size={LIBRARY_ICON_SIZE} aria-hidden="true" />
                            全部组件
                        </button>
                        {BUILTIN_CATEGORIES.map((category) => (
                            <button
                                key={category.name}
                                type="button"
                                className="component-library-category-btn"
                                aria-label={category.name}
                                aria-pressed={activeCategory === category.name}
                                onClick={() => selectCategory(category.name)}
                            >
                                <span aria-hidden="true">{renderLibraryIcon(category)}</span>
                                {category.name === '3D 可视化' ? '3D' : category.name}
                            </button>
                        ))}
                    </nav>
                )}
                <div ref={contentRef} className="min-w-0 flex-1 overflow-y-auto px-2 py-2.5">
                    {activeScope === 'blocks' ? <BlockLibrary query={query} /> : activeScope === 'materials' ? <MaterialLibrary query={query} /> : (
                        <>
                            {showPluginError && (
                                <div className="mb-2 text-xs text-amber-400">{pluginError}</div>
                            )}
                            {visibleCategories.map((category) => {
                                const expanded = !showAllCategories || !collapsedCategories.includes(category.name);
                                return (
                                    <section key={category.name} className="component-library-group">
                                        {showAllCategories ? (
                                            <button
                                                type="button"
                                                className="component-library-group-title flex w-full items-center gap-1.5 text-left"
                                                aria-expanded={expanded}
                                                onClick={() => toggleCategory(category.name)}
                                            >
                                                {renderLibraryIcon(category)}
                                                <span className="truncate">{category.name}</span>
                                                <ChevronDown
                                                    className={`ml-auto shrink-0 ${expanded ? '' : '-rotate-90'}`}
                                                    size={LIBRARY_ICON_SIZE}
                                                />
                                            </button>
                                        ) : (!showCategoryNavigation || category.name !== activeCategory) && (
                                            <h4 className="component-library-group-title">{category.name}</h4>
                                        )}
                                        {expanded && (
                                            <div className="component-library-preview-grid">
                                                {category.items.map((item) => {
                                                    const key = toComponentKey(item);
                                                    return (
                                                        <DraggableComponentItem
                                                            key={key}
                                                            item={item}
                                                            favorite={favoriteSet.has(key)}
                                                            disabled={editorReadonly}
                                                            onToggleFavorite={handleToggleFavorite}
                                                            onUse={handleUse}
                                                        />
                                                    );
                                                })}
                                            </div>
                                        )}
                                    </section>
                                );
                            })}
                            {visibleCategories.length === 0 && !showPluginError && (
                                <div className="py-1.5 text-xs text-[var(--color-text-secondary)]">{emptyMessage}</div>
                            )}
                        </>
                    )}
                </div>
            </div>
        </div>
    );
}
