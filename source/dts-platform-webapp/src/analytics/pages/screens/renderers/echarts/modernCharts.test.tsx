// @vitest-environment jsdom
import fs from 'node:fs';
import path from 'node:path';
import { describe, expect, it, vi } from 'vitest';
import * as echarts from 'echarts/core';
import {
	BarChart,
	ChordChart,
	CustomChart,
	EffectScatterChart,
	FunnelChart,
	GaugeChart,
	HeatmapChart,
	LineChart,
	LinesChart,
	MapChart,
	PieChart,
	ScatterChart,
	TreeChart,
	TreemapChart,
} from 'echarts/charts';
import {
	GeoComponent,
	GridComponent,
	LegendComponent,
	MarkAreaComponent,
	MarkLineComponent,
	MatrixComponent,
	TitleComponent,
	TooltipComponent,
	VisualMapComponent,
} from 'echarts/components';
import { AxisBreak, LabelLayout, LegacyGridContainLabel, ScatterJitter } from 'echarts/features';
import { SVGRenderer } from 'echarts/renderers';
import { hasEChartsMap, registerEChartsMap } from '../../../../components/charts/EChartsRuntime';
import { getThemeTokens } from '../../screenThemes';
import { mapCardDataToConfig } from '../../hooks/cardDataMapper';
import { renderECharts, type EChartsRendererProps } from './index';
import type { ComponentType } from '../../types';

echarts.use([
	TitleComponent,
	TooltipComponent,
	LegendComponent,
	GridComponent,
	GeoComponent,
	VisualMapComponent,
	MatrixComponent,
	MarkAreaComponent,
	MarkLineComponent,
	LineChart,
	BarChart,
	PieChart,
	GaugeChart,
	FunnelChart,
	ScatterChart,
	EffectScatterChart,
	HeatmapChart,
	LinesChart,
	MapChart,
	TreemapChart,
	TreeChart,
	ChordChart,
	CustomChart,
	AxisBreak,
	LabelLayout,
	ScatterJitter,
	LegacyGridContainLabel,
	SVGRenderer,
]);

function renderOptionFor(type: ComponentType, rawConfig: Record<string, unknown>, width = 600, height = 360) {
	const t = getThemeTokens('glacier');
	let mapped = { ...rawConfig };
	if (Array.isArray(rawConfig.header) && Array.isArray(rawConfig.data)) {
		const cardData = {
			cols: (rawConfig.header as string[]).map((h) => ({ name: String(h), display_name: String(h), base_type: 'type/Text' })),
			rows: rawConfig.data as unknown[][],
		};
		mapped = { ...rawConfig, ...mapCardDataToConfig(type, cardData, rawConfig) };
	}

	let capturedOption: Record<string, unknown> | null = null;
	const props: EChartsRendererProps = {
		type,
		c: mapped,
		t,
		width,
		height,
		mode: 'preview',
		componentId: `test-${type}`,
		runtime: { setVariable: vi.fn(), trackEvent: vi.fn() },
		fontFamily: 'sans-serif',
		EChart: ((chartProps: { option: Record<string, unknown> }) => {
			capturedOption = chartProps.option;
			return null;
		}) as unknown as EChartsRendererProps['EChart'],
		renderEChartWithHandles: (option) => {
			capturedOption = option;
			return null;
		},
		themeOptions: { tooltip: { trigger: 'item' } },
		chartMotionOption: {},
		chartTitleLayout: { titleOption: { show: false } },
		legendConfig: { show: true },
		axisGrid: { left: 48, right: 24, top: 28, bottom: 32, containLabel: true },
		seriesColors: Array.isArray(mapped.seriesColors) ? (mapped.seriesColors as string[]) : [],
		axisOverrides: {},
		axisFontSize: 13,
		seriesLabelFontSize: 13,
		xAxisLabelRotate: 0,
		yAxisLabelRotate: 0,
		xAxisLabelPolicy: 'auto',
		yAxisLabelPolicy: 'auto',
		longestXAxisLabelLength: 6,
		axisSeriesLabelShow: true,
		resolvedAxisSeriesLabelStrategy: 'all',
		axisSeriesLabelFormatter: '{c}',
		axisLineLabelPosition: 'top',
		axisBarLabelPosition: 'top',
		axisBarLabelColor: '#1e293b',
		axisTooltipFormatter: undefined,
		isCompactCanvas: false,
		isTinyCanvas: false,
		xAxisCategoryCount: 6,
		plotCenterX: '50%',
		plotCenterY: '52%',
		pieInnerRadius: '44%',
		pieOuterRadius: '76%',
		pieLabelShow: true,
		pieLabelPosition: 'outside',
		radarRadius: '65%',
		radarAxisNameFontSize: 12,
		radarAxisNameColor: '#1e293b',
		radarAxisNameGap: 8,
		radarSeriesLabelShow: false,
		radarSeriesLabelPosition: 'top',
		funnelLeft: '10%',
		funnelRight: '10%',
		funnelTop: 20,
		funnelBottom: 20,
		funnelLabelShow: true,
		funnelLabelPosition: 'inside',
		seriesLabelLineLength: 10,
		seriesLabelLineLength2: 12,
		seriesLabelMinAngle: 6,
		echartsClickHandler: {},
		componentActions: [],
		executeComponentActions: vi.fn(),
		mapDrillRegion: null,
		setMapDrillRegion: vi.fn(),
		mapReadyVersion: 1,
		hasMapFn: (name) => hasEChartsMap(name),
		cardData: null,
	};

	if (type === 'map-chart' && typeof mapped.svgMap === 'string' && mapped.svgMap.trim()) {
		const mapName = String(mapped.mapName || mapped.mapScope || 'test-svg');
		registerEChartsMap(mapName, { svg: mapped.svgMap });
	}

	const node = renderECharts(props);
	if (!capturedOption && node && typeof node === 'object' && 'props' in (node as object)) {
		const el = node as { props?: { children?: { props?: { option?: Record<string, unknown> } } } };
		capturedOption = el.props?.children?.props?.option ?? null;
	}
	return { mapped, option: capturedOption };
}

