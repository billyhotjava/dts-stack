/**
 * Table-family renderer: table, scroll-board, scroll-ranking.
 * Extracted verbatim from ComponentRenderer.tsx — do not modify rendering logic.
 */
import type { CSSProperties, ReactNode, Dispatch, SetStateAction, MouseEvent as ReactMouseEvent } from 'react';
import { ArrowDown, ArrowUp } from 'lucide-react';
import type { CardData, ScreenComponent } from '../types';
import type { ScreenThemeTokens } from '../screenThemes';
import type { ScreenTheme } from '../types';
import { resolveTextColor } from './shared/chartUtils';
import { formatOrgShortName, type OrgShortNameMap } from './shared/orgShortName';
import { MetricNoteBadge, type MetricNote } from './shared/MetricNote';
import {
    compareTableValues, estimateTablePlaceholderRowCount, resolveTableConditionalStyle,
    resolveTableRowConditionalStyle, ThemedScrollTable, resolveBoundTableData,
    resolveFrozenColumnOffsets, resolveTableRowBackgrounds, resolveTableColumnResizePreview,
    resizeTableColumnConfig, resolveTableRowHeight, resolveTableRowHeightMap,
    resizeTableRowHeightConfig, resolveTableCellPaddingY,
    type ColumnEntry,
} from './shared/tableUtils';
import {
    buildTableRowActionParams,
    resolvePreferredDrillValue,
} from './shared/actionUtils';
import { DelayReasonMatrix } from '../../project-cockpit/components/DelayReasonMatrix';

// Re-export the DrillState shape used by this renderer
interface DrillState {
    canDrillDown: boolean;
    breadcrumbs: Array<{ value: string }>;
    handleDrill: (clickPayload: Record<string, unknown>) => boolean;
}

interface ScreenRuntime {
    trackEvent: (event: { kind: string; key: string; value: string; source: string; meta?: string }) => void;
}

export interface TableRendererProps {
    type: string;
    c: Record<string, unknown>;
    t: ScreenThemeTokens;
    width: number;
    height: number;
    theme?: ScreenTheme;
    fontFamily?: string;
    mode: 'designer' | 'preview';
    component: ScreenComponent;
    runtime: ScreenRuntime;
    cardData: CardData | null;
    tableSort: { colIndex: number; order: 'asc' | 'desc' } | null;
    setTableSort: Dispatch<SetStateAction<{ colIndex: number; order: 'asc' | 'desc' } | null>>;
    tablePage: number;
    setTablePage: Dispatch<SetStateAction<number>>;
    drillState: DrillState;
    drillActive: boolean;
    drillRuntimeEnabled: boolean;
    drillLoading: boolean;
    componentActions: Array<Record<string, unknown>>;
    executeComponentActions: (params: Record<string, unknown>) => void;
    hoverActions?: Array<Record<string, unknown>>;
    executeHoverActions?: (params: Record<string, unknown>) => void;
    clearHoverHighlight?: () => void;
    highlightedValue?: string | null;
    renderUnavailableState: (title: string, detail?: string) => ReactNode;
    onConfigMeta?: (meta: Record<string, unknown>) => void;
    orgShortNameMap?: OrgShortNameMap;
}

