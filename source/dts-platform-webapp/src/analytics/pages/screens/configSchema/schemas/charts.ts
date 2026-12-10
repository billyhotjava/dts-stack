import type { ComponentConfigSchema, ConfigField, ConfigGroup } from '../types';
import { STANDARD_GROUPS } from '../types';
import { PROVINCE_PRESETS } from '../../renderers/shared/geoJsonCache';
import { ECHARTS_COMMON_FIELDS, AXIS_CONFIG_FIELDS, AXIS_CHART_FIELDS } from './common';

// ---------------------------------------------------------------------------
// ECharts chart schemas — 14 chart types rendered by EChartsRenderer
// ---------------------------------------------------------------------------

const lineChartSchema: ComponentConfigSchema = {
    type: 'line-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'stackMode', label: '堆叠模式', type: 'select', group: 'chart', options: [
            { label: '关闭', value: 'off' },
            { label: '堆叠', value: 'stack' },
        ], defaultValue: 'off' },
        { key: 'smooth', label: '平滑曲线', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'step', label: '阶梯折线', type: 'select', group: 'chart', options: [
            { label: '关闭', value: '' },
            { label: '起点阶梯', value: 'start' },
            { label: '中点阶梯', value: 'middle' },
            { label: '终点阶梯', value: 'end' },
        ], defaultValue: '' },
        { key: 'showArea', label: '面积填充', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'lineWidth', label: '线宽', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2.5 },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
        {
            key: 'dataZoomVisibleCount',
            label: '单屏显示条数',
            type: 'number',
            group: 'behavior',
            min: 2,
            max: 100,
            step: 1,
            unit: '条',
            placeholder: '全部',
            showIf: (config) => config.enableDataZoom === true,
        },
    ],
};

const barChartSchema: ComponentConfigSchema = {
    type: 'bar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'horizontal', label: '方向', type: 'radio', group: 'chart', options: [
            { label: '纵向', value: false },
            { label: '横向', value: true },
        ], defaultValue: false },
        { key: 'stackMode', label: '堆叠模式', type: 'select', group: 'chart', options: [
            { label: '关闭', value: 'off' },
            { label: '堆叠', value: 'stack' },
            { label: '100% 百分比堆叠', value: 'percent' },
        ], defaultValue: 'off' },
        { key: 'diverging', label: '双向蝴蝶对比', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'showNetDiff', label: '提示中显示差值', type: 'boolean', group: 'chart', defaultValue: true, showIf: (config) => config.diverging === true && config.stackMode !== 'percent' },
        { key: 'netDiffLabel', label: '差值名称', type: 'text', group: 'chart', placeholder: '差值', showIf: (config) => config.diverging === true && config.stackMode !== 'percent' && config.showNetDiff !== false },
        { key: 'showBackground', label: '显示背景槽', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'enableAxisBreak', label: '自动断轴(v6)', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'barGradient', label: '柱体渐变', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'barBackgroundColor', label: '背景槽颜色', type: 'color', group: 'chart', showIf: (config) => config.showBackground === true },
        { key: 'barBorderRadius', label: '柱子圆角', type: 'number', group: 'chart', min: 0, max: 16, step: 1, defaultValue: 6 },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
        {
            key: 'dataZoomVisibleCount',
            label: '单屏显示条数',
            type: 'number',
            group: 'behavior',
            min: 2,
            max: 100,
            step: 1,
            unit: '条',
            placeholder: '全部',
            showIf: (config) => config.enableDataZoom === true,
        },
    ],
};

const pieChartSchema: ComponentConfigSchema = {
    type: 'pie-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'roseType', label: '玫瑰模式', type: 'select', group: 'chart', options: [
            { label: '关闭', value: '' },
            { label: '按半径', value: 'radius' },
            { label: '按面积', value: 'area' },
        ], defaultValue: '' },
        { key: 'chartScalePercent', label: '图形缩放', type: 'number', group: 'layout', min: 40, max: 180, unit: '%', placeholder: '自动' },
        { key: 'halfDonut', label: '半圆环模式', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'padAngle', label: '扇形间距', type: 'number', group: 'chart', min: 0, max: 10, step: 0.5, defaultValue: 2 },
        { key: 'pieBorderRadius', label: '扇形圆角', type: 'number', group: 'chart', min: 0, max: 20, step: 1, defaultValue: 6 },
    ],
};

