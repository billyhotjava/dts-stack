import { type GanttFieldKey, readGanttFieldOverrides, resolveGanttColumns } from '../../project-cockpit/utils/ganttFields';
import type { CardData, ComponentType } from '../types';

type TableColumnBinding = {
    key?: unknown;
    source?: unknown;
    field?: unknown;
    dataKey?: unknown;
    name?: unknown;
};

function asTrimmedString(value: unknown): string | undefined {
    if (typeof value !== 'string') return undefined;
    const text = value.trim();
    return text.length > 0 ? text : undefined;
}

function resolveTableColumnBindingKey(col: TableColumnBinding | undefined): string | undefined {
    if (!col) return undefined;
    return asTrimmedString(col.key)
        ?? asTrimmedString(col.source)
        ?? asTrimmedString(col.field)
        ?? asTrimmedString(col.dataKey)
        ?? asTrimmedString(col.name);
}

function parseColumnIndex(value: string | undefined, columnCount: number): number | undefined {
    if (!value) return undefined;
    const n = Number(value);
    if (!Number.isInteger(n) || n < 0 || n >= columnCount) return undefined;
    return n;
}

function resolveTableFieldIndex(field: string, cols: CardData['cols']): number {
    const direct = cols.findIndex((c) => c.name === field);
    if (direct >= 0) return direct;
    return parseColumnIndex(field, cols.length) ?? -1;
}

function shouldUseIndexBackedTableColumns(
    cols: CardData['cols'],
    config?: Record<string, unknown>,
): boolean {
    const sourceNames = new Set(cols.map((col) => col.name));
    const columns = config?.columns as TableColumnBinding[] | undefined;
    if (Array.isArray(columns) && columns.some((col) => {
        const key = resolveTableColumnBindingKey(col);
        return parseColumnIndex(key, cols.length) != null && !sourceNames.has(key ?? '');
    })) {
        return true;
    }

    const fields = config?.fields as string[] | undefined;
    return Array.isArray(fields) && fields.some((field) =>
        parseColumnIndex(field, cols.length) != null && !sourceNames.has(field),
    );
}

function toTableSourceColumn(
    col: CardData['cols'][number],
    index: number,
    useIndexBackedColumns: boolean,
): { name: string; displayName: string; baseType: string } {
    return {
        name: useIndexBackedColumns ? String(index) : col.name,
        displayName: col.display_name || col.name,
        baseType: col.base_type,
    };
}

/**
 * Map Card query result {rows, cols} to component config fields.
 * Only returns DATA fields (xAxisData, series, data, value, header).
 * Never overrides display fields (title, prefix, suffix, color, etc.).
 */
