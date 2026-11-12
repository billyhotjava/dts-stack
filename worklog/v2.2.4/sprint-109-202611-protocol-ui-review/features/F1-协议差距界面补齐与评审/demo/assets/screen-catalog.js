/* Generated from the source files and hashes recorded below. No product API client is included. */
window.DTS_SCREEN_CATALOG=(function(){'use strict';
const STANDARD_GROUPS = {
  content:    { key: 'content',    label: '内容',   defaultOpen: true },
  typography: { key: 'typography', label: '文字',   defaultOpen: true },
  appearance: { key: 'appearance', label: '外观',   defaultOpen: true },
  layout:     { key: 'layout',    label: '布局',   defaultOpen: false },
  behavior:   { key: 'behavior',  label: '行为',   defaultOpen: false },
  chart:      { key: 'chart',     label: '图表',   defaultOpen: true },
  header:     { key: 'header',    label: '表头样式', defaultOpen: true },
  body:       { key: 'body',      label: '数据行', defaultOpen: true },
  column:     { key: 'column',    label: '列配置', defaultOpen: false },
  pagination: { key: 'pagination', label: '分页',  defaultOpen: false },
  advanced:   { key: 'advanced',  label: '高级',   defaultOpen: false },
};


const componentLibrary = [
    {
        name: '图表',
        icon: '📊',
        items: [
            {
                type: 'line-chart',
                name: '折线图',
                icon: '📈',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '折线图',
                    xAxisData: ['一月', '二月', '三月', '四月', '五月', '六月'],
                    series: [
                        { name: '系列1', data: [120, 200, 150, 80, 70, 110] },
                    ],
                },
            },
            {
                type: 'bar-chart',
                name: '柱状图',
                icon: '📊',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '柱状图',
                    xAxisData: ['一月', '二月', '三月', '四月', '五月', '六月'],
                    series: [
                        { name: '系列1', data: [120, 200, 150, 80, 70, 110] },
                    ],
                },
            },
            {
                type: 'pie-chart',
                name: '饼图',
                icon: '🥧',
                defaultWidth: 350,
                defaultHeight: 300,
                defaultConfig: {
                    title: '饼图',
                    data: [
                        { name: '类别A', value: 335 },
                        { name: '类别B', value: 310 },
                        { name: '类别C', value: 234 },
                        { name: '类别D', value: 135 },
                        { name: '类别E', value: 154 },
                    ],
                },
            },
            {
                type: 'gauge-chart',
                name: '仪表盘',
                icon: '🎯',
                defaultWidth: 300,
                defaultHeight: 300,
                defaultConfig: {
                    title: '完成率',
                    value: 75,
                    min: 0,
                    max: 100,
                },
            },
            {
                type: 'gantt-chart',
                name: '甘特图',
                icon: '📊',
                defaultWidth: 600,
                defaultHeight: 300,
                defaultConfig: {
                    title: '甘特图',
                    tasks: [
                        { name: '任务A', type: '一般节点', planDate: '2026-01-01', actualDate: '2026-01-15', isCompleted: true, isOverdue: false, isIncomplete: false, delayDays: 0, riskLevel: '低', owner: '张三' },
                        { name: '任务B', type: '里程碑节点', planDate: '2026-02-01', actualDate: null, isCompleted: false, isOverdue: false, isIncomplete: true, delayDays: null, riskLevel: '高', owner: '李四' },
                    ],
                },
            },
            {
                type: 'radar-chart',
                name: '雷达图',
                icon: '🕸️',
                defaultWidth: 350,
                defaultHeight: 300,
                defaultConfig: {
                    title: '雷达图',
                    indicator: [
                        { name: '销售', max: 6500 },
                        { name: '管理', max: 16000 },
                        { name: '技术', max: 30000 },
                        { name: '客服', max: 38000 },
                        { name: '研发', max: 52000 },
                    ],
                    data: [4300, 10000, 28000, 35000, 50000],
                },
            },
            {
                type: 'funnel-chart',
                name: '漏斗图',
                icon: '🔽',
                defaultWidth: 350,
                defaultHeight: 300,
                defaultConfig: {
                    title: '漏斗图',
                    data: [
                        { name: '访问', value: 100 },
                        { name: '咨询', value: 80 },
                        { name: '订单', value: 60 },
                        { name: '点击', value: 40 },
                        { name: '展现', value: 20 },
                    ],
                },
            },
            {
                type: 'scatter-chart',
                name: '散点图',
                icon: '⚫',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '散点图',
                    data: [
                        [10, 8.04], [8, 6.95], [13, 7.58], [9, 8.81], [11, 8.33],
                        [14, 9.96], [6, 7.24], [4, 4.26], [12, 10.84], [7, 4.82],
                    ],
                },
            },
            {
                type: 'bar-chart',
                name: '水平条形图',
                icon: '📶',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '水平条形图',
                    horizontal: true,
                    xAxisData: ['产品A', '产品B', '产品C', '产品D', '产品E'],
                    series: [
                        { name: '销量', data: [120, 200, 150, 80, 70] },
                    ],
                },
            },
            {
                type: 'bar-chart',
                name: '堆叠柱状图',
                icon: '🏗️',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '堆叠柱状图',
                    stackMode: 'stack',
                    xAxisData: ['一月', '二月', '三月', '四月', '五月', '六月'],
                    series: [
                        { name: '产品A', data: [120, 200, 150, 80, 70, 110] },
                        { name: '产品B', data: [80, 120, 100, 60, 50, 90] },
                    ],
                },
            },
            {
                type: 'line-chart',
                name: '堆叠面积图',
                icon: '🏔️',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '堆叠面积图',
                    stackMode: 'stack',
                    xAxisData: ['一月', '二月', '三月', '四月', '五月', '六月'],
                    series: [
                        { name: '线上', data: [120, 200, 150, 80, 70, 110] },
                        { name: '线下', data: [80, 120, 100, 60, 50, 90] },
                    ],
                },
            },
            {
                type: 'combo-chart',
                name: '组合图',
                icon: '📉',
                defaultWidth: 480,
                defaultHeight: 320,
                defaultConfig: {
                    title: '组合图',
                    xAxisData: ['一月', '二月', '三月', '四月', '五月', '六月'],
                    series: [
                        { name: '销售额', type: 'bar', yAxisIndex: 0, data: [120, 200, 150, 80, 70, 110] },
                        { name: '增长率', type: 'line', yAxisIndex: 1, data: [12, 18, 14, 8, 6, 10] },
                    ],
                    yAxis: [
                        { name: '销售额' },
                        { name: '增长率(%)' },
                    ],
                },
            },
            {
                type: 'treemap-chart',
                name: '矩形树图',
                icon: '🟩',
                defaultWidth: 420,
                defaultHeight: 320,
                defaultConfig: {
                    title: '矩形树图',
                    data: [
                        { name: '技术部', value: 40, children: [{ name: '前端', value: 18 }, { name: '后端', value: 15 }, { name: '测试', value: 7 }] },
                        { name: '产品部', value: 30, children: [{ name: '设计', value: 12 }, { name: '产品', value: 10 }, { name: '运营', value: 8 }] },
                        { name: '市场部', value: 20, children: [{ name: '品牌', value: 12 }, { name: '渠道', value: 8 }] },
                    ],
                },
            },
            {
                type: 'sunburst-chart',
                name: '旭日图',
                icon: '🌅',
                defaultWidth: 400,
                defaultHeight: 340,
                defaultConfig: {
                    title: '旭日图',
                    data: [
                        { name: '技术部', children: [{ name: '前端', value: 18 }, { name: '后端', value: 15 }, { name: '测试', value: 7 }] },
                        { name: '产品部', children: [{ name: '设计', value: 12 }, { name: '产品', value: 10 }, { name: '运营', value: 8 }] },
                        { name: '市场部', children: [{ name: '品牌', value: 12 }, { name: '渠道', value: 8 }] },
                    ],
                },
            },
            {
                type: 'wordcloud-chart',
                name: '词云图',
                icon: '☁️',
                defaultWidth: 420,
                defaultHeight: 300,
                defaultConfig: {
                    title: '词云图',
                    data: [
                        { name: '大数据', value: 100 },
                        { name: '人工智能', value: 85 },
                        { name: '云计算', value: 72 },
                        { name: '物联网', value: 65 },
                        { name: '区块链', value: 55 },
                        { name: '数字化', value: 50 },
                        { name: '智能制造', value: 45 },
                        { name: '数据治理', value: 40 },
                        { name: '可视化', value: 38 },
                        { name: '机器学习', value: 35 },
                        { name: '深度学习', value: 32 },
                        { name: '数据分析', value: 30 },
                        { name: '自然语言', value: 28 },
                        { name: '知识图谱', value: 25 },
                        { name: '边缘计算', value: 22 },
                    ],
                    shape: 'circle',
                    fontSizeRange: [14, 60],
                    rotationRange: [-45, 45],
                },
            },
            {
                type: 'waterfall-chart',
                name: '瀑布图',
                icon: '🏞️',
                defaultWidth: 480,
                defaultHeight: 320,
                defaultConfig: {
                    title: '瀑布图',
                    data: [
                        { name: '期初余额', value: 1000, isTotal: true },
                        { name: '销售收入', value: 500 },
                        { name: '服务收入', value: 200 },
                        { name: '人力成本', value: -300 },
                        { name: '运营支出', value: -150 },
                        { name: '税费', value: -80 },
                        { name: '期末余额', value: 1170, isTotal: true },
                    ],
                },
            },
            {
                type: 'map-chart',
                name: '区域地图',
                icon: '🗺️',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '区域分布',
                    mapScope: 'china',
                    usePresetGeoJson: true,
                    enableRegionDrill: true,
                    regionVariableKey: 'region_name',
                    regionCodeVariableKey: 'region_code',
                    regions: [
                        {
                            name: '北京市',
                            code: '110000',
                            value: 120,
                            children: [
                                { name: '东城区', code: '110101', value: 40 },
                                { name: '西城区', code: '110102', value: 25 },
                                { name: '朝阳区', code: '110105', value: 55 },
                            ],
                        },
                        {
                            name: '上海市',
                            code: '310000',
                            value: 180,
                            children: [
                                { name: '黄浦区', code: '310101', value: 70 },
                                { name: '徐汇区', code: '310104', value: 60 },
                                { name: '浦东新区', code: '310115', value: 50 },
                            ],
                        },
                        {
                            name: '广东省',
                            code: '440000',
                            value: 140,
                            children: [
                                { name: '广州市', code: '440100', value: 90 },
                                { name: '深圳市', code: '440300', value: 30 },
                                { name: '佛山市', code: '440600', value: 20 },
                            ],
                        },
                    ],
                },
            },
            {
                type: 'map-chart',
                name: '气泡地图',
                icon: '🔵',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '气泡地图',
                    mapScope: 'china',
                    mapMode: 'bubble',
                    usePresetGeoJson: true,
                    scatterData: [
                        { name: '北京', value: [116.46, 39.92, 260] },
                        { name: '上海', value: [121.48, 31.22, 180] },
                        { name: '广州', value: [113.23, 23.16, 140] },
                        { name: '深圳', value: [114.07, 22.62, 120] },
                        { name: '成都', value: [104.06, 30.67, 95] },
                        { name: '杭州', value: [120.19, 30.26, 88] },
                    ],
                    bubbleSizeRange: [8, 40],
                },
            },
            {
                type: 'map-chart',
                name: '流向地图',
                icon: '✈️',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '流向地图',
                    mapScope: 'china',
                    mapMode: 'flow',
                    usePresetGeoJson: true,
                    showFlowEffect: true,
                    flowData: [
                        { from: { name: '北京', coord: [116.46, 39.92] }, to: { name: '上海', coord: [121.48, 31.22] }, value: 100 },
                        { from: { name: '北京', coord: [116.46, 39.92] }, to: { name: '广州', coord: [113.23, 23.16] }, value: 80 },
                        { from: { name: '上海', coord: [121.48, 31.22] }, to: { name: '成都', coord: [104.06, 30.67] }, value: 60 },
                        { from: { name: '广州', coord: [113.23, 23.16] }, to: { name: '杭州', coord: [120.19, 30.26] }, value: 45 },
                    ],
                },
            },
            {
                type: 'map-chart',
                name: '热力地图',
                icon: '🔥',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '热力地图',
                    mapScope: 'china',
                    mapMode: 'heatmap',
                    usePresetGeoJson: true,
                    heatmapData: [
                        [116.46, 39.92, 100], [121.48, 31.22, 85], [113.23, 23.16, 72],
                        [114.07, 22.62, 68], [104.06, 30.67, 55], [120.19, 30.26, 50],
                        [108.95, 34.27, 42], [106.55, 29.56, 38], [118.78, 32.04, 35],
                        [117.00, 36.65, 30], [113.65, 34.76, 28], [114.30, 30.60, 25],
                    ],
                    heatmapRadius: 20,
                },
            },
            {
                type: 'map-chart',
                name: '散点地图',
                icon: '📍',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '散点地图',
                    mapScope: 'china',
                    mapMode: 'scatter',
                    usePresetGeoJson: true,
                    scatterData: [
                        { name: '北京', value: [116.46, 39.92, 1] },
                        { name: '上海', value: [121.48, 31.22, 1] },
                        { name: '广州', value: [113.23, 23.16, 1] },
                        { name: '深圳', value: [114.07, 22.62, 1] },
                        { name: '成都', value: [104.06, 30.67, 1] },
                        { name: '武汉', value: [114.30, 30.60, 1] },
                        { name: '杭州', value: [120.19, 30.26, 1] },
                        { name: '南京', value: [118.78, 32.04, 1] },
                    ],
                    bubbleSizeRange: [6, 6],
                },
            },
            {
                type: 'sankey-chart',
                name: '桑基图',
                icon: '🌊',
                defaultWidth: 520,
                defaultHeight: 360,
                defaultConfig: {
                    title: '桑基图',
                    nodes: [
                        { name: '来源A' }, { name: '来源B' }, { name: '来源C' },
                        { name: '中间1' }, { name: '中间2' },
                        { name: '目标X' }, { name: '目标Y' },
                    ],
                    links: [
                        { source: '来源A', target: '中间1', value: 30 },
                        { source: '来源A', target: '中间2', value: 20 },
                        { source: '来源B', target: '中间1', value: 25 },
                        { source: '来源C', target: '中间2', value: 35 },
                        { source: '中间1', target: '目标X', value: 40 },
                        { source: '中间1', target: '目标Y', value: 15 },
                        { source: '中间2', target: '目标X', value: 20 },
                        { source: '中间2', target: '目标Y', value: 35 },
                    ],
                },
            },
            {
                type: 'heatmap-chart',
                name: '热力图',
                icon: '🟥',
                defaultWidth: 480,
                defaultHeight: 360,
                defaultConfig: {
                    title: '热力图',
                    xAxisData: ['周一', '周二', '周三', '周四', '周五'],
                    yAxisData: ['早上', '下午', '晚上'],
                    data: [
                        [0, 0, 5], [1, 0, 7], [2, 0, 3], [3, 0, 8], [4, 0, 2],
                        [0, 1, 9], [1, 1, 4], [2, 1, 6], [3, 1, 3], [4, 1, 7],
                        [0, 2, 2], [1, 2, 8], [2, 2, 5], [3, 2, 1], [4, 2, 9],
                    ],
                },
            },
            {
                type: 'graph-chart',
                name: '关系图',
                icon: '🔗',
                defaultWidth: 480,
                defaultHeight: 400,
                defaultConfig: {
                    title: '关系图',
                    nodes: [
                        { name: '节点A', value: 10 },
                        { name: '节点B', value: 8 },
                        { name: '节点C', value: 6 },
                        { name: '节点D', value: 4 },
                    ],
                    links: [
                        { source: '节点A', target: '节点B' },
                        { source: '节点A', target: '节点C' },
                        { source: '节点B', target: '节点D' },
                        { source: '节点C', target: '节点D' },
                    ],
                },
            },
            {
                type: 'candlestick-chart',
                name: 'K线图',
                icon: '📉',
                defaultWidth: 520,
                defaultHeight: 340,
                defaultConfig: {
                    title: 'K线图',
                    xAxisData: ['2026-01', '2026-02', '2026-03', '2026-04', '2026-05', '2026-06'],
                    data: [
                        [20, 34, 10, 38],
                        [40, 35, 30, 50],
                        [31, 38, 33, 44],
                        [38, 15, 5, 42],
                        [20, 30, 18, 35],
                        [25, 42, 22, 48],
                    ],
                },
            },
            {
                type: 'boxplot-chart',
                name: '箱线图',
                icon: '📦',
                defaultWidth: 420,
                defaultHeight: 320,
                defaultConfig: {
                    title: '箱线图',
                    xAxisData: ['类别A', '类别B', '类别C'],
                    data: [
                        [850, 940, 955, 980, 1070],
                        [760, 800, 845, 885, 960],
                        [520, 600, 620, 660, 740],
                    ],
                },
            },
            {
                type: 'parallel-chart',
                name: '平行坐标',
                icon: '📐',
                defaultWidth: 520,
                defaultHeight: 340,
                defaultConfig: {
                    title: '平行坐标',
                    dimensions: ['指标A', '指标B', '指标C', '指标D'],
                    data: [
                        [1, 55, 9, 56],
                        [2, 25, 11, 21],
                        [3, 56, 7, 63],
                        [4, 33, 7, 43],
                    ],
                },
            },
            {
                type: 'calendar-chart',
                name: '日历热力图',
                icon: '📅',
                defaultWidth: 520,
                defaultHeight: 220,
                defaultConfig: {
                    title: '日历热力图',
                    range: '2026',
                    data: [
                        ['2026-01-01', 120], ['2026-02-14', 200], ['2026-03-08', 150],
                        ['2026-04-01', 80], ['2026-05-01', 260], ['2026-06-15', 180],
                    ],
                },
            },
            {
                type: 'tree-chart',
                name: '树图',
                icon: '🌳',
                defaultWidth: 480,
                defaultHeight: 400,
                defaultConfig: {
                    title: '树图',
                    data: {
                        name: '根节点',
                        children: [
                            { name: '分支A', children: [{ name: '叶子1' }, { name: '叶子2' }] },
                            { name: '分支B', children: [{ name: '叶子3' }, { name: '叶子4' }] },
                        ],
                    },
                },
            },
            {
                type: 'themeRiver-chart',
                name: '主题河流',
                icon: '🏞️',
                defaultWidth: 520,
                defaultHeight: 300,
                defaultConfig: {
                    title: '主题河流',
                    data: [
                        ['2026/01', 10, '系列A'], ['2026/02', 20, '系列A'], ['2026/03', 30, '系列A'],
                        ['2026/01', 20, '系列B'], ['2026/02', 15, '系列B'], ['2026/03', 25, '系列B'],
                        ['2026/01', 15, '系列C'], ['2026/02', 25, '系列C'], ['2026/03', 10, '系列C'],
                    ],
                },
            },
            {
                type: 'pictorialBar-chart',
                name: '象形柱图',
                icon: '🏛️',
                defaultWidth: 420,
                defaultHeight: 320,
                defaultConfig: {
                    title: '象形柱图',
                    xAxisData: ['类别A', '类别B', '类别C', '类别D'],
                    data: [120, 200, 150, 80],
                    symbol: 'roundRect',
                },
            },
            // ---- P2/P3 扩展图表 ----
            {
                type: 'effectScatter-chart',
                name: '涟漪散点',
                icon: '💧',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    title: '涟漪散点',
                    data: [[20, 30, 15], [40, 60, 20], [60, 40, 12], [80, 70, 18]],
                    symbolSize: 14,
                    rippleScale: 2.5,
                },
            },
            {
                type: 'lines-chart',
                name: '飞线（ECharts）',
                icon: '✈️',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '轨迹',
                    data: [
                        { coords: [[20, 30], [80, 60]] },
                        { coords: [[30, 60], [70, 20]] },
                        { coords: [[50, 20], [50, 80]] },
                    ],
                    effectShow: true,
                    trailLength: 0.6,
                    lineWidth: 2,
                },
            },
            {
                type: 'bar-racing-chart',
                name: '动态排序柱',
                icon: '🏁',
                defaultWidth: 520,
                defaultHeight: 360,
                defaultConfig: {
                    title: '动态排名',
                    series: [
                        { name: 'A', data: [10, 20, 35, 55] },
                        { name: 'B', data: [12, 30, 40, 48] },
                        { name: 'C', data: [8, 18, 30, 52] },
                        { name: 'D', data: [15, 22, 28, 40] },
                    ],
                    categories: ['T1', 'T2', 'T3', 'T4'],
                    topN: 10,
                },
            },
            {
                type: 'polar-line-chart',
                name: '极坐标折线',
                icon: '🔘',
                defaultWidth: 400,
                defaultHeight: 400,
                defaultConfig: {
                    title: '极坐标折线',
                    series: [{ name: '系列1', data: [80, 60, 70, 50, 90, 40, 65] }],
                    categories: ['A', 'B', 'C', 'D', 'E', 'F', 'G'],
                    polarRadius: 160,
                },
            },
            {
                type: 'polar-bar-chart',
                name: '极坐标柱',
                icon: '⭕',
                defaultWidth: 400,
                defaultHeight: 400,
                defaultConfig: {
                    title: '极坐标柱',
                    series: [{ name: '系列1', data: [8, 4, 3, 5, 6] }],
                    categories: ['A', 'B', 'C', 'D', 'E'],
                    polarRadius: 160,
                },
            },
            {
                type: 'liquidFill-chart',
                name: '水球图',
                icon: '🌊',
                defaultWidth: 320,
                defaultHeight: 320,
                defaultConfig: {
                    title: '完成率',
                    value: 0.68,
                    values: [0.68, 0.55],
                    shape: 'circle',
                    labelFontSize: 28,
                },
            },
            {
                type: 'bar3D-chart',
                name: '3D 柱状图',
                icon: '📦',
                defaultWidth: 520,
                defaultHeight: 400,
                defaultConfig: {
                    title: '3D 柱状',
                    rows: [
                        [0, 0, 10], [1, 0, 20], [2, 0, 30],
                        [0, 1, 15], [1, 1, 25], [2, 1, 35],
                        [0, 2, 20], [1, 2, 30], [2, 2, 45],
                    ],
                    visualMapMax: 50,
                },
            },
            {
                type: 'scatter3D-chart',
                name: '3D 散点图',
                icon: '✨',
                defaultWidth: 520,
                defaultHeight: 400,
                defaultConfig: {
                    title: '3D 散点',
                    rows: [
                        [10, 20, 30, 5], [15, 25, 35, 8], [20, 30, 40, 12],
                        [25, 35, 45, 16], [30, 40, 50, 20],
                    ],
                    symbolSize: 12,
                    visualMapMax: 30,
                },
            },
            {
                type: 'line3D-chart',
                name: '3D 曲线',
                icon: '〰️',
                defaultWidth: 520,
                defaultHeight: 400,
                defaultConfig: {
                    title: '3D 曲线',
                    data: Array.from({ length: 60 }, (_, i) => {
                        const t = i / 60;
                        return [
                            Math.cos(t * Math.PI * 4) * 10,
                            Math.sin(t * Math.PI * 4) * 10,
                            t * 20,
                        ];
                    }),
                },
            },
            {
                type: 'surface-chart',
                name: '3D 曲面',
                icon: '🌐',
                defaultWidth: 520,
                defaultHeight: 400,
                defaultConfig: {
                    title: '3D 曲面',
                    data: (() => {
                        const out = [];
                        for (let x = -Math.PI; x < Math.PI; x += 0.2) {
                            for (let y = -Math.PI; y < Math.PI; y += 0.2) {
                                out.push([x, y, Math.sin(x) * Math.cos(y)]);
                            }
                        }
                        return out;
                    })(),
                    visualMapMin: -1,
                    visualMapMax: 1,
                },
            },
            {
                type: 'map3D-chart',
                name: '3D 地图',
                icon: '🗺️',
                defaultWidth: 600,
                defaultHeight: 440,
                defaultConfig: {
                    title: '3D 地图',
                    mapName: 'china',
                    mapScope: 'china',
                    data: [
                        { name: '北京市', value: 120 },
                        { name: '上海市', value: 100 },
                        { name: '广东省', value: 85 },
                    ],
                    visualMapMax: 150,
                },
            },
        ],
    },
    {
        name: '边框',
        icon: '🔲',
        items: [
            {
                type: 'border-box',
                name: '边框1',
                icon: '🔲',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 1,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框2',
                icon: '🔳',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 2,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框3',
                icon: '🔲',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 3,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框4',
                icon: '🔳',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 4,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框5',
                icon: '🔲',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 5,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框6',
                icon: '🔳',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 6,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框7',
                icon: '🔲',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 7,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'border-box',
                name: '边框8',
                icon: '🔳',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    boxType: 8,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
        ],
    },
    {
        name: '装饰',
        icon: '✨',
        items: [
            {
                type: 'decoration',
                name: '装饰1',
                icon: '💠',
                defaultWidth: 200,
                defaultHeight: 60,
                defaultConfig: {
                    decorationType: 1,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰2',
                icon: '💎',
                defaultWidth: 200,
                defaultHeight: 60,
                defaultConfig: {
                    decorationType: 2,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰3',
                icon: '✨',
                defaultWidth: 250,
                defaultHeight: 40,
                defaultConfig: {
                    decorationType: 3,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰4',
                icon: '⭐',
                defaultWidth: 200,
                defaultHeight: 60,
                defaultConfig: {
                    decorationType: 4,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰5',
                icon: '🌟',
                defaultWidth: 300,
                defaultHeight: 50,
                defaultConfig: {
                    decorationType: 5,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰6',
                icon: '💫',
                defaultWidth: 300,
                defaultHeight: 40,
                defaultConfig: {
                    decorationType: 6,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰8',
                icon: '🔷',
                defaultWidth: 300,
                defaultHeight: 60,
                defaultConfig: {
                    decorationType: 8,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
            {
                type: 'decoration',
                name: '装饰10',
                icon: '🔶',
                defaultWidth: 200,
                defaultHeight: 60,
                defaultConfig: {
                    decorationType: 10,
                    color: ['#6586ec', '#2cf7fe'],
                },
            },
        ],
    },
    {
        name: '数据展示',
        icon: '📋',
        items: [
            {
                type: 'number-card',
                name: '指标卡',
                icon: '🔢',
                defaultWidth: 200,
                defaultHeight: 120,
                defaultConfig: {
                    title: '总销售额',
                    value: 128456,
                    prefix: '¥',
                    suffix: '',
                    precision: 0,
                },
            },
            {
                // 收编入 table 组件的 renderMode='scroll' 模式，不再暴露独立 scroll-board 入口。
                // 历史大屏中 type='scroll-board' 的组件仍然兼容渲染（ComponentRenderer/TableRenderer 保留分支）。
                type: 'table',
                name: '轮播表',
                icon: '📜',
                defaultWidth: 400,
                defaultHeight: 250,
                defaultConfig: {
                    renderMode: 'scroll',
                    header: ['列1', '列2', '列3'],
                    data: [
                        ['行1-1', '行1-2', '行1-3'],
                        ['行2-1', '行2-2', '行2-3'],
                        ['行3-1', '行3-2', '行3-3'],
                        ['行4-1', '行4-2', '行4-3'],
                        ['行5-1', '行5-2', '行5-3'],
                    ],
                    rowNum: 5,
                    headerBGC: '#00BAFF',
                    oddRowBGC: '#0A2732',
                    evenRowBGC: '#003B51',
                    waitTime: 2000,
                },
            },
            {
                type: 'table',
                name: '数据表',
                icon: '🗂️',
                defaultWidth: 480,
                defaultHeight: 280,
                defaultConfig: {
                    header: ['列1', '列2', '列3'],
                    data: [
                        ['行1-1', '行1-2', '行1-3'],
                        ['行2-1', '行2-2', '行2-3'],
                        ['行3-1', '行3-2', '行3-3'],
                    ],
                    enableSort: true,
                    enablePagination: true,
                    pageSize: 10,
                    freezeHeader: true,
                    freezeFirstColumn: false,
                    conditionalFormatting: [],
                    headerColor: '#e5e7eb',
                    headerBackground: '#64748b',
                    bodyColor: '#d1d5db',
                    bodyBackground: 'transparent',
                    borderColor: '#94a3b8',
                    fontSize: 13,
                },
            },
            {
                type: 'scroll-ranking',
                name: '排行榜',
                icon: '🏆',
                defaultWidth: 300,
                defaultHeight: 250,
                defaultConfig: {
                    data: [
                        { name: '周口', value: 55 },
                        { name: '南阳', value: 120 },
                        { name: '西峡', value: 78 },
                        { name: '驻马店', value: 66 },
                        { name: '新乡', value: 80 },
                    ],
                    rowNum: 5,
                    waitTime: 2000,
                },
            },
            {
                type: 'water-level',
                name: '水位图',
                icon: '💧',
                defaultWidth: 200,
                defaultHeight: 200,
                defaultConfig: {
                    value: 65,
                    shape: 'round',
                },
            },
            {
                type: 'digital-flop',
                name: '数字翻牌',
                icon: '🔄',
                defaultWidth: 200,
                defaultHeight: 80,
                defaultConfig: {
                    number: [100],
                    content: '{nt}',
                    style: {
                        fontSize: 30,
                        fill: '#3de7c9',
                    },
                },
            },
            {
                type: 'percent-pond',
                name: '进度池',
                icon: '📊',
                defaultWidth: 200,
                defaultHeight: 100,
                defaultConfig: {
                    value: 66,
                    borderWidth: 3,
                    borderRadius: 5,
                    colors: ['#3de7c9', '#00baff'],
                },
            },
            {
                type: 'progress-bar',
                name: '进度条',
                icon: '📏',
                defaultWidth: 300,
                defaultHeight: 40,
                defaultConfig: {
                    value: 75,
                    showLabel: true,
                },
            },
        ],
    },
    {
        name: '文本',
        icon: '📝',
        items: [
            {
                type: 'title',
                name: '标题',
                icon: '🔤',
                defaultWidth: 300,
                defaultHeight: 60,
                defaultConfig: {
                    text: '大屏标题',
                    fontSize: 32,
                    fontWeight: 'bold',
                    color: '#ffffff',
                    textAlign: 'center',
                },
            },
            {
                type: 'datetime',
                name: '日期时间',
                icon: '🕐',
                defaultWidth: 200,
                defaultHeight: 40,
                defaultConfig: {
                    format: 'YYYY-MM-DD HH:mm:ss',
                    fontSize: 16,
                    color: '#ffffff',
                },
            },
            {
                type: 'markdown-text',
                name: 'Markdown',
                icon: '📄',
                defaultWidth: 420,
                defaultHeight: 220,
                defaultConfig: {
                    markdown: '# 标题\n\n- 要点 1\n- 要点 2\n\n[查看详情](https://example.com)',
                    fontSize: 14,
                    color: '#e2e8f0',
                    lineHeight: 1.6,
                },
            },
            {
                type: 'richtext',
                name: '富文本',
                icon: '📝',
                defaultWidth: 420,
                defaultHeight: 220,
                defaultConfig: {
                    content: '<h2 style="color:#e2e8f0">标题</h2><p style="color:#94a3b8">在此编辑内容，支持<strong>粗体</strong>、<em>斜体</em>、<u>下划线</u>等格式。</p>',
                    padding: 12,
                    verticalAlign: 'top',
                    overflow: 'hidden',
                },
            },
            {
                type: 'marquee',
                name: '跑马灯',
                icon: '📢',
                defaultWidth: 420,
                defaultHeight: 56,
                defaultConfig: {
                    text: 'DTS 实时播报：数据接入稳定，任务运行正常，模型服务在线。',
                    speed: 40,
                    color: '#e2e8f0',
                    fontSize: 15,
                    backgroundColor: 'rgba(15,23,42,0.45)',
                },
            },
            {
                type: 'countdown',
                name: '倒计时',
                icon: '⏳',
                defaultWidth: 320,
                defaultHeight: 88,
                defaultConfig: {
                    title: '发布倒计时',
                    targetTime: "2026-11-12T00:00:00.000Z",
                    targetVariableKey: '',
                    showDays: true,
                    color: '#e2e8f0',
                    accentColor: '#22d3ee',
                },
            },
            {
                type: 'carousel',
                name: '轮播卡片',
                icon: '🧭',
                defaultWidth: 420,
                defaultHeight: 160,
                defaultConfig: {
                    title: '业务轮播',
                    itemSourceMode: 'auto',
                    items: [
                        '设备在线率 99.2%',
                        '昨日新增告警 6 条',
                        '当日产线节拍达成 98.7%',
                    ],
                    intervalSeconds: 4,
                    autoPlay: true,
                    dataItemField: '',
                    showDots: true,
                    showControls: true,
                    pauseOnHover: true,
                    color: '#e2e8f0',
                    titleColor: '#94a3b8',
                    fontSize: 24,
                    backgroundColor: 'rgba(15,23,42,0.5)',
                },
            },
            {
                type: 'tab-switcher',
                name: 'Tab切换',
                icon: '🗂️',
                defaultWidth: 420,
                defaultHeight: 52,
                defaultConfig: {
                    label: '维度切换',
                    variableKey: 'tabKey',
                    options: [
                        { label: '总览', value: 'overview' },
                        { label: '产线', value: 'line' },
                        { label: '设备', value: 'device' },
                    ],
                    optionSourceMode: 'manual',
                    dataOptionLabelField: '',
                    dataOptionValueField: '',
                    dataOptionMax: 100,
                    defaultValue: 'overview',
                    compact: false,
                    inactiveTextColor: '#94a3b8',
                    inactiveBackgroundColor: '#0f172a',
                    activeTextColor: '#0f172a',
                    activeBackgroundColor: '#38bdf8',
                },
            },
        ],
    },
    {
        name: '企业组件',
        icon: '🏢',
        items: [
            {
                type: 'section-panel',
                name: '区域面板',
                icon: '📐',
                defaultWidth: 480,
                defaultHeight: 340,
                defaultConfig: {
                    title: '数据概览',
                    titleIcon: '',
                    titleAlign: 'left',
                    showHeader: true,
                    headerHeight: 36,
                    headerBackground: 'transparent',
                    borderStyle: 'solid',
                    borderColor: ['rgba(148, 163, 184, 0.2)'],
                    borderWidth: 1,
                    borderRadius: 12,
                    backgroundColor: 'rgba(30, 41, 59, 0.85)',
                    backdropBlur: 0,
                    shadow: 'subtle',
                    padding: 16,
                },
            },
            {
                type: 'section-panel',
                name: '渐变边框面板',
                icon: '🔲',
                defaultWidth: 480,
                defaultHeight: 340,
                defaultConfig: {
                    title: '趋势分析',
                    titleIcon: '📈',
                    titleAlign: 'left',
                    showHeader: true,
                    headerHeight: 36,
                    headerBackground: 'transparent',
                    borderStyle: 'gradient',
                    borderColor: ['#3b82f6', '#06b6d4'],
                    borderWidth: 1,
                    borderRadius: 12,
                    backgroundColor: 'rgba(30, 41, 59, 0.85)',
                    backdropBlur: 4,
                    shadow: 'medium',
                    padding: 16,
                },
            },
            {
                type: 'section-panel',
                name: '发光面板',
                icon: '✨',
                defaultWidth: 480,
                defaultHeight: 340,
                defaultConfig: {
                    title: '核心指标',
                    titleIcon: '🎯',
                    titleAlign: 'left',
                    showHeader: true,
                    headerHeight: 36,
                    headerBackground: 'transparent',
                    borderStyle: 'glow',
                    borderColor: ['#3b82f6'],
                    borderWidth: 1,
                    borderRadius: 12,
                    backgroundColor: 'rgba(15, 23, 42, 0.9)',
                    backdropBlur: 8,
                    shadow: 'strong',
                    padding: 16,
                },
            },
            {
                type: 'stat-card',
                name: '统计卡片',
                icon: '📊',
                defaultWidth: 240,
                defaultHeight: 100,
                defaultConfig: {
                    title: '总访问量',
                    value: '128,430',
                    suffix: '次',
                    trend: 'up',
                    trendValue: '+12.5%',
                    icon: '📈',
                    accentColor: '#3b82f6',
                    showAccentBar: true,
                    borderRadius: 10,
                    shadow: 'subtle',
                },
            },
            {
                type: 'stat-card',
                name: '成功指标卡',
                icon: '✅',
                defaultWidth: 240,
                defaultHeight: 100,
                defaultConfig: {
                    title: '完成率',
                    value: '96.8',
                    suffix: '%',
                    trend: 'up',
                    trendValue: '+3.2%',
                    icon: '✅',
                    accentColor: '#059669',
                    showAccentBar: true,
                    borderRadius: 10,
                    shadow: 'subtle',
                },
            },
            {
                type: 'stat-card',
                name: '预警指标卡',
                icon: '⚠️',
                defaultWidth: 240,
                defaultHeight: 100,
                defaultConfig: {
                    title: '超期任务',
                    value: '7',
                    suffix: '项',
                    trend: 'down',
                    trendValue: '-2',
                    icon: '⚠️',
                    accentColor: '#dc2626',
                    showAccentBar: true,
                    borderRadius: 10,
                    shadow: 'subtle',
                },
            },
            {
                type: 'divider',
                name: '水平分隔线',
                icon: '━',
                defaultWidth: 400,
                defaultHeight: 20,
                defaultConfig: {
                    direction: 'horizontal',
                    lineStyle: 'solid',
                    lineColor: 'rgba(148, 163, 184, 0.3)',
                    lineWidth: 1,
                },
            },
            {
                type: 'divider',
                name: '渐变分隔线',
                icon: '🌈',
                defaultWidth: 400,
                defaultHeight: 20,
                defaultConfig: {
                    direction: 'horizontal',
                    lineStyle: 'gradient',
                    lineColor: 'rgba(148, 163, 184, 0.3)',
                    lineWidth: 2,
                    gradientColors: ['transparent', '#3b82f6', 'transparent'],
                },
            },
            {
                type: 'divider',
                name: '垂直分隔线',
                icon: '┃',
                defaultWidth: 20,
                defaultHeight: 300,
                defaultConfig: {
                    direction: 'vertical',
                    lineStyle: 'solid',
                    lineColor: 'rgba(148, 163, 184, 0.3)',
                    lineWidth: 1,
                },
            },
        ],
    },
    {
        name: '形状容器',
        icon: '⬛',
        items: [
            {
                type: 'shape',
                name: '基础形状',
                icon: '🔷',
                defaultWidth: 240,
                defaultHeight: 140,
                defaultConfig: {
                    shapeType: 'rect',
                    fillColor: 'rgba(59, 130, 246, 0.2)',
                    borderColor: '#60a5fa',
                    borderWidth: 2,
                    radius: 8,
                },
            },
            {
                type: 'container',
                name: '容器框',
                icon: '🗂️',
                defaultWidth: 520,
                defaultHeight: 320,
                defaultConfig: {
                    title: '业务容器',
                    backgroundColor: 'rgba(15, 23, 42, 0.35)',
                    borderColor: 'rgba(148, 163, 184, 0.35)',
                    borderWidth: 1,
                    radius: 10,
                    titleColor: '#e2e8f0',
                    padding: 12,
                },
            },
        ],
    },
    {
        name: '筛选器',
        icon: '🎛️',
        items: [
            {
                type: 'filter-input',
                name: '输入筛选',
                icon: '⌨️',
                defaultWidth: 260,
                defaultHeight: 54,
                defaultConfig: {
                    label: '关键词',
                    variableKey: 'keyword',
                    placeholder: '请输入关键词',
                    debounceMs: 300,
                },
            },
            {
                type: 'filter-select',
                name: '下拉筛选',
                icon: '🔽',
                defaultWidth: 260,
                defaultHeight: 54,
                defaultConfig: {
                    label: '地区',
                    variableKey: 'region',
                    options: ['华北', '华东', '华南'],
                    optionSourceMode: 'manual',
                    dataOptionLabelField: '',
                    dataOptionValueField: '',
                    dataOptionMax: 200,
                    placeholder: '请选择地区',
                },
            },
            {
                type: 'filter-date-range',
                name: '日期筛选',
                icon: '📅',
                defaultWidth: 320,
                defaultHeight: 72,
                defaultConfig: {
                    label: '日期区间',
                    startKey: 'startDate',
                    endKey: 'endDate',
                },
            },
        ],
    },
    {
        name: '媒体',
        icon: '🖼️',
        items: [
            {
                type: 'image',
                name: '图片',
                icon: '🖼️',
                defaultWidth: 300,
                defaultHeight: 200,
                defaultConfig: {
                    src: '',
                    fit: 'cover',
                },
            },
            {
                type: 'video',
                name: '视频',
                icon: '🎬',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    src: '',
                    autoplay: true,
                    loop: true,
                    muted: true,
                },
            },
            {
                type: 'iframe',
                name: 'iframe',
                icon: '🌐',
                defaultWidth: 400,
                defaultHeight: 300,
                defaultConfig: {
                    src: '',
                },
            },
        ],
    },
    {
        name: '3D 可视化',
        icon: '🌐',
        items: [
            {
                type: 'globe-chart',
                name: '3D 地球',
                icon: '🌍',
                defaultWidth: 600,
                defaultHeight: 600,
                defaultConfig: {
                    baseTexture: 'earth-blue',
                    autoRotate: true,
                    rotateSpeed: 2,
                    scatterData: [],
                    flowData: [],
                },
            },
            {
                type: 'bar3d-chart',
                name: '3D 柱状图',
                icon: '📊',
                defaultWidth: 500,
                defaultHeight: 400,
                defaultConfig: {
                    xAxisData: ['Mon', 'Tue', 'Wed', 'Thu', 'Fri'],
                    yAxisData: ['A', 'B', 'C'],
                    data: [[0, 0, 5], [1, 0, 3], [2, 0, 8], [0, 1, 4], [1, 1, 6]],
                    colorRange: ['#3b82f6', '#ef4444'],
                    viewAngle: 25,
                },
            },
            {
                type: 'scatter3d-chart',
                name: '3D 散点图',
                icon: '🫧',
                defaultWidth: 500,
                defaultHeight: 400,
                defaultConfig: {
                    data: [[1, 2, 3], [4, 5, 6], [7, 8, 9], [2, 4, 6], [3, 6, 9]],
                    pointSize: 8,
                    colorField: 'z',
                    colorRange: ['#3b82f6', '#ef4444'],
                },
            },
        ],
    },
];



// ---------------------------------------------------------------------------
// Shared field sets for ECharts-based charts
// ---------------------------------------------------------------------------

/** Common fields present on virtually every ECharts chart component. */
const ECHARTS_COMMON_FIELDS = [
    { key: 'title',           label: '标题',     type: 'text',        group: 'chart' },
    { key: 'titleColor',      label: '标题颜色', type: 'color',       group: 'chart', themeTokenKey: 'textPrimary' },
    { key: 'titleFontSize',   label: '标题字号', type: 'number',      group: 'chart', min: 10, max: 48, defaultValue: 16 },
    { key: 'backgroundColor', label: '背景色',   type: 'color',       group: 'appearance', themeTokenKey: 'cardBackground' },
    { key: 'legend',         label: '图例',     type: 'legend-config', group: 'chart' },
    { key: 'seriesColors',   label: '系列颜色', type: 'color-array', group: 'chart', themeTokenKey: 'echarts.colorPalette' },
    { key: 'tooltip',        label: '提示框',   type: 'json',        group: 'advanced' },
    { key: 'markLines',      label: '标记线',   type: 'json',        group: 'advanced' },
    { key: 'animation',      label: '动画',     type: 'boolean',     group: 'behavior', defaultValue: true },
    {
        key: 'animationDuration',
        label: '动画时长(ms)',
        type: 'number',
        group: 'behavior',
        min: 0,
        max: 5000,
        step: 100,
        defaultValue: 1000,
        showIf: (config) => config.animation !== false,
    },
    {
        key: 'seriesLabelPosition',
        label: '标签位置',
        type: 'select',
        group: 'chart',
        options: [
            { label: '自动', value: 'auto' },
            { label: '外侧', value: 'outside' },
            { label: '内侧', value: 'inside' },
            { label: '隐藏', value: 'none' },
        ],
        defaultValue: 'auto',
    },
    {
        key: 'seriesLabelFontSize',
        label: '标签字号',
        type: 'number',
        group: 'chart',
        min: 10,
        max: 28,
        step: 1,
        defaultValue: 12,
        showIf: (config) => String(config.seriesLabelPosition ?? 'auto') !== 'none',
    },
    // Chart body padding overrides — let users precisely tune space around the plot area,
    // useful when legend position makes chart body sit too far from legend.
    { key: 'chartPaddingTop',    label: '图形上边距',   type: 'number', group: 'layout', min: 0, max: 300, step: 2, placeholder: '自动' },
    { key: 'chartPaddingRight',  label: '图形右边距',   type: 'number', group: 'layout', min: 0, max: 300, step: 2, placeholder: '自动' },
    { key: 'chartPaddingBottom', label: '图形下边距',   type: 'number', group: 'layout', min: 0, max: 300, step: 2, placeholder: '自动' },
    { key: 'chartPaddingLeft',   label: '图形左边距',   type: 'number', group: 'layout', min: 0, max: 300, step: 2, placeholder: '自动' },
];

/** Extra fields for axis-based charts (line, bar, scatter, combo, waterfall). */
const AXIS_CHART_FIELDS = [
    { key: 'xAxis', label: 'X 轴', type: 'axis-config', group: 'chart' },
    { key: 'yAxis', label: 'Y 轴', type: 'axis-config', group: 'chart' },
    // Series-value label strategy. ComponentRenderer.tsx already implements the
    // density-aware "auto" branch (see axisSeriesLabelAutoHide / resolvedAxisSeriesLabelStrategy);
    // this field just exposes the switch in the editor. "auto" is the requested
    // "show when bars are sparse, hide when crowded" behaviour.
    {
        key: 'axisSeriesLabelStrategy',
        label: '数值标签',
        type: 'select',
        group: 'chart',
        options: [
            { label: '自动（密集时隐藏）', value: 'auto' },
            { label: '全部显示',           value: 'all' },
            { label: '仅首个系列',         value: 'first' },
            { label: '关闭',               value: 'none' },
        ],
        defaultValue: 'auto',
    },
    // Optional override for the auto-computed label step (every Nth category).
    // Leave blank to defer to the renderer's auto algorithm.
    {
        key: 'axisSeriesLabelStep',
        label: '标签间隔',
        type: 'number',
        group: 'chart',
        min: 1,
        max: 50,
        step: 1,
        placeholder: '自动',
        showIf: (config) => String(config.axisSeriesLabelStrategy ?? 'auto') !== 'none',
    },
];



// ---------------------------------------------------------------------------
// Basic component schemas — 14 components rendered by BasicRenderer
// ---------------------------------------------------------------------------

const titleSchema = {
    type: 'title',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography],
    fields: [
        { key: 'text',       label: '文本内容', type: 'text',        group: 'content' },
        { key: 'fontSize',   label: '字号（固定）', type: 'number',      group: 'typography', min: 10, max: 120, defaultValue: 16 },
        // v2 自适应：fontSizeRatio > 0 时启用按容器宽度缩放，覆盖固定字号
        { key: 'fontSizeRatio', label: '自适应比例',  type: 'number', group: 'typography', min: 0, max: 0.3, step: 0.005, defaultValue: 0 },
        { key: 'fontSizeMin',   label: '自适应最小值', type: 'number', group: 'typography', min: 8, max: 40, defaultValue: 14 },
        { key: 'fontSizeMax',   label: '自适应最大值', type: 'number', group: 'typography', min: 16, max: 200, defaultValue: 40 },
        { key: 'fontFamily', label: '字体',     type: 'font-family', group: 'typography' },
        { key: 'fontWeight',  label: '字重',     type: 'select',      group: 'typography', options: [
            { label: '正常', value: 'normal' },
            { label: '粗体', value: 'bold' },
            { label: '300', value: '300' },
            { label: '500', value: '500' },
            { label: '600', value: '600' },
            { label: '700', value: '700' },
        ], defaultValue: 'normal' },
        { key: 'color',      label: '颜色',     type: 'color',       group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'textAlign',  label: '对齐方式', type: 'select',      group: 'typography', options: [
            { label: '左对齐', value: 'flex-start' },
            { label: '居中',   value: 'center' },
            { label: '右对齐', value: 'flex-end' },
        ], defaultValue: 'flex-start' },
    ],
};

const numberCardSchema = {
    type: 'number-card',
    groups: [
        STANDARD_GROUPS.content,
        { key: 'metric-note', label: '指标说明', defaultOpen: false },
        STANDARD_GROUPS.typography,
        STANDARD_GROUPS.appearance,
    ],
    fields: [
        { key: 'metricNote.displayName', label: '指标名称', type: 'text', group: 'metric-note' },
        { key: 'metricNote.unit', label: '单位', type: 'text', group: 'metric-note' },
        { key: 'metricNote.definition', label: '定义', type: 'textarea', group: 'metric-note' },
        { key: 'metricNote.formula', label: '计算公式', type: 'textarea', group: 'metric-note' },
        { key: 'metricNote.scope', label: '统计范围', type: 'textarea', group: 'metric-note' },
        { key: 'metricNote.sourceTable', label: '数据来源', type: 'textarea', group: 'metric-note',
            placeholder: '填写业务可读的数据来源说明' },
        { key: 'metricNote.direction', label: '评价方向', type: 'select', group: 'metric-note', options: [
            { label: '越高越好', value: 'UP' },
            { label: '越低越好', value: 'DOWN' },
            { label: '参考值', value: 'NEUTRAL' },
        ] },
        { key: 'metricNote.thresholds.rule', label: '阈值规则', type: 'select', group: 'metric-note', options: [
            { label: '大于等于阈值时关注', value: '>' },
            { label: '小于等于阈值时关注', value: '<' },
        ] },
        { key: 'metricNote.thresholds.warning', label: '关注阈值', type: 'number', group: 'metric-note' },
        { key: 'metricNote.thresholds.critical', label: '预警阈值', type: 'number', group: 'metric-note' },
        { key: 'title',           label: '标题',       type: 'text',   group: 'content' },
        { key: 'value',           label: '数值',       type: 'number', group: 'content' },
        { key: 'prefix',          label: '前缀',       type: 'text',   group: 'content' },
        { key: 'suffix',          label: '后缀',       type: 'text',   group: 'content' },
        { key: 'titleFontSize',   label: '标题字号（固定）',   type: 'number', group: 'typography', min: 10, max: 60, defaultValue: 16 },
        { key: 'titleFontSizeRatio', label: '标题自适应比例', type: 'number', group: 'typography', min: 0, max: 0.2, step: 0.005, defaultValue: 0 },
        { key: 'titleFontSizeMin',   label: '标题自适应最小值', type: 'number', group: 'typography', min: 8,  max: 40,  defaultValue: 12 },
        { key: 'titleFontSizeMax',   label: '标题自适应最大值', type: 'number', group: 'typography', min: 12, max: 120, defaultValue: 20 },
        { key: 'titleColor',      label: '标题颜色',   type: 'color',  group: 'typography', themeTokenKey: 'numberCard.titleColor' },
        { key: 'valueFontSize',   label: '数值字号（固定）',   type: 'number', group: 'typography', min: 12, max: 120, defaultValue: 30 },
        { key: 'valueFontSizeRatio', label: '数值自适应比例', type: 'number', group: 'typography', min: 0, max: 0.4, step: 0.005, defaultValue: 0 },
        { key: 'valueFontSizeMin',   label: '数值自适应最小值', type: 'number', group: 'typography', min: 10, max: 60,  defaultValue: 16 },
        { key: 'valueFontSizeMax',   label: '数值自适应最大值', type: 'number', group: 'typography', min: 16, max: 240, defaultValue: 96 },
        { key: 'valueColor',      label: '数值颜色',   type: 'color',  group: 'typography', themeTokenKey: 'numberCard.valueColor' },
        { key: 'fontFamily',      label: '字体',       type: 'font-family', group: 'typography' },
        { key: 'backgroundColor', label: '背景色',     type: 'color',  group: 'appearance', themeTokenKey: 'numberCard.background' },
    ],
};

const markdownTextSchema = {
    type: 'markdown-text',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography],
    fields: [
        { key: 'markdown',   label: 'Markdown 内容', type: 'textarea',    group: 'content' },
        { key: 'fontSize',   label: '字号',           type: 'number',      group: 'typography', min: 10, max: 60, defaultValue: 14 },
        { key: 'fontFamily', label: '字体',           type: 'font-family', group: 'typography' },
        { key: 'color',      label: '颜色',           type: 'color',       group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'lineHeight', label: '行高',           type: 'number',      group: 'typography', min: 1, max: 3, step: 0.1, defaultValue: 1.6 },
    ],
};

const richtextSchema = {
    type: 'richtext',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.layout],
    fields: [
        { key: 'content',       label: 'HTML 内容',  type: 'textarea', group: 'content' },
        { key: 'padding',       label: '内边距',      type: 'number',   group: 'layout', min: 0, max: 100, defaultValue: 12 },
        { key: 'overflow',      label: '溢出',        type: 'select',   group: 'layout', options: [
            { label: '隐藏', value: 'hidden' },
            { label: '可见', value: 'visible' },
            { label: '滚动', value: 'scroll' },
        ], defaultValue: 'hidden' },
        { key: 'verticalAlign', label: '垂直对齐',    type: 'select',   group: 'layout', options: [
            { label: '顶部', value: 'top' },
            { label: '居中', value: 'middle' },
            { label: '底部', value: 'bottom' },
        ], defaultValue: 'top' },
    ],
};

const datetimeSchema = {
    type: 'datetime',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography],
    fields: [
        { key: 'format',     label: '格式',   type: 'text',        group: 'content', defaultValue: 'YYYY-MM-DD HH:mm:ss', placeholder: 'YYYY-MM-DD HH:mm:ss' },
        { key: 'fontSize',   label: '字号',   type: 'number',      group: 'typography', min: 10, max: 60 },
        { key: 'fontFamily', label: '字体',   type: 'font-family', group: 'typography' },
        { key: 'color',      label: '颜色',   type: 'color',       group: 'typography', themeTokenKey: 'textPrimary' },
    ],
};

const countdownSchema = {
    type: 'countdown',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'title',             label: '标题',           type: 'text',    group: 'content', defaultValue: '倒计时' },
        { key: 'targetTime',        label: '目标时间',       type: 'text',    group: 'content', placeholder: '2026-12-31T00:00:00' },
        { key: 'targetVariableKey', label: '目标时间变量',   type: 'text',    group: 'content' },
        { key: 'showDays',          label: '显示天数',       type: 'boolean', group: 'content', defaultValue: true },
        { key: 'digitFontSize',     label: '数字字号',       type: 'number',  group: 'typography', min: 12, max: 80, defaultValue: 26 },
        { key: 'labelFontSize',     label: '标签字号',       type: 'number',  group: 'typography', min: 10, max: 40, defaultValue: 12 },
        { key: 'accentColor',       label: '高亮颜色',       type: 'color',   group: 'appearance', themeTokenKey: 'accentColor' },
        { key: 'color',             label: '文字颜色',       type: 'color',   group: 'typography', themeTokenKey: 'textSecondary' },
    ],
};

const marqueeSchema = {
    type: 'marquee',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'text',            label: '滚动文本',   type: 'text',   group: 'content' },
        { key: 'speed',           label: '滚动速度(s)', type: 'number', group: 'behavior', min: 10, max: 200, defaultValue: 40 },
        { key: 'color',           label: '文字颜色',   type: 'color',  group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'fontSize',        label: '字号',       type: 'number', group: 'typography', min: 10, max: 60, defaultValue: 14 },
        { key: 'backgroundColor', label: '背景色',     type: 'color',  group: 'appearance' },
    ],
};

