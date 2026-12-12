import { useCallback, useState } from "react";
import { useDrag } from "react-dnd";
import { generateId, useScreen } from "../ScreenContext";
import type { ComponentItem } from "../types";

type MaterialGroup = {
	name: string;
	size: readonly [number, number];
	assets: ReadonlyArray<readonly [file: string, name: string]>;
};

const groups: MaterialGroup[] = [
	{
		name: "箭头",
		size: [160, 94],
		assets: [
			["arrow-right", "向右箭头"],
			["arrow-left", "向左箭头"],
			["arrow-up", "向上箭头"],
			["arrow-down", "向下箭头"],
			["arrow-both", "双向箭头"],
			["arrow-diagonal", "斜向箭头"],
			["arrow-turn", "转向箭头"],
			["arrow-chevron", "流程箭头"],
			["arrow-loop", "循环箭头"],
			["arrow-dashed", "虚线箭头"],
		],
	},
	{
		name: "形状",
		size: [104, 104],
		assets: [
			["shape-ring", "圆环"],
			["shape-diamond", "菱形"],
			["shape-hexagon", "六边形"],
			["shape-marker", "定位标记"],
			["shape-target", "定位靶心"],
		],
	},
	{
		name: "装饰",
		size: [240, 95],
		assets: [
			["decor-divider", "渐变分隔线"],
			["decor-frame", "科技边框"],
			["decor-heading", "标题底板"],
			["decor-pulse", "监测脉冲线"],
		],
	},
	{
		name: "图表",
		size: [112, 112],
		assets: [
			["chart-bar", "柱状图标"],
			["chart-line", "趋势图标"],
			["chart-donut", "环形图标"],
			["chart-kpi", "指标卡图标"],
		],
	},
	{
		name: "建筑",
		size: [112, 112],
		assets: [
			["building-office", "办公楼"],
			["building-factory", "工厂"],
			["building-warehouse", "仓库"],
			["building-bridge", "桥梁"],
		],
	},
	{
		name: "设备",
		size: [112, 112],
		assets: [
			["device-monitor", "显示器"],
			["device-server", "服务器"],
			["device-database", "数据库"],
			["device-network", "网络节点"],
		],
	},
	{
		name: "文件",
		size: [112, 112],
		assets: [
			["file-document", "文档"],
			["file-folder", "文件夹"],
			["file-report", "数据报告"],
			["file-checklist", "检查清单"],
		],
	},
	{
		name: "背景",
		size: [1920, 1080],
		assets: [
			["background-grid", "深蓝网格"],
			["background-beam", "青色流光"],
			["background-contour", "远山等高线"],
		],
	},
];

function MaterialCard({ file, name, group }: { file: string; name: string; group: MaterialGroup }) {
	const { state, editorReadonly, addComponent, updateConfig } = useScreen();
	const base = new URL(import.meta.env.BASE_URL, document.baseURI);
	const src = new URL(`assets/dts-screen-materials/${file}.png`, base).pathname;
	const background = group.name === "背景";
	const { width: canvasWidth, height: canvasHeight, components } = state.config;
	const [presetWidth, presetHeight] = group.size;
	const scale = Math.min(1, canvasWidth / presetWidth, canvasHeight / presetHeight);
	const width = Math.max(1, Math.round(presetWidth * scale));
	const height = Math.max(1, Math.round(presetHeight * scale));
	const [, drag] = useDrag(
		() => ({
			type: "COMPONENT",
			canDrag: !editorReadonly && !background,
			item: {
				type: "image",
				name,
				icon: "",
				defaultWidth: width,
				defaultHeight: height,
				defaultConfig: { src, fit: "contain" },
			} satisfies ComponentItem,
		}),
		[background, editorReadonly, height, name, src, width],
	);
	const attach = useCallback(
		(node: HTMLButtonElement | null) => {
			drag(node);
		},
		[drag],
	);

	function apply() {
		if (background) {
			updateConfig({ backgroundImage: src });
			return;
		}
		addComponent({
			id: generateId(),
			type: "image",
			name,
			width,
			height,
			x: Math.round((canvasWidth - width) / 2),
			y: Math.round((canvasHeight - height) / 2),
			zIndex: Math.max(0, ...components.map((component) => component.zIndex)) + 1,
			visible: true,
			locked: false,
			config: { src, fit: "contain" },
		});
	}

	return (
		<button
			ref={background ? undefined : attach}
			type="button"
			className="screen-material-card"
			aria-label={`${background ? "设为背景" : "添加"} ${name}`}
			disabled={editorReadonly}
			title={background ? `将${name}设为画布背景` : `${name} · 点击添加或拖到画布`}
			onClick={apply}
		>
			<img className="component-library-sample" src={src} alt="" loading="lazy" draggable={false} />
			<span className="component-library-card__label">{name}</span>
		</button>
	);
}

export function BuiltinMaterials({ query }: { query: string }) {
	const [category, setCategory] = useState(groups[0].name);
	const keyword = query.trim().toLowerCase();
	const visibleGroups = keyword
		? groups
				.map((group) => ({
					...group,
					assets: group.assets.filter(([file, name]) =>
						`${group.name} ${name} ${file}`.toLowerCase().includes(keyword),
					),
				}))
				.filter((group) => group.assets.length > 0)
		: groups.filter((group) => group.name === category);

	return (
		<>
			{!keyword && (
				<nav aria-label="素材分类" className="screen-material-tabs">
					{groups.map((group) => (
						<button
							key={group.name}
							type="button"
							className="component-library-scope-btn"
							aria-pressed={category === group.name}
							onClick={() => setCategory(group.name)}
						>
							{group.name}
						</button>
					))}
				</nav>
			)}
			{visibleGroups.length === 0 && <small>没有匹配的内置素材</small>}
			{visibleGroups.map((group) => (
				<section className="component-library-group" key={group.name}>
					{keyword && <h4 className="component-library-group-title">{group.name}</h4>}
					<div className="component-library-preview-grid">
						{group.assets.map(([file, name]) => (
							<MaterialCard key={file} file={file} name={name} group={group} />
						))}
					</div>
				</section>
			))}
		</>
	);
}