export function mapCardDataToConfig(
    type: ComponentType,
    cardData: CardData,
    config?: Record<string, unknown>,
): Record<string, unknown> {
    const { rows, cols } = cardData;
    if (!rows?.length || !cols?.length) return {};

    switch (type) {
        case 'number-card':
        case 'gauge-chart':
        case 'water-level':
        case 'percent-pond': {
            const valueSourceMode = String(config?.valueSourceMode ?? 'data').trim().toLowerCase();
            if (valueSourceMode === 'manual') {
                return {};
            }
            if (type === 'gauge-chart' && String(config?.gaugeVariant ?? '').trim().toLowerCase() === 'ring' && rows.length >= 2 && cols.length >= 2) {
                const rings = rows.map((row) => ({
                    name: String(row[0] ?? ''),
                    value: toNumber(row[1]),
                }));
                return { rings, value: rings[0]?.value ?? 0 };
            }
            const vf = config?.valueField as string | undefined;
            if (vf) {
                const colIdx = cols.findIndex((c) => c.name === vf);
                if (colIdx >= 0) {
                    const lastRow = rows[rows.length - 1];
                    return { value: toNumber(lastRow?.[colIdx]) };
                }
            }
            const firstCell = rows[0]?.[0];
            const secondCell = cols.length >= 2 ? rows[0]?.[1] : undefined;
            if (
                secondCell !== undefined
                && !Number.isFinite(Number(firstCell))
                && Number.isFinite(Number(secondCell))
            ) {
                return { value: toNumber(secondCell) };
            }
            return { value: toNumber(firstCell) };
        }

        case 'line-chart':
        case 'bar-chart':
            return mapAxisChart(rows, cols, config);

        case 'pie-chart': {
            const nameF = config?.nameField as string | undefined;
            const valF = config?.valueField as string | undefined;
            const nameIdx = nameF ? cols.findIndex((c) => c.name === nameF) : 0;
            const valIdx = valF ? cols.findIndex((c) => c.name === valF) : 1;
            return {
                data: rows.map((row) => ({
                    name: String(row[nameIdx >= 0 ? nameIdx : 0] ?? ''),
                    value: toNumber(row[valIdx >= 0 ? valIdx : 1]),
                })),
            };
        }

        case 'map-chart': {
            const existingRegions = Array.isArray(config?.regions)
                ? (config.regions as Array<Record<string, unknown>>)
                : [];
            const existingByName = new Map(existingRegions.map((r) => [String(r.name ?? ''), r] as const));
            return {
                regions: rows.map((row) => {
                    const name = String(row[0] ?? '');
                    const prev = existingByName.get(name);
                    return {
                        ...(prev || {}),
                        name,
                        value: toNumber(row[1]),
                        ...(cols.length >= 3 && row[2] != null && String(row[2]).trim() !== ''
                            ? { summary: String(row[2]) }
                            : {}),
                    };
                }),
            };
        }

        case 'scroll-board':
        case 'table': {
            const headerSourceMode = String(config?.headerSourceMode ?? 'data').trim().toLowerCase();
            const fields = config?.fields as string[] | undefined;
            const useIndexBackedColumns = shouldUseIndexBackedTableColumns(cols, config);
            if (fields?.length) {
                const indices = fields.map((f) => resolveTableFieldIndex(f, cols)).filter((i) => i >= 0);
                if (indices.length) {
                    const result: Record<string, unknown> = {
                        data: rows.map((row) => indices.map((i) => String(row[i] ?? ''))),
                        _sourceColumns: indices.map((i) => toTableSourceColumn(cols[i], i, useIndexBackedColumns)),
                    };
                    if (headerSourceMode !== 'manual') {
                        result.header = indices.map((i) => cols[i].display_name || cols[i].name);
                    }
                    return result;
                }
            }
            const result: Record<string, unknown> = {
                data: rows.map((row) => row.map((cell) => String(cell ?? ''))),
                _sourceColumns: cols.map((col, index) => toTableSourceColumn(col, index, useIndexBackedColumns)),
            };
            if (headerSourceMode !== 'manual') {
                result.header = cols.map((c) => c.display_name || c.name);
            }
            return result;
        }

        case 'scroll-ranking':
            return {
                data: rows.map((row) => ({
                    name: String(row[0] ?? ''),
                    value: toNumber(row[1]),
                })),
            };

        case 'gantt-chart': {
            // Sprint108 F3-T01: column names come from ganttFields.ts; config.ganttFields can rename them.
            const columns = resolveGanttColumns(cols.map((c) => c.name), 'tasks', readGanttFieldOverrides(config));
            const at = (field: GanttFieldKey) => columns.index[field] ?? -1;
            const levelIdx = at('level');
            const idIdx = at('id');
            const nameIdx = at('name');
            const typeIdx = at('stage');
            const planStartIdx = at('planStart');
            const planEndIdx = at('planEnd');
            const actualStartIdx = at('actualStart');
            const planIdx = at('planDate');
            const baselineStartIdx = at('baselineStart');
            const baselineEndIdx = at('baselineEnd');
            const actualIdx = at('actualDate');
            const completedIdx = at('completed');
            const overdueIdx = at('overdueCompleted');
            const incompleteIdx = at('incomplete');
            const delayIdx = at('delayDays');
            const riskIdx = at('risk');
            const ownerIdx = at('owner');
            const deptIdx = at('unit');
            const majorProjectIdIdx = at('majorProjectId');
            const majorProjectIdx = at('majorProjectName');
            const subprojectIdIdx = at('subprojectId');
            const subprojectIdx = at('subprojectName');
            const statusIdx = at('statusLabel');
            // When a 'level' column exists (hierarchical SQL), only keep leaf 'node' rows
            // to avoid rendering summary rows (project/subsystem) as gantt bars.
            const effectiveRows = levelIdx >= 0
                ? rows.filter((row) => String(row[levelIdx]) === 'node')
                : rows;
            return {
                tasks: effectiveRows.map((row) => ({
                    id: idIdx >= 0 ? String(row[idIdx] ?? '') : '',
                    name: String(row[nameIdx] ?? ''),
                    type: String(row[typeIdx] ?? ''),
                    planDate: planIdx >= 0
                        ? String(row[planIdx] ?? '')
                        : (planEndIdx >= 0 ? String(row[planEndIdx] ?? '') : ''),
                    ...(planStartIdx >= 0 ? { planStartDate: String(row[planStartIdx] ?? '') } : {}),
                    ...(planEndIdx >= 0 ? { planEndDate: String(row[planEndIdx] ?? '') } : {}),
                    ...(actualStartIdx >= 0 ? { actualStartDate: String(row[actualStartIdx] ?? '') } : {}),
                    baselineStartDate: baselineStartIdx >= 0 ? String(row[baselineStartIdx] ?? '') : '',
                    baselineEndDate: baselineEndIdx >= 0 ? String(row[baselineEndIdx] ?? '') : '',
                    actualDate: String(row[actualIdx] ?? ''),
                    isCompleted: completedIdx >= 0 ? Boolean(row[completedIdx]) : false,
                    isOverdue: overdueIdx >= 0 ? Boolean(row[overdueIdx]) : toNumber(row[delayIdx]) > 0,
                    isIncomplete: incompleteIdx >= 0 ? Boolean(row[incompleteIdx]) : false,
                    delayDays: toNumber(row[delayIdx]),
                    riskLevel: String(row[riskIdx] ?? ''),
                    owner: String(row[ownerIdx] ?? ''),
                    dept: deptIdx >= 0 ? String(row[deptIdx] ?? '') : '',
                    majorProjectId: majorProjectIdIdx >= 0 ? String(row[majorProjectIdIdx] ?? '') : '',
                    majorProjectName: String(row[majorProjectIdx] ?? ''),
                    subprojectId: subprojectIdIdx >= 0 ? String(row[subprojectIdIdx] ?? '') : '',
                    subprojectName: String(row[subprojectIdx] ?? ''),
                    status: String(row[statusIdx] ?? ''),
                })),
            };
        }

        case 'funnel-chart': {
            const nameF = config?.nameField as string | undefined;
            const valF = config?.valueField as string | undefined;
            const nameIdx = nameF ? cols.findIndex((c) => c.name === nameF) : 0;
            const valIdx = valF ? cols.findIndex((c) => c.name === valF) : 1;
            return {
                data: rows.map((row) => ({
                    name: String(row[nameIdx >= 0 ? nameIdx : 0] ?? ''),
                    value: toNumber(row[valIdx >= 0 ? valIdx : 1]),
                })),
            };
        }

        case 'combo-chart':
            return mapAxisChart(rows, cols, config, true);

        case 'scatter-chart': {
            const xF = config?.xField as string | undefined;
            const yF = config?.yField as string | undefined;
            const sizeF = config?.sizeField as string | undefined;
            const catF = config?.categoryField as string | undefined;
            const xIdx = xF ? cols.findIndex((c) => c.name === xF) : 0;
            const yIdx = yF ? cols.findIndex((c) => c.name === yF) : 1;
            const sizeIdx = sizeF ? cols.findIndex((c) => c.name === sizeF) : -1;
            const catIdx = catF ? cols.findIndex((c) => c.name === catF) : -1;

            if (catIdx >= 0) {
                const groups = new Map<string, number[][]>();
                for (const row of rows) {
                    const cat = String(row[catIdx] ?? '');
                    const point = [toNumber(row[xIdx >= 0 ? xIdx : 0]), toNumber(row[yIdx >= 0 ? yIdx : 1])];
                    if (sizeIdx >= 0) point.push(toNumber(row[sizeIdx]));
                    if (!groups.has(cat)) groups.set(cat, []);
                    groups.get(cat)!.push(point);
                }
                return {
                    series: Array.from(groups.entries()).map(([name, data]) => ({ name, data })),
                };
            }
            return {
                data: rows.map((row) => {
                    const point = [toNumber(row[xIdx >= 0 ? xIdx : 0]), toNumber(row[yIdx >= 0 ? yIdx : 1])];
                    if (sizeIdx >= 0) point.push(toNumber(row[sizeIdx]));
                    return point;
                }),
            };
        }

        case 'radar-chart': {
            const maxIdx = cols.findIndex((c) => c.name.toLowerCase() === 'max');
            const measureIndices = cols
                .map((_, idx) => idx)
                .filter((idx) => idx !== 0 && idx !== maxIdx);
            if (measureIndices.length === 0) return {};
            const indicator = rows.map((row) => ({
                name: String(row[0] ?? ''),
                ...(maxIdx >= 0 ? { max: toNumber(row[maxIdx]) || 100 } : {}),
            }));
            const series = measureIndices.map((mIdx) => ({
                name: cols[mIdx].display_name || cols[mIdx].name,
                data: rows.map((row) => toNumber(row[mIdx])),
            }));
            return { indicator, series };
        }

        case 'sankey-chart':
        case 'graph-chart':
        case 'chord-chart':
        case 'heatmap-chart': {
            const fallbackValue = type === 'heatmap-chart' ? 0 : 1;
            return {
                rows: rows.map((row) => [
                    String(row[0] ?? ''),
                    String(row[1] ?? ''),
                    row[2] != null && String(row[2]).trim() !== '' ? toNumber(row[2]) : fallbackValue,
                ]),
            };
        }

        case 'matrix-chart': {
            const xCategories = cols.slice(1).map((c) => c.display_name || c.name);
            const yCategories = rows.map((row, idx) => String(row[0] ?? `行${idx + 1}`));
            const matrixRows = rows.map((row) => row.slice(1).map((cell) => String(cell ?? '')));
            return {
                xCategories,
                yCategories,
                matrixRows,
                cornerLabel: cols[0]?.display_name || cols[0]?.name || '',
            };
        }

        case 'bullet-chart': {
            const items = rows.map((row, idx) => {
                const name = String(row[0] ?? `指标${idx + 1}`);
                const rawActual = String(row[1] ?? '').trim();
                const frac = /^\s*(-?\d+(?:\.\d+)?)\s*[/／]\s*(\d+(?:\.\d+)?)\s*$/.exec(rawActual);
                if (frac) {
                    const actual = Number(frac[1]);
                    const max = Number(frac[2]) || 100;
                    const target = cols.length >= 3 && row[2] != null && String(row[2]).trim() !== '' ? toNumber(row[2]) : max;
                    const displayLabel = cols.length >= 4 && row[3] != null && String(row[3]).trim() !== ''
                        ? String(row[3])
                        : `${rawActual} (${((actual / max) * 100).toFixed(1)}%)`;
                    return { name, actual, target, max, displayLabel };
                }
                const actual = toNumber(row[1]);
                const target = cols.length >= 3 && row[2] != null && String(row[2]).trim() !== '' ? toNumber(row[2]) : 100;
                const max = cols.length >= 4 && row[3] != null && String(row[3]).trim() !== ''
                    ? Math.max(actual, target, toNumber(row[3]))
                    : Math.max(actual, target, 100);
                const displayLabel = cols.length >= 5 && row[4] != null && String(row[4]).trim() !== ''
                    ? String(row[4])
                    : undefined;
                return { name, actual, target, max, ...(displayLabel ? { displayLabel } : {}) };
            });
            return { items };
        }

        case 'range-bar-chart': {
            const items = rows.map((row, idx) => {
                const name = String(row[0] ?? `任务${idx + 1}`);
                const start = toNumber(row[1]);
                const end = Math.max(start, toNumber(row[2]));
                const milestone = cols.length >= 4 && row[3] != null && String(row[3]).trim() !== ''
                    ? toNumber(row[3])
                    : end;
                const group = cols.length >= 5 && row[4] != null && String(row[4]).trim() !== ''
                    ? String(row[4])
                    : undefined;
                const label = cols.length >= 6 && row[5] != null && String(row[5]).trim() !== ''
                    ? String(row[5])
                    : undefined;
                return {
                    name,
                    start,
                    end,
                    milestone,
                    ...(group ? { group } : {}),
                    ...(label ? { label } : {}),
                };
            });
            return { items };
        }

        case 'treemap-chart':
        case 'sunburst-chart':
        case 'tree-chart': {
            const treeNodes = buildHierarchyTree(rows, cols.length);
            if (type === 'tree-chart') {
                if (treeNodes.length === 1) {
                    return { data: treeNodes[0] };
                }
                const rootName = asTrimmedString(config?.rootName) ?? asTrimmedString(config?.title) ?? '根节点';
                return { data: { name: rootName, children: treeNodes } };
            }
            return { data: treeNodes };
        }

        case 'polar-bar-chart':
        case 'polar-line-chart': {
            const axisMapped = mapAxisChart(rows, cols, config);
            return {
                categories: axisMapped.xAxisData,
                xAxisData: axisMapped.xAxisData,
                series: axisMapped.series,
            };
        }

        case 'liquidFill-chart': {
            const valField = config?.valueField as string | undefined;
            const valIdx = valField
                ? cols.findIndex((c) => c.name === valField)
                : (cols.length > 1 ? 1 : 0);
            const raw = toNumber(rows[0]?.[valIdx >= 0 ? valIdx : 0]);
            return { value: raw > 1 ? raw / 100 : raw };
        }

        default:
            return {};
    }
}

