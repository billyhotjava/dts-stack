import { Activity, ArrowRight, ArrowUpRight, Blocks, FlaskConical, Layers, Server, Wind } from "lucide-react";
import { useState } from "react";
import { Link, Navigate } from "react-router";
import { canBrowseResScreen, RES_SCREEN_PATH } from "@/analytics/pages/screens/res/resScreenAccess";
import WindFarm from "@/assets/images/background/offshore-wind.svg";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import { useUserRoles } from "@/store/userStore";
import styles from "./WindPortal.module.css";
import { WindPreview } from "./WindPreview";
import { type WindCenter, windPath } from "./windNavigation";

const themes = {
	design: {
		icon: Wind,
		code: "DESIGN",
		load: [42, 56, 3],
		text: "从仿真算例出发，分析风况、载荷与机组响应。",
		links: ["intake", "cases", "analysis"],
		node: "全工况设计训练节点",
		task: "叶片气动载荷预测",
		model: "设计代理模型",
	},
	test: {
		icon: FlaskConical,
		code: "TEST",
		load: [27, 34, 2],
		text: "按试验类型与载荷水平划分样本，核对实测与仿真结果。",
		links: ["intake", "samples", "compare"],
		node: "全尺寸试验训练节点",
		task: "传动链伴随仿真",
		model: "伴随仿真模型",
	},
	operation: {
		icon: Activity,
		code: "OPERATION",
		load: [64, 72, 6],
		text: "汇集场站 SCADA 数据，识别机组状态与运行工况。",
		links: ["intake", "analysis", "deploy"],
		node: "运行数据训练节点",
		task: "风电机组状态识别",
		model: "运行控制代理模型",
	},
	models: {
		icon: Blocks,
		code: "MODELS",
		load: [],
		text: "从交互式开发到模型评估与部署，管理算法和训练任务。",
		links: ["workspace", "training", "models"],
		node: "共享计算资源",
		task: "模型评估",
		model: "模型版本",
	},
};
export type CenterKey = keyof typeof themes;
export type Center = WindCenter & { key: CenterKey };
const shortcutLabels: Record<string, string> = {
	"design/analysis": "敏感性分析",
	"test/compare": "对比验证",
	"operation/analysis": "状态识别",
	"operation/deploy": "模型部署",
};
const centerPath = (item: Center) => windPath(item.key, Object.keys(item.views)[0]);

export function WindHome({ centers }: { centers: Center[] }) {
	const [tasks, setTasks] = useState(false);
	const domains = centers.filter((c) => c.key !== "models");
	const models = centers.find((c) => c.key === "models");
	return (
		<div className={styles.portal}>
			<section
				className={styles.hero}
				style={{ backgroundImage: `linear-gradient(90deg,#072d4a 0%,#0c4261 53%,transparent 81%),url("${WindFarm}")` }}
			>
				<span className={styles.eyebrow}>OFFSHORE WIND　/　海上风电</span>
				<h2>海上风电智能化数据与模型训练平台</h2>
				<div className={styles.heroActions}>
					{models && (
						<Link className="no-underline" to={centerPath(models)}>
							<Blocks size={16} />
							模型开发与训练 <ArrowRight size={16} />
						</Link>
					)}
					{domains.some((c) => c.key === "design") && (
						<Link className="no-underline" to={windPath("design", "intake")}>
							设计数据接入 <ArrowUpRight size={16} />
						</Link>
					)}
				</div>
			</section>
			<section aria-label="专业中心" className={styles.cards}>
				{domains.map((c) => {
					const { icon: Icon, code, text, links } = themes[c.key];
					return (
						<article key={c.key} data-domain={c.key} className={styles.card}>
							<Link to={centerPath(c)} className={styles.cardTitle}>
								<i>
									<Icon size={23} />
								</i>
								<span>
									<small>{code}</small>
									{c.title}
								</span>
								<ArrowRight size={19} />
							</Link>
							<p>{text}</p>
							<nav>
								{links.map((view) => (
									<Link to={windPath(c.key, view)} aria-label={c.views[view]} key={view}>
										{shortcutLabels[`${c.key}/${view}`] ?? c.views[view]}
									</Link>
								))}
							</nav>
						</article>
					);
				})}
			</section>
			<section className={styles.panel}>
				<header>
					<div className={styles.switches}>
						<button type="button" aria-pressed={!tasks} onClick={() => setTasks(false)}>
							算力资源
						</button>
						<button type="button" aria-pressed={tasks} onClick={() => setTasks(true)}>
							近期训练任务
						</button>
					</div>
					<span className={styles.mark}>示例数据 · 非实时监控</span>
				</header>
				{tasks ? (
					<div className={styles.rows}>
						{domains.map((c) => {
							const t = themes[c.key];
							return (
								<div key={c.key} className={styles.task}>
									<b>{t.task}</b>
									<span>{t.model}</span>
									<span>{t.node}</span>
									<Link to={windPath(c.key, "training")}>查看训练配置 →</Link>
								</div>
							);
						})}
					</div>
				) : (
					<div className={styles.nodes}>
						{domains.map((c) => {
							const t = themes[c.key];
							return (
								<div key={c.key} data-domain={c.key}>
									<small>
										<Server size={14} /> {t.code}–01
									</small>
									<b>{t.node}</b>
									<span>DCU 使用 {t.load[2]} / 8 卡</span>
									<div className={styles.load}>
										{["CPU", "内存"].map((name, i) => (
											<div key={name}>
												<span>
													{name} {t.load[i]}%
												</span>
												<div>
													<i style={{ width: `${t.load[i]}%` }} />
												</div>
											</div>
										))}
									</div>
								</div>
							);
						})}
					</div>
				)}
			</section>
		</div>
	);
}