const gaugeChartSchema: ComponentConfigSchema = {
    type: 'gauge-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'gaugeVariant', label: '仪表盘样式', type: 'select', group: 'chart', options: [
            { label: '标准指针盘', value: 'default' },
            { label: '紧凑半圆盘', value: 'semicircle' },
            { label: '多环进度盘', value: 'ring' },
            { label: '分段告警盘', value: 'stage' },
            { label: '评级仪表盘', value: 'grade' },
        ], defaultValue: 'default' },
        { key: 'min',         label: '最小值',   type: 'number', group: 'chart', defaultValue: 0 },
        { key: 'max',         label: '最大值',   type: 'number', group: 'chart', defaultValue: 100 },
        { key: 'value',       label: '当前值',   type: 'number', group: 'chart' },
        { key: 'unit',        label: '数值单位', type: 'text',   group: 'chart', defaultValue: '%' },
    ],
};

const scatterChartSchema: ComponentConfigSchema = {
    type: 'scatter-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'xAxisName', label: 'X 轴名称', type: 'text', group: 'chart' },
        { key: 'yAxisName', label: 'Y 轴名称', type: 'text', group: 'chart' },
        { key: 'freeYAxis', label: '自由数值Y轴', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'jitter',    label: '蜂群抖动(v6)', type: 'number', group: 'chart', min: 0, max: 60, defaultValue: 0 },
        { key: 'enableVisualMap', label: '启用视觉映射', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'visualMapMin', label: '映射最小值', type: 'number', group: 'chart',
            showIf: (c) => c.enableVisualMap === true },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart',
            showIf: (c) => c.enableVisualMap === true },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
    ],
};

const RADAR_COMMON_FIELDS: ConfigField[] = ECHARTS_COMMON_FIELDS.map((field) => {
    if (field.key === 'seriesLabelPosition') {
        return {
            ...field,
            label: '数值标签位置',
            options: [
                { label: '自动（不显示）', value: 'auto' },
                { label: '外侧', value: 'outside' },
                { label: '内侧', value: 'inside' },
                { label: '隐藏', value: 'none' },
            ],
        };
    }
    if (field.key === 'seriesLabelFontSize') {
        return {
            ...field,
            label: '数值标签字号',
            showIf: (config) => {
                const pos = String(config.seriesLabelPosition ?? 'auto').trim().toLowerCase();
                return pos === 'outside' || pos === 'inside';
            },
        };
    }
    return field;
});

const radarChartSchema: ComponentConfigSchema = {
    type: 'radar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...RADAR_COMMON_FIELDS,
        { key: 'radarAxisNameFontSize', label: '指标字号', type: 'number', group: 'chart', min: 10, max: 32, step: 1, defaultValue: 12 },
        { key: 'radarAxisNameColor', label: '指标颜色', type: 'color', group: 'chart', themeTokenKey: 'radar.axisNameColor' },
        { key: 'indicator', label: '指标配置', type: 'json', group: 'chart' },
    ],
};

const funnelChartSchema: ComponentConfigSchema = {
    type: 'funnel-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const mapChartSchema: ComponentConfigSchema = {
    type: 'map-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'mapScope', label: '地图范围', type: 'select', group: 'chart', options: [
            { label: '中国', value: 'china' },
            { label: '世界', value: 'world' },
            ...PROVINCE_PRESETS.map((preset) => ({
                label: preset.name,
                value: preset.code,
            })),
        ], defaultValue: 'china' },
        { key: 'mapMode', label: '地图样式', type: 'select', group: 'chart', options: [
            { label: '区域填充', value: 'region' },
            { label: '气泡图',   value: 'bubble' },
            { label: '热力图',   value: 'heatmap' },
            { label: '散点图',   value: 'scatter' },
            { label: '流向图',   value: 'flow' },
            { label: '自定义SVG底图', value: 'svg' },
        ], defaultValue: 'region' },
        { key: 'svgMap', label: 'SVG 底图源码', type: 'textarea', group: 'advanced',
            showIf: (config) => config.mapMode === 'svg',
        },
        { key: 'mapName',              label: '地图名称',       type: 'text',    group: 'chart' },
        { key: 'regions',              label: '区域数据',       type: 'json',    group: 'chart' },
        { key: 'enableRegionDrill',    label: '启用区域下钻',   type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'regionVariableKey',    label: '区域变量Key',    type: 'text',    group: 'behavior' },
        { key: 'regionCodeVariableKey', label: '区域编码变量Key', type: 'text',  group: 'behavior' },
        { key: 'scatterData',          label: '散点数据',       type: 'json',    group: 'advanced',
            showIf: (config) => config.mapMode === 'bubble' || config.mapMode === 'scatter',
        },
        { key: 'bubbleSizeRange',      label: '气泡大小范围',   type: 'json',    group: 'advanced',
            showIf: (config) => config.mapMode === 'bubble',
        },
        { key: 'bubbleColor',          label: '气泡颜色',       type: 'color',   group: 'advanced',
            showIf: (config) => config.mapMode === 'bubble' || config.mapMode === 'scatter',
        },
        { key: 'heatmapData',          label: '热力数据',       type: 'json',    group: 'advanced',
            showIf: (config) => config.mapMode === 'heatmap',
        },
        { key: 'heatmapRadius',        label: '热力半径',       type: 'number',  group: 'advanced', min: 5, max: 60, defaultValue: 20,
            showIf: (config) => config.mapMode === 'heatmap',
        },
        { key: 'flowData',             label: '流向数据',       type: 'json',    group: 'advanced',
            showIf: (config) => config.mapMode === 'flow',
        },
        { key: 'flowLineStyle',        label: '流向线样式',     type: 'json',    group: 'advanced',
            showIf: (config) => config.mapMode === 'flow',
        },
        { key: 'showFlowEffect',       label: '流向动效',       type: 'boolean', group: 'advanced', defaultValue: true,
            showIf: (config) => config.mapMode === 'flow',
        },
    ],
};

