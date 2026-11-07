import type { CardParameterBinding, DataSourceConfig, ScreenConfig, ScreenComponent, ScreenGlobalVariable } from './types';
import { SCREEN_SCHEMA_VERSION } from './screenSpec';
import { projectManagementCommandCenterTemplate } from './projectManagementCommandCenterTemplate';
import {
    ENTERPRISE, resetIdCounter,
    headerBar, sectionPanel, chart, gradientDivider, kpiRow, threeColumnGrid,
} from './enterpriseTemplateBuilder';

/**
 * Screen Template definition
 */
export type TemplateCategory =
    | 'general'
    | 'government'
    | 'manufacturing'
    | 'retail'
    | 'finance'
    | 'education'
    | 'qms'
    | 'plm'
    | 'hr'
    | 'project-management'
    | 'blank';

export const TEMPLATE_CATEGORY_LABELS: Record<TemplateCategory | 'custom', string> = {
    general: '通用',
    government: '政务',
    manufacturing: '工业',
    retail: '零售',
    finance: '财务',
    education: '教育/医疗',
    qms: 'QMS',
    plm: 'PLM',
    hr: 'HR',
    'project-management': '项目管理',
    blank: '空白',
    custom: '自定义',
};

export const TEMPLATE_CATEGORY_ORDER: Array<TemplateCategory | 'custom'> = [
    'project-management',
    'qms',
    'plm',
    'hr',
    'finance',
    'manufacturing',
    'government',
    'retail',
    'education',
    'general',
    'blank',
    'custom',
];

export interface ScreenTemplate {
    id: string;
    name: string;
    description: string;
    thumbnail: string; // emoji or icon
    category: TemplateCategory;
    tags: string[];
    recommendedVariables?: string[];
    config: Omit<ScreenConfig, 'id'>;
}

const LIGHT_BACKGROUND = '#1e1f26';
const LIGHT_SURFACE = '#ffffff';
const LIGHT_TEXT = '#1c2833';
const LIGHT_MUTED = '#566573';
const LIGHT_BORDER = '#dce6f0';
const LIGHT_HEADER_BACKGROUND = '#dce6f0';
const LIGHT_ALT_ROW = '#f5f9fd';

// Helper to create component with unique ID
function createComponent(
    id: string,
    type: ScreenComponent['type'],
    name: string,
    x: number,
    y: number,
    width: number,
    height: number,
    zIndex: number,
    config: Record<string, unknown>
): ScreenComponent {
    return {
        id,
        type,
        name,
        x,
        y,
        width,
        height,
        zIndex,
        locked: false,
        visible: true,
        config,
    };
}

function createGlobalVariable(
    key: string,
    label: string,
    type: ScreenGlobalVariable['type'] = 'string',
    defaultValue = '',
    description?: string,
): ScreenGlobalVariable {
    return {
        key,
        label,
        type,
        defaultValue,
        description,
    };
}

function createTextTitle(
    id: string,
    name: string,
    text: string,
    x: number,
    y: number,
    width: number,
    height: number,
    options?: {
        fontSize?: number;
        color?: string;
        align?: 'flex-start' | 'center' | 'flex-end';
        fontWeight?: string;
    },
): ScreenComponent {
    return createComponent(id, 'title', name, x, y, width, height, 40, {
        text,
        fontSize: options?.fontSize ?? 28,
        fontWeight: options?.fontWeight ?? '700',
        color: options?.color ?? LIGHT_TEXT,
        textAlign: options?.align ?? 'flex-start',
    });
}

function createMetricCard(
    id: string,
    name: string,
    title: string,
    x: number,
    y: number,
    width: number,
    height: number,
    value: number,
    options?: {
        prefix?: string;
        suffix?: string;
        precision?: number;
        titleColor?: string;
        valueColor?: string;
        backgroundColor?: string;
    },
): ScreenComponent {
    return createComponent(id, 'number-card', name, x, y, width, height, 20, {
        title,
        value,
        prefix: options?.prefix ?? '',
        suffix: options?.suffix ?? '',
        precision: options?.precision ?? 0,
        titleColor: options?.titleColor ?? LIGHT_MUTED,
        valueColor: options?.valueColor ?? LIGHT_TEXT,
        backgroundColor: options?.backgroundColor ?? LIGHT_SURFACE,
    });
}

function createFilterSelectComponent(
    id: string,
    name: string,
    label: string,
    variableKey: string,
    x: number,
    y: number,
    width: number,
    height: number,
    options: string[],
    placeholder = '全部',
): ScreenComponent {
    return createComponent(id, 'filter-select', name, x, y, width, height, 30, {
        label,
        variableKey,
        options,
        placeholder,
        inputBackground: LIGHT_SURFACE,
        inputBorderColor: LIGHT_BORDER,
        inputTextColor: LIGHT_TEXT,
        labelColor: LIGHT_MUTED,
    });
}

function createDateRangeFilterComponent(
    id: string,
    name: string,
    label: string,
    startKey: string,
    endKey: string,
    x: number,
    y: number,
    width: number,
    height: number,
): ScreenComponent {
    return createComponent(id, 'filter-date-range', name, x, y, width, height, 30, {
        label,
        startKey,
        endKey,
        inputBackground: LIGHT_SURFACE,
        inputBorderColor: LIGHT_BORDER,
        inputTextColor: LIGHT_TEXT,
        labelColor: LIGHT_MUTED,
    });
}

function createStaticTableComponent(
    id: string,
    name: string,
    x: number,
    y: number,
    width: number,
    height: number,
    header: string[],
    data: Array<Array<string | number>>,
): ScreenComponent {
    return createComponent(id, 'table', name, x, y, width, height, 15, {
        header,
        data,
        fontSize: 16,
        headerColor: LIGHT_TEXT,
        headerBackground: LIGHT_HEADER_BACKGROUND,
        bodyColor: '#566573',
        bodyBackground: LIGHT_SURFACE,
        oddRowBackground: LIGHT_SURFACE,
        evenRowBackground: LIGHT_ALT_ROW,
        borderColor: LIGHT_BORDER,
        enableSort: true,
        enablePagination: true,
        pageSize: 5,
        freezeHeader: true,
    });
}

function createFinanceSectionTitle(
    id: string,
    name: string,
    text: string,
    x: number,
    y: number,
    width: number,
): ScreenComponent {
    return createTextTitle(id, name, text, x, y, width, 28, {
        fontSize: 20,
        color: LIGHT_TEXT,
        fontWeight: '700',
    });
}

function createFinanceDataTable(
    id: string,
    name: string,
    x: number,
    y: number,
    width: number,
    height: number,
    columns: Array<{
        source: string;
        alias: string;
        align?: 'left' | 'center' | 'right';
        wrap?: boolean;
    }>,
    options?: {
        fontSize?: number;
        headerFontSize?: number;
        enableSort?: boolean;
        enablePagination?: boolean;
        pageSize?: number;
        minColumnWidth?: number;
    },
): ScreenComponent {
    return createComponent(id, 'table', name, x, y, width, height, 15, {
        title: name,
        fields: columns.map((item) => item.source),
        columns: columns.map((item) => ({
            source: item.source,
            alias: item.alias,
            align: item.align ?? (item.wrap ? 'left' : 'center'),
            wrap: item.wrap ?? false,
        })),
        header: columns.map((item) => item.alias),
        data: [],
        fontSize: options?.fontSize ?? 16,
        headerFontSize: options?.headerFontSize ?? 16,
        headerColor: LIGHT_TEXT,
        headerBackground: LIGHT_HEADER_BACKGROUND,
        bodyColor: '#566573',
        bodyBackground: LIGHT_SURFACE,
        oddRowBackground: LIGHT_SURFACE,
        evenRowBackground: LIGHT_ALT_ROW,
        borderColor: LIGHT_BORDER,
        enableSort: options?.enableSort ?? false,
        enablePagination: options?.enablePagination ?? false,
        pageSize: options?.pageSize ?? 8,
        freezeHeader: true,
        minColumnWidth: options?.minColumnWidth ?? 100,
    });
}

/**
 * 内置模板：科技数据中心
 * 深蓝科技风格大屏，适合展示核心业务指标
 */
