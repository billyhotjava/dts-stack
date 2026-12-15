import { Activity, ArrowUpRight, FlaskConical, Wind } from "lucide-react";
import { Link } from "react-router";
import { useMenuRouteAccess } from "@/hooks/useMenuRouteAccess";
import styles from "./WindWorkspace.module.css";

const scenarios = [
	{
		title: "全工况设计",
		icon: Wind,
		description: "整理仿真算例、风况参数与叶片载荷，统一变量名称和计量单位。",
		links: [
			["离线文件接入", "/foundation/data-sources/files"],
			["字段标准", "/data-modeling/standards/fields"],
			["即席查询", "/explore/workbench"],
		],
	},
	{
		title: "全尺寸试验",
		icon: FlaskConical,
		description: "管理叶片、传动链试验数据，核查测点记录和试验批次质量。",
		links: [
			["数据库接入", "/foundation/data-sources/database"],
			["质量规则", "/governance/rules/catalog"],
			["运行与清洗", "/governance/rules/runs"],
		],
	},
	{
		title: "现场运行",
		icon: Activity,
		description: "接入场站与机组数据，跟踪风速、功率和转速等运行指标。",
		links: [
			["API 接入", "/foundation/data-sources/api"],
			["原子指标", "/data-modeling/metrics/atomic"],
			["分析看板", "/bi/dashboards"],
		],
	},
] as const;

export default function WindWorkspace() {
	const canAccess = useMenuRouteAccess();
	return (
		<section className={styles.grid} aria-label="海上风电业务场景">
			{scenarios.map(({ title, description, icon: Icon, links }) => {
				const available = links.filter(([, route]) => canAccess(route));
				if (!available.length) return null;
				return (
					<article className={styles.card} key={title}>
						<h3>
							<Icon size={20} aria-hidden />
							{title}
						</h3>
						<p>{description}</p>
						<div className={styles.links}>
							{available.map(([label, route]) => (
								<Link key={route} to={route}>
									{label}
									<ArrowUpRight size={14} aria-hidden />
								</Link>
							))}
						</div>
					</article>
				);
			})}
		</section>
	);
}