const comboChartSchema: ComponentConfigSchema = {
    type: 'combo-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
    ],
};

const treemapChartSchema: ComponentConfigSchema = {
    type: 'treemap-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const sunburstChartSchema: ComponentConfigSchema = {
    type: 'sunburst-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const wordcloudChartSchema: ComponentConfigSchema = {
    type: 'wordcloud-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'shape', label: '词云形状', type: 'select', group: 'chart', options: [
            { label: '圆形',     value: 'circle' },
            { label: '心形',     value: 'cardioid' },
            { label: '菱形',     value: 'diamond' },
            { label: '三角形',   value: 'triangle-forward' },
            { label: '倒三角',   value: 'triangle' },
            { label: '五边形',   value: 'pentagon' },
            { label: '星形',     value: 'star' },
        ], defaultValue: 'circle' },
        { key: 'fontSizeRange',  label: '字号范围',   type: 'json', group: 'chart', defaultValue: [14, 60] },
        { key: 'rotationRange',  label: '旋转角度范围', type: 'json', group: 'chart', defaultValue: [-45, 45] },
    ],
};

const waterfallChartSchema: ComponentConfigSchema = {
    type: 'waterfall-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
    ],
};

const isGanttBoard = (config: Record<string, unknown>) =>
    config.renderMode === 'board' || config.renderMode === 'board-hierarchical';
const isHierarchicalGantt = (config: Record<string, unknown>) => config.renderMode === 'board-hierarchical';
const isEquipmentGantt = (config: Record<string, unknown>) =>
    isHierarchicalGantt(config) && config.hierarchyMode === 'equipment';
// The equipment detail draws its own date columns and legend, so these two only reach the project detail.
const isProjectGantt = (config: Record<string, unknown>) =>
    isHierarchicalGantt(config) && config.hierarchyMode !== 'equipment';
const isEquipmentLegend = (config: Record<string, unknown>) => isEquipmentGantt(config) && config.ganttHideLegend !== true;

// Hierarchical board sections, closed by default to keep the panel short. resolveGanttViewOptions reads
// their gantt* keys, and an empty value keeps the built-in look.
const GANTT_TOOLBAR_GROUP: ConfigGroup = { key: 'ganttToolbar', label: '工具栏', defaultOpen: false };
const GANTT_GRID_GROUP: ConfigGroup = { key: 'ganttGrid', label: '左侧表格', defaultOpen: false };
const GANTT_TEXT_GROUP: ConfigGroup = { key: 'ganttText', label: '文字', defaultOpen: false };
const GANTT_DETAIL_GROUP: ConfigGroup = { key: 'ganttDetail', label: '明细弹窗', defaultOpen: false };
// Sprint108 F3-T02: which query column feeds each field; works for every render mode (see ganttFields.ts).
const GANTT_FIELDS_GROUP: ConfigGroup = { key: 'ganttFields', label: '字段对应', defaultOpen: false };
const KEEP_DEFAULT = '留空保持默认';