const carouselSchema = {
    type: 'carousel',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'title',           label: '卡片标题',   type: 'text',    group: 'content', defaultValue: '轮播卡片' },
        { key: 'items',           label: '轮播内容',   type: 'json',    group: 'content' },
        { key: 'showDots',        label: '显示指示点', type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'showControls',    label: '显示控制按钮', type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'pauseOnHover',    label: '悬停暂停',   type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'color',           label: '文字颜色',   type: 'color',   group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'titleColor',      label: '标题颜色',   type: 'color',   group: 'typography', themeTokenKey: 'textSecondary' },
        { key: 'fontSize',        label: '字号',       type: 'number',  group: 'typography', min: 12, max: 80, defaultValue: 24 },
        { key: 'backgroundColor', label: '背景色',     type: 'color',   group: 'appearance', themeTokenKey: 'cardBackground' },
        { key: 'borderRadius',    label: '圆角',       type: 'number',  group: 'appearance', min: 0, max: 40, defaultValue: 10 },
    ],
};

const tabSwitcherSchema = {
    type: 'tab-switcher',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'label',                   label: '标签文字',     type: 'text',    group: 'content', defaultValue: '切换' },
        { key: 'variableKey',             label: '绑定变量',     type: 'text',    group: 'behavior' },
        { key: 'options',                 label: 'Tab 选项',    type: 'json',    group: 'content' },
        { key: 'defaultValue',            label: '默认值',       type: 'text',    group: 'content' },
        { key: 'compact',                 label: '紧凑模式',     type: 'boolean', group: 'appearance', defaultValue: false },
        { key: 'activeTextColor',         label: '选中文字色',   type: 'color',   group: 'appearance', defaultValue: '#0f172a' },
        { key: 'activeBackgroundColor',   label: '选中背景色',   type: 'color',   group: 'appearance', defaultValue: '#38bdf8' },
        { key: 'inactiveTextColor',       label: '未选中文字色', type: 'color',   group: 'appearance', themeTokenKey: 'textSecondary' },
        { key: 'inactiveBackgroundColor', label: '未选中背景色', type: 'color',   group: 'appearance' },
    ],
};