function assertEChartsSSRRenders(option: Record<string, unknown>, width = 600, height = 360) {
	const inst = echarts.init(null, null, { renderer: 'svg', ssr: true, width, height });
	try {
		inst.setOption(option);
		const svg = inst.renderToSVGString();
		expect(svg).toContain('<svg');
		expect(svg.length).toBeGreaterThan(200);
	} finally {
		inst.dispose();
	}
}

describe('modern ECharts 6 charts and enhanced variants', () => {
	it('renders matrix-chart, bullet-chart, range-bar-chart, and chord-chart through ECharts 6 SSR', () => {
		const matrix = renderOptionFor('matrix-chart', {
			header: ['网络分区', '报告(份)', '设备覆盖', '合计'],
			data: [
				['B网', '6', '13/14', '6'],
				['N网', '10', '24/25', '10'],
				['合计', '16', '37/39', '16'],
			],
		});
		expect(matrix.option).toBeTruthy();
		assertEChartsSSRRenders(matrix.option!);

		const bullet = renderOptionFor('bullet-chart', {
			header: ['指标', '实际值', '目标值', '上限', '展示标签'],
			data: [
				['B网设备审计', '13/14', '14'],
				['巡检达成率', '98.4', '98', '100', '98.4%'],
			],
		});
		expect(bullet.option).toBeTruthy();
		assertEChartsSSRRenders(bullet.option!);

		const rangeBar = renderOptionFor('range-bar-chart', {
			axisMode: 'month',
			header: ['里程碑', '开始月', '结束月', '确认月', '分组'],
			data: [
				['ERP · 主数据', '1', '4', '4', 'ERP三期'],
				['PLM · 图文档', '2', '6', '6', 'PLM二期'],
			],
		});
		expect(rangeBar.option).toBeTruthy();
		assertEChartsSSRRenders(rangeBar.option!);

		const chord = renderOptionFor('chord-chart', {
			header: ['源', '目标', '权重'],
			data: [
				['B网', '核心机房', '18'],
				['N网', '核心机房', '32'],
				['A网', '核心机房', '14'],
			],
		});
		expect(chord.option).toBeTruthy();
		assertEChartsSSRRenders(chord.option!);
	});

	it('renders bar percent stack, diverging butterfly, axis breaks, half-donut pie, and gauge variants', () => {
		const pctBar = renderOptionFor('bar-chart', {
			horizontal: true,
			stackMode: 'percent',
			header: ['动作', 'B网', 'N网', 'A网'],
			data: [['巡检', '50', '100', '50']],
		});
		expect((pctBar.option?.xAxis as { max?: number })?.max).toBe(100);
		assertEChartsSSRRenders(pctBar.option!);

		const butterfly = renderOptionFor('bar-chart', {
			horizontal: true,
			diverging: true,
			header: ['类别', '借出', '归还'],
			data: [['笔记本', '72', '66'], ['台式机', '30', '26']],
		});
		const bSeries = butterfly.option?.series as Array<{ data: number[] }>;
		expect(bSeries[0].data[0]).toBe(-72);
		expect(bSeries[1].data[0]).toBe(66);
		assertEChartsSSRRenders(butterfly.option!);

		const brokenBar = renderOptionFor('bar-chart', {
			enableAxisBreak: true,
			header: ['项', '数量'],
			data: [['防火墙拦截', '18240'], ['安全检查', '135'], ['SIEM结案', '36']],
		});
		expect((brokenBar.option?.yAxis as { breaks?: unknown[] })?.breaks?.length).toBe(1);
		assertEChartsSSRRenders(brokenBar.option!);

		const halfPie = renderOptionFor('pie-chart', {
			halfDonut: true,
			header: ['级别', '数量'],
			data: [['低级', '21'], ['中级', '11'], ['高级', '4']],
		});
		expect((halfPie.option?.series as Array<{ startAngle?: number; endAngle?: number }>)[0]).toMatchObject({
			startAngle: 180,
			endAngle: 360,
		});
		assertEChartsSSRRenders(halfPie.option!);

		for (const variant of ['semicircle', 'ring', 'stage', 'grade'] as const) {
			const g = renderOptionFor('gauge-chart', {
				gaugeVariant: variant,
				title: '可用率',
				min: 0,
				max: 100,
				value: 96,
				header: ['网络', '达标率'],
				data: [['B网', '92.9'], ['N网', '96.0'], ['A网', '90.0']],
			});
			expect(g.option).toBeTruthy();
			assertEChartsSSRRenders(g.option!, 320, 260);
		}
	});

	it('validates all 6 generated current/v3 OM dashboard JSON screens end-to-end', () => {
		const v3Dir = path.resolve(process.cwd(), '../../worklog/v2.2.4/s10/req/om/05-applications/current/v3');
		const files = fs.readdirSync(v3Dir).filter((f) => f.endsWith('.json')).sort();
		expect(files).toHaveLength(6);

		const screenNames = new Set<string>();
		const parsedScreens = files.map((file) => {
			const json = JSON.parse(fs.readFileSync(path.join(v3Dir, file), 'utf8')) as {
				name: string;
				width: number;
				height: number;
				components: Array<{
					id: string;
					type: ComponentType;
					x: number;
					y: number;
					width: number;
					height: number;
					config: Record<string, unknown>;
					actions?: Array<{ jumpUrlTemplate?: string }>;
				}>;
			};
			screenNames.add(json.name);
			return { file, json };
		});

		const echartTypes = new Set<ComponentType>([
			'bar-chart', 'line-chart', 'combo-chart', 'pie-chart', 'gauge-chart',
			'matrix-chart', 'bullet-chart', 'range-bar-chart', 'chord-chart',
			'treemap-chart', 'tree-chart', 'map-chart',
		]);

		let renderedCharts = 0;
		for (const { json } of parsedScreens) {
			expect(json.width).toBe(1920);
			expect(json.height).toBe(1080);
			for (const comp of json.components) {
				expect(comp.x).toBeGreaterThanOrEqual(0);
				expect(comp.y).toBeGreaterThanOrEqual(0);
				expect(comp.x + comp.width).toBeLessThanOrEqual(1920);
				expect(comp.y + comp.height).toBeLessThanOrEqual(1080);
				for (const act of comp.actions ?? []) {
					if (act.jumpUrlTemplate?.startsWith('screen-ref:')) {
						const targetName = act.jumpUrlTemplate.slice('screen-ref:'.length);
						expect(screenNames.has(targetName)).toBe(true);
					}
				}
				if (echartTypes.has(comp.type)) {
					const { option } = renderOptionFor(comp.type, comp.config, comp.width, comp.height);
					expect(option, `${json.name} / ${comp.id} (${comp.type})`).toBeTruthy();
					assertEChartsSSRRenders(option!, comp.width, comp.height);
					renderedCharts += 1;
				}
			}
		}
		expect(renderedCharts).toBeGreaterThanOrEqual(24);
	});
});