/** Header text, hide switch and width of one left-grid column after the name. */
const ganttGridColumnFields = (name: string, label: string): ConfigField[] => [
    { key: `gantt${name}Header`, label: `${label}列标题`, type: 'text', group: 'ganttGrid', placeholder: KEEP_DEFAULT, showIf: isHierarchicalGantt },
    { key: `ganttHide${name}Column`, label: `隐藏${label}列`, type: 'boolean', group: 'ganttGrid', showIf: isHierarchicalGantt },
    { key: `gantt${name}ColumnWidth`, label: `${label}列宽度`, type: 'number', group: 'ganttGrid', min: 40, max: 400, step: 4, placeholder: '自动',
        showIf: (config) => isHierarchicalGantt(config) && config[`ganttHide${name}Column`] !== true },
];

const ganttChartSchema: ComponentConfigSchema = {
    type: 'gantt-chart',
    groups: [
        STANDARD_GROUPS.content, STANDARD_GROUPS.chart, GANTT_FIELDS_GROUP, GANTT_TOOLBAR_GROUP, GANTT_GRID_GROUP, STANDARD_GROUPS.appearance,
        GANTT_TEXT_GROUP, STANDARD_GROUPS.layout, GANTT_DETAIL_GROUP, STANDARD_GROUPS.advanced,
    ],
    fields: [
        { key: 'title',         label: '标题',       type: 'text',   group: 'content' },
        { key: 'renderMode',    label: '渲染模式',   type: 'select', group: 'chart', options: [
            { label: '甘特图(ECharts)', value: '' },
            { label: '看板',             value: 'board' },
            { label: '详细看板',         value: 'board-hierarchical' },
            { label: '年度月份',         value: 'annual-month' },
        ], defaultValue: '' },
        { key: 'hierarchyMode', label: '层级方式', type: 'select', group: 'chart', options: [{ label: '项目汇总', value: '' }, { label: '设备父子层级', value: 'equipment' }], defaultValue: '', showIf: isHierarchicalGantt },
        { key: 'defaultZoom',   label: '默认时间粒度', type: 'select', group: 'chart', options: [
            { label: '自动', value: '' },
            { label: '适应宽度（详细看板）', value: 'fit' },
            { label: '日',   value: 'day' },
            { label: '周',   value: 'week' },
            { label: '月',   value: 'month' },
            { label: '季度', value: 'quarter' },
        ], defaultValue: '', showIf: isGanttBoard },
        { key: 'ganttDefaultCollapsed', label: '默认全部收起', type: 'boolean', group: 'chart', defaultValue: false, showIf: isEquipmentGantt },
        { key: 'ganttFields', label: '字段对应', type: 'gantt-field-map', group: 'ganttFields',
            showIf: (config) => config.renderMode !== 'annual-month' },

        // Toolbar
        { key: 'ganttHideZoom',          label: '隐藏时间粒度', type: 'boolean', group: 'ganttToolbar', showIf: isHierarchicalGantt },
        { key: 'ganttZoomLabel',         label: '时间粒度文字', type: 'text',    group: 'ganttToolbar', placeholder: '时间粒度',
            showIf: (config) => isHierarchicalGantt(config) && config.ganttHideZoom !== true },
        { key: 'ganttHideExpandButtons', label: '隐藏展开/收起', type: 'boolean', group: 'ganttToolbar', showIf: isEquipmentGantt },
        { key: 'ganttHideLegend',        label: '隐藏颜色说明', type: 'boolean', group: 'ganttToolbar', showIf: isEquipmentGantt },
        { key: 'ganttHideDateRange',     label: '隐藏日期范围', type: 'boolean', group: 'ganttToolbar', showIf: isHierarchicalGantt },
        { key: 'ganttToolbarTextColor',  label: '工具栏文字色', type: 'color',   group: 'ganttToolbar', showIf: isHierarchicalGantt },

        // Left grid
        { key: 'ganttNameHeader',  label: '名称列标题', type: 'text',    group: 'ganttGrid', placeholder: KEEP_DEFAULT, showIf: isHierarchicalGantt },
        { key: 'ganttHideSubline', label: '隐藏编号行', type: 'boolean', group: 'ganttGrid', showIf: isHierarchicalGantt },
        { key: 'ganttIndent',      label: '每级缩进',   type: 'number',  group: 'ganttGrid', min: 0, max: 60, step: 2, placeholder: '16', unit: 'px', showIf: isEquipmentGantt },
        ...ganttGridColumnFields('Unit', '责任'),
        ...ganttGridColumnFields('Rate', '完成率'),
        ...ganttGridColumnFields('Date', '日期'),

        { key: 'sideTextColor', label: '侧边文字色', type: 'color',  group: 'appearance' },
        // Hierarchical board look — unset keeps the built-in colors and sizes (see resolveGanttStyleOptions).
        { key: 'ganttNormalColor', label: '正常条形色',      type: 'color', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttWarnColor',   label: '关注条形色',      type: 'color', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttHighColor',   label: '逾期/高风险条形色', type: 'color', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttHeaderBg',    label: '表头背景色',      type: 'color', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttRowBg',       label: '行背景色',        type: 'color', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttHeaderTextColor', label: '表头文字色', type: 'color',   group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttTextColor',       label: '表格文字色', type: 'color',   group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttHoverBg',         label: '悬停背景色', type: 'color',   group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttLineColor',       label: '网格线颜色', type: 'color',   group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttBarTextColor',    label: '条形文字色', type: 'color',   group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttHideToday',       label: '隐藏今日线', type: 'boolean', group: 'appearance', showIf: isHierarchicalGantt },
        { key: 'ganttTodayColor',      label: '今日线颜色', type: 'color',   group: 'appearance',
            showIf: (config) => isHierarchicalGantt(config) && config.ganttHideToday !== true },

        // Wording
        { key: 'ganttBarLabel', label: '条形文字', type: 'select', group: 'ganttText', options: [
            { label: '节点数 / 任务数', value: '' },
            { label: '名称',            value: 'name' },
            { label: '不显示',          value: 'none' },
        ], defaultValue: '', showIf: isHierarchicalGantt },
        { key: 'ganttLegendTitle', label: '颜色说明标题', type: 'text', group: 'ganttText', placeholder: '条形颜色：', showIf: isEquipmentLegend },
        { key: 'ganttNormalLabel', label: '“正常”文字',   type: 'text', group: 'ganttText', placeholder: '正常', showIf: isEquipmentLegend },
        { key: 'ganttWarnLabel',   label: '“关注”文字',   type: 'text', group: 'ganttText', placeholder: '关注', showIf: isEquipmentLegend },
        { key: 'ganttHighLabel',   label: '“滞后”文字',   type: 'text', group: 'ganttText', placeholder: '滞后', showIf: isEquipmentLegend },
        { key: 'ganttTodayLabel',  label: '“今日”文字',   type: 'text', group: 'ganttText', placeholder: '今日（竖线）',
            showIf: (config) => isEquipmentLegend(config) && config.ganttHideToday !== true },
        { key: 'ganttEmptyText',   label: '无数据提示',   type: 'text', group: 'ganttText', placeholder: KEEP_DEFAULT, showIf: isHierarchicalGantt },
        { key: 'ganttNoPlanText',  label: '无计划提示',   type: 'text', group: 'ganttText', placeholder: '暂无节点计划', showIf: isEquipmentGantt },

        { key: 'ganttLeftWidth',   label: '左侧表格宽度', type: 'number', group: 'layout', min: 200, max: 1600, step: 10, placeholder: '自动', showIf: isHierarchicalGantt },
        { key: 'ganttRowHeight',   label: '行高',         type: 'number', group: 'layout', min: 40,  max: 160,  step: 2,  placeholder: '自动', showIf: isHierarchicalGantt },
        { key: 'ganttBarHeight',   label: '条形高度',     type: 'number', group: 'layout', min: 8,   max: 60,   step: 1,  placeholder: '自动', showIf: isHierarchicalGantt },
        { key: 'ganttFontScale',   label: '字号缩放',     type: 'number', group: 'layout', min: 0.6, max: 2,    step: 0.05, placeholder: '1', unit: '倍', showIf: isHierarchicalGantt },
        { key: 'ganttAxisFontSize',  label: '时间轴字号', type: 'number', group: 'layout', min: 10, max: 40, step: 1, placeholder: '自动', showIf: isHierarchicalGantt },
        { key: 'ganttLabelFontSize', label: '任务列字号', type: 'number', group: 'layout', min: 10, max: 40, step: 1, placeholder: '自动', showIf: isHierarchicalGantt },

        // Detail popup
        { key: 'detailColumns', label: '明细列',     type: 'select', group: 'ganttDetail', options: [
            { label: '默认（计划 / 实际）',               value: '' },
            { label: '计划开始 / 计划完成 / 实际完成',    value: 'planRange' },
        ], defaultValue: '', showIf: isProjectGantt },
        { key: 'detailHideEmptyInfo', label: '明细隐藏无数据项', type: 'boolean', group: 'ganttDetail', defaultValue: false, showIf: isHierarchicalGantt },
        // Sprint108 F3-T04: equipment node columns / project info rows; unset keeps the built-in ones.
        { key: 'ganttDetailFields', label: '显示字段', type: 'gantt-detail-fields', group: 'ganttDetail', showIf: isHierarchicalGantt },
        { key: 'detailLegend',  label: '明细图例',   type: 'multi-select', group: 'ganttDetail', placeholder: '全部显示', options: [
            { label: '计划',   value: 'plan' },
            { label: '实际',   value: 'actual' },
            { label: '基线',   value: 'baseline' },
            { label: '里程碑', value: 'milestone' },
            { label: '今日',   value: 'today' },
        ], showIf: isProjectGantt },
        { key: 'tasks',         label: '任务数据',   type: 'json',   group: 'advanced' },
    ],
};