const progressBarSchema = {
    type: 'progress-bar',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'value',       label: '进度值(%)', type: 'slider',  group: 'content', min: 0, max: 100, defaultValue: 50 },
        { key: 'showLabel',   label: '显示标签',   type: 'boolean', group: 'content', defaultValue: false },
        { key: 'trackHeight', label: '轨道高度',   type: 'number',  group: 'appearance', min: 4, max: 40, defaultValue: 12 },
    ],
};

const shapeSchema = {
    type: 'shape',
    groups: [STANDARD_GROUPS.appearance],
    fields: [
        { key: 'shapeType',   label: '形状类型', type: 'select', group: 'appearance', options: [
            { label: '矩形',   value: 'rect' },
            { label: '圆形',   value: 'circle' },
            { label: '线条',   value: 'line' },
            { label: '箭头',   value: 'arrow' },
        ], defaultValue: 'rect' },
        { key: 'fillColor',   label: '填充色',   type: 'color',  group: 'appearance', defaultValue: 'rgba(59,130,246,0.2)' },
        { key: 'borderColor', label: '边框颜色', type: 'color',  group: 'appearance', defaultValue: '#60a5fa' },
        { key: 'borderWidth', label: '边框宽度', type: 'number', group: 'appearance', min: 0, max: 20, defaultValue: 2 },
        { key: 'radius',      label: '圆角',     type: 'number', group: 'appearance', min: 0, max: 100, defaultValue: 8,
            showIf: (config) => config.shapeType !== 'line' && config.shapeType !== 'arrow' && config.shapeType !== 'circle',
        },
        { key: 'backgroundImage', label: '背景图', type: 'image-url', group: 'appearance' },
    ],
};

