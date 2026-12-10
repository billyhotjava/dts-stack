import { useState } from 'react';
import { Modal } from 'antd';
import { Plus, X } from 'lucide-react';
import type { ScreenComponent } from '../../types';
import { readComponentPluginMeta } from '../../plugins/runtime';
import { ANNUAL_GANTT_LABELS, readAnnualGanttSettings, resolveAnnualGanttFields } from '../../renderers/echarts/annualGanttSettings';
import { resolveBoundTableData } from '../../renderers/shared/tableUtils';
import { StaticDataReviewPanel, type StaticDataPreviewStyle } from './StaticDataReviewPanel';

const ANNUAL_GANTT_SAMPLE_ROWS = [
    ['系统建设', '流程验收', '3', '6'],
    ['系统建设', '报表投用', '10', ''],
];
const CROSS_YEAR_GANTT_SAMPLE_ROWS = [
    ['系统建设', '流程验收', '2026-11', '2027-02'],
    ['系统建设', '报表投用', '2027-01', ''],
];

// Default templates per component type
const STATIC_DATA_TEMPLATES: Record<string, { headers: string[]; rows: string[][] }> = {
    'bar-chart': { headers: ['月份', '销量', '成本'], rows: [['一月', '120', '80'], ['二月', '200', '150'], ['三月', '150', '100']] },
    'line-chart': { headers: ['月份', '指标A', '指标B'], rows: [['一月', '42', '30'], ['二月', '55', '48'], ['三月', '62', '51']] },
    'pie-chart': { headers: ['名称', '数值'], rows: [['类别A', '35'], ['类别B', '25'], ['类别C', '20'], ['类别D', '15']] },
    'table': { headers: ['编号', '名称', '状态'], rows: [['001', '项目A', '进行中'], ['002', '项目B', '已完成']] },
    'scroll-board': { headers: ['项目', '进度', '负责人'], rows: [['项目A', '80%', '张三'], ['项目B', '60%', '李四']] },
    'number-card': { headers: ['label', 'value'], rows: [['总数', '128']] },
    'gauge-chart': { headers: ['label', 'value'], rows: [['完成率', '78']] },
    'radar-chart': { headers: ['维度', '系列A', '系列B'], rows: [['进度', '80', '70'], ['质量', '90', '60'], ['成本', '70', '85']] },
    'funnel-chart': { headers: ['阶段', '数量'], rows: [['线索', '100'], ['商机', '60'], ['成交', '30']] },
    'scatter-chart': { headers: ['X', 'Y'], rows: [['10', '20'], ['30', '50'], ['50', '40'], ['70', '80']] },
    'gantt-chart': {
        headers: ['major_project_name', 'subproject_name', 'node_task', 'node_type', 'plan_start_date', 'plan_end_date', 'actual_start_date', 'actual_date', 'owner'],
        rows: [
            ['核心系统建设', '主数据治理', '主数据同源治理验收', '里程碑节点', '2026-01-10', '2026-03-20', '2026-01-10', '2026-03-15', '应用建设组'],
            ['核心系统建设', '流程贯通', '采购与库存流程上线验收', '里程碑节点', '2026-03-01', '2026-06-20', '2026-03-01', '2026-06-18', '应用建设组'],
        ],
    },
    'sankey-chart': { headers: ['来源节点', '目标节点', '流向数值'], rows: [['PLM二期', 'ERP三期', '6'], ['ERP三期', 'BI平台', '10']] },
    'graph-chart': { headers: ['源节点', '目标节点', '权重'], rows: [['PLM二期', 'ERP三期', '6'], ['ERP三期', 'BI平台', '10']] },
    'heatmap-chart': { headers: ['横轴分类', '纵轴分类', '数值'], rows: [['Q1', 'ERP三期', '2'], ['Q2', 'ERP三期', '3']] },
    'treemap-chart': { headers: ['一级分类', '二级分类', '数值'], rows: [['系统建设', 'ERP三期', '13'], ['系统建设', 'PLM二期', '11']] },
    'sunburst-chart': { headers: ['一级分类', '二级分类', '数值'], rows: [['系统建设', 'ERP三期', '13'], ['系统建设', 'PLM二期', '11']] },
    'tree-chart': { headers: ['父节点', '子节点', '数值'], rows: [['专网重大项目', '子课题一', '4'], ['专网重大项目', '子课题二', '5']] },
    'polar-bar-chart': { headers: ['分类', '系列A'], rows: [['Q1', '41'], ['Q2', '46'], ['Q3', '48'], ['Q4', '47']] },
    'polar-line-chart': { headers: ['分类', '系列A'], rows: [['Q1', '41'], ['Q2', '46'], ['Q3', '48'], ['Q4', '47']] },
    'combo-chart': { headers: ['月份', '柱系列', '线系列'], rows: [['1月', '42', '66'], ['2月', '38', '61'], ['3月', '48', '80']] },
    'water-level': { headers: ['指标名称', 'value'], rows: [['核心可用率', '99.95']] },
    'percent-pond': { headers: ['指标名称', 'value'], rows: [['完成率', '100']] },
    'matrix-chart': {
        headers: ['对象类型', '1月', '2月', '3月', '合计'],
        rows: [
            ['机房设施', '3', '4', '4', '11'],
            ['服务器与存储', '3', '5', '4', '12'],
            ['网络与安全设备', '4', '4', '5', '13'],
        ],
    },
    'bullet-chart': {
        headers: ['指标名称', '实际值', '目标值', '上限', '展示标签'],
        rows: [
            ['B网设备审计', '13', '14', '14', '13/14 (92.9%)'],
            ['N网设备审计', '24', '25', '25', '24/25 (96.0%)'],
            ['A网设备审计', '9', '10', '10', '9/10 (90.0%)'],
        ],
    },
    'range-bar-chart': {
        headers: ['里程碑', '开始月', '结束月', '确认月', '所属系统'],
        rows: [
            ['ERP · 主数据治理', '1', '4', '4', 'ERP 三期'],
            ['PLM · 图文档受控', '2', '6', '6', 'PLM 二期'],
            ['BI · 指标口径确认', '3', '6', '6', 'BI 平台'],
        ],
    },
    'chord-chart': {
        headers: ['源节点', '目标节点', '流向权重'],
        rows: [
            ['B网', '核心机房', '18'],
            ['N网', '核心机房', '32'],
            ['A网', '核心机房', '14'],
        ],
    },
    'map-chart': {
        headers: ['区域名称', '数值', '说明'],
        rows: [
            ['B网', '52', '涉密网核心保障区'],
            ['N网', '89', '集团内网业务核心区'],
            ['A网', '42', '互联网边界接入区'],
        ],
    },
};