const sankeyChartSchema: ComponentConfigSchema = {
    type: 'sankey-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'nodeAlign', label: '节点对齐', type: 'select', group: 'chart', options: [
            { label: '左对齐', value: 'left' },
            { label: '右对齐', value: 'right' },
            { label: '两端对齐', value: 'justify' },
        ] },
        { key: 'orient', label: '方向', type: 'radio', group: 'chart', options: [
            { label: '水平', value: 'horizontal' },
            { label: '垂直', value: 'vertical' },
        ] },
        { key: 'draggable', label: '拖拽节点', type: 'boolean', group: 'chart' },
    ],
};

const heatmapChartSchema: ComponentConfigSchema = {
    type: 'heatmap-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'visualMapMin', label: '最小值', type: 'number', group: 'chart', min: 0 },
        { key: 'visualMapMax', label: '最大值', type: 'number', group: 'chart' },
        { key: 'visualMapColors', label: '色带颜色', type: 'color-array', group: 'chart' },
    ],
};

const graphChartSchema: ComponentConfigSchema = {
    type: 'graph-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'layout', label: '布局', type: 'select', group: 'chart', options: [
            { label: '力导向', value: 'force' },
            { label: '环形', value: 'circular' },
            { label: '自定义', value: 'none' },
        ] },
        { key: 'roam', label: '缩放平移', type: 'boolean', group: 'chart' },
        { key: 'draggable', label: '拖拽节点', type: 'boolean', group: 'chart' },
        { key: 'repulsion', label: '斥力', type: 'slider', group: 'chart', min: 50, max: 500, step: 10, defaultValue: 200 },
        { key: 'symbolSize', label: '节点大小', type: 'slider', group: 'chart', min: 5, max: 50, defaultValue: 20 },
    ],
};