const containerSchema = {
    type: 'container',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'title',           label: '标题',     type: 'text',   group: 'content', defaultValue: '容器' },
        { key: 'padding',         label: '内边距',   type: 'number', group: 'appearance', min: 0, max: 60, defaultValue: 12 },
        { key: 'borderWidth',     label: '边框宽度', type: 'number', group: 'appearance', min: 0, max: 10, defaultValue: 1 },
        { key: 'borderColor',     label: '边框颜色', type: 'color',  group: 'appearance', themeTokenKey: 'cardBorder' },
        { key: 'radius',          label: '圆角',     type: 'number', group: 'appearance', min: 0, max: 40, defaultValue: 10 },
        { key: 'backgroundColor', label: '背景色',   type: 'color',  group: 'appearance', themeTokenKey: 'cardBackground' },
        { key: 'titleColor',      label: '标题颜色', type: 'color',  group: 'appearance', themeTokenKey: 'textPrimary' },
    ],
};

const imageSchema = {
    type: 'image',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'src', label: '图片地址', type: 'image-url', group: 'content' },
        // v2 默认 contain 避免变形；保留原 cover 选项给有封面需求的场景
        { key: 'fit', label: '缩放方式', type: 'select',    group: 'appearance', options: [
            { label: '包含（默认，保持比例）', value: 'contain' },
            { label: '覆盖（裁剪填满）',       value: 'cover' },
            { label: '拉伸（变形填满）',       value: 'fill' },
            { label: '原尺寸',                 value: 'none' },
            { label: '缩小至容器',             value: 'scale-down' },
        ], defaultValue: 'contain' },
        { key: 'objectPosition', label: '对齐方式', type: 'select', group: 'appearance', options: [
            { label: '居中',    value: 'center' },
            { label: '顶部',    value: 'top' },
            { label: '底部',    value: 'bottom' },
            { label: '左侧',    value: 'left' },
            { label: '右侧',    value: 'right' },
            { label: '左上',    value: 'top left' },
            { label: '右上',    value: 'top right' },
            { label: '左下',    value: 'bottom left' },
            { label: '右下',    value: 'bottom right' },
        ], defaultValue: 'center' },
    ],
};