const STATIC_DATA_HINTS: Record<string, string> = {
    'bar-chart': '第1列=X轴标签，其余列=数值系列',
    'line-chart': '第1列=X轴标签，其余列=数值系列',
    'combo-chart': '第1列=X轴标签，其余列=柱/线系列数值',
    'pie-chart': '第1列=名称，第2列=数值',
    'funnel-chart': '第1列=阶段名称，第2列=数值',
    'table': '所有列直接展示为表格',
    'number-card': '第1列=标签，第2列=数值',
    'gauge-chart': '第1列=标签，第2列=数值(0-100)',
    'water-level': '第1列=标签，第2列=百分比数值(0-100)',
    'percent-pond': '第1列=标签，第2列=百分比数值(0-100)',
    'radar-chart': '第1列=维度名，其余列=各系列数值(可选max列)',
    'scatter-chart': '第1列=X值，第2列=Y值',
    'gantt-chart': '按列编辑项目分组、节点名称、计划/实际起止日期与责任组',
    'sankey-chart': '第1列=来源节点，第2列=目标节点，第3列=流向数值',
    'graph-chart': '第1列=源节点，第2列=目标节点，第3列=边权重',
    'heatmap-chart': '第1列=X轴分类，第2列=Y轴分类，第3列=数值',
    'treemap-chart': '前N-1列=多级层级路径，最后1列=数值',
    'sunburst-chart': '前N-1列=多级层级路径，最后1列=数值',
    'tree-chart': '前N-1列=多级树节点路径，最后1列=数值',
    'polar-bar-chart': '第1列=极坐标分类，其余列=数值系列',
    'polar-line-chart': '第1列=极坐标分类，其余列=数值系列',
    'matrix-chart': '第1列=行分类，其余列=列分类数值或“已审/应审”分数（支持合计列）',
    'bullet-chart': '第1列=指标名，第2列=实际值(或a/b分数)，第3列=目标值，第4列=上限，第5列=标签',
    'range-bar-chart': '第1列=任务名，第2列=开始，第3列=结束，第4列=确认节点，第5列=分组',
    'chord-chart': '第1列=源节点，第2列=目标节点，第3列=交互权重',
    'map-chart': '第1列=区域名，第2列=数值，第3列=悬停摘要说明',
};