const candlestickChartSchema: ComponentConfigSchema = {
    type: 'candlestick-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        // 使用 Tailwind 化的红/绿：在浅色与暗色主题下对比度都更稳定；
        // 纯 #ec0000 / #00da3c 在暗色主题上容易糊成一团。
        { key: 'upColor', label: '阳线颜色', type: 'color', group: 'chart', defaultValue: '#ef4444' },
        { key: 'downColor', label: '阴线颜色', type: 'color', group: 'chart', defaultValue: '#10b981' },
        { key: 'showMA', label: '显示均线', type: 'boolean', group: 'chart' },
        { key: 'maPeriods', label: '均线周期', type: 'text', group: 'chart', placeholder: '5,10,20',
            showIf: (config) => !!config.showMA,
        },
    ],
};

const boxplotChartSchema: ComponentConfigSchema = {
    type: 'boxplot-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'orient', label: '方向', type: 'radio', group: 'chart', options: [
            { label: '垂直', value: 'vertical' },
            { label: '水平', value: 'horizontal' },
        ] },
        { key: 'showOutliers', label: '显示异常值', type: 'boolean', group: 'chart' },
    ],
};

const parallelChartSchema: ComponentConfigSchema = {
    type: 'parallel-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'lineOpacity', label: '线条透明度', type: 'slider', group: 'chart', min: 0, max: 1, step: 0.05, defaultValue: 0.5 },
        { key: 'smooth', label: '平滑曲线', type: 'boolean', group: 'chart' },
    ],
};

const calendarChartSchema: ComponentConfigSchema = {
    type: 'calendar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'cellSize', label: '格子大小', type: 'number', group: 'chart', min: 10, max: 30, defaultValue: 16 },
        { key: 'orient', label: '方向', type: 'radio', group: 'chart', options: [
            { label: '水平', value: 'horizontal' },
            { label: '垂直', value: 'vertical' },
        ] },
        { key: 'yearRange', label: '年份范围', type: 'text', group: 'chart', placeholder: '2026' },
        { key: 'visualMapColors', label: '色带颜色', type: 'color-array', group: 'chart' },
    ],
};