const videoSchema = {
    type: 'video',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'src',      label: '视频地址', type: 'text',    group: 'content' },
        { key: 'autoplay', label: '自动播放', type: 'boolean', group: 'behavior', defaultValue: false },
        { key: 'loop',     label: '循环播放', type: 'boolean', group: 'behavior', defaultValue: false },
        { key: 'muted',    label: '静音',     type: 'boolean', group: 'behavior', defaultValue: false },
    ],
};

const iframeSchema = {
    type: 'iframe',
    groups: [STANDARD_GROUPS.content],
    fields: [
        { key: 'src', label: '嵌入地址', type: 'text', group: 'content' },
    ],
};

const BASIC_SCHEMAS = [
    titleSchema,
    numberCardSchema,
    markdownTextSchema,
    richtextSchema,
    datetimeSchema,
    countdownSchema,
    marqueeSchema,
    carouselSchema,
    tabSwitcherSchema,
    progressBarSchema,
    shapeSchema,
    containerSchema,
    imageSchema,
    videoSchema,
    iframeSchema,
];



// ---------------------------------------------------------------------------
// Enterprise component schemas — stat-card, section-panel, divider
// These are rendered in BasicRenderer.tsx but had NO config panel previously.
// ---------------------------------------------------------------------------

const statCardSchema = {
    type: 'stat-card',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance],
    fields: [
        // Content
        { key: 'title',          label: '标题',       type: 'text',    group: 'content', defaultValue: '指标' },
        { key: 'value',          label: '数值',       type: 'text',    group: 'content', defaultValue: '0' },
        { key: 'prefix',         label: '前缀',       type: 'text',    group: 'content' },
        { key: 'suffix',         label: '后缀',       type: 'text',    group: 'content' },
        { key: 'icon',           label: '图标',       type: 'text',    group: 'content' },
        { key: 'trend',          label: '趋势',       type: 'select',  group: 'content', options: [
            { label: '无',   value: 'none' },
            { label: '上升', value: 'up' },
            { label: '下降', value: 'down' },
        ], defaultValue: 'none' },
        { key: 'trendValue',     label: '趋势值',     type: 'text',    group: 'content' },
        // Typography
        { key: 'titleColor',     label: '标题颜色',   type: 'color',   group: 'typography', themeTokenKey: 'textSecondary' },
        { key: 'valueColor',     label: '数值颜色',   type: 'color',   group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'titleFontSize',  label: '标题字号（固定）', type: 'number', group: 'typography', min: 10, max: 60,  defaultValue: 12 },
        { key: 'valueFontSize',  label: '数值字号（固定）', type: 'number', group: 'typography', min: 12, max: 120, defaultValue: 30 },
        // v2 自适应字号（ratio > 0 时启用）
        { key: 'titleFontSizeRatio', label: '标题自适应比例', type: 'number', group: 'typography', min: 0, max: 0.15, step: 0.005, defaultValue: 0 },
        { key: 'titleFontSizeMin',   label: '标题自适应最小值', type: 'number', group: 'typography', min: 8,  max: 24,  defaultValue: 11 },
        { key: 'titleFontSizeMax',   label: '标题自适应最大值', type: 'number', group: 'typography', min: 12, max: 48,  defaultValue: 18 },
        { key: 'valueFontSizeRatio', label: '数值自适应比例', type: 'number', group: 'typography', min: 0, max: 0.3,  step: 0.005, defaultValue: 0 },
        { key: 'valueFontSizeMin',   label: '数值自适应最小值', type: 'number', group: 'typography', min: 10, max: 48,  defaultValue: 16 },
        { key: 'valueFontSizeMax',   label: '数值自适应最大值', type: 'number', group: 'typography', min: 20, max: 160, defaultValue: 64 },
        // Appearance
        { key: 'accentColor',    label: '强调色',     type: 'color',   group: 'appearance', defaultValue: '#3b82f6' },
        { key: 'showAccentBar',  label: '显示强调条', type: 'boolean', group: 'appearance', defaultValue: true },
        { key: 'borderRadius',   label: '圆角',       type: 'number',  group: 'appearance', min: 0, max: 40, defaultValue: 10 },
        { key: 'backgroundColor', label: '背景色',    type: 'color',   group: 'appearance', themeTokenKey: 'cardBackground' },
        { key: 'shadow',         label: '阴影',       type: 'select',  group: 'appearance', options: [
            { label: '无',   value: 'none' },
            { label: '轻微', value: 'subtle' },
            { label: '中等', value: 'medium' },
        ], defaultValue: 'subtle' },
    ],
};