type HierarchyNode = {
    name: string;
    value?: number;
    children?: HierarchyNode[];
};

function buildHierarchyTree(rows: unknown[][], colCount: number): HierarchyNode[] {
    if (colCount <= 2) {
        return rows
            .map((row) => ({
                name: String(row[0] ?? '').trim(),
                ...(colCount === 2 && row[1] != null && String(row[1]).trim() !== ''
                    ? { value: toNumber(row[1]) }
                    : {}),
            }))
            .filter((node) => node.name.length > 0);
    }
    const pathCols = colCount - 1;
    const valueCol = colCount - 1;
    const roots: HierarchyNode[] = [];
    for (const row of rows) {
        const segments: string[] = [];
        for (let i = 0; i < pathCols; i++) {
            const seg = String(row[i] ?? '').trim();
            if (seg) segments.push(seg);
        }
        if (segments.length === 0) continue;
        const leafValRaw = row[valueCol];
        const hasVal = leafValRaw != null && String(leafValRaw).trim() !== '';
        const leafVal = hasVal ? toNumber(leafValRaw) : undefined;
        let level = roots;
        for (let depth = 0; depth < segments.length; depth++) {
            const name = segments[depth];
            const isLeaf = depth === segments.length - 1;
            let node = level.find((n) => n.name === name);
            if (!node) {
                node = { name };
                level.push(node);
            }
            if (isLeaf) {
                if (leafVal !== undefined) {
                    node.value = (node.value ?? 0) + leafVal;
                }
            } else {
                if (!node.children) node.children = [];
                level = node.children;
            }
        }
    }
    return roots;
}