export function renderTable(props: TableRendererProps): ReactNode {
    const {
        type,
        c,
        t,
        height,
        fontFamily,
        mode,
        component,
        runtime,
        cardData,
        tableSort,
        setTableSort,
        tablePage,
        setTablePage,
        drillState,
        drillRuntimeEnabled,
        drillLoading,
        componentActions,
        executeComponentActions,
        hoverActions = [],
        executeHoverActions,
        clearHoverHighlight,
        highlightedValue,
        onConfigMeta,
        orgShortNameMap,
    } = props;

    // 抽出的"滚动表格"渲染逻辑 —— 供 legacy `type='scroll-board'` 与
    // 新的 `type='table' && renderMode='scroll'` 两处调用，保证行为完全一致。
    const renderAsScrollBoard = (sourceTag: string): ReactNode => {
        const { header: displayHeader, data: displayData, columnMeta } = resolveBoundTableData(c, {
            defaultAlign: 'center',
            defaultWrap: c.wrapText === true,
        });
        const filteredConfig = { ...c, header: displayHeader, data: displayData, _columnMeta: columnMeta };
        const canRunScrollBoardActions = mode === 'preview' && componentActions.length > 0;
        const canRunScrollBoardDefaultDrill = mode === 'preview' && !canRunScrollBoardActions && drillRuntimeEnabled && drillState.canDrillDown && !drillLoading;
        const handleScrollBoardRowClick = (row: string[]) => {
            const params = buildTableRowActionParams(displayHeader, row);
            if (canRunScrollBoardActions) {
                executeComponentActions(params);
                return;
            }
            if (!canRunScrollBoardDefaultDrill) {
                return;
            }
            const clickedValue = resolvePreferredDrillValue(params);
            if (!clickedValue) {
                return;
            }
            const accepted = drillState.handleDrill(params);
            runtime.trackEvent({
                kind: 'drill-down',
                key: accepted ? 'drillValue' : 'drillCancelled',
                value: clickedValue,
                source: `drill:${component.id}:${sourceTag}`,
                meta: accepted ? `depth=${drillState.breadcrumbs.length}` : 'missing-mapping-or-duplicate',
            });
        };

        return (
            <div style={{ width: '100%', height: '100%', fontFamily }}>
                <ThemedScrollTable
                    config={filteredConfig}
                    tokens={t}
                    isRowInteractive={canRunScrollBoardActions || canRunScrollBoardDefaultDrill}
                    onRowClick={handleScrollBoardRowClick}
                    orgShortNameMap={orgShortNameMap}
                />
            </div>
        );
    };

    switch (type) {
        case 'scroll-board': {
            // 历史数据兼容路径：type='scroll-board' 直接按滚动表格渲染。
            return renderAsScrollBoard('scroll-board');
        }

        case 'table': {
            const tableRenderMode = String(c.renderMode ?? '').trim().toLowerCase();
            // 新路径：table 组件的滚动模式
            if (tableRenderMode === 'scroll') {
                return renderAsScrollBoard('table-scroll');
            }
            if (tableRenderMode === 'delay-reason-matrix') {
                const sourceCols = Array.isArray(cardData?.cols) ? cardData.cols : [];
                const sourceRows = Array.isArray(cardData?.rows) ? cardData.rows : [];
                const matrixRows = sourceRows.map((row) => Object.fromEntries(
                    sourceCols.map((col, index) => [col.name, row[index]]),
                ));
                const canRunMatrixActions = mode === 'preview' && componentActions.length > 0;
                if (matrixRows.length === 0) {
                    return (
                        <div style={{
                            width: '100%',
                            height: '100%',
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            borderRadius: 16,
                            border: '1px dashed rgba(148, 163, 184, 0.3)',
                            background: 'rgba(248, 250, 252, 0.85)',
                            color: t.textSecondary,
                            fontSize: 13,
                        }}>
                            当前筛选范围暂无归因矩阵数据。
                        </div>
                    );
                }
                return (
                    <div style={{ width: '100%', height: '100%', overflow: 'auto' }}>
                        <DelayReasonMatrix
                            rows={matrixRows}
                            formatDeptLabel={(dept) => formatOrgShortName(dept, orgShortNameMap)}
                            onDrillDept={canRunMatrixActions
                                ? (dept) => {
                                    executeComponentActions({
                                        name: dept,
                                        dept,
                                        data: { dept },
                                    });
                                }
                                : undefined}
                            onDrillReason={canRunMatrixActions
                                ? (dept, reason) => {
                                    executeComponentActions({
                                        name: reason,
                                        dept,
                                        reason,
                                        data: { dept, reason },
                                    });
                                }
                                : undefined}
                        />
                    </div>
                );
            }
            const tableWrapText = c.wrapText !== false;
            const { header: displayHeader, data: displayData, columnMeta } = resolveBoundTableData(c, {
                defaultAlign: 'left',
                defaultWrap: tableWrapText,
            });
            const fontSize = Number(c.fontSize) || 16;
            const headerFontSize = Number(c.headerFontSize) || fontSize;
            const configuredHeaderRowHeight = resolveTableRowHeight(c.headerRowHeight, { min: 24, max: 200 });
            const configuredBodyRowHeight = resolveTableRowHeight(c.rowHeight, { min: 24, max: 300 });
            const rowHeightOverrides = resolveTableRowHeightMap(c.rowHeights, { min: 24, max: 300 });
            const headerColor = resolveTextColor(c.headerColor as string | undefined, '#ffffff');
            // 表头必须完全不透明,否则 sticky 表头会被滚动的行数据透出看不清
            // 用 hex 纯色 #0f2a55(深蓝),与已显式配置该值的看板对齐
            const headerBackground = (c.headerBackground as string) || '#0f2a55';
            // 记录默认白色字体,在大屏深色底上可读
            const bodyColor = resolveTextColor(c.bodyColor as string | undefined, '#ffffff');
            const borderColor = (c.borderColor as string) || 'rgba(148, 163, 184, 0.24)';
            const { oddRowBackground, evenRowBackground } = resolveTableRowBackgrounds(c);
            // 行 hover 高亮(半透明蓝色,与大屏主色调统一)
            const rowHoverBackground = (c.rowHoverBackground as string) || 'rgba(74, 158, 255, 0.18)';
            const enableSort = c.enableSort !== false;
            const enablePagination = c.enablePagination === true;
            const freezeHeader = c.freezeHeader !== false;
            const freezeFirstColumn = c.freezeFirstColumn === true;
            const conditionalRules = c.conditionalRules;

            // Sprint-12 F4/T04: Table 响应式
            // - minColumnWidth: 单列下限宽度，低于这个值容器会触发横向滚动
            //   （而不是 fixed tableLayout 压缩列内容到不可读）
            // - autoPageSize: 根据容器高度动态算 pageSize（优先级高于 c.pageSize）
            const estimatedHeaderHeight = displayHeader.length > 0
                ? (configuredHeaderRowHeight ?? Math.max(36, Math.ceil(headerFontSize * 1.8)))
                : 0;
            const estimatedBodyRowHeight = configuredBodyRowHeight ?? Math.max(36, Math.ceil(fontSize * 1.8));
            const headerPaddingY = resolveTableCellPaddingY(configuredHeaderRowHeight, headerFontSize);
            const placeholderPaddingY = resolveTableCellPaddingY(configuredBodyRowHeight, fontSize);
            const minColumnWidth = Math.max(60, Number(c.minColumnWidth || 100));
            const autoPageSize = c.autoPageSize === true;
            const computedTableMinWidth = columnMeta.reduce((total, meta) => {
                if (meta.widthUnit === 'px' && typeof meta.width === 'number') {
                    return total + Math.max(minColumnWidth, meta.width);
                }
                return total + minColumnWidth;
            }, 0);
            const frozenColumnMeta = columnMeta.map((meta, index) => ({
                ...meta,
                frozen: meta.frozen === true || (freezeFirstColumn && index === 0),
            }));
            const frozenColumnOffsets = resolveFrozenColumnOffsets(frozenColumnMeta, minColumnWidth);

            let pageSize = Math.max(1, Number(c.pageSize || 10));
            if (autoPageSize && enablePagination) {
                // 先假设存在分页页脚，避免 autoPageSize 算出来刚好一页装下全部后又把页脚算掉
                const available = Math.max(0, height - estimatedHeaderHeight - 40);
                const fit = Math.floor(available / estimatedBodyRowHeight);
                pageSize = Math.max(1, fit);
            }

            const activeTableSort = tableSort && enableSort && columnMeta[tableSort.colIndex]?.sortable !== false
                ? tableSort
                : null;
            const indexedRows = displayData.map((cells, originalIndex) => ({ cells, originalIndex }));
            const sortedRows = activeTableSort
                ? [...indexedRows].sort((a, b) => {
                    const v = compareTableValues(a.cells[activeTableSort.colIndex], b.cells[activeTableSort.colIndex]);
                    return activeTableSort.order === 'asc' ? v : -v;
                })
                : indexedRows;
            const totalPages = enablePagination ? Math.max(1, Math.ceil(sortedRows.length / pageSize)) : 1;
            const safePage = Math.max(1, Math.min(tablePage, totalPages));
            const pageRows = enablePagination
                ? sortedRows.slice((safePage - 1) * pageSize, safePage * pageSize)
                : sortedRows;
            const paginationFooterHeight = enablePagination && totalPages > 1 ? 40 : 0;
            const fillerRowCount = displayHeader.length > 0
                ? estimateTablePlaceholderRowCount({
                    containerHeight: height,
                    headerHeight: estimatedHeaderHeight,
                    rowHeight: estimatedBodyRowHeight,
                    footerHeight: paginationFooterHeight,
                    currentRowCount: pageRows.length,
                    minimumVisibleRows: pageRows.length > 0 || sortedRows.length > 0 ? 1 : 0,
                })
                : 0;
            const canRunTableActions = mode === 'preview' && componentActions.length > 0;
            const canRunTableDefaultDrill = mode === 'preview' && !canRunTableActions && drillRuntimeEnabled && drillState.canDrillDown && !drillLoading;
            const canResizeTableColumns = mode === 'designer' && typeof onConfigMeta === 'function';
            const canResizeTableRows = canResizeTableColumns;

            const handleColumnResizeMouseDown = (event: ReactMouseEvent<HTMLSpanElement>, columnIndex: number) => {
                if (!canResizeTableColumns) return;
                event.preventDefault();
                event.stopPropagation();

                const handleEl = event.currentTarget;
                const th = handleEl.closest('th') as HTMLTableCellElement | null;
                const table = handleEl.closest('table') as HTMLTableElement | null;
                if (!th || !table) return;

                const startX = event.clientX;
                const startWidth = th.offsetWidth || minColumnWidth;
                const tableRect = table.getBoundingClientRect();
                const scale = table.offsetWidth > 0 ? tableRect.width / table.offsetWidth : 1;
                const safeScale = Number.isFinite(scale) && scale > 0 ? scale : 1;
                const targetCol = table.querySelector(`col[data-screen-table-col="${columnIndex}"]`) as HTMLTableColElement | null;
                const headerCells = Array.from(table.querySelectorAll('thead th')) as HTMLTableCellElement[];
                const startColumnWidths = headerCells.map((cell) => cell.offsetWidth || minColumnWidth);
                const minimumResizableTableWidth = Math.max(minColumnWidth, startColumnWidths.length * minColumnWidth);
                const previousBodyCursor = document.body.style.cursor;
                const previousBodyUserSelect = document.body.style.userSelect;
                const previousTableMinWidth = table.style.minWidth;
                const previousThWidth = th.style.width;
                const previousColWidth = targetCol?.style.width ?? '';
                let nextWidth = startWidth;

                const applyPreviewWidth = (rawWidth: number) => {
                    const preview = resolveTableColumnResizePreview({
                        columnWidths: startColumnWidths,
                        columnIndex,
                        widthPx: rawWidth,
                        minimumWidth: minColumnWidth,
                        minimumTableWidth: minimumResizableTableWidth,
                    });
                    if (!preview) return;
                    nextWidth = preview.columnWidth;
                    th.style.width = `${nextWidth}px`;
                    if (targetCol) {
                        targetCol.style.width = `${nextWidth}px`;
                    }
                    table.style.minWidth = `${preview.tableMinWidth}px`;
                };

                const restoreDocumentState = () => {
                    document.body.style.cursor = previousBodyCursor;
                    document.body.style.userSelect = previousBodyUserSelect;
                };

                const restorePreviewStyles = () => {
                    table.style.minWidth = previousTableMinWidth;
                    th.style.width = previousThWidth;
                    if (targetCol) {
                        targetCol.style.width = previousColWidth;
                    }
                };

                const cleanupResizeListeners = () => {
                    document.removeEventListener('mousemove', handleMouseMove);
                    document.removeEventListener('mouseup', handleMouseUp);
                    window.removeEventListener('blur', handleWindowBlur);
                    restoreDocumentState();
                };

                const handleMouseMove = (moveEvent: MouseEvent) => {
                    moveEvent.preventDefault();
                    const deltaX = (moveEvent.clientX - startX) / safeScale;
                    applyPreviewWidth(startWidth + deltaX);
                };

                const handleMouseUp = (upEvent: MouseEvent) => {
                    upEvent.preventDefault();
                    cleanupResizeListeners();

                    const nextColumns = resizeTableColumnConfig({
                        columns: c.columns as ColumnEntry[] | undefined,
                        columnMeta,
                        columnIndex,
                        widthPx: nextWidth,
                        minimumWidth: minColumnWidth,
                    });
                    if (nextColumns) {
                        onConfigMeta?.({ columns: nextColumns });
                    }
                };

                const handleWindowBlur = () => {
                    cleanupResizeListeners();
                    restorePreviewStyles();
                };

                document.body.style.cursor = 'col-resize';
                document.body.style.userSelect = 'none';
                document.addEventListener('mousemove', handleMouseMove, { passive: false });
                document.addEventListener('mouseup', handleMouseUp);
                window.addEventListener('blur', handleWindowBlur);
            };

            const handleRowResizeMouseDown = (
                event: ReactMouseEvent<HTMLSpanElement>,
                target: { kind: 'header' } | { kind: 'body'; rowKey: string },
            ) => {
                if (!canResizeTableRows) return;
                event.preventDefault();
                event.stopPropagation();

                const handleEl = event.currentTarget;
                const tr = handleEl.closest('tr') as HTMLTableRowElement | null;
                const table = handleEl.closest('table') as HTMLTableElement | null;
                if (!tr || !table) return;

                const minHeight = 24;
                const maxHeight = target.kind === 'header' ? 200 : 300;
                const targetFontSize = target.kind === 'header' ? headerFontSize : fontSize;
                const fallbackHeight = target.kind === 'header' ? estimatedHeaderHeight : estimatedBodyRowHeight;
                const startY = event.clientY;
                const startHeight = tr.offsetHeight || fallbackHeight;
                const tableRect = table.getBoundingClientRect();
                const verticalScale = table.offsetHeight > 0 && tableRect.height > 0
                    ? tableRect.height / table.offsetHeight
                    : (table.offsetWidth > 0 && tableRect.width > 0 ? tableRect.width / table.offsetWidth : 1);
                const safeScale = Number.isFinite(verticalScale) && verticalScale > 0 ? verticalScale : 1;
                const rowCells = Array.from(tr.children) as HTMLTableCellElement[];
                const previousBodyCursor = document.body.style.cursor;
                const previousBodyUserSelect = document.body.style.userSelect;
                const previousTrHeight = tr.style.height;
                const previousCellStyles = rowCells.map((cell) => ({
                    height: cell.style.height,
                    paddingTop: cell.style.paddingTop,
                    paddingBottom: cell.style.paddingBottom,
                }));
                let nextHeight = resolveTableRowHeight(startHeight, { min: minHeight, max: maxHeight }) ?? minHeight;

                const applyPreviewHeight = (rawHeight: number) => {
                    const resolved = resolveTableRowHeight(rawHeight, { min: minHeight, max: maxHeight });
                    if (resolved == null) return;
                    nextHeight = resolved;
                    const previewPaddingY = resolveTableCellPaddingY(nextHeight, targetFontSize);
                    tr.style.height = `${nextHeight}px`;
                    rowCells.forEach((cell) => {
                        cell.style.height = `${nextHeight}px`;
                        cell.style.paddingTop = `${previewPaddingY}px`;
                        cell.style.paddingBottom = `${previewPaddingY}px`;
                    });
                };

                const restoreDocumentState = () => {
                    document.body.style.cursor = previousBodyCursor;
                    document.body.style.userSelect = previousBodyUserSelect;
                };

                const restorePreviewStyles = () => {
                    tr.style.height = previousTrHeight;
                    rowCells.forEach((cell, idx) => {
                        cell.style.height = previousCellStyles[idx]?.height ?? '';
                        cell.style.paddingTop = previousCellStyles[idx]?.paddingTop ?? '';
                        cell.style.paddingBottom = previousCellStyles[idx]?.paddingBottom ?? '';
                    });
                };

                const cleanupResizeListeners = () => {
                    document.removeEventListener('mousemove', handleMouseMove);
                    document.removeEventListener('mouseup', handleMouseUp);
                    window.removeEventListener('blur', handleWindowBlur);
                    restoreDocumentState();
                };

                const handleMouseMove = (moveEvent: MouseEvent) => {
                    moveEvent.preventDefault();
                    const deltaY = (moveEvent.clientY - startY) / safeScale;
                    applyPreviewHeight(startHeight + deltaY);
                };

                const handleMouseUp = (upEvent: MouseEvent) => {
                    upEvent.preventDefault();
                    cleanupResizeListeners();
                    if (target.kind === 'header') {
                        onConfigMeta?.({ headerRowHeight: nextHeight });
                        return;
                    }
                    if (upEvent.shiftKey) {
                        onConfigMeta?.({ rowHeight: nextHeight, rowHeights: undefined });
                        return;
                    }
                    const nextRowHeights = resizeTableRowHeightConfig({
                        rowHeights: c.rowHeights as Record<string, unknown> | undefined,
                        rowKey: target.rowKey,
                        heightPx: nextHeight,
                        minHeight,
                        maxHeight,
                    });
                    onConfigMeta?.({ rowHeights: nextRowHeights });
                };

                const handleWindowBlur = () => {
                    cleanupResizeListeners();
                    restorePreviewStyles();
                };

                document.body.style.cursor = 'row-resize';
                document.body.style.userSelect = 'none';
                document.addEventListener('mousemove', handleMouseMove, { passive: false });
                document.addEventListener('mouseup', handleMouseUp);
                window.addEventListener('blur', handleWindowBlur);
            };

            const handleRowResizeReset = (
                event: ReactMouseEvent<HTMLSpanElement>,
                target: { kind: 'header' } | { kind: 'body'; rowKey: string },
            ) => {
                if (!canResizeTableRows) return;
                event.preventDefault();
                event.stopPropagation();
                if (target.kind === 'header') {
                    onConfigMeta?.({ headerRowHeight: undefined });
                    return;
                }
                const nextRowHeights = resizeTableRowHeightConfig({
                    rowHeights: c.rowHeights as Record<string, unknown> | undefined,
                    rowKey: target.rowKey,
                    heightPx: null,
                });
                onConfigMeta?.({ rowHeights: nextRowHeights });
            };

            return (
                <div style={{ width: '100%', height: '100%', overflow: 'hidden', display: 'flex', flexDirection: 'column', fontFamily }}>
                    {/*
                      Chrome 95 兼容性说明:
                      - 滚动容器加 position:relative + transform:translateZ(0),
                        触发独立合成层,稳定 sticky th 的位置计算
                      - 不使用 <thead> 整体 sticky,Chrome 91-100 在 flex 嵌套 +
                        overflow:auto 下偶发位置 bug;改用 <th> 单独 sticky
                        (Chrome 56+ 完全稳定)
                    */}
                    <div style={{
                        flex: 1,
                        overflow: 'auto',
                        position: 'relative',
                        // GPU 层提升 — 避免 Chrome 95 sticky 滚动时位置抖动
                        transform: 'translateZ(0)',
                        willChange: 'scroll-position',
                    }}>
                    <table style={{
                        width: '100%',
                        // F4/T04: 横向滚动触发点 —— 容器窄于 minColumnWidth × 列数时 overflow:auto 生效
                        minWidth: computedTableMinWidth > 0 ? computedTableMinWidth : undefined,
                        // 必须用 'separate' + borderSpacing:0,不能用 'collapse'
                        // Chrome 95 在 collapse 模式下 sticky th 位置计算出错,会被数据行盖住
                        borderCollapse: 'separate',
                        borderSpacing: 0,
                        tableLayout: 'fixed',
                    }}>
                        <colgroup>
                            {displayHeader.map((_, i) => (
                                <col
                                    key={i}
                                    data-screen-table-col={i}
                                    style={{ width: columnMeta[i]?.widthCss }}
                                />
                            ))}
                        </colgroup>
                        {displayHeader.length > 0 && (
                            <thead>
                                <tr style={{ background: headerBackground, height: configuredHeaderRowHeight }}>
                                    {displayHeader.map((title, i) => {
                                        const isColumnSortable = enableSort && columnMeta[i]?.sortable !== false;
                                        const frozenLeft = frozenColumnOffsets[i];
                                        const isColumnFrozen = typeof frozenLeft === 'number';
                                        return (
                                        <th key={i} title={title || undefined} style={{
                                            color: headerColor,
                                            fontSize: headerFontSize,
                                            width: columnMeta[i]?.widthCss,
                                            height: configuredHeaderRowHeight,
                                            boxSizing: 'border-box',
                                            // 每个 th 也应用 headerBackground,防止 sticky 时被下方滚动行透出
                                            background: headerBackground,
                                            borderBottom: '1px solid ' + borderColor,
                                            borderRight: i < displayHeader.length - 1 ? '1px solid ' + borderColor : 'none',
                                            padding: `${headerPaddingY}px 10px`,
                                            textAlign: columnMeta[i]?.headerAlign ?? columnMeta[i]?.align ?? 'left',
                                            fontWeight: 600,
                                            position: 'relative',
                                            verticalAlign: 'middle',
                                            whiteSpace: columnMeta[i]?.wrap ? 'normal' : 'nowrap',
                                            overflow: 'hidden',
                                            textOverflow: columnMeta[i]?.wrap ? undefined : 'ellipsis',
                                            overflowWrap: columnMeta[i]?.wrap ? 'anywhere' : undefined,
                                            wordBreak: columnMeta[i]?.wrap ? 'break-word' : undefined,
                                            lineHeight: columnMeta[i]?.wrap ? 1.35 : undefined,
                                            // sticky 仅在 <th> 上,Chrome 56+ 稳定支持
                                            // 不在 <thead> 上加,避免 Chrome 91-100 已知 bug
                                            ...(freezeHeader ? { position: 'sticky', top: 0, zIndex: 11 } : {}),
                                            ...(isColumnFrozen
                                                ? {
                                                    position: 'sticky',
                                                    left: frozenLeft,
                                                    zIndex: freezeHeader ? 12 : 2,
                                                    background: headerBackground,
                                                    boxShadow: `1px 0 0 ${borderColor}`,
                                                }
                                                : {}),
                                        }}>
                                            <button
                                                type="button"
                                                disabled={!isColumnSortable}
                                                onClick={() => {
                                                    if (!isColumnSortable) return;
                                                    setTablePage(1);
                                                    setTableSort((prev) => {
                                                        if (!prev || prev.colIndex !== i) {
                                                            return { colIndex: i, order: 'asc' };
                                                        }
                                                        if (prev.order === 'asc') {
                                                            return { colIndex: i, order: 'desc' };
                                                        }
                                                        return null;
                                                    });
                                                }}
                                                style={{
                                                    border: 'none',
                                                    background: 'transparent',
                                                    color: headerColor,
                                                    fontSize: 'inherit',
                                                    fontWeight: 600,
                                                    cursor: isColumnSortable ? 'pointer' : 'default',
                                                    display: 'inline-flex',
                                                    alignItems: 'center',
                                                    gap: 4,
                                                    padding: 0,
                                                    maxWidth: '100%',
                                                    textAlign: 'inherit',
                                                    whiteSpace: columnMeta[i]?.wrap ? 'normal' : 'nowrap',
                                                }}
                                            >
                                                <span>{title}</span>
                                                {columnMeta[i]?.masked && (
                                                    <span style={{ fontSize: 9, opacity: 0.5, marginLeft: 2 }} title="此列数据已脱敏">*</span>
                                                )}
                                                {columnMeta[i]?.metricNote ? (
                                                    <span
                                                        onClick={(e) => e.stopPropagation()}
                                                        onMouseDown={(e) => e.stopPropagation()}
                                                        style={{ display: 'inline-flex', marginLeft: 2 }}
                                                    >
                                                        <MetricNoteBadge
                                                            note={columnMeta[i].metricNote as MetricNote}
                                                            iconColor={headerColor}
                                                            iconSize={Math.max(9, Math.round(headerFontSize * 0.75))}
                                                        />
                                                    </span>
                                                ) : null}
                                                {activeTableSort?.colIndex === i ? (
                                                    activeTableSort.order === 'asc'
                                                        ? <ArrowUp size={10} strokeWidth={1.8} aria-hidden="true" />
                                                        : <ArrowDown size={10} strokeWidth={1.8} aria-hidden="true" />
                                                ) : null}
                                            </button>
                                            {canResizeTableColumns ? (
                                                <span
                                                    className="screen-table-column-resize-handle"
                                                    role="separator"
                                                    aria-orientation="vertical"
                                                    title="拖拽调整列宽"
                                                    onPointerDown={(event) => event.stopPropagation()}
                                                    onMouseDown={(event) => handleColumnResizeMouseDown(event, i)}
                                                    style={{
                                                        position: 'absolute',
                                                        top: 0,
                                                        right: -3,
                                                        width: 7,
                                                        height: '100%',
                                                        cursor: 'col-resize',
                                                        userSelect: 'none',
                                                        zIndex: 30,
                                                        background: 'transparent',
                                                    }}
                                                />
                                            ) : null}
                                            {canResizeTableRows ? (
                                                <span
                                                    className="screen-table-row-resize-handle"
                                                    data-row-resize-target="header"
                                                    role="separator"
                                                    aria-orientation="horizontal"
                                                    title="拖拽调整表头行高（双击恢复默认）"
                                                    onPointerDown={(event) => event.stopPropagation()}
                                                    onClick={(event) => event.stopPropagation()}
                                                    onMouseDown={(event) => handleRowResizeMouseDown(event, { kind: 'header' })}
                                                    onDoubleClick={(event) => handleRowResizeReset(event, { kind: 'header' })}
                                                    style={{
                                                        position: 'absolute',
                                                        left: 0,
                                                        right: 6,
                                                        bottom: 0,
                                                        height: 6,
                                                        cursor: 'row-resize',
                                                        userSelect: 'none',
                                                        zIndex: 25,
                                                        background: 'transparent',
                                                    }}
                                                />
                                            ) : null}
                                        </th>
                                        );
                                    })}
                                </tr>
                            </thead>
                        )}
                        <tbody>
                            {pageRows.map((rowItem, rowIndex) => {
                                const row = rowItem.cells;
                                const rowKey = String(rowItem.originalIndex);
                                const effectiveRowHeight = rowHeightOverrides[rowKey] ?? configuredBodyRowHeight;
                                const rowPaddingY = resolveTableCellPaddingY(effectiveRowHeight, fontSize);
                                // 整行所有字段拼接 — 作为 tr 的 title,鼠标悬停 0.5s 自动浏览器弹窗显示完整记录
                                const rowFullText = displayHeader
                                    .map((h, i) => `${h}: ${row[i] ?? ''}`)
                                    .join('\n');
                                const rowConditional = resolveTableRowConditionalStyle(
                                    conditionalRules,
                                    row,
                                    columnMeta,
                                );
                                const isRowHighlighted = Boolean(
                                    highlightedValue
                                    && row.some((cell) => String(cell ?? '').trim() === highlightedValue),
                                );
                                const canRunHoverActions = mode === 'preview' && hoverActions.length > 0 && Boolean(executeHoverActions);
                                return (
                                <tr
                                    key={rowIndex}
                                    className="screen-table-row"
                                    data-highlighted={isRowHighlighted ? 'true' : undefined}
                                    style={{
                                        background: isRowHighlighted
                                            ? 'rgba(59, 130, 246, 0.28)'
                                            : (rowIndex % 2 === 0 ? oddRowBackground : evenRowBackground),
                                        boxShadow: isRowHighlighted ? 'inset 3px 0 0 #3b82f6' : undefined,
                                        height: effectiveRowHeight,
                                        cursor: canRunTableActions || canRunTableDefaultDrill ? 'pointer' : 'default',
                                        // CSS 变量 — hover 时由 .screen-table-row:hover > td 规则消费
                                        ['--screen-table-row-hover' as string]: rowHoverBackground,
                                    } as CSSProperties}
                                    title={rowFullText}
                                    onMouseEnter={canRunHoverActions
                                        ? () => executeHoverActions?.(buildTableRowActionParams(displayHeader, row))
                                        : undefined}
                                    onMouseLeave={canRunHoverActions ? () => clearHoverHighlight?.() : undefined}
                                    onClick={() => {
                                        const params = buildTableRowActionParams(displayHeader, row);
                                        if (canRunTableActions) {
                                            executeComponentActions(params);
                                            return;
                                        }
                                        if (canRunTableDefaultDrill) {
                                            const clickedValue = resolvePreferredDrillValue(params);
                                            if (!clickedValue) return;
                                            const accepted = drillState.handleDrill(params);
                                            runtime.trackEvent({
                                                kind: 'drill-down',
                                                key: accepted ? 'drillValue' : 'drillCancelled',
                                                value: clickedValue,
                                                source: `drill:${component.id}:table`,
                                                meta: accepted ? `depth=${drillState.breadcrumbs.length}` : 'missing-mapping-or-duplicate',
                                            });
                                        }
                                    }}
                                >
                                    {displayHeader.map((_, colIndex) => {
                                        const conditional = resolveTableConditionalStyle(
                                            conditionalRules,
                                            colIndex,
                                            row[colIndex],
                                            columnMeta[colIndex],
                                        );
                                        const frozenLeft = frozenColumnOffsets[colIndex];
                                        const isColumnFrozen = typeof frozenLeft === 'number';
                                        const rowBackground = isRowHighlighted
                                            ? 'rgba(59, 130, 246, 0.28)'
                                            : (rowIndex % 2 === 0 ? oddRowBackground : evenRowBackground);
                                        const cellBackground = isRowHighlighted
                                            ? 'rgba(59, 130, 246, 0.28)'
                                            : (conditional.background || rowConditional.background || rowBackground);
                                        // 单元格原生 title — 悬停保留完整部门名称/原始值，单元格内容优先显示简称
                                        const cellText = row[colIndex] == null ? '' : String(row[colIndex]);
                                        const displayCellText = formatOrgShortName(cellText, orgShortNameMap);
                                        return (
                                            <td
                                                key={colIndex}
                                                title={cellText || undefined}
                                                style={{
                                                fontSize: conditional.fontSize || rowConditional.fontSize || fontSize,
                                                fontWeight: conditional.fontWeight || rowConditional.fontWeight,
                                                color: conditional.color || rowConditional.color || bodyColor,
                                                background: cellBackground,
                                                height: effectiveRowHeight,
                                                boxSizing: 'border-box',
                                                borderBottom: '1px solid ' + borderColor,
                                                borderRight: colIndex < displayHeader.length - 1 ? '1px solid ' + borderColor : 'none',
                                                padding: `${rowPaddingY}px 10px`,
                                                verticalAlign: 'middle',
                                                position: isColumnFrozen ? 'sticky' : 'relative',
                                                textAlign: columnMeta[colIndex]?.align || 'left',
                                                whiteSpace: columnMeta[colIndex]?.wrap ? 'normal' : 'nowrap',
                                                overflow: 'hidden',
                                                textOverflow: columnMeta[colIndex]?.wrap ? undefined : 'ellipsis',
                                                overflowWrap: columnMeta[colIndex]?.wrap ? 'anywhere' : undefined,
                                                wordBreak: columnMeta[colIndex]?.wrap ? 'break-word' : undefined,
                                                lineHeight: columnMeta[colIndex]?.wrap ? 1.4 : undefined,
                                                ...(isColumnFrozen
                                                    ? {
                                                        left: frozenLeft,
                                                        zIndex: 1,
                                                        boxShadow: `1px 0 0 ${borderColor}`,
                                                        background: cellBackground,
                                                    }
                                                    : {}),
                                            }}>
                                                {columnMeta[colIndex]?.masked ? (
                                                    <span
                                                        style={{ color: 'rgba(148,163,184,0.6)', fontStyle: 'italic' }}
                                                        title="数据已脱敏"
                                                    >
                                                        {row[colIndex] ?? '***'}
                                                    </span>
                                                ) : (
                                                    displayCellText
                                                )}
                                                {canResizeTableRows ? (
                                                    <span
                                                        className="screen-table-row-resize-handle"
                                                        data-row-resize-target="body"
                                                        data-row-key={rowKey}
                                                        role="separator"
                                                        aria-orientation="horizontal"
                                                        title="拖拽调整行高（按住 Shift 同步所有行，双击恢复默认）"
                                                        onPointerDown={(event) => event.stopPropagation()}
                                                        onClick={(event) => event.stopPropagation()}
                                                        onMouseDown={(event) => handleRowResizeMouseDown(event, { kind: 'body', rowKey })}
                                                        onDoubleClick={(event) => handleRowResizeReset(event, { kind: 'body', rowKey })}
                                                        style={{
                                                            position: 'absolute',
                                                            left: 0,
                                                            right: 0,
                                                            bottom: 0,
                                                            height: 6,
                                                            cursor: 'row-resize',
                                                            userSelect: 'none',
                                                            zIndex: 15,
                                                            background: 'transparent',
                                                        }}
                                                    />
                                                ) : null}
                                            </td>
                                        );
                                    })}
                                </tr>
                                );
                            })}
                            {Array.from({ length: fillerRowCount }, (_, fillerIndex) => {
                                const visualRowIndex = pageRows.length + fillerIndex;
                                const fillerBackground = visualRowIndex % 2 === 0 ? oddRowBackground : evenRowBackground;
                                return (
                                    <tr
                                        key={`placeholder-row-${fillerIndex}`}
                                        aria-hidden="true"
                                        style={{ background: fillerBackground }}
                                    >
                                        {displayHeader.map((_, colIndex) => (
                                            <td key={colIndex} style={{
                                                fontSize,
                                                color: 'transparent',
                                                background: fillerBackground,
                                                borderBottom: '1px solid ' + borderColor,
                                                borderRight: colIndex < displayHeader.length - 1 ? '1px solid ' + borderColor : 'none',
                                                padding: `${placeholderPaddingY}px 10px`,
                                                height: estimatedBodyRowHeight,
                                                boxSizing: 'border-box',
                                                textAlign: columnMeta[colIndex]?.align || 'left',
                                                whiteSpace: columnMeta[colIndex]?.wrap ? 'normal' : 'nowrap',
                                                overflow: 'hidden',
                                                textOverflow: columnMeta[colIndex]?.wrap ? undefined : 'ellipsis',
                                                overflowWrap: columnMeta[colIndex]?.wrap ? 'anywhere' : undefined,
                                                wordBreak: columnMeta[colIndex]?.wrap ? 'break-word' : undefined,
                                                lineHeight: columnMeta[colIndex]?.wrap ? 1.4 : undefined,
                                                ...(typeof frozenColumnOffsets[colIndex] === 'number'
                                                    ? {
                                                        position: 'sticky',
                                                        left: frozenColumnOffsets[colIndex],
                                                        zIndex: 1,
                                                        boxShadow: `1px 0 0 ${borderColor}`,
                                                        background: fillerBackground,
                                                    }
                                                    : {}),
                                            }}>
                                                {'\u00A0'}
                                            </td>
                                        ))}
                                    </tr>
                                );
                            })}
                        </tbody>
                    </table>
                    </div>
                    {enablePagination && totalPages > 1 ? (
                        <div style={{
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'flex-end',
                            gap: 6,
                            paddingTop: 8,
                            color: t.textSecondary,
                            fontSize: 12,
                        }}>
                            <button
                                type="button"
                                disabled={safePage <= 1}
                                onClick={() => setTablePage((p) => Math.max(1, p - 1))}
                                style={{ border: '1px solid rgba(148,163,184,0.35)', background: 'transparent', color: t.textPrimary, borderRadius: 4, padding: '2px 8px', cursor: 'pointer' }}
                            >
                                上一页
                            </button>
                            <span>{safePage}/{totalPages}</span>
                            <button
                                type="button"
                                disabled={safePage >= totalPages}
                                onClick={() => setTablePage((p) => Math.min(totalPages, p + 1))}
                                style={{ border: '1px solid rgba(148,163,184,0.35)', background: 'transparent', color: t.textPrimary, borderRadius: 4, padding: '2px 8px', cursor: 'pointer' }}
                            >
                                下一页
                            </button>
                        </div>
                    ) : null}
                </div>
            );
        }
        default:
            return null;
    }
}