const sectionPanelSchema = {
    type: 'section-panel',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout],
    fields: [
        // Content
        { key: 'title',            label: '标题',       type: 'text',    group: 'content' },
        { key: 'titleIcon',        label: '标题图标',   type: 'text',    group: 'content' },
        { key: 'showHeader',       label: '显示表头',   type: 'boolean', group: 'content', defaultValue: true },
        // Typography
        { key: 'titleColor',       label: '标题颜色',   type: 'color',   group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'titleAlign',       label: '标题对齐',   type: 'select',  group: 'typography', options: [
            { label: '左对齐', value: 'left' },
            { label: '居中',   value: 'center' },
        ], defaultValue: 'left' },
        // Appearance
        { key: 'borderStyle',      label: '边框样式',   type: 'select',  group: 'appearance', options: [
            { label: '实线',   value: 'solid' },
            { label: '渐变',   value: 'gradient' },
            { label: '发光',   value: 'glow' },
        ], defaultValue: 'solid' },
        { key: 'borderWidth',      label: '边框宽度',   type: 'number',  group: 'appearance', min: 0, max: 10, defaultValue: 1 },
        { key: 'borderRadius',     label: '圆角',       type: 'number',  group: 'appearance', min: 0, max: 40, defaultValue: 12 },
        { key: 'borderColor',      label: '边框颜色',   type: 'color-array', group: 'appearance' },
        { key: 'backgroundColor',  label: '背景色',     type: 'color',   group: 'appearance', defaultValue: 'rgba(30, 41, 59, 0.85)' },
        { key: 'headerBackground', label: '表头背景',   type: 'color',   group: 'appearance', defaultValue: 'transparent' },
        { key: 'shadow',           label: '阴影',       type: 'select',  group: 'appearance', options: [
            { label: '无',   value: 'none' },
            { label: '轻微', value: 'subtle' },
            { label: '中等', value: 'medium' },
            { label: '强烈', value: 'strong' },
        ], defaultValue: 'none' },
        { key: 'backdropBlur',     label: '模糊程度',   type: 'number',  group: 'appearance', min: 0, max: 30, defaultValue: 0 },
        // Layout
        { key: 'headerHeight',     label: '表头高度',   type: 'number',  group: 'layout', min: 24, max: 80, defaultValue: 36,
            showIf: (config) => config.showHeader !== false,
        },
        { key: 'padding',          label: '内边距',     type: 'number',  group: 'layout', min: 0, max: 60, defaultValue: 16 },
    ],
};

const dividerSchema = {
    type: 'divider',
    groups: [STANDARD_GROUPS.appearance],
    fields: [
        { key: 'direction',      label: '方向',     type: 'radio',       group: 'appearance', options: [
            { label: '水平', value: 'horizontal' },
            { label: '垂直', value: 'vertical' },
        ], defaultValue: 'horizontal' },
        { key: 'lineStyle',      label: '线条样式', type: 'select',      group: 'appearance', options: [
            { label: '实线', value: 'solid' },
            { label: '虚线', value: 'dashed' },
            { label: '点线', value: 'dotted' },
            { label: '渐变', value: 'gradient' },
        ], defaultValue: 'solid' },
        { key: 'lineColor',      label: '线条颜色', type: 'color',       group: 'appearance', defaultValue: 'rgba(148, 163, 184, 0.3)' },
        { key: 'lineWidth',      label: '线条宽度', type: 'number',      group: 'appearance', min: 1, max: 10, defaultValue: 1 },
        { key: 'gradientColors', label: '渐变颜色', type: 'color-array', group: 'appearance',
            showIf: (config) => config.lineStyle === 'gradient',
        },
    ],
};

const ENTERPRISE_SCHEMAS = [
    statCardSchema,
    sectionPanelSchema,
    dividerSchema,
];



// ---------------------------------------------------------------------------
// Table component schema — rendered by TableRenderer
// ---------------------------------------------------------------------------

const tableSchema = {
    type: 'table',
    groups: [
        STANDARD_GROUPS.header,
        STANDARD_GROUPS.body,
        STANDARD_GROUPS.column,
        STANDARD_GROUPS.pagination,
        STANDARD_GROUPS.appearance,
        STANDARD_GROUPS.behavior,
        STANDARD_GROUPS.advanced,
    ],
    fields: [
        // Header group
        { key: 'headerBackground', label: '表头背景',   type: 'color',  group: 'header', defaultValue: 'rgba(148, 163, 184, 0.16)' },
        { key: 'headerColor',      label: '表头文字色', type: 'color',  group: 'header', themeTokenKey: 'textPrimary' },
        { key: 'headerFontSize',   label: '表头字号',   type: 'number', group: 'header', min: 10, max: 30, defaultValue: 16 },
        // Body group
        { key: 'bodyColor',          label: '数据文字色',   type: 'color',  group: 'body', themeTokenKey: 'textSecondary' },
        { key: 'bodyBackground',     label: '数据行背景',   type: 'color',  group: 'body', defaultValue: 'transparent' },
        { key: 'oddRowBackground',   label: '奇数行背景',   type: 'color',  group: 'body', defaultValue: 'transparent' },
        { key: 'evenRowBackground',  label: '偶数行背景',   type: 'color',  group: 'body', defaultValue: 'rgba(148, 163, 184, 0.06)' },
        { key: 'fontSize',           label: '数据字号',     type: 'number', group: 'body', min: 10, max: 30, defaultValue: 16 },
        // Column group
        { key: 'columns',           label: '列配置',       type: 'column-style', group: 'column' },
        { key: 'conditionalRules',  label: '条件样式规则', type: 'json',         group: 'column' },
        // Pagination group
        { key: 'enablePagination', label: '启用分页',     type: 'boolean', group: 'pagination', defaultValue: false },
        // v2: autoPageSize=true 时按容器高度动态计算每页行数，会覆盖 pageSize
        { key: 'autoPageSize',    label: '自适应每页行数', type: 'boolean', group: 'pagination', defaultValue: false,
            showIf: (config) => config.enablePagination === true,
        },
        { key: 'pageSize',        label: '每页行数',     type: 'number',  group: 'pagination', min: 1, max: 100, defaultValue: 10,
            showIf: (config) => config.enablePagination === true && config.autoPageSize !== true,
        },
        // v2: 列宽下限，容器窄于 minColumnWidth × 列数时触发横向滚动
        { key: 'minColumnWidth',  label: '列宽下限(px)', type: 'number', group: 'column', min: 60, max: 400, defaultValue: 100 },
        // Appearance group
        { key: 'borderColor',     label: '边框颜色',     type: 'color',   group: 'appearance', defaultValue: 'rgba(148, 163, 184, 0.24)' },
        // Behavior group
        { key: 'enableSort',         label: '启用排序',     type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'freezeHeader',       label: '冻结表头',     type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'freezeFirstColumn',  label: '冻结首列',     type: 'boolean', group: 'behavior', defaultValue: false },
        // Advanced group
        { key: 'renderMode',     label: '渲染模式',     type: 'select',  group: 'advanced', options: [
            { label: '标准表格',     value: '' },
            { label: '滚动表格',     value: 'scroll' },
            { label: '归因矩阵',     value: 'delay-reason-matrix' },
        ], defaultValue: '' },
        // ---- Scroll-mode 专属字段（原 scroll-board 的字段全部收编为 table.renderMode='scroll'） ----
        // 放到 behavior/body 分组下，showIf 限定仅在 scroll 模式才显示。
        { key: 'rowNum',     label: '显示行数',     type: 'number', group: 'behavior',
            min: 1, max: 20, defaultValue: 5,
            showIf: (c) => c.renderMode === 'scroll',
        },
        { key: 'waitTime',   label: '轮播等待(ms)', type: 'number', group: 'behavior',
            min: 500, max: 10000, step: 500, defaultValue: 2000,
            showIf: (c) => c.renderMode === 'scroll',
        },
        { key: 'headerBGC',  label: '滚动表头背景', type: 'color',  group: 'header',
            themeTokenKey: 'scrollBoard.headerBg',
            showIf: (c) => c.renderMode === 'scroll',
        },
        { key: 'oddRowBGC',  label: '滚动奇数行底',  type: 'color',  group: 'body',
            themeTokenKey: 'scrollBoard.oddRowBg',
            showIf: (c) => c.renderMode === 'scroll',
        },
        { key: 'evenRowBGC', label: '滚动偶数行底',  type: 'color',  group: 'body',
            themeTokenKey: 'scrollBoard.evenRowBg',
            showIf: (c) => c.renderMode === 'scroll',
        },
    ],
};

const TABLE_SCHEMAS = [
    tableSchema,
];




// ---------------------------------------------------------------------------
// ECharts chart schemas — 14 chart types rendered by EChartsRenderer
// ---------------------------------------------------------------------------

const lineChartSchema = {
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
        { key: 'showArea', label: '面积填充', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'lineWidth', label: '线宽', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2.5 },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
    ],
};

const barChartSchema = {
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
        ], defaultValue: 'off' },
        { key: 'barBorderRadius', label: '柱子圆角', type: 'number', group: 'chart', min: 0, max: 16, step: 1, defaultValue: 6 },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
    ],
};

const pieChartSchema = {
    type: 'pie-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'roseType', label: '玫瑰模式', type: 'select', group: 'chart', options: [
            { label: '关闭', value: '' },
            { label: '按半径', value: 'radius' },
            { label: '按面积', value: 'area' },
        ], defaultValue: '' },
        { key: 'padAngle', label: '扇形间距', type: 'number', group: 'chart', min: 0, max: 10, step: 0.5, defaultValue: 2 },
        { key: 'pieBorderRadius', label: '扇形圆角', type: 'number', group: 'chart', min: 0, max: 20, step: 1, defaultValue: 6 },
    ],
};

const gaugeChartSchema = {
    type: 'gauge-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'min',         label: '最小值',   type: 'number', group: 'chart', defaultValue: 0 },
        { key: 'max',         label: '最大值',   type: 'number', group: 'chart', defaultValue: 100 },
        { key: 'value',       label: '当前值',   type: 'number', group: 'chart' },
    ],
};

const scatterChartSchema = {
    type: 'scatter-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
        { key: 'xAxisName', label: 'X 轴名称', type: 'text', group: 'chart' },
        { key: 'yAxisName', label: 'Y 轴名称', type: 'text', group: 'chart' },
        { key: 'enableVisualMap', label: '启用视觉映射', type: 'boolean', group: 'chart', defaultValue: false },
        { key: 'visualMapMin', label: '映射最小值', type: 'number', group: 'chart',
            showIf: (c) => c.enableVisualMap === true },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart',
            showIf: (c) => c.enableVisualMap === true },
        { key: 'enableDataZoom', label: '启用缩放滑块', type: 'boolean', group: 'behavior', defaultValue: false },
    ],
};