/** Map axis chart data respecting config.xAxisField and config.series[].field */
function mapAxisChart(
    rows: unknown[][],
    cols: CardData['cols'],
    config?: Record<string, unknown>,
    isComboChart = false,
): Record<string, unknown> {
    const xField = config?.xAxisField as string | undefined;
    const cfgSeries = config?.series as Array<{ field?: string; name?: string; type?: 'bar' | 'line'; yAxisIndex?: number; stack?: string }> | undefined;

    // Resolve x-axis column index
    // A single-column result (e.g. `select 1` / `select count(*)`) has no category column: draw that column
    // as the only series over row ordinals instead of returning an empty series list.
    if (cols.length === 1) {
        const onlyCol = cols[0];
        return {
            xAxisData: rows.map((_, index) => String(index + 1)),
            series: [{ name: onlyCol.display_name || onlyCol.name, data: rows.map((row) => toNumber(row[0])) }],
        };
    }

    const xIdx = xField ? cols.findIndex((c) => c.name === xField) : 0;
    const effectiveXIdx = xIdx >= 0 ? xIdx : 0;
    const xAxisData = rows.map((row) => String(row[effectiveXIdx] ?? ''));

    // If config defines explicit series with field names that exist in the current result, use them.
    // Field names left over from a previous data source must not produce all-zero series.
    if (cfgSeries?.length && cfgSeries.some((s) => s.field && cols.some((c) => c.name === s.field))) {
        const series = cfgSeries
            .filter((s) => s.field)
            .map((s) => {
                const colIdx = cols.findIndex((c) => c.name === s.field);
                return {
                    name: s.name || s.field!,
                    ...(isComboChart ? {
                        type: s.type ?? 'bar',
                        yAxisIndex: s.yAxisIndex ?? 0,
                        ...(s.stack ? { stack: s.stack } : {}),
                    } : {}),
                    data: rows.map((row) => isComboChart && row[colIdx] == null ? null : toNumber(row[colIdx])),
                };
            });
        return { xAxisData, series };
    }

    // Fallback: all non-x columns become series
    const series = cols
        .map((col, idx) => ({ col, idx }))
        .filter(({ idx }) => idx !== effectiveXIdx)
        .map(({ col, idx }) => ({
            name: col.display_name || col.name,
            data: rows.map((row) => toNumber(row[idx])),
        }));
    return { xAxisData, series };
}

function toNumber(val: unknown): number {
    if (typeof val === 'number') return val;
    const n = Number(val);
    return Number.isFinite(n) ? n : 0;
}