const techDataCenterTemplate: ScreenTemplate = {
    id: 'tech-data-center',
    name: '科技数据中心',
    description: '深蓝科技风格大屏，适合展示核心业务指标和实时数据监控',
    thumbnail: '🌐',
    category: 'general',
    tags: ['监控', '实时', '运维', 'KPI'],
    config: {
        name: '科技数据中心',
        description: '数据可视化大屏',
        width: 1920,
        height: 1080,
        backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            // ===== 顶部区域 =====
            // 标题栏背景
            createComponent('header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, {
                backgroundColor: '#044B8C',
                borderWidth: 0,
                borderRadius: 0,
            }),
            // 主标题
            createComponent('title-main', 'title', '主标题', 760, 15, 400, 60, 100, {
                text: '智能数据监控中心',
                fontSize: 42,
                fontWeight: 'bold',
                color: '#ffffff',
                textAlign: 'center',
            }),
            // 标题装饰
            createComponent('deco-title-left', 'decoration', '标题装饰左', 300, 35, 400, 40, 99, {
                decorationType: 3,
                color: ['#ffffff', '#88bbdd'],
            }),
            createComponent('deco-title-right', 'decoration', '标题装饰右', 1220, 35, 400, 40, 99, {
                decorationType: 3,
                color: ['#ffffff', '#88bbdd'],
            }),
            // 日期时间
            createComponent('datetime-top', 'datetime', '日期时间', 1650, 25, 230, 40, 98, {
                format: 'YYYY-MM-DD HH:mm:ss',
                fontSize: 18,
                color: '#ffffff',
            }),

            // ===== 顶部数据卡片区 =====
            createComponent('card-1', 'number-card', '总用户数', 60, 100, 240, 100, 50, {
                title: '总用户数',
                value: 1285634,
                prefix: '',
                suffix: '',
                precision: 0,
                titleColor: '#909eab',
                valueColor: '#1e8449',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-2', 'number-card', '在线用户', 320, 100, 240, 100, 50, {
                title: '实时在线',
                value: 42568,
                prefix: '',
                suffix: '',
                precision: 0,
                titleColor: '#909eab',
                valueColor: '#1e8449',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-3', 'number-card', '今日交易', 580, 100, 240, 100, 50, {
                title: '今日交易额',
                value: 8956234,
                prefix: '¥',
                suffix: '',
                precision: 0,
                titleColor: '#909eab',
                valueColor: '#d4850a',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-4', 'number-card', '系统负载', 840, 100, 240, 100, 50, {
                title: '系统负载',
                value: 67.5,
                prefix: '',
                suffix: '%',
                precision: 1,
                titleColor: '#909eab',
                valueColor: '#ea580c',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-5', 'number-card', 'API调用', 1100, 100, 240, 100, 50, {
                title: 'API调用次数',
                value: 15678923,
                prefix: '',
                suffix: '',
                precision: 0,
                titleColor: '#909eab',
                valueColor: '#7c3aed',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-6', 'number-card', '成功率', 1360, 100, 240, 100, 50, {
                title: '服务成功率',
                value: 99.97,
                prefix: '',
                suffix: '%',
                precision: 2,
                titleColor: '#909eab',
                valueColor: '#1e8449',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),
            createComponent('card-7', 'number-card', '新增用户', 1620, 100, 240, 100, 50, {
                title: '今日新增',
                value: 3256,
                prefix: '+',
                suffix: '',
                precision: 0,
                titleColor: '#909eab',
                valueColor: '#1e8449',
                backgroundColor: 'rgba(26, 82, 118, 0.06)',
            }),

            // ===== 左侧区域 =====
            // 左侧边框
            createComponent('border-left', 'border-box', '左边框', 30, 220, 450, 420, 10, {
                boxType: 7,
                color: ['#2980b9', '#1a5276'],
            }),
            // 左侧小标题
            createComponent('title-left', 'title', '流量趋势', 50, 235, 150, 30, 30, {
                text: '📈 流量趋势',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            // 折线图
            createComponent('chart-line', 'line-chart', '流量趋势图', 45, 270, 420, 350, 20, {
                title: '',
                xAxisData: ['00:00', '04:00', '08:00', '12:00', '16:00', '20:00', '24:00'],
                series: [
                    { name: '今日', data: [1200, 800, 2400, 4800, 3600, 5200, 4100] },
                    { name: '昨日', data: [1000, 700, 2000, 4200, 3200, 4800, 3800] },
                ],
                lineSmooth: true,
                areaStyle: true,
            }),

            // ===== 左下区域 =====
            createComponent('border-left-bottom', 'border-box', '左下边框', 30, 660, 450, 400, 10, {
                boxType: 8,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('title-left-bottom', 'title', '热门地区', 50, 675, 150, 30, 30, {
                text: '🏆 热门地区',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('ranking', 'scroll-ranking', '地区排行', 50, 715, 410, 330, 20, {
                data: [
                    { name: '北京市', value: 89532 },
                    { name: '上海市', value: 76234 },
                    { name: '广东省', value: 68921 },
                    { name: '浙江省', value: 54328 },
                    { name: '江苏省', value: 48762 },
                    { name: '四川省', value: 42156 },
                    { name: '湖北省', value: 38654 },
                ],
                rowNum: 7,
                waitTime: 2500,
            }),

            // ===== 中央区域 =====
            createComponent('border-center', 'border-box', '中间边框', 500, 220, 920, 520, 10, {
                boxType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('title-center', 'title', '业务概览', 520, 235, 150, 30, 30, {
                text: '📊 业务概览',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            // 中央大型饼图
            createComponent('chart-pie', 'pie-chart', '业务分布', 540, 280, 420, 420, 20, {
                title: '业务类型分布',
                data: [
                    { name: '数据分析', value: 3350 },
                    { name: '实时监控', value: 2810 },
                    { name: 'API服务', value: 2340 },
                    { name: '数据同步', value: 1350 },
                    { name: '报表生成', value: 1540 },
                ],
            }),
            // 右侧仪表盘
            createComponent('gauge-1', 'gauge-chart', 'CPU使用率', 980, 280, 200, 200, 20, {
                title: 'CPU',
                value: 67,
                min: 0,
                max: 100,
            }),
            createComponent('gauge-2', 'gauge-chart', '内存使用率', 1200, 280, 200, 200, 20, {
                title: '内存',
                value: 82,
                min: 0,
                max: 100,
            }),
            createComponent('water', 'water-level', '磁盘使用', 980, 500, 180, 180, 20, {
                value: 45,
                shape: 'round',
            }),
            createComponent('percent', 'percent-pond', '网络带宽', 1180, 560, 220, 60, 20, {
                value: 78,
                borderWidth: 3,
                borderRadius: 5,
                colors: ['#2980b9', '#1a5276'],
            }),
            createComponent('digital', 'digital-flop', '今日请求', 1180, 640, 220, 60, 20, {
                number: [9876543],
                content: '{nt} 次',
                style: {
                    fontSize: 28,
                    fill: '#1a5276',
                },
            }),

            // ===== 中下区域 =====
            createComponent('border-center-bottom', 'border-box', '中下边框', 500, 760, 920, 300, 10, {
                boxType: 6,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('title-center-bottom', 'title', '实时日志', 520, 775, 150, 30, 30, {
                text: '📜 实时日志',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('scroll-board', 'table', '日志表', 520, 815, 880, 230, 20, {
                renderMode: 'scroll',
                header: ['时间', '服务', '事件', '状态'],
                data: [
                    ['2024-01-30 14:32:15', 'API Gateway', '请求处理完成', '✅ 成功'],
                    ['2024-01-30 14:32:14', '数据同步', '增量同步执行', '✅ 成功'],
                    ['2024-01-30 14:32:13', '监控告警', '负载恢复正常', '✅ 成功'],
                    ['2024-01-30 14:32:12', '报表服务', '日报生成完成', '✅ 成功'],
                    ['2024-01-30 14:32:11', '用户服务', '登录验证通过', '✅ 成功'],
                    ['2024-01-30 14:32:10', 'ETL Pipeline', '数据抽取完成', '✅ 成功'],
                ],
                rowNum: 5,
                headerBGC: '#dce6f0',
                oddRowBGC: '#ffffff',
                evenRowBGC: '#f5f9fd',
                waitTime: 3000,
            }),

            // ===== 右侧区域 =====
            createComponent('border-right', 'border-box', '右边框', 1440, 220, 450, 420, 10, {
                boxType: 7,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('title-right', 'title', '周数据对比', 1460, 235, 180, 30, 30, {
                text: '📊 周数据对比',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('chart-bar', 'bar-chart', '周对比图', 1455, 270, 420, 350, 20, {
                title: '',
                xAxisData: ['周一', '周二', '周三', '周四', '周五', '周六', '周日'],
                series: [
                    { name: '本周', data: [320, 332, 301, 334, 390, 230, 210] },
                    { name: '上周', data: [220, 182, 191, 234, 290, 330, 310] },
                ],
            }),

            // ===== 右下区域 =====
            createComponent('border-right-bottom', 'border-box', '右下边框', 1440, 660, 450, 400, 10, {
                boxType: 8,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('title-right-bottom', 'title', '服务状态', 1460, 675, 150, 30, 30, {
                text: '⚡ 服务状态',
                fontSize: 18,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('radar', 'radar-chart', '系统健康', 1455, 715, 420, 330, 20, {
                title: '系统健康度',
                indicator: [
                    { name: '响应速度', max: 100 },
                    { name: '稳定性', max: 100 },
                    { name: '可用性', max: 100 },
                    { name: '安全性', max: 100 },
                    { name: '性能', max: 100 },
                ],
                data: [92, 96, 99, 88, 85],
            }),

            // ===== 底部装饰 =====
            createComponent('deco-bottom-1', 'decoration', '底部装饰1', 100, 1050, 300, 20, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('deco-bottom-2', 'decoration', '底部装饰2', 810, 1050, 300, 20, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('deco-bottom-3', 'decoration', '底部装饰3', 1520, 1050, 300, 20, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
        ],
    },
};

/**
 * 内置模板：空白模板
 */
const blankTemplate: ScreenTemplate = {
    id: 'blank',
    name: '空白模板',
    description: '从零开始创建你的数据大屏',
    thumbnail: '📄',
    category: 'blank',
    tags: ['空白', '自定义'],
    config: {
        name: '未命名大屏',
        description: '',
        width: 1920,
        height: 1080,
        backgroundColor: '#1e1f26',
        theme: 'dark-command',
        components: [],
    },
};

/**
 * 内置模板：专利数据中心
 * 深蓝背景，展示专利申请/受理/授权核心指标、类型分布、月度趋势、部门排行和最新授权
 */
const patentDataCenterTemplate: ScreenTemplate = {
    id: 'patent-data-center',
    name: '专利数据中心',
    description: '专利数据可视化大屏：KPI指标、类型占比、月度趋势、部门排行、近期授权、申请详情、超期预警',
    thumbnail: '📋',
    category: 'general',
    tags: ['专利', '知识产权', 'KPI', '趋势'],
    config: {
        name: '专利数据中心',
        description: '专利数据可视化大屏',
        width: 1920,
        height: 1080,
        backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            // =============================================================
            //  顶部标题区  y: 0–80
            // =============================================================
            createComponent('patent-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, {
                backgroundColor: '#044B8C',
                borderWidth: 0,
                borderRadius: 0,
            }),
            createComponent('patent-title', 'title', '主标题', 660, 12, 600, 55, 100, {
                text: '专利数据中心',
                fontSize: 38,
                fontWeight: 'bold',
                color: '#ffffff',
                textAlign: 'center',
            }),
            createComponent('patent-deco-left', 'decoration', '标题装饰左', 200, 30, 400, 35, 99, {
                decorationType: 3,
                color: ['#ffffff', '#88bbdd'],
            }),
            createComponent('patent-deco-right', 'decoration', '标题装饰右', 1320, 30, 400, 35, 99, {
                decorationType: 3,
                color: ['#ffffff', '#88bbdd'],
            }),
            createComponent('patent-datetime', 'datetime', '日期时间', 1660, 22, 220, 35, 98, {
                format: 'YYYY-MM-DD HH:mm:ss',
                fontSize: 16,
                color: '#ffffff',
            }),

            // =============================================================
            //  第一行: KPI 指标卡  y: 78–168  (6 个等宽卡片)
            //  每卡 280w, 间距 20, 起始 x=40
            // =============================================================
            createComponent('patent-kpi-1', 'number-card', '申请总量', 40, 78, 280, 90, 50, {
                title: '申请总量',
                value: 12586,
                prefix: '',
                suffix: '件',
            }),
            createComponent('patent-kpi-2', 'number-card', '受理数量', 340, 78, 280, 90, 50, {
                title: '受理数量',
                value: 10234,
                prefix: '',
                suffix: '件',
            }),
            createComponent('patent-kpi-3', 'number-card', '授权数量', 640, 78, 280, 90, 50, {
                title: '授权数量',
                value: 6892,
                prefix: '',
                suffix: '件',
            }),
            createComponent('patent-kpi-4', 'number-card', '授权率', 940, 78, 280, 90, 50, {
                title: '授权率',
                value: 67.3,
                prefix: '',
                suffix: '%',
            }),
            createComponent('patent-kpi-5', 'number-card', '同比增长', 1240, 78, 280, 90, 50, {
                title: '同比增长',
                value: 12.5,
                prefix: '+',
                suffix: '%',
            }),
            createComponent('patent-kpi-6', 'number-card', '当年授权', 1540, 78, 340, 90, 50, {
                title: '当年授权',
                value: 1856,
                prefix: '',
                suffix: '件',
            }),

            // =============================================================
            //  第二行: 三列图表  y: 180–530
            //  列1(x:30  w:590)  列2(x:640 w:640)  列3(x:1300 w:590)
            // =============================================================

            // ---- 列 1: 专利类型占比 (饼图) ----
            createComponent('patent-border-pie', 'border-box', '类型占比边框', 30, 180, 590, 350, 10, {
                boxType: 7,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-pie-title', 'title', '类型占比标题', 50, 190, 200, 28, 30, {
                text: '专利类型占比',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('patent-pie', 'pie-chart', '专利类型占比', 40, 220, 570, 300, 20, {
                title: '',
                data: [
                    { name: '发明专利', value: 5230 },
                    { name: '实用新型', value: 4826 },
                    { name: '外观设计', value: 2530 },
                ],
            }),

            // ---- 列 2: 月度专利趋势 (折线图) ----
            createComponent('patent-border-line', 'border-box', '月度趋势边框', 640, 180, 640, 350, 10, {
                boxType: 7,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-line-title', 'title', '月度趋势标题', 660, 190, 220, 28, 30, {
                text: '月度专利趋势',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('patent-line', 'line-chart', '月度趋势', 650, 220, 620, 300, 20, {
                title: '',
                xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月',
                    '7月', '8月', '9月', '10月', '11月', '12月'],
                series: [
                    { name: '受理', data: [820, 932, 901, 934, 1290, 1330, 1320, 1100, 1250, 1380, 1420, 1500] },
                    { name: '授权', data: [520, 632, 601, 634, 890, 930, 920, 800, 850, 980, 1020, 1100] },
                ],
            }),

            // ---- 列 3: 部门专利排行 (柱状图) ----
            createComponent('patent-border-bar', 'border-box', '部门排行边框', 1300, 180, 590, 350, 10, {
                boxType: 7,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-bar-title', 'title', '部门排行标题', 1320, 190, 200, 28, 30, {
                text: '部门专利排行',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('patent-bar', 'bar-chart', '部门排行', 1310, 220, 570, 300, 20, {
                title: '',
                xAxisData: ['研发一部', '研发二部', '研发三部', '产品部', '设计部',
                    '测试部', '工程部', '市场部', '质量部', '制造部'],
                series: [
                    { name: '申请数', data: [2350, 1980, 1650, 1420, 1180, 980, 860, 720, 650, 580] },
                ],
            }),

            // =============================================================
            //  第三行: 三列表格  y: 545–1050
            //  同上三列宽度
            // =============================================================

            // ---- 列 1: 近期专利授权 (近半年) ----
            createComponent('patent-border-grant', 'border-box', '近期授权边框', 30, 545, 590, 500, 10, {
                boxType: 8,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-grant-title', 'title', '近期授权标题', 50, 555, 250, 28, 30, {
                text: '近期专利授权（近半年）',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('patent-grant-board', 'table', '近期授权列表', 45, 590, 560, 445, 20, {
                renderMode: 'scroll',
                header: ['授权日期', '专利号', '专利名称', '部门'],
                data: [
                    ['2025-01-28', 'ZL2024100012.5', '一种智能数据处理方法', '研发一部'],
                    ['2025-01-25', 'ZL2024100013.X', '分布式存储系统及装置', '研发二部'],
                    ['2025-01-22', 'ZL2024100014.4', '基于AI的图像识别系统', '研发三部'],
                    ['2025-01-18', 'ZL2024100015.9', '多模态交互界面设计', '设计部'],
                    ['2025-01-15', 'ZL2024100016.3', '高性能缓存优化方法', '研发一部'],
                    ['2024-12-28', 'ZL2024100017.8', '自动化测试框架系统', '测试部'],
                    ['2024-12-20', 'ZL2024100018.0', '数据安全加密传输协议', '研发二部'],
                    ['2024-12-15', 'ZL2024100019.5', '智能推荐算法引擎', '产品部'],
                    ['2024-11-28', 'ZL2024100020.X', '低功耗芯片散热结构', '工程部'],
                    ['2024-11-15', 'ZL2024100021.4', '新型柔性显示面板', '制造部'],
                ],
                rowNum: 8,
                headerBGC: '#dce6f0',
                oddRowBGC: '#ffffff',
                evenRowBGC: '#f5f9fd',
                waitTime: 3000,
            }),

            // ---- 列 2: 当年申请详情 ----
            createComponent('patent-border-detail', 'border-box', '申请详情边框', 640, 545, 640, 500, 10, {
                boxType: 8,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-detail-title', 'title', '申请详情标题', 660, 555, 200, 28, 30, {
                text: '当年申请详情',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#2980b9',
                textAlign: 'left',
            }),
            createComponent('patent-detail-board', 'table', '申请详情列表', 655, 590, 610, 445, 20, {
                renderMode: 'scroll',
                header: ['申请日期', '专利号', '专利名称', '类型', '状态'],
                data: [
                    ['2025-02-05', 'CN2025100001.2', '一种新型机器学习框架', '发明', '已受理'],
                    ['2025-02-03', 'CN2025100002.7', '物联网设备管理平台', '发明', '审查中'],
                    ['2025-01-28', 'CN2025100003.1', '便携式检测装置', '实用新型', '已受理'],
                    ['2025-01-25', 'CN2025100004.6', '智能温控系统', '发明', '已受理'],
                    ['2025-01-20', 'CN2025100005.0', '电子设备外壳结构', '外观设计', '已授权'],
                    ['2025-01-18', 'CN2025100006.5', '自适应负载均衡方法', '发明', '审查中'],
                    ['2025-01-15', 'CN2025100007.X', '新型散热器结构', '实用新型', '已受理'],
                    ['2025-01-10', 'CN2025100008.4', '语音交互处理方法', '发明', '已授权'],
                    ['2025-01-08', 'CN2025100009.9', '数据压缩编码方法', '发明', '审查中'],
                    ['2025-01-05', 'CN2025100010.0', '柔性电路板结构设计', '实用新型', '已受理'],
                ],
                rowNum: 8,
                headerBGC: '#dce6f0',
                oddRowBGC: '#ffffff',
                evenRowBGC: '#f5f9fd',
                waitTime: 3500,
            }),

            // ---- 列 3: 受理超期预警 ----
            createComponent('patent-border-overdue', 'border-box', '超期预警边框', 1300, 545, 590, 500, 10, {
                boxType: 8,
                color: ['#c0392b', '#dc2626'],
            }),
            createComponent('patent-overdue-title', 'title', '超期预警标题', 1320, 555, 250, 28, 30, {
                text: '受理超期预警',
                fontSize: 15,
                fontWeight: 'bold',
                color: '#dc2626',
                textAlign: 'left',
            }),
            createComponent('patent-overdue-board', 'table', '超期预警列表', 1315, 590, 560, 445, 20, {
                renderMode: 'scroll',
                header: ['申请日期', '专利号', '专利名称', '超期天数'],
                data: [
                    ['2023-05-10', 'CN2023100001.5', '高并发消息队列系统', '1006'],
                    ['2023-06-15', 'CN2023100002.X', '智能仓储管理方法', '970'],
                    ['2023-07-20', 'CN2023100003.4', '分布式计算调度引擎', '935'],
                    ['2023-08-08', 'CN2023100004.9', '生物特征识别装置', '916'],
                    ['2023-09-12', 'CN2023100005.3', '自动驾驶决策系统', '881'],
                    ['2023-10-05', 'CN2023100006.8', '量子加密通信协议', '858'],
                    ['2023-11-18', 'CN2023100007.2', '柔性传感器阵列', '814'],
                    ['2023-12-01', 'CN2023100008.7', '智能电网调度方法', '801'],
                    ['2024-01-10', 'CN2024100009.1', '新型催化剂制备方法', '761'],
                    ['2024-02-20', 'CN2024100010.3', '多模态融合检测方法', '720'],
                ],
                rowNum: 8,
                headerBGC: '#fecaca',
                oddRowBGC: '#ffffff',
                evenRowBGC: '#fff1f2',
                waitTime: 3000,
            }),

            // ===== 底部装饰 =====
            createComponent('patent-deco-bottom-1', 'decoration', '底部装饰1', 100, 1052, 300, 18, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-deco-bottom-2', 'decoration', '底部装饰2', 810, 1052, 300, 18, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
            createComponent('patent-deco-bottom-3', 'decoration', '底部装饰3', 1520, 1052, 300, 18, 5, {
                decorationType: 5,
                color: ['#2980b9', '#1a5276'],
            }),
        ],
    },
};

/**
 * 专利数据中心 · 钛合金灰
 * 深灰色调，无 DataV 边框/装饰，纯卡片布局
 */
const patentTitaniumTemplate: ScreenTemplate = {
    id: 'patent-titanium',
    name: '专利数据中心 · 钛合金灰',
    description: '克制专业的深灰色调，无霓虹边框，适合涉密科技企业',
    thumbnail: '🔩',
    category: 'general',
    tags: ['专利', '钛合金', '深灰'],
    config: {
        name: '专利数据中心 · 钛合金灰',
        description: '专利数据可视化大屏（钛合金灰）',
        width: 1920,
        height: 1080,
        backgroundColor: '#1e1f26',
        theme: 'dark-command',
        components: [
            createComponent('ti-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, {
                backgroundColor: '#044B8C',
                borderWidth: 0,
                borderRadius: 0,
            }),
            createComponent('ti-title', 'title', '主标题', 660, 15, 600, 50, 100, {
                text: '专利数据中心', fontSize: 34, fontWeight: '600', color: '#ffffff', textAlign: 'center',
            }),
            createComponent('ti-datetime', 'datetime', '日期时间', 1660, 22, 220, 35, 98, {
                format: 'YYYY-MM-DD HH:mm:ss', fontSize: 16, color: '#ffffff',
            }),
            createComponent('ti-kpi-1', 'number-card', '申请总量', 40, 78, 280, 90, 50, {
                title: '申请总量', value: 12586, prefix: '', suffix: '件',
            }),
            createComponent('ti-kpi-2', 'number-card', '受理数量', 340, 78, 280, 90, 50, {
                title: '受理数量', value: 10234, prefix: '', suffix: '件',
            }),
            createComponent('ti-kpi-3', 'number-card', '授权数量', 640, 78, 280, 90, 50, {
                title: '授权数量', value: 6892, prefix: '', suffix: '件',
            }),
            createComponent('ti-kpi-4', 'number-card', '授权率', 940, 78, 280, 90, 50, {
                title: '授权率', value: 67.3, prefix: '', suffix: '%',
            }),
            createComponent('ti-kpi-5', 'number-card', '同比增长', 1240, 78, 280, 90, 50, {
                title: '同比增长', value: 12.5, prefix: '+', suffix: '%',
            }),
            createComponent('ti-kpi-6', 'number-card', '当年授权', 1540, 78, 340, 90, 50, {
                title: '当年授权', value: 1856, prefix: '', suffix: '件',
            }),
            createComponent('ti-pie-title', 'title', '类型占比标题', 50, 185, 200, 28, 30, {
                text: '专利类型占比', fontSize: 15, fontWeight: '600', color: '#1c2833', textAlign: 'left',
            }),
            createComponent('ti-pie', 'pie-chart', '专利类型占比', 30, 215, 590, 310, 20, {
                title: '', data: [
                    { name: '发明专利', value: 5230 }, { name: '实用新型', value: 4826 }, { name: '外观设计', value: 2530 },
                ],
            }),
            createComponent('ti-line-title', 'title', '月度趋势标题', 650, 185, 220, 28, 30, {
                text: '月度专利趋势', fontSize: 15, fontWeight: '600', color: '#1c2833', textAlign: 'left',
            }),
            createComponent('ti-line', 'line-chart', '月度趋势', 640, 215, 640, 310, 20, {
                title: '',
                xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月', '7月', '8月', '9月', '10月', '11月', '12月'],
                series: [
                    { name: '受理', data: [820, 932, 901, 934, 1290, 1330, 1320, 1100, 1250, 1380, 1420, 1500] },
                    { name: '授权', data: [520, 632, 601, 634, 890, 930, 920, 800, 850, 980, 1020, 1100] },
                ],
            }),
            createComponent('ti-bar-title', 'title', '部门排行标题', 1320, 185, 200, 28, 30, {
                text: '部门专利排行', fontSize: 15, fontWeight: '600', color: '#1c2833', textAlign: 'left',
            }),
            createComponent('ti-bar', 'bar-chart', '部门排行', 1300, 215, 590, 310, 20, {
                title: '',
                xAxisData: ['研发一部', '研发二部', '研发三部', '产品部', '设计部', '测试部', '工程部', '市场部', '质量部', '制造部'],
                series: [{ name: '申请数', data: [2350, 1980, 1650, 1420, 1180, 980, 860, 720, 650, 580] }],
            }),
            createComponent('ti-grant-title', 'title', '近期授权标题', 50, 545, 250, 28, 30, {
                text: '近期专利授权（近半年）', fontSize: 15, fontWeight: '600', color: '#1c2833', textAlign: 'left',
            }),
            createComponent('ti-grant-board', 'table', '近期授权列表', 30, 580, 590, 470, 20, {
                renderMode: 'scroll',
                header: ['授权日期', '专利号', '专利名称', '部门'],
                data: [
                    ['2025-01-28', 'ZL2024100012.5', '一种智能数据处理方法', '研发一部'],
                    ['2025-01-25', 'ZL2024100013.X', '分布式存储系统及装置', '研发二部'],
                    ['2025-01-22', 'ZL2024100014.4', '基于AI的图像识别系统', '研发三部'],
                    ['2025-01-18', 'ZL2024100015.9', '多模态交互界面设计', '设计部'],
                    ['2025-01-15', 'ZL2024100016.3', '高性能缓存优化方法', '研发一部'],
                    ['2024-12-28', 'ZL2024100017.8', '自动化测试框架系统', '测试部'],
                    ['2024-12-20', 'ZL2024100018.0', '数据安全加密传输协议', '研发二部'],
                    ['2024-12-15', 'ZL2024100019.5', '智能推荐算法引擎', '产品部'],
                    ['2024-11-28', 'ZL2024100020.X', '低功耗芯片散热结构', '工程部'],
                    ['2024-11-15', 'ZL2024100021.4', '新型柔性显示面板', '制造部'],
                ],
                rowNum: 8, headerBGC: '#dce6f0',
                oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3000,
            }),
            createComponent('ti-detail-title', 'title', '申请详情标题', 650, 545, 200, 28, 30, {
                text: '当年申请详情', fontSize: 15, fontWeight: '600', color: '#1c2833', textAlign: 'left',
            }),
            createComponent('ti-detail-board', 'table', '申请详情列表', 640, 580, 640, 470, 20, {
                renderMode: 'scroll',
                header: ['申请日期', '专利号', '专利名称', '类型', '状态'],
                data: [
                    ['2025-02-05', 'CN2025100001.2', '一种新型机器学习框架', '发明', '已受理'],
                    ['2025-02-03', 'CN2025100002.7', '物联网设备管理平台', '发明', '审查中'],
                    ['2025-01-28', 'CN2025100003.1', '便携式检测装置', '实用新型', '已受理'],
                    ['2025-01-25', 'CN2025100004.6', '智能温控系统', '发明', '已受理'],
                    ['2025-01-20', 'CN2025100005.0', '电子设备外壳结构', '外观设计', '已授权'],
                    ['2025-01-18', 'CN2025100006.5', '自适应负载均衡方法', '发明', '审查中'],
                    ['2025-01-15', 'CN2025100007.X', '新型散热器结构', '实用新型', '已受理'],
                    ['2025-01-10', 'CN2025100008.4', '语音交互处理方法', '发明', '已授权'],
                    ['2025-01-08', 'CN2025100009.9', '数据压缩编码方法', '发明', '审查中'],
                    ['2025-01-05', 'CN2025100010.0', '柔性电路板结构设计', '实用新型', '已受理'],
                ],
                rowNum: 8, headerBGC: '#dce6f0',
                oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3500,
            }),
            createComponent('ti-overdue-title', 'title', '超期预警标题', 1320, 545, 250, 28, 30, {
                text: '受理超期预警', fontSize: 15, fontWeight: '600', color: '#dc2626', textAlign: 'left',
            }),
            createComponent('ti-overdue-board', 'table', '超期预警列表', 1300, 580, 590, 470, 20, {
                renderMode: 'scroll',
                header: ['申请日期', '专利号', '专利名称', '超期天数'],
                data: [
                    ['2023-05-10', 'CN2023100001.5', '高并发消息队列系统', '1006'],
                    ['2023-06-15', 'CN2023100002.X', '智能仓储管理方法', '970'],
                    ['2023-07-20', 'CN2023100003.4', '分布式计算调度引擎', '935'],
                    ['2023-08-08', 'CN2023100004.9', '生物特征识别装置', '916'],
                    ['2023-09-12', 'CN2023100005.3', '自动驾驶决策系统', '881'],
                    ['2023-10-05', 'CN2023100006.8', '量子加密通信协议', '858'],
                    ['2023-11-18', 'CN2023100007.2', '柔性传感器阵列', '814'],
                    ['2023-12-01', 'CN2023100008.7', '智能电网调度方法', '801'],
                    ['2024-01-10', 'CN2024100009.1', '新型催化剂制备方法', '761'],
                    ['2024-02-20', 'CN2024100010.3', '多模态融合检测方法', '720'],
                ],
                rowNum: 8, headerBGC: '#fecaca',
                oddRowBGC: '#ffffff', evenRowBGC: '#fff1f2', waitTime: 3000,
            }),
        ],
    },
};

/**
 * 商务数据看板 · 白色
 * 参考 Innovation Dashboard 风格，浅灰底 + 白色面板 + ECharts 图表
 * 不使用任何 DataV 组件，纯 ECharts + 基础组件
 */
const businessLightTemplate: ScreenTemplate = {
    id: 'business-light',
    name: '商务数据看板 · 白色',
    description: '浅灰底白面板风格，2x2 图表布局，适合办公会议投屏',
    thumbnail: '📊',
    category: 'general',
    tags: ['商务', '白色', '会议', 'ROI'],
    config: {
        name: '商务数据看板',
        description: '白色商务风格数据看板',
        width: 1920,
        height: 1080,
        backgroundColor: '#1e1f26',
        theme: 'dark-command',
        components: [
            // ===== 顶部标题栏 =====
            createComponent('bl-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, {
                backgroundColor: '#044B8C',
                borderWidth: 0,
                borderRadius: 0,
            }),
            createComponent('bl-title', 'title', '主标题', 660, 18, 600, 44, 100, {
                text: 'Innovation Dashboard', fontSize: 24, fontWeight: '650', color: '#ffffff', textAlign: 'center',
            }),
            createComponent('bl-datetime', 'datetime', '日期时间', 1660, 24, 220, 32, 98, {
                format: 'YYYY-MM-DD HH:mm:ss', fontSize: 13, color: '#ffffff',
            }),

            // ===== KPI 指标卡 =====
            createComponent('bl-kpi-1', 'number-card', '总收入', 30, 76, 290, 80, 50, {
                title: 'Projected Revenue', value: 3085, prefix: '$', suffix: 'M',
            }),
            createComponent('bl-kpi-2', 'number-card', '总成本', 340, 76, 290, 80, 50, {
                title: 'Projected Cost', value: 785, prefix: '$', suffix: 'M',
            }),
            createComponent('bl-kpi-3', 'number-card', '利润率', 650, 76, 290, 80, 50, {
                title: 'Projected Margin', value: 2300, prefix: '$', suffix: 'M',
            }),
            createComponent('bl-kpi-4', 'number-card', '项目数', 960, 76, 290, 80, 50, {
                title: 'Active Projects', value: 6, prefix: '', suffix: '',
            }),
            createComponent('bl-kpi-5', 'number-card', 'ROI', 1270, 76, 290, 80, 50, {
                title: 'Average ROI', value: 293, prefix: '', suffix: '%',
            }),
            createComponent('bl-kpi-6', 'number-card', '对齐得分', 1580, 76, 310, 80, 50, {
                title: 'Alignment Score', value: 4.2, prefix: '', suffix: '/5',
            }),

            // ===== 第一行图表: 柱状图 + 折线图 =====
            createComponent('bl-bar-title', 'title', '收入对比标题', 46, 174, 300, 24, 30, {
                text: 'Projected Return vs Cost', fontSize: 14, fontWeight: '700', color: '#1f2328', textAlign: 'left',
            }),
            createComponent('bl-bar', 'bar-chart', '收入对比', 30, 200, 920, 390, 20, {
                title: '',
                xAxisData: ['FIT3000 Treadmill', 'FIT5000 VR Trainer', 'FIT3100 Cardio', 'Eco Fitness Watch', 'Orio Wearable', 'Orio VR Device'],
                series: [
                    { name: 'Revenue', data: [900, 1250, 520, 260, 95, 60] },
                    { name: 'Cost', data: [200, 180, 280, 70, 35, 22] },
                    { name: 'Margin', data: [700, 1070, 240, 190, 60, 38] },
                ],
            }),

            createComponent('bl-line-title', 'title', '季度趋势标题', 976, 174, 300, 24, 30, {
                text: 'Projected Revenue Trend', fontSize: 14, fontWeight: '700', color: '#1f2328', textAlign: 'left',
            }),
            createComponent('bl-line', 'line-chart', '季度趋势', 960, 200, 930, 390, 20, {
                title: '',
                xAxisData: ['Q1 2024', 'Q2 2024', 'Q3 2024', 'Q4 2024', 'Q1 2025', 'Q2 2025'],
                series: [
                    { name: 'Revenue', data: [420, 580, 760, 920, 1050, 1250] },
                    { name: 'Cost', data: [180, 210, 240, 260, 280, 310] },
                ],
            }),

            // ===== 第二行图表: 饼图 + 柱状图 =====
            createComponent('bl-pie-title', 'title', '投资组合标题', 46, 608, 300, 24, 30, {
                text: 'Portfolio Distribution', fontSize: 14, fontWeight: '700', color: '#1f2328', textAlign: 'left',
            }),
            createComponent('bl-pie', 'pie-chart', '投资组合', 30, 634, 920, 420, 20, {
                title: '', data: [
                    { name: 'Fitness Equipment', value: 2670 },
                    { name: 'Wearable Devices', value: 355 },
                    { name: 'VR Products', value: 1310 },
                    { name: 'IoT Sensors', value: 450 },
                ],
            }),

            createComponent('bl-score-title', 'title', '评估得分标题', 976, 608, 300, 24, 30, {
                text: 'Strategic Alignment Scores', fontSize: 14, fontWeight: '700', color: '#1f2328', textAlign: 'left',
            }),
            createComponent('bl-score', 'bar-chart', '评估得分', 960, 634, 930, 420, 20, {
                title: '',
                xAxisData: ['FIT3000', 'FIT5000', 'FIT3100', 'Eco Watch', 'Orio', 'Orio VR'],
                series: [
                    { name: 'Impact', data: [3, 5, 4, 3, 2, 2] },
                    { name: 'Supply Fit', data: [4, 5, 4, 3, 2, 2] },
                    { name: 'Alignment', data: [4, 5, 4, 3, 2, 2] },
                ],
            }),
        ],
    },
};

// ============================================================
// 空白模板 - 不同尺寸
// ============================================================
const blank4kTemplate: ScreenTemplate = {
    id: 'blank-4k', name: '空白模板 · 4K', description: '3840×2160 超高清空白大屏', thumbnail: '🖥️',
    category: 'blank', tags: ['空白', '4K', '超高清'],
    config: { name: '未命名大屏(4K)', description: '', width: 3840, height: 2160, backgroundColor: '#1e1f26', theme: 'dark-command', components: [] },
};
const blankSmallTemplate: ScreenTemplate = {
    id: 'blank-small', name: '空白模板 · 小屏', description: '1280×720 小屏幕空白模板', thumbnail: '📱',
    category: 'blank', tags: ['空白', '小屏', '720p'],
    config: { name: '未命名大屏(720p)', description: '', width: 1280, height: 720, backgroundColor: '#1e1f26', theme: 'dark-command', components: [] },
};

// ============================================================
// 政务/智慧城市模板
// ============================================================
const smartCityTemplate: ScreenTemplate = {
    id: 'smart-city', name: '智慧城市总览', description: '中间地图+左右数据面板，适合城市管理/政务展示', thumbnail: '🏙️',
    category: 'government', tags: ['智慧城市', '政务', '地图', '监控'],
    config: {
        name: '智慧城市总览', description: '智慧城市数据大屏', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('sc-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('sc-title', 'title', '主标题', 660, 12, 600, 55, 100, { text: '智慧城市运营中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('sc-deco-l', 'decoration', '装饰左', 200, 30, 400, 35, 99, { decorationType: 3, color: ['#ffffff', '#88bbdd'] }),
            createComponent('sc-deco-r', 'decoration', '装饰右', 1320, 30, 400, 35, 99, { decorationType: 3, color: ['#ffffff', '#88bbdd'] }),
            createComponent('sc-dt', 'datetime', '时间', 1660, 22, 220, 35, 98, { format: 'YYYY-MM-DD HH:mm:ss', fontSize: 16, color: '#ffffff' }),
            createComponent('sc-kpi-1', 'number-card', '常住人口', 40, 80, 220, 85, 50, { title: '常住人口(万)', value: 1862, prefix: '', suffix: '' }),
            createComponent('sc-kpi-2', 'number-card', '今日车流', 280, 80, 220, 85, 50, { title: '今日车流(万)', value: 342, prefix: '', suffix: '' }),
            createComponent('sc-kpi-3', 'number-card', '空气质量', 1420, 80, 220, 85, 50, { title: '空气质量(AQI)', value: 45, prefix: '', suffix: '' }),
            createComponent('sc-kpi-4', 'number-card', '城市安全指数', 1660, 80, 220, 85, 50, { title: '安全指数', value: 96.8, prefix: '', suffix: '' }),
            createComponent('sc-border-l', 'border-box', '左边框', 30, 180, 470, 440, 10, { boxType: 7, color: ['#2980b9', '#1a5276'] }),
            createComponent('sc-bar', 'bar-chart', '各区人口', 45, 210, 440, 400, 20, { title: '各区常住人口', xAxisData: ['A区', 'B区', 'C区', 'D区', 'E区', 'F区'], series: [{ name: '人口(万)', data: [320, 285, 256, 198, 175, 168] }] }),
            createComponent('sc-map', 'map-chart', '中心地图', 520, 180, 880, 520, 20, { title: '城市区域分布', mapScope: 'china', usePresetGeoJson: true, enableRegionDrill: true, regionVariableKey: 'region', regions: [{ name: '北京市', code: '110000', value: 120 }, { name: '上海市', code: '310000', value: 180 }, { name: '广东省', code: '440000', value: 140 }, { name: '浙江省', code: '330000', value: 95 }] }),
            createComponent('sc-border-r', 'border-box', '右边框', 1420, 180, 470, 440, 10, { boxType: 7, color: ['#2980b9', '#1a5276'] }),
            createComponent('sc-pie', 'pie-chart', '服务分布', 1435, 210, 440, 400, 20, { title: '公共服务占比', data: [{ name: '交通', value: 35 }, { name: '教育', value: 25 }, { name: '医疗', value: 20 }, { name: '环保', value: 12 }, { name: '安防', value: 8 }] }),
            createComponent('sc-border-bl', 'border-box', '左下边框', 30, 640, 620, 420, 10, { boxType: 8, color: ['#2980b9', '#1a5276'] }),
            createComponent('sc-line', 'line-chart', '月度趋势', 45, 670, 590, 380, 20, { title: '月度事件趋势', xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'], series: [{ name: '交通事件', data: [120, 132, 101, 134, 90, 80] }, { name: '治安事件', data: [60, 72, 51, 74, 50, 40] }] }),
            createComponent('sc-border-br', 'border-box', '右下边框', 670, 640, 1220, 420, 10, { boxType: 8, color: ['#2980b9', '#1a5276'] }),
            createComponent('sc-board', 'table', '实时事件', 685, 670, 1190, 380, 20, { renderMode: 'scroll', header: ['时间', '区域', '事件类型', '状态'], data: [['14:32', 'A区', '交通拥堵', '处理中'], ['14:28', 'C区', '消防报警', '已处置'], ['14:25', 'B区', '公共设施报修', '已派单'], ['14:20', 'E区', '噪音投诉', '已处置'], ['14:15', 'D区', '道路积水', '处理中']], rowNum: 6, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 2500 }),
        ],
    },
};

const govServiceTemplate: ScreenTemplate = {
    id: 'gov-service', name: '政务服务大屏', description: '政务服务数据展示，办件量/满意度/服务效率', thumbnail: '🏛️',
    category: 'government', tags: ['政务', '服务', '办件', '满意度'],
    config: {
        name: '政务服务大屏', description: '政务服务运营数据', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('gs-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('gs-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '政务服务运营大屏', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('gs-kpi-1', 'number-card', '累计办件', 40, 85, 290, 85, 50, { title: '累计办件量', value: 1286534, prefix: '', suffix: '' }),
            createComponent('gs-kpi-2', 'number-card', '今日办件', 350, 85, 290, 85, 50, { title: '今日办件', value: 3256, prefix: '', suffix: '' }),
            createComponent('gs-kpi-3', 'number-card', '满意度', 660, 85, 290, 85, 50, { title: '群众满意度', value: 98.6, prefix: '', suffix: '%' }),
            createComponent('gs-kpi-4', 'number-card', '在线率', 970, 85, 290, 85, 50, { title: '系统在线率', value: 99.97, prefix: '', suffix: '%' }),
            createComponent('gs-kpi-5', 'number-card', '平均时长', 1280, 85, 290, 85, 50, { title: '平均办理(分)', value: 12.5, prefix: '', suffix: '' }),
            createComponent('gs-kpi-6', 'number-card', '好评率', 1590, 85, 290, 85, 50, { title: '好评率', value: 96.3, prefix: '', suffix: '%' }),
            createComponent('gs-bar', 'bar-chart', '部门办件量', 30, 190, 620, 400, 20, { title: '部门办件量TOP10', xAxisData: ['民政局', '人社局', '住建局', '公安局', '市监局', '教育局', '卫健委', '交通局'], series: [{ name: '办件量', data: [4560, 3890, 3420, 3100, 2860, 2540, 2100, 1850] }] }),
            createComponent('gs-line', 'line-chart', '月度趋势', 670, 190, 620, 400, 20, { title: '月度办件趋势', xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'], series: [{ name: '办件量', data: [42000, 38000, 45000, 48000, 52000, 56000] }, { name: '在线办件', data: [28000, 26000, 32000, 36000, 40000, 45000] }] }),
            createComponent('gs-pie', 'pie-chart', '办件类型', 1310, 190, 580, 400, 20, { title: '办件类型分布', data: [{ name: '即办件', value: 45 }, { name: '承诺件', value: 30 }, { name: '联办件', value: 15 }, { name: '上报件', value: 10 }] }),
            createComponent('gs-board', 'table', '实时办件', 30, 610, 920, 440, 20, { renderMode: 'scroll', header: ['时间', '事项', '部门', '状态'], data: [['14:30', '营业执照变更', '市监局', '已办结'], ['14:28', '社保转移', '人社局', '办理中'], ['14:25', '不动产登记', '住建局', '已办结'], ['14:22', '户口迁移', '公安局', '办理中'], ['14:20', '婚姻登记', '民政局', '已办结'], ['14:18', '食品经营许可', '市监局', '审核中']], rowNum: 7, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3000 }),
            createComponent('gs-gauge', 'gauge-chart', '效率仪表', 970, 620, 300, 300, 20, { title: '办结效率', value: 95.2, min: 0, max: 100 }),
            createComponent('gs-ranking', 'scroll-ranking', '窗口排名', 1290, 620, 590, 430, 20, { data: [{ name: '1号窗口', value: 156 }, { name: '2号窗口', value: 142 }, { name: '3号窗口', value: 128 }, { name: '4号窗口', value: 115 }, { name: '5号窗口', value: 98 }], rowNum: 5, waitTime: 2000 }),
        ],
    },
};

// ============================================================
// 制造/能源模板
// ============================================================
const productionMonitorTemplate: ScreenTemplate = {
    id: 'production-monitor', name: '生产监控大屏', description: '工厂生产线实时监控，OEE/产量/告警', thumbnail: '🏭',
    category: 'manufacturing', tags: ['生产', '制造', 'OEE', '产线'],
    config: {
        name: '生产监控大屏', description: '生产线实时监控', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('pm-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('pm-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '智能制造监控中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('pm-dt', 'datetime', '时间', 1660, 22, 220, 35, 98, { format: 'YYYY-MM-DD HH:mm:ss', fontSize: 16, color: '#ffffff' }),
            createComponent('pm-g1', 'gauge-chart', 'OEE', 40, 85, 220, 220, 50, { title: 'OEE', value: 87.5, min: 0, max: 100 }),
            createComponent('pm-g2', 'gauge-chart', '可用率', 280, 85, 220, 220, 50, { title: '可用率', value: 95.2, min: 0, max: 100 }),
            createComponent('pm-g3', 'gauge-chart', '性能率', 520, 85, 220, 220, 50, { title: '性能率', value: 92.1, min: 0, max: 100 }),
            createComponent('pm-g4', 'gauge-chart', '良品率', 760, 85, 220, 220, 50, { title: '良品率', value: 99.6, min: 0, max: 100 }),
            createComponent('pm-kpi-1', 'number-card', '今日产量', 1020, 85, 210, 85, 50, { title: '今日产量', value: 12560, prefix: '', suffix: '' }),
            createComponent('pm-kpi-2', 'number-card', '计划达成', 1250, 85, 210, 85, 50, { title: '计划达成率', value: 98.7, prefix: '', suffix: '%' }),
            createComponent('pm-kpi-3', 'number-card', '故障次数', 1480, 85, 200, 85, 50, { title: '今日故障', value: 3, prefix: '', suffix: '次' }),
            createComponent('pm-kpi-4', 'number-card', '能耗', 1700, 85, 180, 85, 50, { title: '累计能耗(kWh)', value: 28560, prefix: '', suffix: '' }),
            createComponent('pm-line', 'line-chart', '产量趋势', 30, 320, 620, 360, 20, { title: '24小时产量趋势', xAxisData: ['00:00', '02:00', '04:00', '06:00', '08:00', '10:00', '12:00', '14:00', '16:00', '18:00', '20:00', '22:00'], series: [{ name: '产量', data: [0, 0, 0, 120, 480, 520, 310, 540, 560, 480, 420, 280] }, { name: '计划', data: [0, 0, 0, 500, 500, 500, 300, 500, 500, 500, 500, 300] }] }),
            createComponent('pm-bar', 'bar-chart', '产线对比', 670, 320, 620, 360, 20, { title: '产线产量对比', xAxisData: ['A线', 'B线', 'C线', 'D线', 'E线'], series: [{ name: '实际', data: [2560, 2340, 2180, 1980, 1560] }, { name: '计划', data: [2500, 2500, 2300, 2000, 1800] }] }),
            createComponent('pm-pie', 'pie-chart', '停机原因', 1310, 320, 580, 360, 20, { title: '停机原因分布', data: [{ name: '设备故障', value: 35 }, { name: '物料短缺', value: 25 }, { name: '换型调试', value: 20 }, { name: '品质异常', value: 12 }, { name: '计划停机', value: 8 }] }),
            createComponent('pm-progress1', 'progress-bar', '产线A进度', 40, 700, 420, 35, 20, { value: 95, showLabel: true }),
            createComponent('pm-progress2', 'progress-bar', '产线B进度', 40, 745, 420, 35, 20, { value: 88, showLabel: true }),
            createComponent('pm-progress3', 'progress-bar', '产线C进度', 40, 790, 420, 35, 20, { value: 92, showLabel: true }),
            createComponent('pm-progress4', 'progress-bar', '产线D进度', 40, 835, 420, 35, 20, { value: 76, showLabel: true }),
            createComponent('pm-board', 'table', '告警列表', 490, 700, 900, 350, 20, { renderMode: 'scroll', header: ['时间', '产线', '设备', '告警内容', '级别'], data: [['14:32', 'A线', '注塑机#3', '温度超限 285°C', '警告'], ['14:28', 'C线', '输送带#1', '速度异常', '提示'], ['14:15', 'B线', 'CNC#5', '刀具寿命到期', '提示'], ['13:50', 'D线', '焊接机#2', '焊接质量异常', '警告'], ['13:30', 'A线', '冲压机#1', '液压压力低', '严重']], rowNum: 6, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3000 }),
            createComponent('pm-ranking', 'scroll-ranking', '设备效率', 1410, 700, 480, 350, 20, { data: [{ name: 'CNC加工中心', value: 96 }, { name: '注塑机组', value: 92 }, { name: '冲压线', value: 89 }, { name: '焊接工站', value: 85 }, { name: '喷涂线', value: 82 }], rowNum: 5, waitTime: 2000 }),
        ],
    },
};

const energyManagementTemplate: ScreenTemplate = {
    id: 'energy-management', name: '能源管理大屏', description: '能耗监测/碳排放/节能分析', thumbnail: '⚡',
    category: 'manufacturing', tags: ['能源', '能耗', '碳排放', '节能'],
    config: {
        name: '能源管理大屏', description: '企业能源管理数据', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('em-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('em-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '能源管理监控平台', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('em-kpi-1', 'number-card', '总能耗', 40, 85, 290, 85, 50, { title: '今日总能耗(kWh)', value: 128560, prefix: '', suffix: '' }),
            createComponent('em-kpi-2', 'number-card', '碳排放', 350, 85, 290, 85, 50, { title: '碳排放(tCO2)', value: 86.2, prefix: '', suffix: '' }),
            createComponent('em-kpi-3', 'number-card', '节能率', 660, 85, 290, 85, 50, { title: '节能达成率', value: 92.5, prefix: '', suffix: '%' }),
            createComponent('em-kpi-4', 'number-card', '用电成本', 970, 85, 290, 85, 50, { title: '今日电费(元)', value: 89650, prefix: '¥', suffix: '' }),
            createComponent('em-line', 'line-chart', '能耗趋势', 30, 190, 920, 400, 20, { title: '24小时能耗趋势', xAxisData: ['00:00', '04:00', '08:00', '12:00', '16:00', '20:00'], series: [{ name: '电能(kWh)', data: [2800, 1500, 8200, 12500, 11800, 6200] }, { name: '天然气(m³)', data: [120, 80, 350, 480, 420, 200] }] }),
            createComponent('em-pie', 'pie-chart', '能源结构', 970, 190, 460, 400, 20, { title: '能源消费结构', data: [{ name: '电力', value: 65 }, { name: '天然气', value: 20 }, { name: '蒸汽', value: 10 }, { name: '其他', value: 5 }] }),
            createComponent('em-bar', 'bar-chart', '车间对比', 1450, 190, 440, 400, 20, { title: '车间能耗对比', xAxisData: ['一车间', '二车间', '三车间', '四车间'], series: [{ name: '能耗', data: [42000, 38000, 28000, 20000] }] }),
            createComponent('em-combo', 'combo-chart', '月度能耗', 30, 610, 920, 440, 20, { title: '月度能耗与成本', xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'], series: [{ name: '能耗(万kWh)', type: 'bar', yAxisIndex: 0, data: [380, 350, 420, 460, 440, 400] }, { name: '成本(万元)', type: 'line', yAxisIndex: 1, data: [268, 245, 296, 325, 310, 282] }], yAxis: [{ name: '能耗(万kWh)' }, { name: '成本(万元)' }] }),
            createComponent('em-ranking', 'scroll-ranking', '耗能排行', 970, 620, 450, 430, 20, { data: [{ name: '空调系统', value: 35200 }, { name: '生产设备', value: 28600 }, { name: '照明系统', value: 12400 }, { name: '压缩空气', value: 8900 }, { name: '其他', value: 5400 }], rowNum: 5, waitTime: 2000 }),
            createComponent('em-gauge', 'gauge-chart', '节能指数', 1450, 620, 430, 300, 20, { title: '节能指数', value: 92.5, min: 0, max: 100 }),
        ],
    },
};

// ============================================================
// 零售/电商模板
// ============================================================
const salesRealtimeTemplate: ScreenTemplate = {
    id: 'sales-realtime', name: '销售实时大屏', description: 'GMV/订单量/区域销售实时监控', thumbnail: '💰',
    category: 'retail', tags: ['销售', 'GMV', '电商', '实时'],
    config: {
        name: '销售实时大屏', description: '销售数据实时监控', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('sr-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('sr-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '全渠道销售实时监控', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('sr-dt', 'datetime', '时间', 1660, 22, 220, 35, 98, { format: 'YYYY-MM-DD HH:mm:ss', fontSize: 16, color: '#ffffff' }),
            createComponent('sr-kpi-gmv', 'number-card', 'GMV', 560, 80, 340, 100, 50, { title: '今日GMV', value: 8956234, prefix: '¥', suffix: '', valueFontSize: 42, valueColor: '#d4850a' }),
            createComponent('sr-kpi-1', 'number-card', '订单量', 40, 80, 240, 85, 50, { title: '今日订单', value: 42568, prefix: '', suffix: '' }),
            createComponent('sr-kpi-2', 'number-card', '客单价', 300, 80, 240, 85, 50, { title: '客单价', value: 210, prefix: '¥', suffix: '' }),
            createComponent('sr-kpi-3', 'number-card', '转化率', 960, 80, 240, 85, 50, { title: '转化率', value: 3.8, prefix: '', suffix: '%' }),
            createComponent('sr-kpi-4', 'number-card', '退货率', 1220, 80, 240, 85, 50, { title: '退货率', value: 2.1, prefix: '', suffix: '%' }),
            createComponent('sr-kpi-5', 'number-card', '新客占比', 1480, 80, 200, 85, 50, { title: '新客占比', value: 28.5, prefix: '', suffix: '%' }),
            createComponent('sr-kpi-6', 'number-card', '复购率', 1700, 80, 180, 85, 50, { title: '复购率', value: 45.2, prefix: '', suffix: '%' }),
            createComponent('sr-map', 'map-chart', '区域销售', 30, 190, 620, 440, 20, { title: '区域销售分布', mapScope: 'china', mapMode: 'bubble', usePresetGeoJson: true, scatterData: [{ name: '北京', value: [116.46, 39.92, 2600] }, { name: '上海', value: [121.48, 31.22, 3200] }, { name: '广州', value: [113.23, 23.16, 1800] }, { name: '深圳', value: [114.07, 22.62, 1500] }, { name: '杭州', value: [120.19, 30.26, 1200] }], bubbleSizeRange: [10, 40] }),
            createComponent('sr-line', 'line-chart', '销售趋势', 670, 190, 620, 440, 20, { title: '24小时GMV趋势', xAxisData: ['00:00', '02:00', '04:00', '06:00', '08:00', '10:00', '12:00', '14:00', '16:00', '18:00', '20:00', '22:00'], series: [{ name: '今日', data: [120, 80, 50, 30, 180, 520, 680, 560, 450, 620, 890, 780] }, { name: '昨日', data: [100, 70, 45, 25, 160, 480, 620, 520, 410, 580, 820, 720] }] }),
            createComponent('sr-funnel', 'funnel-chart', '转化漏斗', 1310, 190, 580, 440, 20, { title: '购买转化漏斗', data: [{ name: '浏览', value: 100 }, { name: '加购', value: 42 }, { name: '下单', value: 28 }, { name: '付款', value: 22 }, { name: '签收', value: 20 }] }),
            createComponent('sr-ranking', 'scroll-ranking', '品类排行', 30, 650, 620, 400, 20, { data: [{ name: '数码电子', value: 2850000 }, { name: '服饰鞋包', value: 2120000 }, { name: '美妆护肤', value: 1560000 }, { name: '食品饮料', value: 980000 }, { name: '家居日用', value: 720000 }, { name: '母婴玩具', value: 560000 }], rowNum: 6, waitTime: 2000 }),
            createComponent('sr-board', 'table', '实时订单', 670, 650, 1220, 400, 20, { renderMode: 'scroll', header: ['时间', '订单号', '商品', '金额', '城市'], data: [['14:32:15', 'SO20260224001', 'iPhone 16 Pro', '¥8,999', '上海'], ['14:32:12', 'SO20260224002', 'AirPods Pro', '¥1,899', '北京'], ['14:32:08', 'SO20260224003', 'Nike AJ1', '¥1,299', '广州'], ['14:31:55', 'SO20260224004', '戴森吹风机', '¥3,290', '杭州'], ['14:31:48', 'SO20260224005', 'MacBook Air', '¥9,999', '深圳']], rowNum: 7, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 2000 }),
        ],
    },
};

const storeOperationTemplate: ScreenTemplate = {
    id: 'store-operation', name: '门店运营看板', description: '门店销售对比/日趋势/品类占比', thumbnail: '🏪',
    category: 'retail', tags: ['门店', '零售', '运营', '对比'],
    config: {
        name: '门店运营看板', description: '门店运营数据看板', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('so-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('so-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '门店运营分析看板', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('so-kpi-1', 'number-card', '总营收', 40, 85, 290, 85, 50, { title: '今日总营收', value: 856200, prefix: '¥', suffix: '' }),
            createComponent('so-kpi-2', 'number-card', '客流量', 350, 85, 290, 85, 50, { title: '今日客流', value: 12860, prefix: '', suffix: '' }),
            createComponent('so-kpi-3', 'number-card', '坪效', 660, 85, 290, 85, 50, { title: '坪效(元/㎡)', value: 285, prefix: '', suffix: '' }),
            createComponent('so-kpi-4', 'number-card', '人效', 970, 85, 290, 85, 50, { title: '人效(元/人)', value: 4280, prefix: '', suffix: '' }),
            createComponent('so-bar', 'bar-chart', '门店对比', 30, 190, 620, 400, 20, { title: '门店销售额对比', xAxisData: ['旗舰店', 'A商场店', 'B广场店', 'C购物中心', 'D社区店', 'E机场店'], series: [{ name: '销售额', data: [186000, 152000, 128000, 96000, 72000, 56000] }] }),
            createComponent('so-line', 'line-chart', '日趋势', 670, 190, 620, 400, 20, { title: '近7日销售趋势', xAxisData: ['周一', '周二', '周三', '周四', '周五', '周六', '周日'], series: [{ name: '销售额', data: [120000, 115000, 125000, 118000, 135000, 186000, 168000] }, { name: '客流', data: [1800, 1720, 1850, 1760, 2100, 2860, 2540] }] }),
            createComponent('so-pie', 'pie-chart', '品类占比', 1310, 190, 580, 400, 20, { title: '品类销售占比', data: [{ name: '服饰', value: 35 }, { name: '鞋品', value: 25 }, { name: '配饰', value: 20 }, { name: '箱包', value: 12 }, { name: '其他', value: 8 }] }),
            createComponent('so-combo', 'combo-chart', '客单价趋势', 30, 610, 920, 440, 20, { title: '销售额与客单价', xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'], series: [{ name: '销售额(万)', type: 'bar', yAxisIndex: 0, data: [580, 520, 620, 680, 650, 720] }, { name: '客单价', type: 'line', yAxisIndex: 1, data: [210, 195, 225, 238, 230, 252] }], yAxis: [{ name: '销售额(万)' }, { name: '客单价(元)' }] }),
            createComponent('so-ranking', 'scroll-ranking', 'TOP商品', 970, 620, 920, 430, 20, { data: [{ name: '经典款外套', value: 56800 }, { name: '限定版运动鞋', value: 48200 }, { name: '真丝连衣裙', value: 42500 }, { name: '设计师手袋', value: 38900 }, { name: '羊绒围巾', value: 32600 }], rowNum: 5, waitTime: 2000 }),
        ],
    },
};

// ============================================================
// 金融/风控模板
// ============================================================
const financeMonitorTemplate: ScreenTemplate = {
    id: 'finance-monitor', name: '资金监控大屏', description: '资金流动/结构分析/交易明细', thumbnail: '🏦',
    category: 'finance', tags: ['金融', '资金', '交易', '监控'],
    config: {
        name: '资金监控大屏', description: '资金监控数据大屏', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('fm-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('fm-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '资金监控中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('fm-kpi-1', 'number-card', '总资产', 40, 85, 290, 85, 50, { title: '管理总资产(亿)', value: 1256.8, prefix: '¥', suffix: '' }),
            createComponent('fm-kpi-2', 'number-card', '今日流入', 350, 85, 290, 85, 50, { title: '今日流入(万)', value: 86520, prefix: '¥', suffix: '' }),
            createComponent('fm-kpi-3', 'number-card', '今日流出', 660, 85, 290, 85, 50, { title: '今日流出(万)', value: 72350, prefix: '¥', suffix: '' }),
            createComponent('fm-kpi-4', 'number-card', '净流入', 970, 85, 290, 85, 50, { title: '净流入(万)', value: 14170, prefix: '¥', suffix: '' }),
            createComponent('fm-line', 'line-chart', '资金流趋势', 30, 190, 920, 400, 20, { title: '近30日资金流趋势', xAxisData: ['1日', '5日', '10日', '15日', '20日', '25日', '30日'], series: [{ name: '流入', data: [8200, 9100, 7800, 8600, 9500, 10200, 8650] }, { name: '流出', data: [7100, 8200, 6900, 7800, 8600, 9100, 7235] }] }),
            createComponent('fm-pie', 'pie-chart', '资产结构', 970, 190, 460, 400, 20, { title: '资产结构分布', data: [{ name: '固定收益', value: 45 }, { name: '权益投资', value: 25 }, { name: '货币基金', value: 15 }, { name: '另类投资', value: 10 }, { name: '现金', value: 5 }] }),
            createComponent('fm-waterfall', 'waterfall-chart', '资金变动', 1450, 190, 440, 400, 20, { title: '月度资金变动', data: [{ name: '期初', value: 10000, isTotal: true }, { name: '利息收入', value: 800 }, { name: '投资收益', value: 1200 }, { name: '运营支出', value: -600 }, { name: '税费', value: -200 }, { name: '期末', value: 11200, isTotal: true }] }),
            createComponent('fm-board', 'table', '交易明细', 30, 610, 1200, 440, 20, { renderMode: 'scroll', header: ['时间', '交易类型', '对手方', '金额(万)', '状态'], data: [['14:32', '融资', '工商银行', '+5,000', '已完成'], ['14:28', '投资', '国债', '-3,200', '已完成'], ['14:22', '回款', '项目A', '+1,800', '已完成'], ['14:18', '付款', '供应商B', '-960', '处理中'], ['14:12', '收款', '客户C', '+2,400', '已完成']], rowNum: 7, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3000 }),
            createComponent('fm-gauge', 'gauge-chart', '流动性', 1250, 620, 300, 300, 20, { title: '流动性指标', value: 85, min: 0, max: 100 }),
            createComponent('fm-radar', 'radar-chart', '风险评估', 1570, 620, 320, 300, 20, { title: '风险评估', indicator: [{ name: '信用风险', max: 100 }, { name: '市场风险', max: 100 }, { name: '流动性', max: 100 }, { name: '操作风险', max: 100 }, { name: '合规风险', max: 100 }], data: [85, 72, 88, 92, 95] }),
        ],
    },
};

const riskAlertTemplate: ScreenTemplate = {
    id: 'risk-alert', name: '风控预警大屏', description: '风险等级/告警滚动/风险分布', thumbnail: '🛡️',
    category: 'finance', tags: ['风控', '预警', '风险', '合规'],
    config: {
        name: '风控预警大屏', description: '风控预警数据大屏', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('ra-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('ra-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '风控预警监控中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('ra-kpi-1', 'number-card', '待处理告警', 40, 85, 290, 85, 50, { title: '待处理告警', value: 23, prefix: '', suffix: '条', valueColor: '#c0392b' }),
            createComponent('ra-kpi-2', 'number-card', '今日新增', 350, 85, 290, 85, 50, { title: '今日新增', value: 8, prefix: '', suffix: '条' }),
            createComponent('ra-kpi-3', 'number-card', '处置率', 660, 85, 290, 85, 50, { title: '处置率', value: 94.5, prefix: '', suffix: '%' }),
            createComponent('ra-kpi-4', 'number-card', '误报率', 970, 85, 290, 85, 50, { title: '误报率', value: 3.2, prefix: '', suffix: '%' }),
            createComponent('ra-g1', 'gauge-chart', '风险等级', 40, 190, 280, 280, 50, { title: '综合风险', value: 32, min: 0, max: 100 }),
            createComponent('ra-g2', 'gauge-chart', '信用风险', 340, 190, 280, 280, 50, { title: '信用风险', value: 28, min: 0, max: 100 }),
            createComponent('ra-g3', 'gauge-chart', '市场风险', 640, 190, 280, 280, 50, { title: '市场风险', value: 42, min: 0, max: 100 }),
            createComponent('ra-g4', 'gauge-chart', '操作风险', 940, 190, 280, 280, 50, { title: '操作风险', value: 18, min: 0, max: 100 }),
            createComponent('ra-map', 'map-chart', '风险分布', 1240, 190, 650, 380, 20, { title: '区域风险分布', mapScope: 'china', usePresetGeoJson: true, enableRegionDrill: false, regionVariableKey: 'region', regions: [{ name: '北京市', code: '110000', value: 45 }, { name: '上海市', code: '310000', value: 38 }, { name: '广东省', code: '440000', value: 52 }, { name: '浙江省', code: '330000', value: 28 }, { name: '江苏省', code: '320000', value: 32 }] }),
            createComponent('ra-board', 'table', '告警列表', 30, 490, 1190, 560, 20, { renderMode: 'scroll', header: ['时间', '告警ID', '风险类型', '客户/对象', '风险等级', '状态'], data: [['14:32', 'RA-20260224-001', '异常交易', '客户A', '高', '待处理'], ['14:28', 'RA-20260224-002', '信用违约', '企业B', '中', '处理中'], ['14:22', 'RA-20260224-003', '合规风险', '项目C', '低', '已处置'], ['14:18', 'RA-20260224-004', '欺诈嫌疑', '账户D', '高', '待处理'], ['14:12', 'RA-20260224-005', '大额转账', '客户E', '中', '已处置']], rowNum: 8, headerBGC: '#fecaca', oddRowBGC: '#ffffff', evenRowBGC: '#fff1f2', waitTime: 3000 }),
            createComponent('ra-line', 'line-chart', '告警趋势', 1240, 590, 650, 460, 20, { title: '近7日告警趋势', xAxisData: ['周一', '周二', '周三', '周四', '周五', '周六', '周日'], series: [{ name: '高风险', data: [3, 5, 2, 4, 6, 1, 2] }, { name: '中风险', data: [8, 12, 6, 10, 14, 4, 6] }, { name: '低风险', data: [15, 18, 12, 16, 20, 8, 10] }] }),
        ],
    },
};

// ============================================================
// 教育/医疗模板
// ============================================================
const campusDataTemplate: ScreenTemplate = {
    id: 'campus-data', name: '校园数据大屏', description: '在校生/教师/班级/成绩数据', thumbnail: '🎓',
    category: 'education', tags: ['教育', '校园', '学生', '教学'],
    config: {
        name: '校园数据大屏', description: '校园数据可视化大屏', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('cd-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('cd-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '智慧校园数据中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('cd-kpi-1', 'number-card', '在校生', 40, 85, 290, 85, 50, { title: '在校学生', value: 12860, prefix: '', suffix: '人' }),
            createComponent('cd-kpi-2', 'number-card', '教师', 350, 85, 290, 85, 50, { title: '教职工', value: 856, prefix: '', suffix: '人' }),
            createComponent('cd-kpi-3', 'number-card', '班级', 660, 85, 290, 85, 50, { title: '教学班级', value: 420, prefix: '', suffix: '个' }),
            createComponent('cd-kpi-4', 'number-card', '就业率', 970, 85, 290, 85, 50, { title: '就业率', value: 96.8, prefix: '', suffix: '%' }),
            createComponent('cd-bar', 'bar-chart', '学院人数', 30, 190, 620, 400, 20, { title: '学院在校生人数', xAxisData: ['计算机', '经管', '外语', '机械', '艺术', '医学', '法学', '理学'], series: [{ name: '在校生', data: [2860, 2120, 1650, 1420, 1080, 960, 850, 720] }] }),
            createComponent('cd-pie', 'pie-chart', '学历分布', 670, 190, 580, 400, 20, { title: '学历层次分布', data: [{ name: '本科', value: 65 }, { name: '硕士', value: 25 }, { name: '博士', value: 8 }, { name: '其他', value: 2 }] }),
            createComponent('cd-radar', 'radar-chart', '教学评估', 1270, 190, 620, 400, 20, { title: '教学质量评估', indicator: [{ name: '教学水平', max: 100 }, { name: '科研能力', max: 100 }, { name: '就业质量', max: 100 }, { name: '国际化', max: 100 }, { name: '基础设施', max: 100 }], data: [92, 85, 88, 72, 90] }),
            createComponent('cd-line', 'line-chart', '招生趋势', 30, 610, 920, 440, 20, { title: '近5年招生趋势', xAxisData: ['2022', '2023', '2024', '2025', '2026'], series: [{ name: '招生人数', data: [3200, 3400, 3600, 3800, 4000] }, { name: '毕业人数', data: [2800, 3000, 3200, 3400, 3500] }] }),
            createComponent('cd-ranking', 'scroll-ranking', '成绩排名', 970, 620, 920, 430, 20, { data: [{ name: '计算机学院', value: 88 }, { name: '经管学院', value: 85 }, { name: '理学院', value: 84 }, { name: '外语学院', value: 82 }, { name: '医学院', value: 81 }], rowNum: 5, waitTime: 2000 }),
        ],
    },
};

const hospitalOperationTemplate: ScreenTemplate = {
    id: 'hospital-operation', name: '医院运营大屏', description: '门诊/住院/手术/科室数据', thumbnail: '🏥',
    category: 'education', tags: ['医疗', '医院', '门诊', '运营'],
    config: {
        name: '医院运营大屏', description: '医院运营数据大屏', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('ho-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('ho-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '智慧医院运营大屏', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('ho-kpi-1', 'number-card', '门诊量', 40, 85, 290, 85, 50, { title: '今日门诊量', value: 3256, prefix: '', suffix: '人次' }),
            createComponent('ho-kpi-2', 'number-card', '住院', 350, 85, 290, 85, 50, { title: '在院患者', value: 1286, prefix: '', suffix: '人' }),
            createComponent('ho-kpi-3', 'number-card', '手术', 660, 85, 290, 85, 50, { title: '今日手术', value: 86, prefix: '', suffix: '台' }),
            createComponent('ho-kpi-4', 'number-card', '床位率', 970, 85, 290, 85, 50, { title: '床位使用率', value: 92.5, prefix: '', suffix: '%' }),
            createComponent('ho-kpi-5', 'number-card', '满意度', 1280, 85, 290, 85, 50, { title: '患者满意度', value: 97.2, prefix: '', suffix: '%' }),
            createComponent('ho-bar', 'bar-chart', '科室门诊', 30, 190, 620, 400, 20, { title: '科室门诊量', xAxisData: ['内科', '外科', '儿科', '妇产', '骨科', '眼科', '口腔', '中医'], series: [{ name: '门诊量', data: [620, 480, 350, 320, 280, 240, 210, 180] }] }),
            createComponent('ho-line', 'line-chart', '月度趋势', 670, 190, 620, 400, 20, { title: '月度门诊量趋势', xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'], series: [{ name: '门诊', data: [82000, 76000, 88000, 92000, 95000, 98000] }, { name: '住院', data: [1200, 1150, 1280, 1300, 1320, 1350] }] }),
            createComponent('ho-gauge', 'gauge-chart', '急诊等待', 1310, 190, 280, 280, 20, { title: '急诊平均等待(分)', value: 28, min: 0, max: 60 }),
            createComponent('ho-pie', 'pie-chart', '收入结构', 1610, 190, 280, 280, 20, { title: '收入结构', data: [{ name: '药品', value: 35 }, { name: '医疗服务', value: 40 }, { name: '检查检验', value: 18 }, { name: '其他', value: 7 }] }),
            createComponent('ho-board', 'table', '手术排程', 30, 610, 920, 440, 20, { renderMode: 'scroll', header: ['时间', '手术室', '科室', '手术类型', '状态'], data: [['14:30', '手术室1', '外科', '腹腔镜手术', '进行中'], ['14:00', '手术室2', '骨科', '关节置换', '进行中'], ['15:00', '手术室3', '妇产', '剖宫产', '等待中'], ['15:30', '手术室1', '外科', '甲状腺手术', '等待中'], ['16:00', '手术室4', '眼科', '白内障手术', '等待中']], rowNum: 7, headerBGC: '#dce6f0', oddRowBGC: '#ffffff', evenRowBGC: '#f5f9fd', waitTime: 3000 }),
            createComponent('ho-ranking', 'scroll-ranking', '医生排名', 970, 620, 920, 430, 20, { data: [{ name: '张主任(外科)', value: 156 }, { name: '李教授(内科)', value: 142 }, { name: '王主任(儿科)', value: 128 }, { name: '赵教授(妇产)', value: 115 }, { name: '刘主任(骨科)', value: 98 }], rowNum: 5, waitTime: 2000 }),
        ],
    },
};

// ============================================================
// 通用模板补充
// ============================================================
const opsKpiTemplate: ScreenTemplate = {
    id: 'ops-kpi-center', name: '运营指标中心', description: '九宫格KPI+趋势+进度条', thumbnail: '📋',
    category: 'general', tags: ['运营', 'KPI', '指标', '九宫格'],
    config: {
        name: '运营指标中心', description: '核心运营指标看板', width: 1920, height: 1080, backgroundColor: '#1e1f26', theme: 'dark-command',
        components: [
            createComponent('ok-header-bar', 'border-box', '标题栏背景', 0, 0, 1920, 72, 90, { backgroundColor: '#044B8C', borderWidth: 0, borderRadius: 0 }),
            createComponent('ok-title', 'title', '主标题', 560, 12, 800, 55, 100, { text: '运营指标中心', fontSize: 36, fontWeight: 'bold', color: '#ffffff', textAlign: 'center' }),
            createComponent('ok-kpi-1', 'number-card', 'DAU', 40, 85, 280, 90, 50, { title: '日活用户(DAU)', value: 128560, prefix: '', suffix: '' }),
            createComponent('ok-kpi-2', 'number-card', 'MAU', 340, 85, 280, 90, 50, { title: '月活用户(MAU)', value: 2856000, prefix: '', suffix: '' }),
            createComponent('ok-kpi-3', 'number-card', '留存率', 640, 85, 280, 90, 50, { title: '次日留存率', value: 42.5, prefix: '', suffix: '%' }),
            createComponent('ok-kpi-4', 'number-card', 'ARPU', 940, 85, 280, 90, 50, { title: 'ARPU(元)', value: 28.6, prefix: '¥', suffix: '' }),
            createComponent('ok-kpi-5', 'number-card', '付费率', 1240, 85, 280, 90, 50, { title: '付费转化率', value: 5.2, prefix: '', suffix: '%' }),
            createComponent('ok-kpi-6', 'number-card', 'NPS', 1540, 85, 340, 90, 50, { title: 'NPS得分', value: 72, prefix: '', suffix: '' }),
            createComponent('ok-line1', 'line-chart', 'DAU趋势', 30, 195, 620, 380, 20, { title: 'DAU趋势(近30日)', xAxisData: ['1日', '5日', '10日', '15日', '20日', '25日', '30日'], series: [{ name: 'DAU', data: [118000, 125000, 128000, 132000, 126000, 130000, 128560] }] }),
            createComponent('ok-line2', 'line-chart', '留存曲线', 670, 195, 620, 380, 20, { title: '留存率曲线', xAxisData: ['次日', '3日', '7日', '14日', '30日'], series: [{ name: '留存率', data: [42.5, 28.2, 18.6, 12.4, 8.2] }] }),
            createComponent('ok-bar', 'bar-chart', '渠道分布', 1310, 195, 580, 380, 20, { title: '用户来源渠道', xAxisData: ['自然流量', 'SEM', '社交媒体', '应用商店', '推荐', '其他'], series: [{ name: '用户数', data: [45000, 28000, 22000, 18000, 12000, 3560] }] }),
            createComponent('ok-p1', 'progress-bar', 'DAU目标', 40, 600, 420, 35, 20, { value: 86, showLabel: true }),
            createComponent('ok-p2', 'progress-bar', '收入目标', 40, 645, 420, 35, 20, { value: 92, showLabel: true }),
            createComponent('ok-p3', 'progress-bar', '留存目标', 40, 690, 420, 35, 20, { value: 78, showLabel: true }),
            createComponent('ok-funnel', 'funnel-chart', '转化漏斗', 490, 600, 580, 450, 20, { title: '用户转化漏斗', data: [{ name: '访问', value: 100 }, { name: '注册', value: 45 }, { name: '激活', value: 32 }, { name: '付费', value: 8 }, { name: '续费', value: 5 }] }),
            createComponent('ok-pie', 'pie-chart', '收入结构', 1090, 600, 400, 450, 20, { title: '收入结构', data: [{ name: '会员订阅', value: 45 }, { name: '广告收入', value: 30 }, { name: '增值服务', value: 18 }, { name: '其他', value: 7 }] }),
            createComponent('ok-scatter', 'scatter-chart', '用户分布', 1510, 600, 380, 450, 20, { title: '活跃度-消费分布', data: [[10, 8], [8, 7], [13, 8], [9, 9], [11, 8], [14, 10], [6, 7], [4, 4], [12, 11], [7, 5]] }),
        ],
    },
};

const qmsTemplateVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('plantCode', '工厂', 'string', ''),
    createGlobalVariable('defectLevel', '问题等级', 'string', ''),
    createGlobalVariable('capaOwner', 'CAPA责任人', 'string', ''),
    createGlobalVariable('dateFrom', '开始日期', 'date', ''),
    createGlobalVariable('dateTo', '结束日期', 'date', ''),
];

const qmsCockpitTemplate: ScreenTemplate = {
    id: 'qms-cockpit',
    name: 'QMS质量驾驶舱',
    description: '覆盖偏差、CAPA、稽核和整改闭环的质量管理大屏模板。',
    thumbnail: '🧪',
    category: 'qms',
    tags: ['QMS', 'CAPA', '偏差', '稽核', '整改'],
    recommendedVariables: qmsTemplateVariables.map((item) => item.key),
    config: {
        name: 'QMS质量驾驶舱',
        description: '质量事件与CAPA闭环监控',
        width: 1920,
        height: 1080,
        backgroundColor: LIGHT_BACKGROUND,
        theme: 'dark-command',
        globalVariables: qmsTemplateVariables,
        components: [
            createTextTitle('qms-title', 'QMS标题', 'QMS质量驾驶舱', 40, 24, 560, 44, { fontSize: 32 }),
            createTextTitle('qms-subtitle', 'QMS副标题', '质量事件、CAPA、稽核和整改闭环的统一看板', 40, 64, 760, 28, { fontSize: 14, color: LIGHT_MUTED }),
            createFilterSelectComponent('qms-plant-filter', '工厂筛选', '工厂', 'plantCode', 1160, 28, 180, 64, ['华东工厂', '苏州工厂', '上海工厂']),
            createFilterSelectComponent('qms-level-filter', '等级筛选', '问题等级', 'defectLevel', 1355, 28, 170, 64, ['重大', '高', '中', '低']),
            createDateRangeFilterComponent('qms-date-filter', '日期筛选', '统计周期', 'dateFrom', 'dateTo', 1540, 28, 340, 64),
            createMetricCard('qms-kpi-1', '偏差总数', '当月偏差', 40, 116, 260, 110, 128, { valueColor: '#1a5276' }),
            createMetricCard('qms-kpi-2', 'CAPA关闭率', 'CAPA关闭率', 320, 116, 260, 110, 92, { suffix: '%', valueColor: '#0f766e' }),
            createMetricCard('qms-kpi-3', '稽核发现', '稽核发现项', 600, 116, 260, 110, 37, { valueColor: '#d4850a' }),
            createMetricCard('qms-kpi-4', '超期整改', '超期整改项', 880, 116, 260, 110, 9, { valueColor: '#dc2626' }),
            {
                ...createComponent('qms-line-trend', 'line-chart', '偏差趋势', 40, 256, 860, 310, 15, {
                    title: '质量事件趋势',
                    xAxisData: ['W1', 'W2', 'W3', 'W4', 'W5', 'W6'],
                    series: [
                        { name: '偏差', data: [24, 21, 28, 18, 16, 14] },
                        { name: 'CAPA发起', data: [18, 17, 22, 14, 13, 11] },
                    ],
                    lineSmooth: true,
                    areaStyle: true,
                    seriesColors: ['#1a5276', '#0ea5e9'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'dateFrom', sourcePath: 'name', transform: 'raw' }],
                },
            },
            {
                ...createComponent('qms-capa-owner', 'bar-chart', 'CAPA责任人积压', 930, 256, 450, 310, 15, {
                    title: 'CAPA责任人积压',
                    xAxisData: ['赵雷', '王敏', '李鑫', '陈工', '赵燕'],
                    series: [{ name: '待关闭', data: [8, 6, 5, 3, 2] }],
                    seriesColors: ['#0f766e'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'capaOwner', sourcePath: 'name', transform: 'raw' }],
                },
            },
            {
                ...createComponent('qms-issue-mix', 'pie-chart', '问题结构', 1400, 256, 480, 310, 15, {
                    title: '问题结构',
                    data: [
                        { name: '偏差', value: 38 },
                        { name: '变更', value: 21 },
                        { name: '投诉', value: 16 },
                        { name: '供应商', value: 12 },
                    ],
                    seriesColors: ['#1a5276', '#0ea5e9', '#38bdf8', '#cbd5e1'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'defectLevel', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createStaticTableComponent('qms-open-issues', '未结问题清单', 40, 596, 860, 420, ['编号', '主题', '责任部门', '到期', '状态'], [
                ['Q-2401', '无菌偏差复盘', '质量部', '03-18', '推进中'],
                ['Q-2408', '批记录补录', '生产部', '03-16', '超期'],
                ['Q-2411', '供应商稽核整改', '采购部', '03-22', '待确认'],
                ['Q-2415', 'OOS根因确认', '实验室', '03-20', '推进中'],
                ['Q-2419', '培训有效性核查', 'QA', '03-25', '待启动'],
            ]),
            {
                ...createComponent('qms-workshop-bar', 'bar-chart', '车间问题排行', 930, 596, 450, 420, 15, {
                    title: '车间问题排行',
                    xAxisData: ['包装', '制剂', '仓储', 'QC', '公用工程'],
                    series: [{ name: '事件数', data: [16, 11, 9, 7, 4] }],
                    seriesColors: ['#d4850a'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'plantCode', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createStaticTableComponent('qms-audit-table', '稽核与整改节奏', 1400, 596, 480, 420, ['域', '本月计划', '已完成', '风险'], [
                ['内部稽核', 12, 9, '中'],
                ['外部稽核', 6, 5, '低'],
                ['供应商稽核', 8, 4, '高'],
                ['培训追踪', 14, 11, '中'],
                ['偏差复盘', 18, 15, '中'],
            ]),
        ],
    },
};

const plmTemplateVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('productLine', '产品线', 'string', ''),
    createGlobalVariable('releaseStage', '阶段', 'string', ''),
    createGlobalVariable('changePriority', '变更优先级', 'string', ''),
    createGlobalVariable('dateFrom', '开始日期', 'date', ''),
    createGlobalVariable('dateTo', '结束日期', 'date', ''),
];

const plmCockpitTemplate: ScreenTemplate = {
    id: 'plm-cockpit',
    name: 'PLM研发交付看板',
    description: '覆盖阶段门、ECR/ECO、BOM影响和版本发布节奏的 PLM 模板。',
    thumbnail: '🧩',
    category: 'plm',
    tags: ['PLM', '阶段门', 'ECR', 'ECO', 'BOM'],
    recommendedVariables: plmTemplateVariables.map((item) => item.key),
    config: {
        name: 'PLM研发交付看板',
        description: '研发阶段门与变更交付总览',
        width: 1920,
        height: 1080,
        backgroundColor: LIGHT_BACKGROUND,
        theme: 'dark-command',
        globalVariables: plmTemplateVariables,
        components: [
            createTextTitle('plm-title', 'PLM标题', 'PLM研发交付看板', 40, 24, 560, 44, { fontSize: 32 }),
            createTextTitle('plm-subtitle', 'PLM副标题', '跟踪项目阶段门、工程变更、BOM影响和版本发布节奏', 40, 64, 760, 28, { fontSize: 14, color: LIGHT_MUTED }),
            createFilterSelectComponent('plm-product-filter', '产品线筛选', '产品线', 'productLine', 1130, 28, 210, 64, ['平台型产品', '离散制造', '质量系统']),
            createFilterSelectComponent('plm-stage-filter', '阶段筛选', '阶段', 'releaseStage', 1355, 28, 170, 64, ['概念', '设计', '试产', '验证', '发布']),
            createDateRangeFilterComponent('plm-date-filter', 'PLM日期筛选', '统计周期', 'dateFrom', 'dateTo', 1540, 28, 340, 64),
            createMetricCard('plm-kpi-1', '在研项目', '在研项目', 40, 116, 260, 110, 14, { valueColor: '#1a5276' }),
            createMetricCard('plm-kpi-2', '工程变更', '本月ECR/ECO', 320, 116, 260, 110, 29, { valueColor: '#0f766e' }),
            createMetricCard('plm-kpi-3', '延期节点', '延期节点', 600, 116, 260, 110, 7, { valueColor: '#dc2626' }),
            createMetricCard('plm-kpi-4', '影响BOM', '受影响BOM', 880, 116, 260, 110, 63, { valueColor: '#d4850a' }),
            {
                ...createComponent('plm-stage-gate', 'bar-chart', '阶段门通过', 40, 256, 860, 310, 15, {
                    title: '阶段门推进',
                    xAxisData: ['概念', '设计', '试产', '验证', '发布'],
                    series: [{ name: '项目数', data: [14, 11, 7, 5, 3] }],
                    seriesColors: ['#1a5276'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'releaseStage', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createComponent('plm-change-trend', 'line-chart', '变更趋势', 930, 256, 450, 310, 15, {
                title: '工程变更趋势',
                xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'],
                series: [
                    { name: 'ECR', data: [8, 11, 13, 9, 14, 16] },
                    { name: 'ECO', data: [6, 7, 9, 8, 10, 12] },
                ],
                lineSmooth: true,
                areaStyle: true,
                seriesColors: ['#0f766e', '#38bdf8'],
            }),
            {
                ...createComponent('plm-change-priority', 'pie-chart', '变更优先级', 1400, 256, 480, 310, 15, {
                    title: '变更优先级结构',
                    data: [
                        { name: '紧急', value: 6 },
                        { name: '高', value: 11 },
                        { name: '中', value: 9 },
                        { name: '低', value: 3 },
                    ],
                    seriesColors: ['#dc2626', '#d4850a', '#0ea5e9', '#cbd5e1'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'changePriority', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createStaticTableComponent('plm-milestone-table', '阶段门里程碑', 40, 596, 860, 420, ['项目', '当前阶段', '计划完成', '负责人', '状态'], [
                ['QMS二期', '验证', '03-28', '周工', '推进中'],
                ['MES联动', '设计', '04-10', '刘工', '存在风险'],
                ['主数据平台', '试产', '03-22', '王工', '推进中'],
                ['供应商协同', '概念', '04-18', '陈工', '待评审'],
                ['数据中台', '发布', '03-15', '李工', '待验收'],
            ]),
            createStaticTableComponent('plm-bom-impact', 'BOM影响清单', 930, 596, 450, 420, ['BOM', '零件数', '影响版本', '状态'], [
                ['BOM-A12', 24, 'R2.3', '评估中'],
                ['BOM-C07', 18, 'R2.2', '已确认'],
                ['BOM-H31', 13, 'R3.0', '待发起'],
                ['BOM-M11', 9, 'R1.8', '关闭'],
                ['BOM-P05', 7, 'R2.1', '推进中'],
            ]),
            createStaticTableComponent('plm-release-table', '版本发布节奏', 1400, 596, 480, 420, ['版本', '计划', '范围', '风险'], [
                ['R3.0', '04-12', '主平台', '高'],
                ['R2.3', '03-26', 'QMS功能', '中'],
                ['R2.2', '03-18', 'BOM修订', '低'],
                ['R1.8', '03-14', '小版本补丁', '低'],
                ['R3.1', '05-09', '供应链联动', '中'],
            ]),
        ],
    },
};

const hrTemplateVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('ownerOrgId', '组织', 'string', ''),
    createGlobalVariable('staffType', '人员类型', 'string', ''),
    createGlobalVariable('trainingStatus', '培训状态', 'string', ''),
    createGlobalVariable('dateFrom', '开始日期', 'date', ''),
    createGlobalVariable('dateTo', '结束日期', 'date', ''),
];

const hrCockpitTemplate: ScreenTemplate = {
    id: 'hr-cockpit',
    name: 'HR人效与培训看板',
    description: '覆盖编制、到岗、培训、绩效和离职风险的 HR 系统模板。',
    thumbnail: '👥',
    category: 'hr',
    tags: ['HR', '人效', '培训', '绩效', '离职风险'],
    recommendedVariables: hrTemplateVariables.map((item) => item.key),
    config: {
        name: 'HR人效与培训看板',
        description: '组织人效与培训运行总览',
        width: 1920,
        height: 1080,
        backgroundColor: LIGHT_BACKGROUND,
        theme: 'dark-command',
        globalVariables: hrTemplateVariables,
        components: [
            createTextTitle('hr-title', 'HR标题', 'HR人效与培训看板', 40, 24, 560, 44, { fontSize: 32 }),
            createTextTitle('hr-subtitle', 'HR副标题', '编制、到岗、培训、绩效与离职风险的一体化视图', 40, 64, 720, 28, { fontSize: 14, color: LIGHT_MUTED }),
            createFilterSelectComponent('hr-org-filter', '组织筛选', '组织', 'ownerOrgId', 1130, 28, 210, 64, ['总部', '制造中心', '质量中心', '研发中心']),
            createFilterSelectComponent('hr-staff-filter', '人员类型筛选', '人员类型', 'staffType', 1355, 28, 170, 64, ['正式员工', '劳务', '实习生']),
            createDateRangeFilterComponent('hr-date-filter', 'HR日期筛选', '统计周期', 'dateFrom', 'dateTo', 1540, 28, 340, 64),
            createMetricCard('hr-kpi-1', '编制达成', '编制达成率', 40, 116, 260, 110, 94, { suffix: '%', valueColor: '#1a5276' }),
            createMetricCard('hr-kpi-2', '关键岗缺口', '关键岗缺口', 320, 116, 260, 110, 12, { valueColor: '#dc2626' }),
            createMetricCard('hr-kpi-3', '培训完成', '培训完成率', 600, 116, 260, 110, 88, { suffix: '%', valueColor: '#0f766e' }),
            createMetricCard('hr-kpi-4', '离职风险', '高风险人数', 880, 116, 260, 110, 17, { valueColor: '#d4850a' }),
            {
                ...createComponent('hr-org-workload', 'bar-chart', '组织负载', 40, 256, 860, 310, 15, {
                    title: '组织负载与编制',
                    xAxisData: ['总部', '制造', '质量', '研发', '共享服务'],
                    series: [
                        { name: '在岗', data: [138, 296, 114, 162, 88] },
                        { name: '编制', data: [145, 320, 120, 175, 92] },
                    ],
                    seriesColors: ['#1a5276', '#cbd5e1'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'ownerOrgId', sourcePath: 'name', transform: 'raw' }],
                },
            },
            {
                ...createComponent('hr-training-status', 'pie-chart', '培训状态', 930, 256, 450, 310, 15, {
                    title: '培训状态',
                    data: [
                        { name: '已完成', value: 244 },
                        { name: '进行中', value: 58 },
                        { name: '待安排', value: 23 },
                    ],
                    seriesColors: ['#0f766e', '#38bdf8', '#d4850a'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'trainingStatus', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createComponent('hr-turnover-trend', 'line-chart', '离职风险趋势', 1400, 256, 480, 310, 15, {
                title: '离职风险趋势',
                xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'],
                series: [
                    { name: '主动离职预警', data: [9, 11, 12, 15, 14, 17] },
                    { name: '关键岗预警', data: [4, 5, 5, 7, 6, 8] },
                ],
                lineSmooth: true,
                areaStyle: true,
                seriesColors: ['#d4850a', '#dc2626'],
            }),
            createStaticTableComponent('hr-hiring-table', '招聘与补缺清单', 40, 596, 860, 420, ['岗位', '组织', '需求人数', '到岗', '状态'], [
                ['数据治理经理', '总部', 2, 1, '招聘中'],
                ['质量体系专员', '质量中心', 3, 2, '推进中'],
                ['MES顾问', '制造中心', 2, 0, '高优先'],
                ['实施经理', '研发中心', 1, 1, '关闭'],
                ['培训专员', '共享服务', 1, 0, '待面试'],
            ]),
            createStaticTableComponent('hr-performance-table', '绩效与人才池', 930, 596, 450, 420, ['等级', '人数', '占比', '动作'], [
                ['A档', 46, '14%', '保留'],
                ['B档', 174, '54%', '发展'],
                ['C档', 86, '26%', '辅导'],
                ['待观察', 19, '6%', '跟进'],
            ]),
            createStaticTableComponent('hr-risk-table', '离职风险名单', 1400, 596, 480, 420, ['姓名', '组织', '风险项', '建议'], [
                ['张某', '研发中心', 'offer竞争', '主管面谈'],
                ['李某', '制造中心', '班次压力', '轮岗调整'],
                ['王某', '质量中心', '发展停滞', '培训提升'],
                ['周某', '总部', '长期出差', '岗位协同'],
            ]),
        ],
    },
};

const financeTemplateVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('financeOrg', '核算组织', 'string', ''),
    createGlobalVariable('budgetVersion', '预算版本', 'string', ''),
    createGlobalVariable('expenseType', '费用类型', 'string', ''),
    createGlobalVariable('dateFrom', '开始日期', 'date', ''),
    createGlobalVariable('dateTo', '结束日期', 'date', ''),
];

const financeExecutionTemplate: ScreenTemplate = {
    id: 'finance-execution-cockpit',
    name: '财务执行驾驶舱',
    description: '覆盖预算、执行、成本、回款和应收应付的财务系统模板。',
    thumbnail: '💹',
    category: 'finance',
    tags: ['财务', '预算', '执行', '回款', '应收应付'],
    recommendedVariables: financeTemplateVariables.map((item) => item.key),
    config: {
        name: '财务执行驾驶舱',
        description: '预算执行与资金回收监控',
        width: 1920,
        height: 1080,
        backgroundColor: LIGHT_BACKGROUND,
        theme: 'dark-command',
        globalVariables: financeTemplateVariables,
        components: [
            createTextTitle('finance-title', '财务标题', '财务执行驾驶舱', 40, 24, 560, 44, { fontSize: 32 }),
            createTextTitle('finance-subtitle', '财务副标题', '预算、执行、成本、回款与应收应付的一体化财务视图', 40, 64, 780, 28, { fontSize: 14, color: LIGHT_MUTED }),
            createFilterSelectComponent('finance-org-filter', '财务组织筛选', '核算组织', 'financeOrg', 1130, 28, 210, 64, ['集团总部', '制造事业部', '研发事业部', '营销中心']),
            createFilterSelectComponent('finance-budget-filter', '预算版本筛选', '预算版本', 'budgetVersion', 1355, 28, 170, 64, ['2026-V1', '2026-R1', '滚动预测']),
            createDateRangeFilterComponent('finance-date-filter', '财务日期筛选', '统计周期', 'dateFrom', 'dateTo', 1540, 28, 340, 64),
            createMetricCard('finance-kpi-1', '预算执行', '预算执行率', 40, 116, 260, 110, 87, { suffix: '%', valueColor: '#1a5276' }),
            createMetricCard('finance-kpi-2', '回款率', '回款率', 320, 116, 260, 110, 91, { suffix: '%', valueColor: '#0f766e' }),
            createMetricCard('finance-kpi-3', '逾期应收', '逾期应收', 600, 116, 260, 110, 1280, { suffix: '万', valueColor: '#dc2626' }),
            createMetricCard('finance-kpi-4', '降本达成', '降本达成', 880, 116, 260, 110, 76, { suffix: '%', valueColor: '#d4850a' }),
            createComponent('finance-budget-line', 'line-chart', '预算执行趋势', 40, 256, 860, 310, 15, {
                title: '预算执行趋势',
                xAxisData: ['1月', '2月', '3月', '4月', '5月', '6月'],
                series: [
                    { name: '预算', data: [1200, 1350, 1280, 1420, 1510, 1600] },
                    { name: '实际', data: [1160, 1312, 1254, 1480, 1438, 1526] },
                ],
                lineSmooth: true,
                areaStyle: true,
                seriesColors: ['#1a5276', '#0f766e'],
            }),
            {
                ...createComponent('finance-expense-pie', 'pie-chart', '费用结构', 930, 256, 450, 310, 15, {
                    title: '费用结构',
                    data: [
                        { name: '制造费用', value: 34 },
                        { name: '研发投入', value: 22 },
                        { name: '销售费用', value: 19 },
                        { name: '管理费用', value: 13 },
                    ],
                    seriesColors: ['#1a5276', '#0ea5e9', '#38bdf8', '#cbd5e1'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'expenseType', sourcePath: 'name', transform: 'raw' }],
                },
            },
            {
                ...createComponent('finance-ar-bar', 'bar-chart', '应收账龄', 1400, 256, 480, 310, 15, {
                    title: '应收账龄',
                    xAxisData: ['0-30天', '31-60天', '61-90天', '90天+'],
                    series: [{ name: '金额(万)', data: [860, 420, 260, 128] }],
                    seriesColors: ['#d4850a'],
                }),
                interaction: {
                    enabled: true,
                    mappings: [{ variableKey: 'financeOrg', sourcePath: 'name', transform: 'raw' }],
                },
            },
            createStaticTableComponent('finance-payback-table', '回款节奏', 40, 596, 860, 420, ['客户', '计划回款', '实际回款', '差异', '状态'], [
                ['华东制药', '320万', '280万', '-40万', '跟催'],
                ['中部器械', '180万', '180万', '0', '达成'],
                ['北方供应链', '260万', '212万', '-48万', '风险'],
                ['华南医药', '145万', '156万', '+11万', '达成'],
                ['西部工业', '90万', '72万', '-18万', '跟催'],
            ]),
            createStaticTableComponent('finance-cost-table', '降本项目', 930, 596, 450, 420, ['项目', '年度目标', '已实现', '责任'], [
                ['采购议价', '320万', '210万', '采购'],
                ['能源优化', '180万', '102万', '制造'],
                ['库存压降', '260万', '148万', '供应链'],
                ['差旅收口', '90万', '64万', '行政'],
            ]),
            createStaticTableComponent('finance-ap-table', '应付与付款计划', 1400, 596, 480, 420, ['供应商', '到期', '金额', '状态'], [
                ['A供应商', '03-15', '86万', '待支付'],
                ['B供应商', '03-18', '42万', '已审核'],
                ['C供应商', '03-20', '55万', '待复核'],
                ['D供应商', '03-25', '31万', '计划中'],
            ]),
        ],
    },
};

// ═══════════════════════════════════════════════════════════════
// 财务报表模板（辅助余额 / 自有资金 / 个人辅助余额 / 项目经费）
// ═══════════════════════════════════════════════════════════════

const FINANCE_PLUGIN_ID = 'finance-kit';
const FINANCE_PLUGIN_VERSION = '1.0.0';
const FINANCE_SQL_DATABASE_ID = 1;
const FINANCE_SQL_REFRESH_INTERVAL = 300;
const FINANCE_SQL_TIMEOUT_SECONDS = 60;
const FINANCE_AMOUNT_PATTERN = 'FM999,999,999,990.00';
const FINANCE_PERCENT_PATTERN = 'FM990.00';

const FINANCE_PLUGIN_PROPERTY_SCHEMAS: Record<string, Record<string, unknown>> = {
    shell: {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '主标题', type: 'string', defaultValue: '财务分析中心' },
            { key: 'subtitle', label: '副标题', type: 'string', defaultValue: 'Financial cockpit' },
            { key: 'sections', label: '占位分区', type: 'array', defaultValue: ['筛选区', '指标区', '明细区'] },
        ],
    },
    'header-bar': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: '财务专题大屏' },
            { key: 'titleFontSize', label: '标题字号', type: 'number', defaultValue: 24, min: 12, max: 48, step: 1 },
            { key: 'subtitle', label: '副标题', type: 'string', defaultValue: 'Financial dashboard' },
            { key: 'orgName', label: '机构名称', type: 'string', defaultValue: 'BI数据平台' },
            { key: 'dateText', label: '日期文案', type: 'string', defaultValue: '数据日期：2026-03-30' },
        ],
    },
    'filter-strip': {
        version: '1.0.0',
        fields: [
            { key: 'filters', label: '筛选项', type: 'array', defaultValue: ['年度: 2026', '部门: 全部', '状态: 全部'] },
        ],
    },
    'kpi-card': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: '核心指标' },
            {
                key: 'valueSourceMode',
                label: '数值来源',
                type: 'select',
                defaultValue: 'data',
                options: [
                    { label: '数据', value: 'data' },
                    { label: '手工', value: 'manual' },
                ],
            },
            { key: 'value', label: '数值', type: 'string', defaultValue: '0' },
            { key: 'prefix', label: '前缀', type: 'string', defaultValue: '' },
            { key: 'suffix', label: '后缀', type: 'string', defaultValue: '' },
            { key: 'unit', label: '单位', type: 'string', defaultValue: '万元' },
            { key: 'hint', label: '说明', type: 'string', defaultValue: '较上期持平' },
            {
                key: 'tone',
                label: '语义色',
                type: 'select',
                defaultValue: 'accent',
                options: [
                    { label: '默认', value: 'accent' },
                    { label: '成功', value: 'success' },
                    { label: '预警', value: 'warning' },
                    { label: '风险', value: 'danger' },
                ],
            },
        ],
    },
    'note-panel': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: '口径说明' },
            { key: 'titleFontSize', label: '标题字号', type: 'number', defaultValue: 15, min: 12, max: 36, step: 1 },
            { key: 'notes', label: '说明列表', type: 'array', defaultValue: ['说明一', '说明二'] },
        ],
    },
    'ranking-list': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: 'TOP 排名' },
            { key: 'titleFontSize', label: '标题字号', type: 'number', defaultValue: 15, min: 12, max: 36, step: 1 },
            { key: 'maxItems', label: '显示条数', type: 'number', defaultValue: 8, min: 1, max: 20, step: 1 },
            {
                key: 'items',
                label: '排行数据',
                type: 'array',
                defaultValue: [
                    { name: '项目A', value: '1,250.00', extra: '同比 +8.2%' },
                    { name: '项目B', value: '930.50', extra: '同比 +5.7%' },
                ],
            },
        ],
    },
    'summary-table': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: '财务明细' },
            { key: 'titleFontSize', label: '标题字号', type: 'number', defaultValue: 15, min: 12, max: 36, step: 1 },
            {
                key: 'headerSourceMode',
                label: '表头来源',
                type: 'select',
                defaultValue: 'data',
                options: [
                    { label: '数据', value: 'data' },
                    { label: '手工', value: 'manual' },
                ],
            },
            { key: 'maxRows', label: '显示行数', type: 'number', defaultValue: 6, min: 1, max: 20, step: 1 },
            { key: 'headers', label: '表头', type: 'array', defaultValue: ['项目', '预算', '执行', '余额'] },
            {
                key: 'rows',
                label: '表格数据',
                type: 'array',
                defaultValue: [
                    { col1: '科研项目A', col2: '1,200', col3: '860', col4: '340' },
                    { col1: '科研项目B', col2: '980', col3: '760', col4: '220' },
                ],
            },
        ],
    },
    'status-grid': {
        version: '1.0.0',
        fields: [
            { key: 'title', label: '标题', type: 'string', defaultValue: '状态总览' },
            { key: 'titleFontSize', label: '标题字号', type: 'number', defaultValue: 15, min: 12, max: 36, step: 1 },
            {
                key: 'items',
                label: '状态项',
                type: 'array',
                defaultValue: [
                    { title: '执行健康', value: '良好', hint: '执行率 82%', tone: 'success' },
                    { title: '预警项目', value: '3', hint: '需重点关注', tone: 'warning' },
                ],
            },
        ],
    },
};

function createFinancePluginComponent(
    id: string,
    type: ScreenComponent['type'],
    componentId: string,
    name: string,
    x: number,
    y: number,
    width: number,
    height: number,
    zIndex: number,
    config: Record<string, unknown>,
): ScreenComponent {
    const resolvedConfig = componentId === 'kpi-card' && config.valueSourceMode === undefined
        ? { valueSourceMode: 'data', ...config }
        : config;
    return createComponent(id, type, name, x, y, width, height, zIndex, {
        ...resolvedConfig,
        __plugin: {
            pluginId: FINANCE_PLUGIN_ID,
            componentId,
            version: FINANCE_PLUGIN_VERSION,
            installed: true,
        },
        __pluginPropertySchema: FINANCE_PLUGIN_PROPERTY_SCHEMAS[componentId] || null,
        __pluginDataContract: null,
    });
}

function financeVariableBinding(name: string, variableKey: string): CardParameterBinding {
    return { name, variableKey };
}

function createFinanceSqlDataSource(
    query: string,
    options: {
        maxRows?: number;
        refreshInterval?: number;
        parameterBindings?: CardParameterBinding[];
    } = {},
): DataSourceConfig {
    return {
        type: 'sql',
        sourceType: 'sql',
        refreshInterval: options.refreshInterval ?? FINANCE_SQL_REFRESH_INTERVAL,
        sqlConfig: {
            databaseId: FINANCE_SQL_DATABASE_ID,
            query,
            queryTimeoutSeconds: FINANCE_SQL_TIMEOUT_SECONDS,
            maxRows: options.maxRows ?? 2000,
            parameterBindings: options.parameterBindings ?? [],
        },
    };
}

function withDataSource(component: ScreenComponent, dataSource: DataSourceConfig): ScreenComponent {
    return {
        ...component,
        dataSource,
    };
}

const AUX_BALANCE_FILTER_SQL = `
WHERE 1 = 1
  [[ AND dept_name = {{filterDept}} ]]
  [[ AND (
    subject_code ILIKE '%' || {{searchText}} || '%'
    OR subject_name ILIKE '%' || {{searchText}} || '%'
    OR COALESCE(contract_name, '') ILIKE '%' || {{searchText}} || '%'
    OR expense_category_label ILIKE '%' || {{searchText}} || '%'
  ) ]]
`;

const PERSONAL_BALANCE_FILTER_SQL = `
WHERE 1 = 1
  [[ AND employee_dept = {{filterDept}} ]]
  [[ AND employee_name = {{filterEmployee}} ]]
  [[ AND (
    employee_name ILIKE '%' || {{searchText}} || '%'
    OR employee_dept ILIKE '%' || {{searchText}} || '%'
    OR subject_name ILIKE '%' || {{searchText}} || '%'
  ) ]]
`;

const auxBalanceBindings: CardParameterBinding[] = [
    financeVariableBinding('filterDept', 'filterDept'),
    financeVariableBinding('searchText', 'searchText'),
];

const ownFundBindings: CardParameterBinding[] = [
    financeVariableBinding('selectedYear', 'selectedYear'),
];

const personalBalanceBindings: CardParameterBinding[] = [
    financeVariableBinding('filterDept', 'filterDept'),
    financeVariableBinding('filterEmployee', 'filterEmployee'),
    financeVariableBinding('searchText', 'searchText'),
];

const auxBalanceVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('filterDept', '部门筛选', 'string', ''),
    createGlobalVariable('searchText', '搜索关键词', 'string', ''),
];

const auxiliaryBalanceDashboardTemplate: ScreenTemplate = {
    id: 'fin-auxiliary-balance',
    name: '辅助余额大屏',
    description: '辅助余额驾驶舱：余额总量、费用结构、部门分布、合同排行与明细清单。',
    thumbnail: '💼',
    category: 'finance',
    tags: ['辅助余额', '费用结构', '合同', '部门', '财务'],
    recommendedVariables: auxBalanceVariables.map((v) => v.key),
    config: {
        name: '辅助余额大屏',
        description: '财务模板族：辅助余额大屏',
        width: 1920,
        height: 1080,
        backgroundColor: '#edf4fb',
        theme: 'light-business',
        globalVariables: auxBalanceVariables,
        components: [
            createFinancePluginComponent('ab-header', 'container', 'header-bar', '财务标题栏', 24, 20, 1872, 108, 40, {
                title: '辅助余额大屏',
                subtitle: 'Auxiliary balance dashboard',
                orgName: 'BI数据平台 / 财务分析中心',
                dateText: '数据日期：2026-03-30',
            }),
            createFinancePluginComponent('ab-filters', 'container', 'filter-strip', '财务筛选条', 24, 142, 1872, 74, 35, {
                filters: ['部门: 全部', '费用类别: 全部', '合同状态: 全部'],
            }),
            withDataSource(createFinancePluginComponent('ab-kpi-total', 'number-card', 'kpi-card', '余额合计', 24, 236, 456, 138, 30, {
                title: '余额合计',
                unit: '元',
                precision: 2,
                hint: '全部辅助余额汇总',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT COALESCE(SUM(balance), 0) AS value
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
            `, { parameterBindings: auxBalanceBindings })),
            withDataSource(createFinancePluginComponent('ab-kpi-subject', 'number-card', 'kpi-card', '科目数量', 496, 236, 456, 138, 30, {
                title: '科目数量',
                unit: '个',
                precision: 0,
                hint: '当前筛选范围内的科目数',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT COUNT(DISTINCT subject_code) AS value
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
            `, { parameterBindings: auxBalanceBindings })),
            withDataSource(createFinancePluginComponent('ab-kpi-contract', 'number-card', 'kpi-card', '合同数量', 968, 236, 456, 138, 30, {
                title: '合同数量',
                unit: '份',
                precision: 0,
                hint: '“无合同”不计入合同数',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT COUNT(DISTINCT contract_name_norm) AS value
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
                  [[ AND has_contract = TRUE ]]
            `, { parameterBindings: auxBalanceBindings })),
            withDataSource(createFinancePluginComponent('ab-kpi-dept', 'number-card', 'kpi-card', '涉及部门', 1440, 236, 456, 138, 30, {
                title: '涉及部门',
                unit: '个',
                precision: 0,
                hint: '余额分布部门数',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT COUNT(DISTINCT dept_name) AS value
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
            `, { parameterBindings: auxBalanceBindings })),
            withDataSource(createComponent('ab-chart-dept', 'bar-chart', '部门余额分布', 24, 394, 720, 286, 20, {
                title: '部门余额分布',
                xAxisField: 'dept_name',
                series: [{ name: '余额(元)', field: 'dept_balance' }],
                seriesColors: ['#2e73d6'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT dept_name, SUM(balance) AS dept_balance
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
                GROUP BY dept_name
                ORDER BY dept_balance DESC
                LIMIT 8
            `, { maxRows: 8, parameterBindings: auxBalanceBindings })),
            withDataSource(createComponent('ab-chart-structure', 'pie-chart', '费用结构分布', 760, 394, 420, 286, 20, {
                title: '费用结构分布',
                nameField: 'expense_category_label',
                valueField: 'category_balance',
                seriesColors: ['#2e73d6', '#62a0ff', '#1f9d8b', '#f59e0b', '#8b5cf6'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT expense_category_label, SUM(balance) AS category_balance
                FROM public.biz_dwd_aux_balance
                ${AUX_BALANCE_FILTER_SQL}
                GROUP BY expense_category_label
                ORDER BY category_balance DESC
            `, { parameterBindings: auxBalanceBindings })),
            withDataSource(createFinancePluginComponent('ab-status', 'container', 'status-grid', '余额状态卡', 1200, 394, 300, 286, 20, {
                title: '财务关注点',
                titleField: 'title',
                valueField: 'value',
                hintField: 'hint',
                toneField: 'tone',
            }), createFinanceSqlDataSource(`
                WITH base AS (
                  SELECT *
                  FROM public.biz_dwd_aux_balance
                  ${AUX_BALANCE_FILTER_SQL}
                ),
                top_dept AS (
                  SELECT dept_name, SUM(balance) AS dept_balance
                  FROM base
                  GROUP BY dept_name
                  ORDER BY dept_balance DESC
                  LIMIT 1
                ),
                top_contract AS (
                  SELECT contract_name_norm, dept_name, SUM(balance) AS contract_balance
                  FROM base
                  WHERE has_contract = TRUE
                  GROUP BY contract_name_norm, dept_name
                  ORDER BY contract_balance DESC
                  LIMIT 1
                ),
                no_contract AS (
                  SELECT COUNT(DISTINCT subject_code) AS no_contract_subject_count
                  FROM base
                  WHERE COALESCE(has_contract, FALSE) = FALSE
                ),
                top_category AS (
                  SELECT expense_category_label, SUM(balance) AS category_balance
                  FROM base
                  GROUP BY expense_category_label
                  ORDER BY category_balance DESC
                  LIMIT 1
                )
                SELECT '最大余额部门' AS title,
                       COALESCE((SELECT dept_name FROM top_dept), '暂无数据') AS value,
                       COALESCE((SELECT TO_CHAR(dept_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM top_dept), '暂无数据') AS hint,
                       'accent' AS tone
                UNION ALL
                SELECT '最大合同',
                       COALESCE((SELECT contract_name_norm FROM top_contract), '暂无数据'),
                       COALESCE((SELECT dept_name || ' / ' || TO_CHAR(contract_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM top_contract), '暂无数据'),
                       'success'
                UNION ALL
                SELECT '无合同科目',
                       COALESCE((SELECT no_contract_subject_count::text || ' 项' FROM no_contract), '0 项'),
                       '需关注挂账依据',
                       'warning'
                UNION ALL
                SELECT '主要费用类别',
                       COALESCE((SELECT expense_category_label FROM top_category), '暂无数据'),
                       COALESCE((SELECT TO_CHAR(category_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM top_category), '暂无数据'),
                       'accent'
            `, { maxRows: 4, parameterBindings: auxBalanceBindings })),
            createFinanceSectionTitle('ab-ranking-title', '合同排行标题', '合同余额 TOP 5', 1500, 394, 396),
            withDataSource(createFinanceDataTable('ab-ranking', '合同余额排行表', 1500, 430, 396, 250, [
                { source: 'contract_name', alias: '合同名称', align: 'left', wrap: true },
                { source: 'balance_amount', alias: '余额(元)', align: 'right' },
                { source: 'dept_name', alias: '部门名称', align: 'left', wrap: true },
            ], {
                pageSize: 5,
                minColumnWidth: 112,
            }), createFinanceSqlDataSource(`
                WITH base AS (
                  SELECT *
                  FROM public.biz_dwd_aux_balance
                  ${AUX_BALANCE_FILTER_SQL}
                )
                SELECT contract_name_norm AS contract_name,
                       TO_CHAR(SUM(balance), '${FINANCE_AMOUNT_PATTERN}') AS balance_amount,
                       dept_name
                FROM base
                WHERE has_contract = TRUE
                GROUP BY contract_name_norm, dept_name
                ORDER BY SUM(balance) DESC
                LIMIT 5
            `, { maxRows: 5, parameterBindings: auxBalanceBindings })),
            createFinanceSectionTitle('ab-summary-title', '余额明细标题', '辅助余额明细', 24, 700, 1260),
            withDataSource(createFinanceDataTable('ab-summary', '辅助余额明细表', 24, 736, 1260, 300, [
                { source: 'subject_code', alias: '科目编号', align: 'center' },
                { source: 'subject_name', alias: '科目名称', align: 'left', wrap: true },
                { source: 'dept_name', alias: '部门名称', align: 'left', wrap: true },
                { source: 'contract_name', alias: '合同名称', align: 'left', wrap: true },
                { source: 'balance', alias: '余额(元)', align: 'right' },
            ], {
                pageSize: 8,
                minColumnWidth: 120,
            }), createFinanceSqlDataSource(`
                WITH base AS (
                  SELECT *
                  FROM public.biz_dwd_aux_balance
                  ${AUX_BALANCE_FILTER_SQL}
                )
                SELECT subject_code,
                       subject_name,
                       dept_name,
                       COALESCE(contract_name_norm, '无合同') AS contract_name,
                       TO_CHAR(balance, '${FINANCE_AMOUNT_PATTERN}') AS balance
                FROM base
                ORDER BY balance DESC, subject_code
                LIMIT 8
            `, { maxRows: 8, parameterBindings: auxBalanceBindings })),
            createFinancePluginComponent('ab-note', 'markdown-text', 'note-panel', '口径说明', 1304, 700, 592, 336, 15, {
                title: '余额与口径说明',
                notes: [
                    '辅助余额直接展示科目余额，不再引入复杂派生指标。',
                    '合同数量不统计“—”占位值，无合同科目单独在状态卡提示。',
                    '模板优先保留金额、部门、合同三个财务核心视角，便于接真实数据源替换。',
                ],
            }),
        ],
    },
};

const ownFundVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('selectedYear', '年度', 'string', '2026'),
];

const ownFundDashboardTemplate: ScreenTemplate = {
    id: 'fin-own-fund',
    name: '自有资金表',
    description: '自有资金驾驶舱：年初、增加、使用、年末余额、同比增长与基金结构。',
    thumbnail: '🏦',
    category: 'finance',
    tags: ['自有资金', '基金', '年度', '余额'],
    recommendedVariables: ownFundVariables.map((v) => v.key),
    config: {
        name: '自有资金表',
        description: '财务模板族：自有资金表',
        width: 1920,
        height: 1080,
        backgroundColor: '#edf4fb',
        theme: 'light-business',
        globalVariables: ownFundVariables,
        components: [
            createFinancePluginComponent('of-header', 'container', 'header-bar', '财务标题栏', 24, 20, 1872, 108, 40, {
                title: '自有资金表',
                subtitle: 'Own fund dashboard',
                orgName: 'BI数据平台 / 资金管理',
                dateText: '统计年度：2026',
            }),
            createFinancePluginComponent('of-filters', 'container', 'filter-strip', '财务筛选条', 24, 142, 1872, 74, 35, {
                filters: ['年度: 2026', '基金类别: 全部', '统计口径: 年末余额 / 同比'],
            }),
            withDataSource(createFinancePluginComponent('of-kpi-open', 'number-card', 'kpi-card', '年初余额', 24, 236, 360, 138, 30, {
                title: '年初余额',
                unit: '万元',
                precision: 2,
                hint: '当前统计年度基线',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT opening_amount AS value
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                LIMIT 1
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createFinancePluginComponent('of-kpi-increase', 'number-card', 'kpi-card', '本年预计增加', 396, 236, 360, 138, 30, {
                title: '本年预计增加',
                unit: '万元',
                precision: 2,
                hint: '计提与收益转入',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT increase_amount AS value
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                LIMIT 1
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createFinancePluginComponent('of-kpi-use', 'number-card', 'kpi-card', '本年预计使用', 768, 236, 360, 138, 30, {
                title: '本年预计使用',
                unit: '万元',
                precision: 2,
                hint: '项目投入与专项使用',
                tone: 'warning',
            }), createFinanceSqlDataSource(`
                SELECT usage_amount AS value
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                LIMIT 1
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createFinancePluginComponent('of-kpi-balance', 'number-card', 'kpi-card', '年末余额', 1140, 236, 360, 138, 30, {
                title: '年末余额',
                unit: '万元',
                precision: 2,
                hint: '年初 + 增加 - 使用',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT year_end_balance AS value
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                LIMIT 1
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createFinancePluginComponent('of-kpi-yoy', 'number-card', 'kpi-card', '同比增长率', 1512, 236, 360, 138, 30, {
                title: '同比增长率',
                unit: '%',
                precision: 2,
                hint: '较上年年末余额',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT year_over_year_growth_rate AS value
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                LIMIT 1
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createComponent('of-chart-trend', 'line-chart', '年度余额趋势', 24, 394, 560, 286, 20, {
                title: '年度余额趋势',
                xAxisField: 'year_num',
                series: [
                    { name: '年末余额', field: 'year_end_balance' },
                    { name: '预计使用', field: 'usage_amount' },
                ],
                seriesColors: ['#9dbcf8', '#2e73d6'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT year_num, year_end_balance, usage_amount
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code = '全部'
                ORDER BY year_num
            `)),
            withDataSource(createComponent('of-chart-category', 'bar-chart', '基金类别对比', 604, 394, 720, 286, 20, {
                title: '基金类别对比',
                xAxisField: 'fund_category_label',
                series: [
                    { name: '年初余额', field: 'opening_amount' },
                    { name: '预计增加', field: 'increase_amount' },
                    { name: '预计使用', field: 'usage_amount' },
                    { name: '年末余额', field: 'year_end_balance' },
                ],
                seriesColors: ['#9dbcf8', '#62a0ff', '#f59e0b', '#2e73d6'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT fund_category_label, opening_amount, increase_amount, usage_amount, year_end_balance
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code <> '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                ORDER BY fund_category_sort
            `, { parameterBindings: ownFundBindings })),
            withDataSource(createComponent('of-chart-structure', 'pie-chart', '基金余额构成', 1364, 394, 532, 286, 20, {
                title: '年末余额构成',
                nameField: 'fund_category_label',
                valueField: 'year_end_balance',
                seriesColors: ['#2e73d6', '#1f9d8b', '#f59e0b'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT fund_category_label, year_end_balance
                FROM public.biz_ads_own_fund_kpi
                WHERE fund_category_code <> '全部'
                  AND year_num = CAST({{selectedYear}} AS INTEGER)
                ORDER BY fund_category_sort
            `, { parameterBindings: ownFundBindings })),
            createFinanceSectionTitle('of-summary-title', '基金汇总标题', '年度与类别资金汇总', 24, 700, 1040),
            withDataSource(createFinanceDataTable('of-summary', '基金汇总表', 24, 736, 1040, 300, [
                { source: 'year_label', alias: '年度', align: 'center' },
                { source: 'fund_category_label', alias: '基金类别', align: 'left', wrap: true },
                { source: 'opening_amount', alias: '年初余额(万)', align: 'right' },
                { source: 'increase_amount', alias: '预计增加(万)', align: 'right' },
                { source: 'usage_amount', alias: '预计使用(万)', align: 'right' },
                { source: 'derived_balance', alias: '年末余额(万)', align: 'right' },
                { source: 'year_over_year_growth_rate', alias: '同比增长率', align: 'right' },
            ], {
                pageSize: 5,
                minColumnWidth: 120,
            }), createFinanceSqlDataSource(`
                WITH selected_year AS (
                  SELECT CAST({{selectedYear}} AS INTEGER) AS year_num
                ),
                summary_rows AS (
                  SELECT year_num,
                         fund_category_code,
                         fund_category_sort,
                         fund_category_label,
                         opening_amount,
                         increase_amount,
                         usage_amount,
                         derived_balance,
                         year_over_year_growth_rate
                  FROM public.biz_dws_own_fund_yearly
                  WHERE year_num = (SELECT year_num FROM selected_year)
                  UNION ALL
                  SELECT year_num,
                         fund_category_code,
                         fund_category_sort,
                         fund_category_label,
                         opening_amount,
                         increase_amount,
                         usage_amount,
                         derived_balance,
                         year_over_year_growth_rate
                  FROM public.biz_dws_own_fund_yearly
                  WHERE fund_category_code = '全部'
                    AND year_num = (SELECT year_num - 1 FROM selected_year)
                )
                SELECT year_num::text AS year_label,
                       fund_category_label,
                       TO_CHAR(opening_amount, '${FINANCE_AMOUNT_PATTERN}') AS opening_amount,
                       TO_CHAR(increase_amount, '${FINANCE_AMOUNT_PATTERN}') AS increase_amount,
                       TO_CHAR(usage_amount, '${FINANCE_AMOUNT_PATTERN}') AS usage_amount,
                       TO_CHAR(derived_balance, '${FINANCE_AMOUNT_PATTERN}') AS derived_balance,
                       CASE
                         WHEN year_over_year_growth_rate IS NULL THEN '--'
                         ELSE TO_CHAR(year_over_year_growth_rate, '${FINANCE_PERCENT_PATTERN}') || '%'
                       END AS year_over_year_growth_rate
                FROM summary_rows
                ORDER BY
                  CASE
                    WHEN fund_category_code = '全部'
                     AND year_num = (SELECT year_num - 1 FROM selected_year) THEN 0
                    ELSE 1
                  END,
                  year_num,
                  fund_category_sort
            `, { maxRows: 5, parameterBindings: ownFundBindings })),
            withDataSource(createFinancePluginComponent('of-status', 'container', 'status-grid', '资金状态卡', 1084, 700, 812, 160, 15, {
                title: '年度资金摘要',
                titleField: 'title',
                valueField: 'value',
                hintField: 'hint',
                toneField: 'tone',
            }), createFinanceSqlDataSource(`
                WITH current_year AS (
                  SELECT *
                  FROM public.biz_ads_own_fund_kpi
                  WHERE year_num = CAST({{selectedYear}} AS INTEGER)
                ),
                total_fund AS (
                  SELECT *
                  FROM current_year
                  WHERE fund_category_code = '全部'
                ),
                top_category AS (
                  SELECT fund_category_label, year_end_balance
                  FROM current_year
                  WHERE fund_category_code <> '全部'
                  ORDER BY year_end_balance DESC
                  LIMIT 1
                )
                SELECT '数据完整性' AS title,
                       CASE WHEN COALESCE((SELECT is_complete_sources FROM total_fund), FALSE) THEN '完整' ELSE '待核验' END AS value,
                       COALESCE((SELECT source_count::text || ' 类来源齐全' FROM total_fund), '暂无数据') AS hint,
                       CASE WHEN COALESCE((SELECT is_complete_sources FROM total_fund), FALSE) THEN 'success' ELSE 'warning' END AS tone
                UNION ALL
                SELECT '净增加额',
                       COALESCE((SELECT TO_CHAR(year_end_balance - opening_amount, '${FINANCE_AMOUNT_PATTERN}') || ' 万元' FROM total_fund), '暂无数据'),
                       '年末余额较年初余额变化',
                       'accent'
                UNION ALL
                SELECT '使用率',
                       COALESCE((SELECT TO_CHAR(usage_rate, '${FINANCE_PERCENT_PATTERN}') || '%' FROM total_fund), '暂无数据'),
                       '预计使用 ÷ (年初 + 增加)',
                       'warning'
                UNION ALL
                SELECT '主体基金',
                       COALESCE((SELECT fund_category_label FROM top_category), '暂无数据'),
                       COALESCE((SELECT TO_CHAR(year_end_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 万元' FROM top_category), '暂无数据'),
                       'accent'
            `, { maxRows: 4, parameterBindings: ownFundBindings })),
            createFinancePluginComponent('of-note', 'markdown-text', 'note-panel', '口径说明', 1084, 876, 812, 160, 15, {
                title: '自有资金口径',
                notes: [
                    '年末余额 = 年初余额 + 预计增加 - 预计使用。',
                    '净变动率反映相对年初余额的变化，同比增长率单独按上年年末余额计算。',
                    '模板只保留年初、增加、使用、年末和同比等财务常用指标。',
                ],
            }),
        ],
    },
};

const personalBalanceVariables: ScreenGlobalVariable[] = [
    createGlobalVariable('filterEmployee', '职工筛选', 'string', ''),
    createGlobalVariable('filterDept', '部门筛选', 'string', ''),
    createGlobalVariable('searchText', '搜索关键词', 'string', ''),
];

const personalBalanceDashboardTemplate: ScreenTemplate = {
    id: 'fin-personal-balance',
    name: '辅助余额表_个人维度',
    description: '个人维度辅助余额驾驶舱：借贷结构、个人净额排行、重点风险与人员明细。',
    thumbnail: '👤',
    category: 'finance',
    tags: ['个人辅助余额', '借款', '职工', '余额'],
    recommendedVariables: personalBalanceVariables.map((v) => v.key),
    config: {
        name: '辅助余额表_个人维度',
        description: '财务模板族：辅助余额表_个人维度',
        width: 1920,
        height: 1080,
        backgroundColor: '#edf4fb',
        theme: 'light-business',
        globalVariables: personalBalanceVariables,
        components: [
            createFinancePluginComponent('pb-header', 'container', 'header-bar', '财务标题栏', 24, 20, 1872, 108, 40, {
                title: '辅助余额表_个人维度',
                subtitle: 'Auxiliary balance dashboard · personal dimension',
                orgName: 'BI数据平台 / 个人往来分析',
                dateText: '数据日期：2026-03-30',
            }),
            createFinancePluginComponent('pb-filters', 'container', 'filter-strip', '财务筛选条', 24, 142, 1872, 74, 35, {
                filters: ['部门: 全部', '职工: 全部', '科目: 借款 / 应付薪酬'],
            }),
            withDataSource(createFinancePluginComponent('pb-kpi-net', 'number-card', 'kpi-card', '净余额', 24, 236, 360, 138, 30, {
                title: '净余额',
                unit: '元',
                precision: 2,
                hint: '正数为借方净额，负数为贷方净额',
                tone: 'danger',
            }), createFinanceSqlDataSource(`
                SELECT COALESCE(SUM(balance), 0) AS value
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
            `, { parameterBindings: personalBalanceBindings })),
            withDataSource(createFinancePluginComponent('pb-kpi-debit', 'number-card', 'kpi-card', '借方余额', 396, 236, 360, 138, 30, {
                title: '借方余额',
                unit: '元',
                precision: 2,
                hint: '借方余额合计',
                tone: 'warning',
            }), createFinanceSqlDataSource(`
                SELECT COALESCE(SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END), 0) AS value
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
            `, { parameterBindings: personalBalanceBindings })),
            withDataSource(createFinancePluginComponent('pb-kpi-credit', 'number-card', 'kpi-card', '贷方余额', 768, 236, 360, 138, 30, {
                title: '贷方余额',
                unit: '元',
                precision: 2,
                hint: '贷方余额合计',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT COALESCE(SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END), 0) AS value
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
            `, { parameterBindings: personalBalanceBindings })),
            withDataSource(createFinancePluginComponent('pb-kpi-employee', 'number-card', 'kpi-card', '涉及职工', 1140, 236, 360, 138, 30, {
                title: '涉及职工',
                unit: '人',
                precision: 0,
                hint: '存在借贷往来记录',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT COUNT(DISTINCT employee_name) AS value
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
            `, { parameterBindings: personalBalanceBindings })),
            withDataSource(createFinancePluginComponent('pb-kpi-dept', 'number-card', 'kpi-card', '涉及部门', 1512, 236, 360, 138, 30, {
                title: '涉及部门',
                unit: '个',
                precision: 0,
                hint: '存在个人往来记录的部门',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT COUNT(DISTINCT employee_dept) AS value
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
            `, { parameterBindings: personalBalanceBindings })),
            withDataSource(createComponent('pb-chart-employee', 'bar-chart', '职工净额分布', 24, 394, 760, 286, 20, {
                title: '职工净余额分布',
                xAxisField: 'employee_name',
                series: [{ name: '净余额(元)', field: 'net_balance' }],
                seriesColors: ['#2e73d6'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT employee_name, SUM(balance) AS net_balance
                FROM public.biz_dwd_aux_balance_personal
                ${PERSONAL_BALANCE_FILTER_SQL}
                GROUP BY employee_name
                ORDER BY net_balance ASC, employee_name
                LIMIT 8
            `, { maxRows: 8, parameterBindings: personalBalanceBindings })),
            withDataSource(createComponent('pb-chart-subject', 'pie-chart', '借贷结构', 804, 394, 360, 286, 20, {
                title: '借贷结构',
                nameField: 'name',
                valueField: 'value',
                seriesColors: ['#2e73d6', '#f59e0b'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                WITH base AS (
                  SELECT *
                  FROM public.biz_dwd_aux_balance_personal
                  ${PERSONAL_BALANCE_FILTER_SQL}
                )
                SELECT '借方余额' AS name,
                       COALESCE(SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END), 0) AS value
                FROM base
                UNION ALL
                SELECT '贷方余额' AS name,
                       COALESCE(SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END), 0) AS value
                FROM base
            `, { maxRows: 2, parameterBindings: personalBalanceBindings })),
            createFinanceSectionTitle('pb-ranking-title', '贷方净额排行标题', '贷方净额 TOP 5', 1184, 394, 356),
            withDataSource(createFinanceDataTable('pb-ranking', '贷方净额排行表', 1184, 430, 356, 250, [
                { source: 'employee_name', alias: '职工姓名', align: 'left', wrap: true },
                { source: 'credit_net_amount', alias: '贷方净额(元)', align: 'right' },
                { source: 'employee_dept', alias: '部门名称', align: 'left', wrap: true },
            ], {
                pageSize: 5,
                minColumnWidth: 112,
            }), createFinanceSqlDataSource(`
                WITH employee_balance AS (
                  SELECT employee_name,
                         employee_dept,
                         SUM(balance) AS net_balance
                  FROM public.biz_dwd_aux_balance_personal
                  ${PERSONAL_BALANCE_FILTER_SQL}
                  GROUP BY employee_name, employee_dept
                )
                SELECT employee_name,
                       TO_CHAR(net_balance, '${FINANCE_AMOUNT_PATTERN}') AS credit_net_amount,
                       employee_dept
                FROM employee_balance
                WHERE net_balance < 0
                ORDER BY net_balance ASC, employee_name
                LIMIT 5
            `, { maxRows: 5, parameterBindings: personalBalanceBindings })),
            withDataSource(createFinancePluginComponent('pb-status', 'container', 'status-grid', '个人往来状态卡', 1560, 394, 336, 286, 20, {
                title: '重点关注',
                titleField: 'title',
                valueField: 'value',
                hintField: 'hint',
                toneField: 'tone',
            }), createFinanceSqlDataSource(`
                WITH base AS (
                  SELECT *
                  FROM public.biz_dwd_aux_balance_personal
                  ${PERSONAL_BALANCE_FILTER_SQL}
                ),
                summary AS (
                  SELECT COALESCE(SUM(balance), 0) AS net_balance
                  FROM base
                ),
                dept_focus AS (
                  SELECT employee_dept, SUM(balance) AS net_balance
                  FROM base
                  GROUP BY employee_dept
                  ORDER BY ABS(SUM(balance)) DESC, employee_dept
                  LIMIT 1
                ),
                employee_focus AS (
                  SELECT employee_name, employee_dept, SUM(balance) AS net_balance
                  FROM base
                  GROUP BY employee_name, employee_dept
                  ORDER BY ABS(SUM(balance)) DESC, employee_name
                  LIMIT 1
                ),
                debit_focus AS (
                  SELECT employee_dept,
                         SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END) AS debit_total
                  FROM base
                  GROUP BY employee_dept
                  ORDER BY debit_total DESC, employee_dept
                  LIMIT 1
                )
                SELECT '净额方向' AS title,
                       CASE WHEN COALESCE((SELECT net_balance FROM summary), 0) < 0 THEN '贷方净额' ELSE '借方净额' END AS value,
                       COALESCE((SELECT TO_CHAR(net_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM summary), '暂无数据') AS hint,
                       CASE WHEN COALESCE((SELECT net_balance FROM summary), 0) < 0 THEN 'danger' ELSE 'accent' END AS tone
                UNION ALL
                SELECT '重点部门',
                       COALESCE((SELECT employee_dept FROM dept_focus), '暂无数据'),
                       COALESCE((SELECT TO_CHAR(net_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM dept_focus), '暂无数据'),
                       'warning'
                UNION ALL
                SELECT '最大单人',
                       COALESCE((SELECT employee_name FROM employee_focus), '暂无数据'),
                       COALESCE((SELECT employee_dept || ' / ' || TO_CHAR(net_balance, '${FINANCE_AMOUNT_PATTERN}') || ' 元' FROM employee_focus), '暂无数据'),
                       'danger'
                UNION ALL
                SELECT '借方集中',
                       COALESCE((SELECT employee_dept FROM debit_focus), '暂无数据'),
                       COALESCE((SELECT TO_CHAR(debit_total, '${FINANCE_AMOUNT_PATTERN}') || ' 元借方' FROM debit_focus), '暂无数据'),
                       'accent'
            `, { maxRows: 4, parameterBindings: personalBalanceBindings })),
            createFinanceSectionTitle('pb-summary-title', '个人余额明细标题', '个人借贷明细', 24, 700, 1260),
            withDataSource(createFinanceDataTable('pb-summary', '个人余额明细表', 24, 736, 1260, 300, [
                { source: 'employee_name', alias: '职工姓名', align: 'left', wrap: true },
                { source: 'employee_dept', alias: '部门名称', align: 'left', wrap: true },
                { source: 'debit_total', alias: '借方余额(元)', align: 'right' },
                { source: 'credit_total', alias: '贷方余额(元)', align: 'right' },
                { source: 'net_balance', alias: '净余额(元)', align: 'right' },
                { source: 'finance_focus', alias: '财务关注', align: 'left', wrap: true },
            ], {
                pageSize: 8,
                minColumnWidth: 118,
            }), createFinanceSqlDataSource(`
                WITH employee_balance AS (
                  SELECT employee_name,
                         employee_dept,
                         SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END) AS debit_total,
                         SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END) AS credit_total,
                         SUM(balance) AS net_balance
                  FROM public.biz_dwd_aux_balance_personal
                  ${PERSONAL_BALANCE_FILTER_SQL}
                  GROUP BY employee_name, employee_dept
                )
                SELECT employee_name,
                       employee_dept,
                       TO_CHAR(debit_total, '${FINANCE_AMOUNT_PATTERN}') AS debit_total,
                       TO_CHAR(credit_total, '${FINANCE_AMOUNT_PATTERN}') AS credit_total,
                       TO_CHAR(net_balance, '${FINANCE_AMOUNT_PATTERN}') AS net_balance,
                       CASE
                         WHEN net_balance <= -10000 THEN '贷方净额较大'
                         WHEN net_balance < 0 THEN '贷方略高'
                         WHEN net_balance >= 10000 THEN '借方净额较大'
                         ELSE '基本平衡'
                       END AS finance_focus
                FROM employee_balance
                ORDER BY ABS(net_balance) DESC, employee_name
                LIMIT 8
            `, { maxRows: 8, parameterBindings: personalBalanceBindings })),
            createFinancePluginComponent('pb-note', 'markdown-text', 'note-panel', '借贷口径说明', 1304, 700, 592, 336, 15, {
                title: '个人往来口径',
                notes: [
                    '个人维度只保留借方、贷方、净额三类财务常用指标。',
                    '净余额为正表示借方净额，为负表示贷方净额，适合直接做风险筛查。',
                    '模板把复杂部门拆解收敛到重点关注卡和人员明细表，便于财务复核。',
                ],
            }),
        ],
    },
};

const projectFundVariables: ScreenGlobalVariable[] = [];

const projectFundDashboardTemplate: ScreenTemplate = {
    id: 'fin-project-fund',
    name: '项目经费表',
    description: '项目经费驾驶舱：总经费、总支出、剩余经费、超支金额、收款情况与项目明细。',
    thumbnail: '📊',
    category: 'finance',
    tags: ['项目经费', '收款', '预算执行', '剩余经费'],
    recommendedVariables: projectFundVariables.map((v) => v.key),
    config: {
        name: '项目经费表',
        description: '财务模板族：项目经费表',
        width: 1920,
        height: 1080,
        backgroundColor: '#edf4fb',
        theme: 'light-business',
        globalVariables: projectFundVariables,
        components: [
            createFinancePluginComponent('pf-header', 'container', 'header-bar', '财务标题栏', 24, 20, 1872, 108, 40, {
                title: '项目经费表',
                subtitle: 'Project fund dashboard',
                orgName: 'BI数据平台 / 项目预算控制',
                dateText: '数据日期：2026-03-30',
            }),
            createFinancePluginComponent('pf-filters', 'container', 'filter-strip', '财务筛选条', 24, 142, 1872, 74, 35, {
                filters: ['研制周期: 全部', '研究室: 全部', '重大项目: 全部'],
            }),
            withDataSource(createFinancePluginComponent('pf-kpi-budget', 'number-card', 'kpi-card', '总经费', 24, 236, 292, 138, 30, {
                title: '总经费',
                unit: '万元',
                precision: 2,
                hint: '全部项目经费合计',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT sum_total_fund AS value
                FROM public.biz_ads_project_fund_kpi
                WHERE summary_scope = 'all_projects'
                  AND scope_key = 'all'
                LIMIT 1
            `)),
            withDataSource(createFinancePluginComponent('pf-kpi-spent', 'number-card', 'kpi-card', '总支出', 328, 236, 292, 138, 30, {
                title: '总支出',
                unit: '万元',
                precision: 2,
                hint: '直接 + 间接支出',
                tone: 'warning',
            }), createFinanceSqlDataSource(`
                SELECT sum_total_spent AS value
                FROM public.biz_ads_project_fund_kpi
                WHERE summary_scope = 'all_projects'
                  AND scope_key = 'all'
                LIMIT 1
            `)),
            withDataSource(createFinancePluginComponent('pf-kpi-remaining', 'number-card', 'kpi-card', '剩余经费', 632, 236, 292, 138, 30, {
                title: '剩余经费',
                unit: '万元',
                precision: 2,
                hint: '仅汇总正余额项目',
                tone: 'success',
            }), createFinanceSqlDataSource(`
                SELECT sum_remaining_fund AS value
                FROM public.biz_ads_project_fund_kpi
                WHERE summary_scope = 'all_projects'
                  AND scope_key = 'all'
                LIMIT 1
            `)),
            withDataSource(createFinancePluginComponent('pf-kpi-overspend', 'number-card', 'kpi-card', '超支金额', 936, 236, 292, 138, 30, {
                title: '超支金额',
                unit: '万元',
                precision: 2,
                hint: '负剩余经费绝对值汇总',
                tone: 'danger',
            }), createFinanceSqlDataSource(`
                SELECT COALESCE(SUM(GREATEST(-remaining_fund, 0)), 0) AS value
                FROM public.biz_dwd_project_fund
            `)),
            withDataSource(createFinancePluginComponent('pf-kpi-received', 'number-card', 'kpi-card', '已收款', 1240, 236, 292, 138, 30, {
                title: '已收款',
                unit: '万元',
                precision: 2,
                hint: '已回款金额',
                tone: 'accent',
            }), createFinanceSqlDataSource(`
                SELECT sum_received_fund AS value
                FROM public.biz_ads_project_fund_kpi
                WHERE summary_scope = 'all_projects'
                  AND scope_key = 'all'
                LIMIT 1
            `)),
            withDataSource(createFinancePluginComponent('pf-kpi-receivable', 'number-card', 'kpi-card', '待收经费', 1544, 236, 292, 138, 30, {
                title: '待收经费',
                unit: '万元',
                precision: 2,
                hint: '不依赖项目状态字段',
                tone: 'warning',
            }), createFinanceSqlDataSource(`
                SELECT sum_receivable_fund AS value
                FROM public.biz_ads_project_fund_kpi
                WHERE summary_scope = 'all_projects'
                  AND scope_key = 'all'
                LIMIT 1
            `)),
            withDataSource(createComponent('pf-chart-budget', 'bar-chart', '项目预算与执行', 24, 394, 880, 286, 20, {
                title: '项目预算与执行',
                xAxisField: 'project_id',
                series: [
                    { name: '总经费', field: 'total_fund' },
                    { name: '总支出', field: 'total_spent' },
                    { name: '剩余经费', field: 'remaining_positive' },
                ],
                seriesColors: ['#9dbcf8', '#2e73d6', '#1f9d8b'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT project_id,
                       total_fund,
                       total_spent,
                       GREATEST(remaining_fund, 0) AS remaining_positive
                FROM public.biz_dwd_project_fund
                ORDER BY project_id
            `, { maxRows: 8 })),
            withDataSource(createComponent('pf-chart-collection', 'bar-chart', '项目收款情况', 924, 394, 560, 286, 20, {
                title: '项目收款情况',
                xAxisField: 'project_id',
                series: [
                    { name: '已收款', field: 'received_fund' },
                    { name: '待收经费', field: 'receivable_fund' },
                ],
                seriesColors: ['#2e73d6', '#f59e0b'],
                backgroundColor: '#ffffff',
            }), createFinanceSqlDataSource(`
                SELECT project_id, received_fund, receivable_fund
                FROM public.biz_dwd_project_fund
                ORDER BY receivable_fund DESC, project_id
                LIMIT 6
            `, { maxRows: 6 })),
            withDataSource(createFinancePluginComponent('pf-status', 'container', 'status-grid', '项目经费状态卡', 1504, 394, 392, 286, 20, {
                title: '执行与回款摘要',
                titleField: 'title',
                valueField: 'value',
                hintField: 'hint',
                toneField: 'tone',
            }), createFinanceSqlDataSource(`
                WITH summary AS (
                  SELECT *
                  FROM public.biz_ads_project_fund_kpi
                  WHERE summary_scope = 'all_projects'
                    AND scope_key = 'all'
                ),
                overspend AS (
                  SELECT COUNT(*) FILTER (WHERE remaining_fund < 0) AS overspend_project_count,
                         COALESCE(SUM(GREATEST(-remaining_fund, 0)), 0) AS overspend_amount
                  FROM public.biz_dwd_project_fund
                )
                SELECT '总执行率' AS title,
                       COALESCE((SELECT TO_CHAR(overall_total_rate, '${FINANCE_PERCENT_PATTERN}') || '%' FROM summary), '暂无数据') AS value,
                       '总支出 ÷ 总经费' AS hint,
                       'accent' AS tone
                UNION ALL
                SELECT '直接成本执行率',
                       COALESCE((SELECT TO_CHAR(overall_direct_rate, '${FINANCE_PERCENT_PATTERN}') || '%' FROM summary), '暂无数据'),
                       '直接支出 ÷ 直接控制数',
                       'warning'
                UNION ALL
                SELECT '待收占比',
                       COALESCE((
                         SELECT TO_CHAR(
                           CASE WHEN sum_total_fund = 0 THEN 0 ELSE sum_receivable_fund * 100.0 / sum_total_fund END,
                           '${FINANCE_PERCENT_PATTERN}'
                         ) || '%'
                         FROM summary
                       ), '暂无数据'),
                       '待收经费 ÷ 总经费',
                       'warning'
                UNION ALL
                SELECT '超支项目',
                       COALESCE((SELECT overspend_project_count::text || ' 个' FROM overspend), '0 个'),
                       COALESCE((SELECT TO_CHAR(overspend_amount, '${FINANCE_AMOUNT_PATTERN}') || ' 万元' FROM overspend), '0.00 万元'),
                       CASE WHEN COALESCE((SELECT overspend_project_count FROM overspend), 0) > 0 THEN 'danger' ELSE 'success' END
            `, { maxRows: 4 })),
            createFinanceSectionTitle('pf-summary-title', '项目经费明细标题', '项目经费明细', 24, 700, 1260),
            withDataSource(createFinanceDataTable('pf-summary', '项目经费明细表', 24, 736, 1260, 300, [
                { source: 'project_id', alias: '项目编号', align: 'left', wrap: true },
                { source: 'research_dept', alias: '研究室', align: 'left', wrap: true },
                { source: 'total_fund', alias: '总经费(万)', align: 'right' },
                { source: 'total_spent', alias: '总支出(万)', align: 'right' },
                { source: 'remaining_fund', alias: '剩余经费(万)', align: 'right' },
                { source: 'received_fund', alias: '已收款(万)', align: 'right' },
                { source: 'receivable_fund', alias: '待收经费(万)', align: 'right' },
                { source: 'project_attr', alias: '项目属性', align: 'center' },
            ], {
                pageSize: 8,
                minColumnWidth: 118,
            }), createFinanceSqlDataSource(`
                SELECT project_id,
                       research_dept,
                       TO_CHAR(total_fund, '${FINANCE_AMOUNT_PATTERN}') AS total_fund,
                       TO_CHAR(total_spent, '${FINANCE_AMOUNT_PATTERN}') AS total_spent,
                       TO_CHAR(remaining_fund, '${FINANCE_AMOUNT_PATTERN}') AS remaining_fund,
                       TO_CHAR(received_fund, '${FINANCE_AMOUNT_PATTERN}') AS received_fund,
                       TO_CHAR(receivable_fund, '${FINANCE_AMOUNT_PATTERN}') AS receivable_fund,
                       CASE
                         WHEN is_major_project IS true THEN '重大项目'
                         WHEN is_major_project IS false THEN '非重大项目'
                         ELSE '未标注'
                       END AS project_attr
                FROM public.biz_dwd_project_fund
                ORDER BY project_id
                LIMIT 8
            `, { maxRows: 8 })),
            createFinanceSectionTitle('pf-ranking-title', '待收经费排行标题', '待收经费 TOP 4', 1304, 700, 592),
            withDataSource(createFinanceDataTable('pf-ranking', '待收经费排行表', 1304, 736, 592, 124, [
                { source: 'project_id', alias: '项目编号', align: 'left', wrap: true },
                { source: 'receivable_amount', alias: '待收经费(万)', align: 'right' },
                { source: 'research_dept', alias: '研究室', align: 'left', wrap: true },
            ], {
                pageSize: 4,
                minColumnWidth: 140,
            }), createFinanceSqlDataSource(`
                SELECT project_id,
                       TO_CHAR(receivable_fund, '${FINANCE_AMOUNT_PATTERN}') AS receivable_amount,
                       research_dept
                FROM public.biz_dwd_project_fund
                ORDER BY receivable_fund DESC, project_id
                LIMIT 4
            `, { maxRows: 4 })),
            createFinancePluginComponent('pf-note', 'markdown-text', 'note-panel', '预算执行说明', 1304, 876, 592, 160, 15, {
                title: '项目经费口径',
                notes: [
                    '剩余经费只汇总正余额项目，超支金额单独汇总负余额绝对值。',
                    '模板不依赖 project_status 字段，避免状态缺失时口径失真。',
                    '项目经费大屏优先保留金额、收款、剩余和超支这类财务常用指标。',
                ],
            }),
        ],
    },
};

/**
 * 所有可用模板
 */
// ── Enterprise Templates (professional, minimal, section-panel based) ──

function buildEnterpriseDarkTemplate(): ScreenTemplate {
    resetIdCounter(9000);
    const T = ENTERPRISE.dark;
    const W = 1920, H = 1080;
    const components: ScreenComponent[] = [
        ...headerBar(T, '数字化转型指挥中心', W),
        ...kpiRow(T, 24, 68, 220, 16, [
            { title: '总收入', value: '12.8', suffix: '亿', trend: 'up', trendValue: '+8.3%', icon: '💰', accentColor: T.success },
            { title: '活跃用户', value: '86.4', suffix: '万', trend: 'up', trendValue: '+12.1%', icon: '👥', accentColor: T.accent },
            { title: '系统可用率', value: '99.97', suffix: '%', trend: 'up', trendValue: '+0.02%', icon: '✅', accentColor: T.info },
            { title: '数据处理量', value: '3.2', suffix: 'TB/日', trend: 'up', trendValue: '+18%', icon: '📊', accentColor: '#7c3aed' },
            { title: '安全事件', value: '0', suffix: '项', icon: '🛡️', accentColor: T.success },
            { title: '待处理告警', value: '3', suffix: '项', trend: 'down', trendValue: '-5', icon: '⚠️', accentColor: T.warning },
            { title: '项目交付率', value: '94.2', suffix: '%', trend: 'up', trendValue: '+3.1%', icon: '🎯', accentColor: T.accent },
            { title: 'IT 成本指数', value: '0.82', icon: '📉', accentColor: T.danger },
        ]),
        gradientDivider(T, 24, 176, W - 48),
        ...threeColumnGrid(T, {
            startY: 196,
            screenWidth: W,
            rowHeight: 400,
            gap: 16,
            edgePadding: 24,
            sections: [
                { title: '营收趋势', titleIcon: '📈', chartType: 'line-chart', chartName: '月度营收', chartConfig: { xAxisField: 'month', yAxisField: 'revenue', smooth: true } },
                { title: '业务分布', titleIcon: '🧩', chartType: 'pie-chart', chartName: '业务占比', chartConfig: { nameField: 'category', valueField: 'amount' } },
                { title: '区域排行', titleIcon: '🏆', chartType: 'bar-chart', chartName: '区域销售', chartConfig: { xAxisField: 'region', yAxisField: 'sales', horizontal: true } },
                { title: '系统性能', titleIcon: '⚡', chartType: 'gauge-chart', chartName: '系统负载', chartConfig: { value: 72, min: 0, max: 100, title: 'CPU 使用率' } },
                { title: '用户活跃度', titleIcon: '📊', chartType: 'bar-chart', chartName: '日活跃用户', chartConfig: { xAxisField: 'date', yAxisField: 'dau' } },
                { title: '告警分布', titleIcon: '🔔', chartType: 'radar-chart', chartName: '告警雷达', chartConfig: { dimensions: ['安全', '性能', '容量', '可用', '合规'] } },
            ],
        }),
    ];
    return {
        id: 'enterprise-digital-transformation',
        name: '数字化转型指挥中心',
        category: 'general',
        thumbnail: '🏢',
        description: '企业级深色主题，section-panel 面板布局，8 个 KPI + 6 区域图表',
        tags: ['企业', '数字化', '指挥中心', 'KPI'],
        config: {
            schemaVersion: SCREEN_SCHEMA_VERSION,
            name: '数字化转型指挥中心',
            width: W, height: H,
            backgroundColor: T.canvas,
            theme: 'enterprise-dark',
            components,
            pages: [],
            globalVariables: [],
        },
    };
}

function buildEnterpriseLightTemplate(): ScreenTemplate {
    resetIdCounter(9200);
    const T = ENTERPRISE.light;
    const W = 1920, H = 1080;
    const components: ScreenComponent[] = [
        ...headerBar(T, '供应链全景看板', W),
        ...kpiRow(T, 24, 68, 280, 16, [
            { title: '订单总量', value: '42,830', suffix: '单', trend: 'up', trendValue: '+6.2%', icon: '📦', accentColor: T.accent },
            { title: '准时交付率', value: '96.1', suffix: '%', trend: 'up', trendValue: '+1.8%', icon: '🚚', accentColor: T.success },
            { title: '库存周转天数', value: '28.4', suffix: '天', trend: 'down', trendValue: '-2.1天', icon: '📋', accentColor: T.info },
            { title: '供应商评分', value: '4.3', suffix: '/5', icon: '⭐', accentColor: T.warning },
            { title: '异常工单', value: '12', suffix: '项', trend: 'down', trendValue: '-8', icon: '⚠️', accentColor: T.danger },
            { title: '成本节约', value: '1,280', suffix: '万', trend: 'up', trendValue: '+15%', icon: '💰', accentColor: T.success },
        ]),
        gradientDivider(T, 24, 176, W - 48),
        // Left column: 2 panels
        sectionPanel(T, '采购趋势', 24, 196, 620, 400, { titleIcon: '📈' }),
        chart('line-chart', '月度采购', 40, 240, 588, 340, { xAxisField: 'month', yAxisField: 'amount', smooth: true }),
        sectionPanel(T, '库存分布', 24, 612, 620, 400, { titleIcon: '📊' }),
        chart('bar-chart', '仓库库存', 40, 656, 588, 340, { xAxisField: 'warehouse', yAxisField: 'quantity' }),
        // Center column
        sectionPanel(T, '供应链地图', 660, 196, 616, 816, { titleIcon: '🗺️', shadow: 'medium' }),
        chart('pie-chart', '区域分布', 676, 240, 584, 756, { nameField: 'region', valueField: 'amount' }),
        // Right column: 2 panels
        sectionPanel(T, '供应商排行', 1292, 196, 604, 400, { titleIcon: '🏆' }),
        chart('bar-chart', '供应商评分', 1308, 240, 572, 340, { xAxisField: 'supplier', yAxisField: 'score', horizontal: true }),
        sectionPanel(T, '异常预警', 1292, 612, 604, 400, { titleIcon: '🔔' }),
        chart('table', '异常工单', 1308, 656, 572, 340, {}),
    ];
    return {
        id: 'enterprise-supply-chain',
        name: '供应链全景看板',
        category: 'manufacturing',
        thumbnail: '🏭',
        description: '企业级浅色主题，供应链全链路可视化，采购/库存/交付/异常',
        tags: ['企业', '供应链', '采购', '库存'],
        config: {
            schemaVersion: SCREEN_SCHEMA_VERSION,
            name: '供应链全景看板',
            width: W, height: H,
            backgroundColor: T.canvas,
            theme: 'enterprise-light',
            components,
            pages: [],
            globalVariables: [],
        },
    };
}

function buildCustomer360Template(): ScreenTemplate {
    resetIdCounter(9400);
    const T = ENTERPRISE.light;
    const W = 1920, H = 1080;
    const components: ScreenComponent[] = [
        ...headerBar(T, '客户 360° 画像', W),
        // Top: customer info card
        sectionPanel(T, '客户概览', 24, 68, W - 48, 160, { titleIcon: '👤', shadow: 'medium' }),
        ...kpiRow(T, 40, 112, 200, 12, [
            { title: '客户等级', value: 'VIP', icon: '⭐', accentColor: T.warning },
            { title: '累计消费', value: '128.6', suffix: '万', icon: '💳', accentColor: T.accent },
            { title: '最近购买', value: '3', suffix: '天前', icon: '🛒', accentColor: T.info },
            { title: '满意度评分', value: '4.7', suffix: '/5', icon: '😊', accentColor: T.success },
            { title: '活跃度', value: '高', icon: '🔥', accentColor: T.danger },
            { title: '生命周期', value: '成长期', icon: '📈', accentColor: '#7c3aed' },
            { title: '推荐意愿', value: '82', suffix: '%', icon: '📣', accentColor: T.accent },
            { title: '流失风险', value: '低', icon: '🛡️', accentColor: T.success },
        ]),
        gradientDivider(T, 24, 240, W - 48),
        // Bottom: 4-column grid
        sectionPanel(T, '消费趋势', 24, 260, 460, 380, { titleIcon: '📈' }),
        chart('line-chart', '月消费', 40, 304, 428, 320, { xAxisField: 'month', yAxisField: 'spend', smooth: true }),
        sectionPanel(T, '品类偏好', 500, 260, 460, 380, { titleIcon: '🎯' }),
        chart('pie-chart', '品类占比', 516, 304, 428, 320, { nameField: 'category', valueField: 'amount' }),
        sectionPanel(T, '行为轨迹', 976, 260, 460, 380, { titleIcon: '👣' }),
        chart('bar-chart', '渠道行为', 992, 304, 428, 320, { xAxisField: 'channel', yAxisField: 'visits' }),
        sectionPanel(T, '标签画像', 1452, 260, 444, 380, { titleIcon: '🏷️' }),
        chart('wordcloud-chart', '标签云', 1468, 304, 412, 320, { nameField: 'tag', valueField: 'weight' }),
        // Bottom row
        sectionPanel(T, '交易明细', 24, 656, 940, 380, { titleIcon: '📋' }),
        chart('table', '近期交易', 40, 700, 908, 320, {}),
        sectionPanel(T, '推荐策略', 980, 656, 916, 380, { titleIcon: '🎁' }),
        chart('table', '推荐商品', 996, 700, 884, 320, {}),
    ];
    return {
        id: 'enterprise-customer-360',
        name: '客户 360° 画像',
        category: 'retail',
        thumbnail: '👤',
        description: '企业级客户全景画像，KPI+消费趋势+标签云+交易明细',
        tags: ['企业', '客户', 'CRM', '画像'],
        config: {
            schemaVersion: SCREEN_SCHEMA_VERSION,
            name: '客户 360° 画像',
            width: W, height: H,
            backgroundColor: T.canvas,
            theme: 'enterprise-light',
            components,
            pages: [],
            globalVariables: [],
        },
    };
}

const enterpriseDigitalTransformationTemplate = buildEnterpriseDarkTemplate();
const enterpriseSupplyChainTemplate = buildEnterpriseLightTemplate();
const enterpriseCustomer360Template = buildCustomer360Template();

export const screenTemplates: ScreenTemplate[] = [
    blankTemplate,
    blank4kTemplate,
    blankSmallTemplate,
    enterpriseDigitalTransformationTemplate,
    enterpriseSupplyChainTemplate,
    enterpriseCustomer360Template,
    techDataCenterTemplate,
    patentDataCenterTemplate,
    patentTitaniumTemplate,
    businessLightTemplate,
    opsKpiTemplate,
    smartCityTemplate,
    govServiceTemplate,
    productionMonitorTemplate,
    energyManagementTemplate,
    salesRealtimeTemplate,
    storeOperationTemplate,
    financeMonitorTemplate,
    riskAlertTemplate,
    financeExecutionTemplate,
    campusDataTemplate,
    hospitalOperationTemplate,
    qmsCockpitTemplate,
    plmCockpitTemplate,
    hrCockpitTemplate,
    projectManagementCommandCenterTemplate,
    auxiliaryBalanceDashboardTemplate,
    ownFundDashboardTemplate,
    personalBalanceDashboardTemplate,
    projectFundDashboardTemplate,
];

/**
 * 根据ID获取模板
 */
export function getTemplateById(id: string): ScreenTemplate | undefined {
    return screenTemplates.find(t => t.id === id);
}

/**
 * 基于模板创建新配置（生成新的组件ID）
 */
function isRawSqlDataSource(dataSource: DataSourceConfig | undefined): boolean {
    const type = dataSource?.sourceType ?? dataSource?.type;
    return type === 'sql' || type === 'database';
}

/**
 * Built-in templates document their intended warehouse queries as raw SQL bound to a fixed
 * database. A new screen must not inherit those bindings: the author binds governed data
 * sources explicitly, so the template only contributes layout and presentation.
 */
function withoutRawSqlDataSource(component: ScreenComponent): ScreenComponent {
    if (!isRawSqlDataSource(component.dataSource)) return component;
    const { dataSource: _dataSource, ...rest } = component;
    return rest;
}

export function createConfigFromTemplate(template: ScreenTemplate): Omit<ScreenConfig, 'id'> {
    const timestamp = Date.now();
    return {
        schemaVersion: SCREEN_SCHEMA_VERSION,
        ...template.config,
        components: template.config.components.map((comp, idx) => ({
            ...withoutRawSqlDataSource(comp),
            id: `comp_${timestamp}_${idx}_${Math.random().toString(36).substr(2, 9)}`,
        })),
        ...(template.config.pages
            ? {
                  pages: template.config.pages.map((page) => ({
                      ...page,
                      components: page.components.map(withoutRawSqlDataSource),
                  })),
              }
            : {}),
    };
}