const shortcuts: Record<string, [string, string][]> = {
	"design/intake": [
		["接入 RES 文件", "/foundation/data-sources/access/new?kind=file&format=res"],
		["离线文件接入", "/foundation/data-sources/files"],
		["模型工作台", "/data-modeling/dimensions/workbench"],
	],
	"design/cases": [
		["接入任务", "/foundation/data-sources/files"],
		["模型工作台", "/data-modeling/dimensions/workbench"],
	],
	"design/analysis": [["风电设计仿真分析", RES_SCREEN_PATH]],
	"test/intake": [
		["数据库接入", "/foundation/data-sources/database"],
		["离线文件接入", "/foundation/data-sources/files"],
	],
	"operation/intake": [
		["API 接入", "/foundation/data-sources/api"],
		["数据库接入", "/foundation/data-sources/database"],
	],
	"models/workspace": [
		["进入 Jupyter 工作台", "/explore/etl/scripts?tab=notebook-workspace"],
		["脚本开发", "/explore/etl/scripts"],
	],
	samples: [["数据资产目录", "/catalog/search"]],
	prepare: [
		["质量规则", "/governance/rules/catalog"],
		["运行与清洗", "/governance/rules/runs"],
	],
	training: [["交互式开发", "/explore/etl/scripts?tab=notebook-workspace"]],
	exchange: [["数据 API 管理", "/services/apis"]],
};

export function WindCenterPage({ center, view }: { center: Center; view: string | null }) {
	const canAccess = useMenuRouteAccess();
	const roles = useUserRoles();
	const items = Object.entries(center.views);
	const { icon: Icon, code, text } = themes[center.key];
	if (!view || !items.some(([id]) => id === view)) return <Navigate to={centerPath(center)} replace />;
	const actions = (shortcuts[`${center.key}/${view}`] ?? shortcuts[view] ?? []).filter(
		([, path]) =>
			(path !== RES_SCREEN_PATH || canBrowseResScreen(roles)) &&
			canAccess(path) &&
			(!path.includes("format=res") || canAccess("/foundation/data-sources/files")),
	);
	return (
		<main className={styles.portal} data-domain={center.key}>
			<section className={styles.intro}>
				<div className={styles.introTitle}>
					<i>
						<Icon size={24} />
					</i>
					<div>
						<small>{code}</small>
						<h2>{center.title}</h2>
					</div>
					<Link to="/workbench">
						返回风电总览 <ArrowUpRight size={15} />
					</Link>
				</div>
				<p>{text}</p>
				<nav aria-label={center.title}>
					{items.map(([id, label]) => (
						<Link
							className="no-underline"
							key={id}
							aria-current={id === view ? "page" : undefined}
							to={windPath(center.key, id)}
						>
							{label}
						</Link>
					))}
				</nav>
			</section>
			<div className={styles.heading}>
				<h2>{center.views[view]}</h2>
				{actions.length > 0 && (
					<div className={styles.actions}>
						{actions.map(([label, path]) => (
							<Link className="no-underline" to={path} key={path}>
								{label}
								<ArrowUpRight size={15} />
							</Link>
						))}
					</div>
				)}
			</div>
			<section className={styles.panel}>
				<header>
					<strong>
						<Layers size={17} /> 界面预览
					</strong>
					<span className={styles.mark}>示例数据 · 不提交业务任务</span>
				</header>
				<WindPreview key={center.key + view} domain={center.key} view={view} />
			</section>
		</main>
	);
}