const radarChartSchema = {
    type: 'radar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'indicator', label: '指标配置', type: 'json', group: 'chart' },
    ],
};

const funnelChartSchema = {
    type: 'funnel-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const mapChartSchema = {
    type: 'map-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'mapScope', label: '地图范围', type: 'select', group: 'chart', options: [
            { label: '中国', value: 'china' },
            { label: '世界', value: 'world' },
        ], defaultValue: 'china' },
        { key: 'mapMode', label: '地图样式', type: 'select', group: 'chart', options: [
            { label: '区域填充', value: 'region' },
            { label: '气泡图',   value: 'bubble' },
            { label: '热力图',   value: 'heatmap' },
            { label: '散点图',   value: 'scatter' },
            { label: '流向图',   value: 'flow' },
        ], defaultValue: 'region' },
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

const comboChartSchema = {
    type: 'combo-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
    ],
};

const treemapChartSchema = {
    type: 'treemap-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const sunburstChartSchema = {
    type: 'sunburst-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const wordcloudChartSchema = {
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

const waterfallChartSchema = {
    type: 'waterfall-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        ...AXIS_CHART_FIELDS,
    ],
};

const isGanttBoard = (config) =>
    config.renderMode === 'board' || config.renderMode === 'board-hierarchical';
const isHierarchicalGantt = (config) => config.renderMode === 'board-hierarchical';
const isEquipmentGantt = (config) =>
    isHierarchicalGantt(config) && config.hierarchyMode === 'equipment';
// The equipment detail draws its own date columns and legend, so these two only reach the project detail.
const isProjectGantt = (config) =>
    isHierarchicalGantt(config) && config.hierarchyMode !== 'equipment';
const isEquipmentLegend = (config) => isEquipmentGantt(config) && config.ganttHideLegend !== true;

// Hierarchical board sections, closed by default to keep the panel short. resolveGanttViewOptions reads
// their gantt* keys, and an empty value keeps the built-in look.
const GANTT_TOOLBAR_GROUP = { key: 'ganttToolbar', label: '工具栏', defaultOpen: false };
const GANTT_GRID_GROUP = { key: 'ganttGrid', label: '左侧表格', defaultOpen: false };
const GANTT_TEXT_GROUP = { key: 'ganttText', label: '文字', defaultOpen: false };
const GANTT_DETAIL_GROUP = { key: 'ganttDetail', label: '明细弹窗', defaultOpen: false };
// Sprint108 F3-T02: which query column feeds each field; works for every render mode (see ganttFields.ts).
const GANTT_FIELDS_GROUP = { key: 'ganttFields', label: '字段对应', defaultOpen: false };
const KEEP_DEFAULT = '留空保持默认';

/** Header text, hide switch and width of one left-grid column after the name. */
const ganttGridColumnFields = (name, label) => [
    { key: `gantt${name}Header`, label: `${label}列标题`, type: 'text', group: 'ganttGrid', placeholder: KEEP_DEFAULT, showIf: isHierarchicalGantt },
    { key: `ganttHide${name}Column`, label: `隐藏${label}列`, type: 'boolean', group: 'ganttGrid', showIf: isHierarchicalGantt },
    { key: `gantt${name}ColumnWidth`, label: `${label}列宽度`, type: 'number', group: 'ganttGrid', min: 40, max: 400, step: 4, placeholder: '自动',
        showIf: (config) => isHierarchicalGantt(config) && config[`ganttHide${name}Column`] !== true },
];

const ganttChartSchema = {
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
        { key: 'ganttFields', label: '字段对应', type: 'gantt-field-map', group: 'ganttFields' },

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

const sankeyChartSchema = {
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

const heatmapChartSchema = {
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

const graphChartSchema = {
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

const candlestickChartSchema = {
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

const boxplotChartSchema = {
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

const parallelChartSchema = {
    type: 'parallel-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'lineOpacity', label: '线条透明度', type: 'slider', group: 'chart', min: 0, max: 1, step: 0.05, defaultValue: 0.5 },
        { key: 'smooth', label: '平滑曲线', type: 'boolean', group: 'chart' },
    ],
};

const calendarChartSchema = {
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

const treeChartSchema = {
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

const themeRiverChartSchema = {
    type: 'themeRiver-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
    ],
};

const pictorialBarChartSchema = {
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

const effectScatterChartSchema = {
    type: 'effectScatter-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'symbolSize', label: '点大小', type: 'number', group: 'chart', min: 4, max: 40, defaultValue: 12 },
        { key: 'rippleScale', label: '涟漪倍率', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2.5 },
    ],
};

const linesChartSchema = {
    type: 'lines-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '轨迹数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'effectShow', label: '显示流光', type: 'boolean', group: 'chart', defaultValue: true },
        { key: 'trailLength', label: '流光长度', type: 'number', group: 'chart', min: 0, max: 1, step: 0.1, defaultValue: 0.6 },
        { key: 'lineWidth', label: '线宽', type: 'number', group: 'chart', min: 1, max: 6, step: 0.5, defaultValue: 2 },
        { key: 'lineColor', label: '线颜色', type: 'color', group: 'chart', themeTokenKey: 'accentColor' },
    ],
};

const barRacingChartSchema = {
    type: 'bar-racing-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'series', label: '序列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '时间点列表', type: 'json', group: 'chart' },
        { key: 'topN', label: '展示数量', type: 'number', group: 'chart', min: 3, max: 20, defaultValue: 10 },
    ],
};

const polarLineChartSchema = {
    type: 'polar-line-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'series', label: '系列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '角度类别', type: 'json', group: 'chart' },
        { key: 'polarRadius', label: '极坐标半径', type: 'number', group: 'layout', min: 60, max: 400, defaultValue: 160 },
    ],
};

const polarBarChartSchema = {
    type: 'polar-bar-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'series', label: '系列数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'categories', label: '角度类别', type: 'json', group: 'chart' },
        { key: 'polarRadius', label: '极坐标半径', type: 'number', group: 'layout', min: 60, max: 400, defaultValue: 160 },
    ],
};

const liquidFillChartSchema = {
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

const bar3DChartSchema = {
    type: 'bar3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'rows', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart', defaultValue: 100 },
    ],
};

const scatter3DChartSchema = {
    type: 'scatter3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'rows', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'symbolSize', label: '点大小', type: 'number', group: 'chart', min: 4, max: 30, defaultValue: 10 },
        { key: 'visualMapMax', label: '映射最大值', type: 'number', group: 'chart', defaultValue: 100 },
    ],
};

const line3DChartSchema = {
    type: 'line3D-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
    ],
};

const surfaceChartSchema = {
    type: 'surface-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.layout, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        ...ECHARTS_COMMON_FIELDS,
        { key: 'data', label: '数据 (JSON)', type: 'json', group: 'chart' },
        { key: 'visualMapMin', label: '映射最小', type: 'number', group: 'chart', defaultValue: -1 },
        { key: 'visualMapMax', label: '映射最大', type: 'number', group: 'chart', defaultValue: 1 },
    ],
};

const map3DChartSchema = {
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

const CHART_SCHEMAS = [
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
];



// ---------------------------------------------------------------------------
// DataV component schemas — rendered by DataVRenderer, TableRenderer, or
// ComponentRenderer (water-level, digital-flop, percent-pond)
// ---------------------------------------------------------------------------

const borderBoxSchema = {
    type: 'border-box',
    groups: [STANDARD_GROUPS.appearance],
    fields: [
        { key: 'boxType', label: '边框样式', type: 'select', group: 'appearance', options: [
            { label: '样式 1', value: 1 },
            { label: '样式 2', value: 2 },
            { label: '样式 3', value: 3 },
            { label: '样式 4', value: 4 },
            { label: '样式 5', value: 5 },
            { label: '样式 6', value: 6 },
            { label: '样式 7', value: 7 },
            { label: '样式 8', value: 8 },
        ], defaultValue: 1 },
        { key: 'color',           label: '边框颜色', type: 'color-array', group: 'appearance' },
        { key: 'backgroundColor', label: '背景色',   type: 'color',       group: 'appearance' },
    ],
};

const decorationSchema = {
    type: 'decoration',
    groups: [STANDARD_GROUPS.appearance],
    fields: [
        { key: 'decorationType', label: '装饰样式', type: 'select', group: 'appearance', options: [
            { label: '样式 1',  value: 1 },
            { label: '样式 2',  value: 2 },
            { label: '样式 3',  value: 3 },
            { label: '样式 4',  value: 4 },
            { label: '样式 5',  value: 5 },
            { label: '样式 6',  value: 6 },
            { label: '样式 8',  value: 8 },
            { label: '样式 10', value: 10 },
        ], defaultValue: 1 },
        { key: 'color',           label: '装饰颜色', type: 'color-array', group: 'appearance' },
        { key: 'backgroundColor', label: '背景色',   type: 'color',       group: 'appearance' },
    ],
};

const scrollBoardSchema = {
    type: 'scroll-board',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.header, STANDARD_GROUPS.body, STANDARD_GROUPS.behavior],
    fields: [
        // Content / data
        { key: 'header',    label: '表头数据',   type: 'json',    group: 'content' },
        { key: 'data',      label: '表体数据',   type: 'json',    group: 'content' },
        // Header
        { key: 'headerBGC', label: '表头背景色', type: 'color',   group: 'header', themeTokenKey: 'scrollBoard.headerBg' },
        // Body
        { key: 'oddRowBGC',  label: '奇数行背景', type: 'color',  group: 'body', themeTokenKey: 'scrollBoard.oddRowBg' },
        { key: 'evenRowBGC', label: '偶数行背景', type: 'color',  group: 'body', themeTokenKey: 'scrollBoard.evenRowBg' },
        // Behavior
        { key: 'rowNum',   label: '显示行数',     type: 'number',  group: 'behavior', min: 1, max: 20, defaultValue: 5 },
        { key: 'waitTime', label: '轮播等待(ms)', type: 'number',  group: 'behavior', min: 500, max: 10000, step: 500, defaultValue: 2000 },
    ],
};

const scrollRankingSchema = {
    type: 'scroll-ranking',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'data',            label: '排名数据',     type: 'json',        group: 'content' },
        { key: 'color',           label: '进度条颜色',   type: 'color-array', group: 'typography' },
        { key: 'textColor',       label: '文字颜色',     type: 'color',       group: 'typography' },
        { key: 'backgroundColor', label: '背景色',       type: 'color',       group: 'appearance' },
        { key: 'rowNum',          label: '显示行数',     type: 'number',      group: 'behavior', min: 1, max: 20, defaultValue: 5 },
        // ScrollRanking 内部使用 CSS animation duration（秒），之前 schema 只暴露 waitTime(ms)，
        // 字段名完全对不上 renderer 读的 c.duration，导致 UI 设置永远不生效。
        { key: 'duration',        label: '滚动时长(s)',  type: 'number',      group: 'behavior', min: 1, max: 60, step: 1, defaultValue: 10 },
    ],
};

const waterLevelSchema = {
    type: 'water-level',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'value',           label: '水位值',   type: 'number',      group: 'content', min: 0, max: 100 },
        { key: 'color',           label: '水波颜色', type: 'color-array', group: 'appearance' },
        // 关联主题 token：暗色主题下 fallback 'rgba(0,0,0,0.1)' 近乎不可见。
        { key: 'backgroundColor', label: '背景色',   type: 'color',       group: 'appearance', themeTokenKey: 'cardBackground' },
        { key: 'textColor',       label: '文字颜色', type: 'color',       group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'shape',           label: '形状',     type: 'select',      group: 'appearance', options: [
            { label: '圆形',     value: 'round' },
            { label: '矩形',     value: 'rect' },
            { label: '圆角矩形', value: 'roundRect' },
        ], defaultValue: 'round' },
    ],
};

const digitalFlopSchema = {
    type: 'digital-flop',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'number',          label: '数值',   type: 'json',   group: 'content' },
        { key: 'content',         label: '模板',   type: 'text',   group: 'content', placeholder: '{nt}个' },
        { key: 'style.fontSize',  label: '字号',   type: 'number', group: 'typography', min: 10, max: 80, defaultValue: 30 },
        { key: 'style.fill',      label: '颜色',   type: 'color',  group: 'typography', themeTokenKey: 'textPrimary' },
        { key: 'backgroundColor', label: '背景色', type: 'color',  group: 'appearance' },
    ],
};

const percentPondSchema = {
    type: 'percent-pond',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.typography, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'value',           label: '百分比值',  type: 'slider',      group: 'content', min: 0, max: 100 },
        { key: 'textColor',       label: '文字颜色',  type: 'color',       group: 'typography' },
        { key: 'colors',          label: '填充颜色',  type: 'color-array', group: 'appearance', themeTokenKey: 'progressBar.fillGradient' },
        { key: 'backgroundColor', label: '背景色',    type: 'color',       group: 'appearance' },
        { key: 'borderRadius',    label: '圆角',      type: 'number',      group: 'appearance', min: 0, max: 20, defaultValue: 5 },
        { key: 'borderWidth',     label: '边框宽度',  type: 'number',      group: 'appearance', min: 0, max: 10, defaultValue: 2 },
    ],
};