const treeChartSchema: ComponentConfigSchema = {
    type: 'tree-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'layout', label: '布局', type: 'select', group: 'chart', options: [
            { label: '正交', value: 'orthogonal' },
            { label: '径向', value: 'radial' },
        ] },
        { key: 'orient', label: '方向', type: 'select', group: 'chart', options: [
            { label: '左到右', value: 'LR' },
            { label: '右到左', value: 'RL' },
            { label: '上到下', value: 'TB' },
            { label: '下到上', value: 'BT' },
        ], showIf: (config) => config.layout !== 'radial' },
        { key: 'expandAndCollapse', label: '展开折叠', type: 'boolean', group: 'chart' },
        { key: 'symbolSize', label: '节点大小', type: 'slider', group: 'chart', min: 5, max: 30, defaultValue: 14 },
    ],
};

const themeRiverChartSchema: ComponentConfigSchema = {
    type: 'themeRiver-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const pictorialBarChartSchema: ComponentConfigSchema = {
    type: 'pictorialBar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'symbol', label: '图形', type: 'select', group: 'chart', options: [
            { label: '圆形', value: 'circle' },
            { label: '矩形', value: 'rect' },
            { label: '圆角矩形', value: 'roundRect' },
            { label: '三角形', value: 'triangle' },
            { label: '菱形', value: 'diamond' },
            { label: '箭头', value: 'arrow' },
        ] },
        { key: 'symbolRepeat', label: '重复填充', type: 'boolean', group: 'chart' },
        { key: 'barWidth', label: '柱宽', type: 'slider', group: 'chart', min: 10, max: 60, defaultValue: 30 },
    ],
};

// ===========================================================================
// 扩展图表 Schema（P2/P3）：effectScatter / lines / bar-racing /
// polar-line / polar-bar / liquidFill / bar3D / scatter3D / line3D / surface / map3D
// ===========================================================================

const effectScatterChartSchema: ComponentConfigSchema = {
    type: 'effectScatter-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CONFIG_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'symbolSize', label: '点大小', type: 'number', group: 'chart', min: 4, max: 40, defaultValue: 12 },
        { key: 'rippleScale', label: '涟漪倍率', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2.5 },
    ],
};

const linesChartSchema: ComponentConfigSchema = {
    type: 'lines-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CONFIG_FIELDS,
        { key: 'data', label: '轨迹数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'effectShow', label: '显示流光', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'trailLength', label: '流光长度', type: 'number', group: 'chart', min: 0, max: 1, step: 0.1, defaultValue: 0.6 },
        { key: 'lineWidth', label: '线宽', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2 },
        { key: 'lineColor', label: '线颜色', type: 'color', group: 'chart', themeTokenKey: 'accentColor' },
    ],
};

const barRacingChartSchema: ComponentConfigSchema = {
    type: 'bar-racing-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CONFIG_FIELDS,
        { key: 'series', label: '序列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '时间点列表', type: 'json', group: 'chart' },
        { key: 'topN', label: '展示数量', type: 'number', group: 'chart', min: 3, max: 20, defaultValue: 10 },
    ],
};

const polarLineChartSchema: ComponentConfigSchema = {
    type: 'polar-line-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'series', label: '系列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '角度类别', type: 'json', group: 'chart' },
        { key: 'polarRadius', label: '极坐标半径', type: 'number', group: 'layout', min: 60, max: 400, defaultValue: 160 },
    ],
};

const polarBarChartSchema: ComponentConfigSchema = {
    type: 'polar-bar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'series', label: '系列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '角度类别', type: 'json', group: 'chart' },
        { key: 'polarRadius', label: '极坐标半径', type: 'number', group: 'layout', min: 60, max: 400, defaultValue: 160 },
    ],
};

const liquidFillChartSchema: ComponentConfigSchema = {
    type: 'liquidFill-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'value', label: '当前比例', type: 'number', group: 'chart', min: 0, max: 1, step: 0.01, defaultValue: 0.65 },
        { key: 'values', label: '多层值 (JSON)', type: 'json', group: 'chart' },
        { key: 'shape', label: '形状', type: 'select', group: 'appearance', options: [
            { label: '圆形', value: 'circle' },
            { label: '矩形', value: 'rect' },
            { label: '圆角矩形', value: 'roundRect' },
            { label: '三角形', value: 'triangle' },
            { label: '菱形', value: 'diamond' },
            { label: '图钉', value: 'pin' },
            { label: '箭头', value: 'arrow' },
        ], defaultValue: 'circle' },
        { key: 'primaryColor', label: '主色', type: 'color', group: 'appearance', themeTokenKey: 'accentColor' },
        { key: 'outlineColor', label: '外圈颜色', type: 'color', group: 'appearance', themeTokenKey: 'accentColor' },
        { key: 'labelFontSize', label: '标签字号', type: 'number', group: 'appearance', min: 12, max: 64, defaultValue: 28 },
    ],
};