function inferHeadersFromComponentConfig(componentType: string, config: Record<string, unknown>): string[] | null {
    const fm = config._fieldMapping as { dimension?: string; measures?: string[] } | undefined;
    if (fm && (fm.dimension || (Array.isArray(fm.measures) && fm.measures.length > 0))) {
        const cols = [
            ...(fm.dimension ? [String(fm.dimension)] : ['维度']),
            ...(Array.isArray(fm.measures) ? fm.measures.map(String) : []),
            ...(componentType === 'radar-chart' ? ['max'] : []),
        ];
        if (cols.length >= 2) return cols;
    }
    if (componentType === 'bar-chart' || componentType === 'line-chart' || componentType === 'combo-chart'
        || componentType === 'polar-bar-chart' || componentType === 'polar-line-chart') {
        const xField = typeof config.xAxisField === 'string' && config.xAxisField.trim() ? config.xAxisField.trim() : undefined;
        const series = Array.isArray(config.series) ? (config.series as Array<{ field?: string; name?: string }>) : [];
        const seriesFields = series.map((s) => (s.field || s.name || '').trim()).filter(Boolean);
        if (xField && seriesFields.length > 0) {
            return [xField, ...seriesFields];
        }
    }
    if (componentType === 'gantt-chart' && config.ganttFields && typeof config.ganttFields === 'object') {
        const gf = config.ganttFields as Record<string, unknown>;
        const seen = new Set<string>();
        const orderedKeys = ['majorProjectName', 'subprojectName', 'name', 'stage', 'planStart', 'planEnd', 'planDate', 'actualStart', 'actualDate', 'owner', 'delayDays'];
        for (const k of orderedKeys) {
            const v = typeof gf[k] === 'string' ? gf[k].trim() : '';
            if (v) seen.add(v);
        }
        if (seen.size >= 3) return Array.from(seen);
    }
    if ((componentType === 'number-card' || componentType === 'gauge-chart' || componentType === 'water-level')
        && typeof config.valueField === 'string' && config.valueField.trim()) {
        return ['指标名称', config.valueField.trim()];
    }
    return null;
}