const flylineChartSchema = {
    type: 'flyline-chart',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance],
    fields: [
        { key: 'points',          label: '坐标点',   type: 'json',        group: 'content' },
        { key: 'lines',           label: '飞线数据', type: 'json',        group: 'content' },
        { key: 'color',           label: '颜色',     type: 'color-array', group: 'appearance' },
        { key: 'backgroundColor', label: '背景色',   type: 'color',       group: 'appearance' },
    ],
};

const DATAV_SCHEMAS = [
    borderBoxSchema,
    decorationSchema,
    scrollBoardSchema,
    scrollRankingSchema,
    waterLevelSchema,
    digitalFlopSchema,
    percentPondSchema,
    flylineChartSchema,
];



// ---------------------------------------------------------------------------
// Filter component schemas — rendered by FilterRenderer
// ---------------------------------------------------------------------------

/** Shared fields across all three filter component types. */
const FILTER_SHARED_FIELDS = [
    { key: 'label',       label: '标签文字', type: 'text', group: 'content', defaultValue: '筛选' },
    { key: 'variableKey', label: '绑定变量', type: 'text', group: 'behavior' },
    { key: 'placeholder', label: '占位文字', type: 'text', group: 'content', defaultValue: '请输入' },
    { key: 'scopeHint',   label: '作用域提示', type: 'text', group: 'content' },
];

/** Shared style fields across all three filter component types. */
const FILTER_STYLE_FIELDS = [
    { key: 'labelColor',      label: '标签颜色',     type: 'color', group: 'appearance', themeTokenKey: 'textSecondary' },
    { key: 'inputTextColor',  label: '输入文字颜色', type: 'color', group: 'appearance', themeTokenKey: 'textPrimary' },
    { key: 'inputBorderColor', label: '输入边框色',  type: 'color', group: 'appearance' },
    { key: 'inputBackground', label: '输入背景色',   type: 'color', group: 'appearance' },
];

const filterInputSchema = {
    type: 'filter-input',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        ...FILTER_SHARED_FIELDS,
        { key: 'debounceMs', label: '防抖延迟(ms)', type: 'number', group: 'behavior', min: 0, max: 5000, step: 100 },
        ...FILTER_STYLE_FIELDS,
    ],
};

const filterSelectSchema = {
    type: 'filter-select',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        ...FILTER_SHARED_FIELDS,
        { key: 'options',  label: '选项列表', type: 'json',    group: 'content' },
        { key: 'optionSourceMode', label: '选项来源', type: 'select', group: 'content', options: [
            { label: '手工配置', value: 'manual' },
            { label: '数据字段', value: 'data' },
        ], defaultValue: 'manual' },
        { key: 'dataOptionLabelField', label: '选项标签字段', type: 'text', group: 'content',
            showIf: (config) => config.optionSourceMode === 'data',
        },
        { key: 'dataOptionValueField', label: '选项值字段', type: 'text', group: 'content',
            showIf: (config) => config.optionSourceMode === 'data',
        },
        { key: 'dataOptionMax', label: '最大选项数', type: 'number', group: 'content', min: 1, max: 1000, defaultValue: 200,
            showIf: (config) => config.optionSourceMode === 'data',
        },
        { key: 'multiple', label: '多选',     type: 'boolean', group: 'behavior', defaultValue: false },
        ...FILTER_STYLE_FIELDS,
        { key: 'optionBackground', label: '下拉背景色', type: 'color', group: 'appearance' },
        { key: 'optionTextColor', label: '下拉文字色', type: 'color', group: 'appearance' },
    ],
};

const filterDateRangeSchema = {
    type: 'filter-date-range',
    groups: [STANDARD_GROUPS.content, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior],
    fields: [
        { key: 'label',       label: '标签文字',   type: 'text', group: 'content', defaultValue: '日期区间' },
        { key: 'scopeHint',   label: '作用域提示', type: 'text', group: 'content' },
        { key: 'startKey', label: '开始日期变量', type: 'text', group: 'behavior' },
        { key: 'endKey',   label: '结束日期变量', type: 'text', group: 'behavior' },
        { key: 'format',      label: '日期格式',   type: 'text',    group: 'content', defaultValue: 'YYYY-MM-DD' },
        { key: 'showTime',    label: '显示时间',   type: 'boolean', group: 'content', defaultValue: false },
        ...FILTER_STYLE_FIELDS,
    ],
};

const FILTER_SCHEMAS = [
    filterInputSchema,
    filterSelectSchema,
    filterDateRangeSchema,
];



// Note: 3D charts use a subset of ECHARTS_COMMON_FIELDS — fields are listed explicitly
// because globe/bar3d/scatter3d skip legend, tooltip, and other 2D-only options.

// ---------------------------------------------------------------------------
// 3D chart schemas — globe-chart, bar3d-chart, scatter3d-chart
// Rendered in ComponentRenderer.tsx via ECharts GL
// ---------------------------------------------------------------------------

const globeChartSchema = {
    type: 'globe-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        // Only title-related fields from ECHARTS_COMMON, not axis/legend
        { key: 'title',          label: '标题',       type: 'text',    group: 'chart' },
        { key: 'titleColor',     label: '标题颜色',   type: 'color',   group: 'chart', themeTokenKey: 'textPrimary' },
        { key: 'titleFontSize',  label: '标题字号',   type: 'number',  group: 'chart', min: 10, max: 48, defaultValue: 16 },
        // Globe-specific
        { key: 'autoRotate',      label: '自动旋转',   type: 'boolean', group: 'behavior', defaultValue: true },
        { key: 'rotateSpeed',     label: '旋转速度',   type: 'number',  group: 'behavior', min: 1, max: 50, defaultValue: 10 },
        { key: 'viewDistance',    label: '视距',       type: 'number',  group: 'behavior', min: 50, max: 500, defaultValue: 200 },
        { key: 'showAtmosphere',  label: '显示大气层', type: 'boolean', group: 'appearance', defaultValue: true },
        { key: 'globeBackground', label: '背景色',     type: 'color',   group: 'appearance', defaultValue: '#000' },
        { key: 'baseTexture',     label: '底纹贴图',   type: 'text',    group: 'appearance' },
        { key: 'heightTexture',   label: '高度贴图',   type: 'text',    group: 'appearance' },
        { key: 'pointSize',       label: '散点大小',   type: 'number',  group: 'chart', min: 2, max: 40, defaultValue: 12 },
        // Data
        { key: 'scatterData',    label: '散点数据',   type: 'json',    group: 'advanced' },
        { key: 'flowData',       label: '飞线数据',   type: 'json',    group: 'advanced' },
    ],
};

const bar3dChartSchema = {
    type: 'bar3d-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        { key: 'title',         label: '标题',       type: 'text',    group: 'chart' },
        { key: 'titleColor',    label: '标题颜色',   type: 'color',   group: 'chart', themeTokenKey: 'textPrimary' },
        { key: 'titleFontSize', label: '标题字号',   type: 'number',  group: 'chart', min: 10, max: 48, defaultValue: 16 },
        // 3D-specific
        { key: 'xAxisData',    label: 'X 轴数据',   type: 'json',    group: 'chart' },
        { key: 'yAxisData',    label: 'Y 轴数据',   type: 'json',    group: 'chart' },
        { key: 'data',         label: '数据',       type: 'json',    group: 'chart' },
        { key: 'colorRange',   label: '色彩范围',   type: 'json',    group: 'appearance', defaultValue: ['#313695', '#a50026'] },
        { key: 'viewAlpha',    label: '视角 Alpha', type: 'number',  group: 'behavior', min: 0, max: 90, defaultValue: 40 },
        { key: 'viewBeta',     label: '视角 Beta',  type: 'number',  group: 'behavior', min: 0, max: 360, defaultValue: 30 },
        { key: 'autoRotate',   label: '自动旋转',   type: 'boolean', group: 'behavior', defaultValue: false },
        { key: 'showLabel',    label: '显示标签',   type: 'boolean', group: 'appearance', defaultValue: false },
        { key: 'boxWidth',     label: '盒宽',       type: 'number',  group: 'appearance', min: 20, max: 300, defaultValue: 100 },
        { key: 'boxDepth',     label: '盒深',       type: 'number',  group: 'appearance', min: 20, max: 300, defaultValue: 80 },
        { key: 'boxHeight',    label: '盒高',       type: 'number',  group: 'appearance', min: 20, max: 200, defaultValue: 60 },
    ],
};

const scatter3dChartSchema = {
    type: 'scatter3d-chart',
    groups: [STANDARD_GROUPS.chart, STANDARD_GROUPS.appearance, STANDARD_GROUPS.behavior, STANDARD_GROUPS.advanced],
    fields: [
        { key: 'title',         label: '标题',       type: 'text',    group: 'chart' },
        { key: 'titleColor',    label: '标题颜色',   type: 'color',   group: 'chart', themeTokenKey: 'textPrimary' },
        { key: 'titleFontSize', label: '标题字号',   type: 'number',  group: 'chart', min: 10, max: 48, defaultValue: 16 },
        // 3D-specific
        { key: 'data',         label: '数据',       type: 'json',    group: 'chart' },
        { key: 'xAxisName',    label: 'X 轴名称',   type: 'text',    group: 'chart', defaultValue: 'X' },
        { key: 'yAxisName',    label: 'Y 轴名称',   type: 'text',    group: 'chart', defaultValue: 'Y' },
        { key: 'zAxisName',    label: 'Z 轴名称',   type: 'text',    group: 'chart', defaultValue: 'Z' },
        { key: 'colorRange',   label: '色彩范围',   type: 'json',    group: 'appearance', defaultValue: ['#50a3ba', '#eac736'] },
        { key: 'pointSize',    label: '散点大小',   type: 'number',  group: 'appearance', min: 2, max: 40, defaultValue: 8 },
        { key: 'viewAlpha',    label: '视角 Alpha', type: 'number',  group: 'behavior', min: 0, max: 90, defaultValue: 40 },
        { key: 'viewBeta',     label: '视角 Beta',  type: 'number',  group: 'behavior', min: 0, max: 360, defaultValue: 30 },
        { key: 'autoRotate',   label: '自动旋转',   type: 'boolean', group: 'behavior', defaultValue: false },
        { key: 'showLabel',    label: '显示标签',   type: 'boolean', group: 'appearance', defaultValue: false },
    ],
};

const THREE_D_SCHEMAS = [
    globeChartSchema,
    bar3dChartSchema,
    scatter3dChartSchema,
];

return {library:componentLibrary,groups:STANDARD_GROUPS,schemas:[...BASIC_SCHEMAS,...ENTERPRISE_SCHEMAS,...TABLE_SCHEMAS,...CHART_SCHEMAS,...DATAV_SCHEMAS,...FILTER_SCHEMAS,...THREE_D_SCHEMAS]};}());
window.DTS_SCREEN_CATALOG_META={
  "source_files_sha256": {
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/types.ts": "c343a5851c81ec60dfbf2107c313e11f286699adf44d0821e4d4a05da0ea2e42",
    "source/dts-platform-webapp/src/analytics/pages/screens/componentLibrary.ts": "eb72ae4d5f33591ab1c37ef44e5efbcdbe72ca201f8b9bc9be62a118e5c56b55",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/common.ts": "50d3c54e651d3fcba770bf622b0f3b7a1885e4aed96bead288ce5f4e4ca13f2f",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/basic.ts": "ff5d1fe99f1edf300c107adcfe78ce764bf209ccf7df842b94bf003829a92c0c",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/enterprise.ts": "b0bc4c34cffa261936e04aff687d65793104fc7ce3455136a8253c7dcc95e9ff",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/table.ts": "118a0d66a4eeb0e75dafc008e2a881830ca2a295e22e384d9dc02ca5e834ea8b",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/charts.ts": "ada0ac5f3498071100806c5a9ef99d7e1a4138a6ad65d2e167cb144e840ad8e2",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/datav.ts": "f1a56f39b2f32a2790a833fc1a942ef567e2eb223f5bec0be68391d5fb44b4a2",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/filters.ts": "1c9b5bddeaaf82ce32f2ae416ae848518e75aba1f5d9ff04795dfded205eac3a",
    "source/dts-platform-webapp/src/analytics/pages/screens/configSchema/schemas/three-d.ts": "4a9f057a67f0b77309668f05245ceedbd17bcb4006fdc44f3eb4284efd130c1b"
  },
  "categories": 10,
  "library_items": 94,
  "schemas": 68,
  "fields": 1027,
  "conditional_fields": 153,
  "fixed_default_override": "countdown targetTime=2026-11-12T00:00:00.000Z for reproducible static review",
  "scope": "Source definitions only; static rendering is a fixed review example; plugins and customer data are not loaded"
};