const bar3DChartSchema: ComponentConfigSchema = {
    type: 'bar3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'rows', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart', defaultValue: 100 },
    ],
};

const scatter3DChartSchema: ComponentConfigSchema = {
    type: 'scatter3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'rows', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'symbolSize', label: '点大小', type: 'number', group: 'chart', min: 4, max: 30, defaultValue: 10 },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart', defaultValue: 100 },
    ],
};

const line3DChartSchema: ComponentConfigSchema = {
    type: 'line3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
    ],
};

const surfaceChartSchema: ComponentConfigSchema = {
    type: 'surface-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'visualMapMin', label: '映射最小', type: 'number', group: 'chart', defaultValue: -1 },
        { key: 'visualMapMax', label: '映射最大', type: 'number', group: 'chart', defaultValue: 1 },
    ],
};

const map3DChartSchema: ComponentConfigSchema = {
    type: 'map3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'mapName',   label: '地图名',   type: 'text',   group: 'chart', defaultValue: 'china' },
        { key: 'mapScope',  label: '地图范围', type: 'text',   group: 'chart', defaultValue: 'china' },
        { key: 'geoJsonUrl', label: 'GeoJSON URL', type: 'text', group: 'chart' },
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart', defaultValue: 100 },
    ],
};

// ECharts 6 & 业务扩展图表
const matrixChartSchema: ComponentConfigSchema = {
    type: 'matrix-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'cornerLabel', label: '左上角标题', type: 'text', group: 'chart', placeholder: '对象/分类' },
        { key: 'normalizeByColumn', label: '按列独立着色', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'lowColor', label: '低值底色', type: 'color', group: 'appearance' },
        { key: 'highColor', label: '高值主色', type: 'color', group: 'appearance' },
        { key: 'cellFontSize', label: '格内字号', type: 'number', group: 'appearance', min: 10, max: 20, defaultValue: 13 },
    ],
};

const bulletChartSchema: ComponentConfigSchema = {
    type: 'bullet-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'unit', label: '数值单位', type: 'text', group: 'chart', defaultValue: '%' },
        { key: 'cellFontSize', label: '标签字号', type: 'number', group: 'appearance', min: 10, max: 20, defaultValue: 13 },
    ],
};

const rangeBarChartSchema: ComponentConfigSchema = {
    type: 'range-bar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'axisMode', label: '横轴类型', type: 'select', group: 'chart', options: [
            { label: '月份 (1–12月)', value: 'month' },
            { label: '通用数值区间', value: 'numeric' },
        ], defaultValue: 'month' },
        { key: 'unit', label: '刻度单位', type: 'text', group: 'chart', defaultValue: '月' },
        { key: 'min', label: '横轴起点', type: 'number', group: 'chart' },
        { key: 'max', label: '横轴终点', type: 'number', group: 'chart' },
    ],
};

const chordChartSchema: ComponentConfigSchema = {
    type: 'chord-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'padAngle', label: '节点间距', type: 'number', group: 'chart', min: 0, max: 12, step: 0.5, defaultValue: 2 },
    ],
};

export const CHART_SCHEMAS: ComponentConfigSchema[] = [
    lineChartSchema,
    barChartSchema,
    pieChartSchema,
    gaugeChartSchema,
    scatterChartSchema,
    radarChartSchema,
    funnelChartSchema,
    mapChartSchema,
    comboChartSchema,
    treemapChartSchema,
    sunburstChartSchema,
    wordcloudChartSchema,
    waterfallChartSchema,
    ganttChartSchema,
    sankeyChartSchema,
    heatmapChartSchema,
    graphChartSchema,
    candlestickChartSchema,
    boxplotChartSchema,
    parallelChartSchema,
    calendarChartSchema,
    treeChartSchema,
    themeRiverChartSchema,
    pictorialBarChartSchema,
    // P2/P3 扩展图表
    effectScatterChartSchema,
    linesChartSchema,
    barRacingChartSchema,
    polarLineChartSchema,
    polarBarChartSchema,
    liquidFillChartSchema,
    bar3DChartSchema,
    scatter3DChartSchema,
    line3DChartSchema,
    surfaceChartSchema,
    map3DChartSchema,
    // ECharts 6 & 业务扩展图表
    matrixChartSchema,
    bulletChartSchema,
    rangeBarChartSchema,
    chordChartSchema,
];