export function StaticDataEditor({ component, updateComponent, previewStyle }: {
    component: ScreenComponent;
    updateComponent: (id: string, updates: Partial<ScreenComponent>) => void;
    previewStyle?: StaticDataPreviewStyle;
}) {
    const config = component.config;
    const componentType = component.type;
    const pluginMeta = readComponentPluginMeta(config);
    const isFinanceSummaryTable = pluginMeta?.pluginId === 'finance-kit' && pluginMeta?.componentId === 'summary-table';
    const isNativeTable = !pluginMeta
        && (componentType === 'table' || componentType === 'scroll-board')
        && String(config.renderMode ?? '').trim().toLowerCase() !== 'delay-reason-matrix';
    const isAnnualGantt = componentType === 'gantt-chart' && config.renderMode === 'annual-month';
    const annualGantt = isAnnualGantt ? readAnnualGanttSettings(config.annualGantt) : undefined;
    const annualFields = annualGantt ? resolveAnnualGanttFields(annualGantt.fields) : undefined;
    const crossYear = annualGantt?.periodMode === 'year-month';
    const initialJsonMode = config.staticEditMode === 'json';
    const [mode, setMode] = useState<'table' | 'json'>(initialJsonMode ? 'json' : 'table');

    const defaultTemplate = annualFields
        ? { headers: Object.values(annualFields), rows: crossYear ? CROSS_YEAR_GANTT_SAMPLE_ROWS : ANNUAL_GANTT_SAMPLE_ROWS }
        : STATIC_DATA_TEMPLATES[componentType] || { headers: ['列1', '列2', '列3'], rows: [['', '', ''], ['', '', '']] };
    const monthHint = crossYear ? '按 YYYY-MM 填写，如 2026-11。' : '填 1–12，可带“月”字。';
    const dataHint = annualFields
        ? `按${annualFields.project}分组，${annualFields.start}和${annualFields.acceptance}${monthHint}${annualFields.acceptance}留空表示${annualGantt?.labels?.ongoing ?? ANNUAL_GANTT_LABELS.ongoing}。`
        : STATIC_DATA_HINTS[componentType];
    const cellText = (cell: unknown) => String(isAnnualGantt ? cell ?? '' : cell);

    // Parse existing data into header + rows
    const [headers, setHeaders] = useState<string[]>(() => {
        const h = config.header as string[] | undefined;
        if (Array.isArray(h) && h.length > 0) return h.map(String);
        if (isFinanceSummaryTable) {
            const financeHeaders = config.headers as string[] | undefined;
            if (Array.isArray(financeHeaders) && financeHeaders.length > 0) return financeHeaders.map(String);
        }
        if (isNativeTable && Array.isArray(config.columns) && config.columns.length > 0) {
            const { columnMeta } = resolveBoundTableData({ columns: config.columns });
            // Named bindings use the source field as a key. The display alias stays in the column style.
            return columnMeta.map((column) => /^\d+$/.test(column.key) ? column.title : column.key);
        }
        const inferred = isAnnualGantt ? null : inferHeadersFromComponentConfig(componentType, config);
        if (inferred) return inferred;
        return defaultTemplate.headers;
    });
    const [rows, setRows] = useState<string[][]>(() => {
        const d = config.data as string[][] | undefined;
        if (isNativeTable) {
            if (!Array.isArray(d) || d.length === 0) return [headers.map(() => '')];
            return d.map((row) => {
                const cells = Array.isArray(row) ? row : [];
                return Array.from({ length: Math.max(headers.length, cells.length) }, (_, index) =>
                    String(cells[index] ?? ''),
                );
            });
        }
        if (Array.isArray(d) && d.length > 0 && Array.isArray(d[0])) {
            return d.map((r) => Array.isArray(r) ? r.map(cellText) : []);
        }
        const rawRows = config.rows as unknown[] | undefined;
        if (Array.isArray(rawRows) && rawRows.length > 0 && Array.isArray(rawRows[0])) {
            return (rawRows as unknown[][]).map((r) => r.map((cell) => String(cell ?? '')));
        }
        if (isFinanceSummaryTable) {
            const financeRows = config.rows as Array<Record<string, unknown>> | undefined;
            if (Array.isArray(financeRows) && financeRows.length > 0) {
                return financeRows.map((row) => Object.values(row).map((cell) => String(cell ?? '')));
            }
        }
        if (headers.length !== defaultTemplate.headers.length) {
            return [headers.map(() => '')];
        }
        return defaultTemplate.rows;
    });
    const [jsonText, setJsonText] = useState(() =>
        initialJsonMode ? JSON.stringify([headers, ...rows], null, 2) : '',
    );
    const [jsonError, setJsonError] = useState<string | null>(null);
    const [expandedOpen, setExpandedOpen] = useState(false);

    // Sync to component config
    const applyTableData = (nextHeaders: string[], nextRows: string[][]) => {
        updateComponent(component.id, {
            config: {
                ...config,
                header: nextHeaders,
                data: nextRows,
                ...(isNativeTable ? { _sourceColumns: undefined } : {}),
                ...(isFinanceSummaryTable
                    ? {
                        headers: nextHeaders,
                        headerSourceMode: 'manual',
                    }
                    : {}),
            },
        });
    };

    const updateCell = (rowIdx: number, colIdx: number, value: string) => {
        const next = rows.map((r, ri) => ri === rowIdx ? r.map((c, ci) => ci === colIdx ? value : c) : [...r]);
        setRows(next);
        applyTableData(headers, next);
    };

    const updateHeader = (colIdx: number, value: string) => {
        const next = headers.map((h, i) => i === colIdx ? value : h);
        setHeaders(next);
        applyTableData(next, rows);
    };

    const addRow = () => {
        const next = [...rows, headers.map(() => '')];
        setRows(next);
        applyTableData(headers, next);
    };

    const deleteRow = (idx: number) => {
        if (rows.length <= 1) return;
        const next = rows.filter((_, i) => i !== idx);
        setRows(next);
        applyTableData(headers, next);
    };

    const addColumn = () => {
        const nextH = [...headers, '新列'];
        const nextR = rows.map((r) => [...r, '']);
        setHeaders(nextH);
        setRows(nextR);
        applyTableData(nextH, nextR);
    };

    const deleteColumn = (idx: number) => {
        if (headers.length <= 1) return;
        const nextH = headers.filter((_, i) => i !== idx);
        const nextR = rows.map((r) => r.filter((_, i) => i !== idx));
        setHeaders(nextH);
        setRows(nextR);
        applyTableData(nextH, nextR);
    };

    const switchToJson = () => {
        setJsonText(JSON.stringify([headers, ...rows], null, 2));
        setJsonError(null);
        setMode('json');
    };

    const applyJson = () => {
        try {
            const parsed: unknown = JSON.parse(jsonText);
            if (!Array.isArray(parsed) || parsed.length < 1 || !Array.isArray(parsed[0])) {
                throw new Error('需要至少一行（表头）');
            }
            const h = parsed[0].map(String);
            const d = parsed.slice(1).map((r: unknown) => {
                const row = Array.isArray(r) ? r.map(cellText) : [];
                while (row.length < h.length) row.push('');
                return row.slice(0, h.length);
            });
            setHeaders(h);
            setRows(d.length > 0 ? d : [h.map(() => '')]);
            applyTableData(h, d.length > 0 ? d : [h.map(() => '')]);
            setJsonError(null);
            setMode('table');
        } catch (e) {
            setJsonError(e instanceof Error ? e.message : 'JSON 错误');
        }
    };

    const renderEditableTable = (expanded: boolean) => {
        const colMinWidth = expanded ? 140 : (headers.length > 3 ? 120 : 88);
        return (
            <div className="border border-border-default rounded bg-surface-card">
                <div style={{ overflow: 'auto', maxHeight: expanded ? '62vh' : 320 }}>
                    <table
                        className="bg-surface-card"
                        style={{
                            width: 'max-content',
                            minWidth: '100%',
                            borderCollapse: 'collapse',
                            fontSize: 13,
                            color: 'var(--color-text-primary, #e2e8f0)',
                        }}
                    >
                        <thead>
                            <tr>
                                <th
                                    className="bg-surface-card"
                                    style={{
                                        width: 32,
                                        minWidth: 32,
                                        position: 'sticky',
                                        left: 0,
                                        zIndex: 2,
                                        padding: '4px 4px',
                                        borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                        borderRight: '1px solid var(--color-border, rgba(255,255,255,0.08))',
                                        fontSize: 10,
                                        color: 'var(--color-text-tertiary)',
                                    }}
                                >#</th>
                                {headers.map((h, ci) => (
                                    <th
                                        key={ci}
                                        className="bg-surface-card"
                                        style={{
                                            minWidth: colMinWidth,
                                            padding: 0,
                                            borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                            borderRight: '1px solid var(--color-border, rgba(255,255,255,0.06))',
                                            position: 'relative',
                                        }}
                                    >
                                        <input
                                            type="text"
                                            value={h}
                                            onChange={(e) => updateHeader(ci, e.target.value)}
                                            style={{
                                                width: '100%',
                                                minWidth: colMinWidth,
                                                border: 'none',
                                                background: 'transparent',
                                                padding: '6px 22px 6px 8px',
                                                fontSize: 13,
                                                fontWeight: 600,
                                                outline: 'none',
                                                boxSizing: 'border-box',
                                                color: 'inherit',
                                            }}
                                        />
                                        {headers.length > 1 && (
                                            <button
                                                type="button"
                                                onClick={() => deleteColumn(ci)}
                                                style={{
                                                    position: 'absolute',
                                                    top: '50%',
                                                    right: 4,
                                                    transform: 'translateY(-50%)',
                                                    background: 'none',
                                                    border: 'none',
                                                    color: 'var(--color-text-tertiary)',
                                                    cursor: 'pointer',
                                                    lineHeight: 1,
                                                    display: 'inline-flex',
                                                    alignItems: 'center',
                                                    justifyContent: 'center',
                                                }}
                                                title="删除列"
                                                aria-label="删除列"
                                            >
                                                <X size={11} aria-hidden="true" />
                                            </button>
                                        )}
                                    </th>
                                ))}
                                <th
                                    className="bg-surface-card"
                                    style={{
                                        width: 32,
                                        minWidth: 32,
                                        padding: 0,
                                        borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                    }}
                                >
                                    <button
                                        type="button"
                                        onClick={addColumn}
                                        style={{
                                            background: 'none',
                                            border: 'none',
                                            color: 'var(--color-primary, #509EE3)',
                                            cursor: 'pointer',
                                            padding: '2px 6px',
                                            display: 'inline-flex',
                                            alignItems: 'center',
                                            justifyContent: 'center',
                                        }}
                                        title="添加列"
                                        aria-label="添加列"
                                    >
                                        <Plus size={14} aria-hidden="true" />
                                    </button>
                                </th>
                            </tr>
                        </thead>
                        <tbody>
                            {rows.map((row, ri) => (
                                <tr key={ri}>
                                    <td
                                        className="bg-surface-card"
                                        style={{
                                            position: 'sticky',
                                            left: 0,
                                            zIndex: 1,
                                            padding: '2px 4px',
                                            textAlign: 'center',
                                            fontSize: 10,
                                            color: 'var(--color-text-tertiary)',
                                            borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                            borderRight: '1px solid var(--color-border, rgba(255,255,255,0.08))',
                                            userSelect: 'none',
                                        }}
                                    >
                                        {ri + 1}
                                    </td>
                                    {headers.map((_, ci) => (
                                        <td
                                            key={ci}
                                            style={{
                                                minWidth: colMinWidth,
                                                padding: 0,
                                                borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                                borderRight: '1px solid var(--color-border, rgba(255,255,255,0.06))',
                                            }}
                                        >
                                            <input
                                                type="text"
                                                value={row[ci] ?? ''}
                                                onChange={(e) => updateCell(ri, ci, e.target.value)}
                                                style={{
                                                    width: '100%',
                                                    minWidth: colMinWidth,
                                                    border: 'none',
                                                    background: 'transparent',
                                                    padding: '5px 8px',
                                                    fontSize: 13,
                                                    outline: 'none',
                                                    boxSizing: 'border-box',
                                                    color: 'inherit',
                                                }}
                                            />
                                        </td>
                                    ))}
                                    <td
                                        style={{
                                            width: 32,
                                            minWidth: 32,
                                            padding: 0,
                                            textAlign: 'center',
                                            borderBottom: '1px solid var(--color-border, rgba(255,255,255,0.1))',
                                        }}
                                    >
                                        {rows.length > 1 && (
                                            <button
                                                type="button"
                                                onClick={() => deleteRow(ri)}
                                                style={{
                                                    background: 'none',
                                                    border: 'none',
                                                    color: 'var(--color-text-tertiary)',
                                                    cursor: 'pointer',
                                                    display: 'inline-flex',
                                                    alignItems: 'center',
                                                    justifyContent: 'center',
                                                }}
                                                title="删除行"
                                                aria-label="删除行"
                                            >
                                                <X size={12} aria-hidden="true" />
                                            </button>
                                        )}
                                    </td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
                <div className="bg-surface-card" style={{ padding: '4px 8px', borderTop: '1px solid var(--color-border, rgba(255,255,255,0.1))' }}>
                    <button
                        type="button"
                        onClick={addRow}
                        className="bg-surface-card"
                        style={{
                            border: '1px dashed var(--color-border, rgba(255,255,255,0.15))',
                            borderRadius: 4,
                            padding: '3px 12px',
                            cursor: 'pointer',
                            fontSize: 13,
                            color: 'var(--color-primary, #509EE3)',
                            width: '100%',
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            gap: 6,
                        }}
                    >
                        <Plus size={13} aria-hidden="true" />
                        添加行
                    </button>
                </div>
            </div>
        );
    };

    const renderJsonEditor = () => (
        <div className="border border-border-default rounded bg-surface-card p-2">
            <textarea
                className="property-input flex-1 px-2.5 py-1.5 border border-border-default rounded bg-surface-card text-text-primary text-xs focus:outline-none focus:border-brand"
                style={{ width: '100%', height: 200, fontFamily: 'monospace', fontSize: 13, resize: 'vertical', color: 'var(--color-text-primary, #e2e8f0)' }}
                value={jsonText}
                onChange={(e) => { setJsonText(e.target.value); setJsonError(null); }}
                spellCheck={false}
            />
            {jsonError && <div style={{ color: '#ef4444', fontSize: 13, marginTop: 4 }}>{jsonError}</div>}
            <button type="button" className="property-btn-small inline-flex items-center justify-center px-3 py-1.5 min-h-8 border border-border-default rounded bg-surface-card text-text-primary text-xs cursor-pointer hover:border-brand hover:bg-brand/10" style={{ marginTop: 6, width: '100%' }} onClick={applyJson}>
                应用 JSON
            </button>
        </div>
    );

    return (
        <>
            <div className="text-xs text-text-secondary mb-1" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6 }}>
                <span>静态数据</span>
                <span style={{ display: 'flex', gap: 8 }}>
                    <button
                        type="button"
                        style={{ background: 'none', border: 'none', color: 'var(--color-primary, #509EE3)', cursor: 'pointer', fontSize: 13 }}
                        onClick={() => setExpandedOpen(true)}
                        title="在宽屏弹窗中按表格编辑全部列"
                    >
                        表格弹窗
                    </button>
                    <button type="button" style={{ background: 'none', border: 'none', color: 'var(--color-text-secondary)', cursor: 'pointer', fontSize: 13 }}
                        onClick={() => {
                            setHeaders(defaultTemplate.headers);
                            setRows(defaultTemplate.rows);
                            setJsonText(JSON.stringify([defaultTemplate.headers, ...defaultTemplate.rows], null, 2));
                            setJsonError(null);
                            applyTableData(defaultTemplate.headers, defaultTemplate.rows);
                        }}
                        title="重置为当前组件类型的示例数据"
                    >重置模板</button>
                    <button type="button" style={{ background: 'none', border: 'none', color: 'var(--color-primary, #509EE3)', cursor: 'pointer', fontSize: 13 }}
                        onClick={() => mode === 'table' ? switchToJson() : setMode('table')}
                    >{mode === 'table' ? 'JSON' : '表格'}</button>
                </span>
            </div>

            {mode === 'table' ? renderEditableTable(false) : renderJsonEditor()}

            <Modal
                open={expandedOpen}
                className="screen-data-editor-modal"
                title={`静态数据表格编辑（${headers.length} 列 × ${rows.length} 行）`}
                width={1180}
                style={{ top: 44 }}
                footer={null}
                onCancel={() => setExpandedOpen(false)}
                destroyOnClose
            >
                <div className="grid gap-4 md:grid-cols-[minmax(0,1fr)_minmax(250px,30%)]">
                    <div className="min-w-0">
                        <div className="mb-2 flex gap-2">
                            <button type="button" className="property-btn-small" aria-pressed={mode === 'table'} onClick={() => setMode('table')}>表格编辑</button>
                            <button type="button" className="property-btn-small" aria-pressed={mode === 'json'} onClick={() => { if (mode !== 'json') switchToJson(); }}>JSON 编辑</button>
                        </div>
                        {mode === 'table' ? renderEditableTable(true) : renderJsonEditor()}
                    </div>
                    {expandedOpen && <StaticDataReviewPanel component={component} headers={headers} rows={rows} style={previewStyle}
                        nativeTable={isNativeTable} onConfig={patch => updateComponent(component.id, { config: { ...config, ...patch } })} />}
                </div>
            </Modal>

            <div style={{ fontSize: 10, color: 'var(--color-text-secondary)', padding: '4px 0', lineHeight: 1.4 }}>
                {headers.length} 列 × {rows.length} 行
                {dataHint && (
                    <span style={{ display: 'block', marginTop: 2, color: '#60a5fa' }}>
                        格式：{dataHint}
                    </span>
                )}
            </div>
        </>
    );
}
