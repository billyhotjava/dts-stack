import { ArrowRight, Check, ChevronRight, Database, FileText, Radio, SlidersHorizontal } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router";
import type { CenterKey } from "./WindPortal";
import s from "./WindPortal.module.css";
import { windPath } from "./windNavigation";

type Channel = [string, string, string];
type Source = { name: string; format: string; scope: string; channels: Channel[] };
const res: Source = {
	name: "RES 仿真文件",
	format: "RES-01",
	scope: "6,001 行 × 189 列　·　50–650 s　·　步长 0.1 s",
	channels: [
		["Time", "仿真时间", "s"],
		["Wind1VelX", "纵向风速", "m/s"],
		["RootFxb1", "叶根 1 载荷 Fx", "kN"],
		["TwrBsMyt", "塔底弯矩 My", "kN·m"],
		["GenPwr", "发电功率", "kW"],
	],
};
const sources: Record<string, Source[]> = {
	design: [
		res,
		{
			name: "WeMoLab",
			format: "模型接口",
			scope: "整机配置、部件参数与控制参数",
			channels: [
				["RotorDiameter", "风轮直径", "m"],
				["HubHeight", "轮毂高度", "m"],
				["RatedPower", "额定功率", "kW"],
			],
		},
		{
			name: "全工况仿真平台",
			format: "仿真接口",
			scope: "工况编号、风况与气动载荷",
			channels: [
				["CaseID", "工况编号", "—"],
				["WindSpeed", "风速", "m/s"],
				["Thrust", "气动推力", "kN"],
			],
		},
	],
	test: [
		{
			name: "叶片试验平台",
			format: "测点采集",
			scope: "静载、疲劳与结构响应",
			channels: [
				["Load", "载荷谱", "kN"],
				["Strain", "结构应变", "με"],
				["Deflection", "位移响应", "mm"],
			],
		},
		{
			name: "传动链试验平台",
			format: "测点采集",
			scope: "轴系与传动特性",
			channels: [
				["Torque", "扭矩", "kN·m"],
				["Speed", "转速", "rpm"],
				["Vib", "振动", "m/s²"],
			],
		},
		{
			name: "虚拟测试系统",
			format: "试验接口",
			scope: "载荷与模拟响应",
			channels: [
				["LoadStep", "载荷水平", "%"],
				["Stress", "应力", "MPa"],
			],
		},
	],
	operation: [
		{
			name: "机组 SCADA",
			format: "机组点表",
			scope: "功率及电气测点",
			channels: [
				["P", "有功功率", "kW"],
				["U", "电压", "V"],
				["I", "电流", "A"],
				["F", "频率", "Hz"],
			],
		},
		{
			name: "风电场 SCADA",
			format: "场站点表",
			scope: "功率调节、频率响应与并网特性",
			channels: [
				["AGC", "有功调节", "MW"],
				["AVC", "无功调节", "Mvar"],
				["GridFreq", "并网频率", "Hz"],
			],
		},
	],
};
const domains = {
	design: {
		object: "仿真算例",
		groups: ["正常发电", "极端风况", "停机过程"],
		labels: ["DLC 1.1", "DLC 1.3", "DLC 4.1"],
		steps: ["校验时间步长", "标记缺失与全零通道", "统一载荷单位", "特征归一化"],
		targets: ["整机总体设计", "叶片气动载荷", "传动链动力学", "机电耦合特性", "控制参数"],
		features: ["风速与风轮转速", "风速与桨距角", "轴系转速与扭矩", "发电机转速与加速度", "风速与控制指令"],
		outputs: ["发电功率", "叶根弯矩", "主轴载荷", "电磁转矩", "桨距角"],
		node: "DESIGN–01",
	},
	test: {
		object: "试验批次",
		groups: ["叶片静载", "叶片疲劳", "传动链加载"],
		labels: ["BLADE-S", "BLADE-F", "DRIVE"],
		steps: ["清洗异常测点", "同步测点时钟", "按测点位置对齐", "重采样与分段"],
		targets: ["传动链伴随仿真"],
		features: ["载荷谱、转速与振动"],
		outputs: ["扭矩响应"],
		node: "TEST–01",
	},
	operation: {
		object: "风场机组",
		groups: ["并网发电", "限功率运行", "待机"],
		labels: ["A 场 · WT", "B 场 · WT", "C 场 · WT"],
		steps: [],
		targets: ["运行控制代理模型", "机组状态识别"],
		features: ["风速、转速与有功指令", "功率、电压与频率"],
		outputs: ["有功功率", "运行状态"],
		node: "OPERATION–01",
	},
	models: {
		object: "模型版本",
		groups: ["设计", "试验", "运行"],
		labels: ["DES", "TST", "OPS"],
		steps: [],
		targets: ["叶片气动载荷", "传动链伴随仿真", "运行控制代理模型"],
		features: ["风况与载荷", "扭矩与转速", "机组与场站测点"],
		outputs: ["叶根弯矩", "扭矩响应", "运行功率"],
		node: "按专业选择节点",
	},
};
type Props = { domain: CenterKey; view: string };
function Intake({ domain }: Props) {
	const [index, setIndex] = useState(0);
	const options = sources[domain];
	const active = options[index];
	return (
		<div className={s.split}>
			<div className={s.choices}>
				<h3>数据来源</h3>
				{options.map((source, i) => (
					<button type="button" key={source.name} onClick={() => setIndex(i)} aria-pressed={i === index}>
						{source === res ? <FileText /> : i === 0 ? <Radio /> : <Database />}
						<span>
							<b>{source.name}</b>
							<small>{source.format}</small>
						</span>
						<ChevronRight size={16} />
					</button>
				))}
			</div>
			<div className={s.detail}>
				<h3>{active.name} · 字段预览</h3>
				<p>{active.scope}</p>
				<table>
					<thead>
						<tr>
							<th>变量</th>
							<th>业务含义</th>
							<th>单位</th>
						</tr>
					</thead>
					<tbody>
						{active.channels.map(([code, name, unit]) => (
							<tr key={code}>
								<td>{code}</td>
								<td>{name}</td>
								<td>{unit}</td>
							</tr>
						))}
					</tbody>
				</table>
				<Link className={s.jump} to={windPath(domain, "samples")}>
					查看样本划分 <ArrowRight size={15} />
				</Link>
			</div>
		</div>
	);
}

function Records({ domain, view }: Props) {
	const d = domains[domain];
	const [group, setGroup] = useState(0);
	const [term, setTerm] = useState("");
	const [selected, setSelected] = useState(0);
	const samples = view === "samples";
	const rows = Array.from({ length: 6 }, (_, idx) => ({
		id: `${d.labels[idx % 3]}-0${idx + 1}`,
		condition: d.groups[idx % 3],
		idx,
	})).filter(
		(row) =>
			(!group || group - 1 === row.idx % 3) &&
			(row.id + row.condition).toLowerCase().includes(term.trim().toLowerCase()),
	);
	const current = rows.find((r) => r.idx === selected) ?? rows[0];
	const detail = current && [
		["来源", current.id],
		[domain === "operation" ? "机组状态" : "类别", current.condition],
		...(domain === "design"
			? [
					["文件格式", "RES-01"],
					["原始列数", "189"],
					["时间范围", "50–650 s"],
				]
			: domain === "test"
				? [
						["载荷等级", `${String(40 + current.idx * 10)}%`],
						["试验类型", current.idx % 3 === 2 ? "传动链" : "叶片"],
					]
				: [
						["测点来源", "SCADA"],
						["时间窗口", "10 min"],
					]),
	];
	return (
		<div className={s.records}>
			<div className={s.tableArea}>
				<div className={s.tools}>
					<input
						aria-label="搜索记录"
						placeholder={`搜索${d.object}或类别`}
						value={term}
						onChange={(e) => setTerm(e.target.value)}
					/>
					<select aria-label="筛选类别" value={group} onChange={(e) => setGroup(Number(e.target.value))}>
						<option value={0}>全部类别</option>
						{d.groups.map((g, i) => (
							<option key={g} value={i + 1}>
								{g}
							</option>
						))}
					</select>
					<span>{rows.length} 条</span>
				</div>
				<table>
					<thead>
						<tr>
							<th>{d.object}</th>
							<th>{domain === "operation" ? "状态" : "类别"}</th>
							<th>{samples ? "样本划分" : domain === "operation" ? "机型" : "版本"}</th>
						</tr>
					</thead>
					<tbody>
						{rows.map((r) => (
							<tr key={r.id} data-current={r === current}>
								<td>
									<button type="button" aria-pressed={r === current} onClick={() => setSelected(r.idx)}>
										{r.id}
									</button>
								</td>
								<td>{r.condition}</td>
								<td>
									{samples
										? ["训练集", "验证集", "测试集"][Math.floor(r.idx / 2)]
										: domain === "operation"
											? "海上 10 MW"
											: `V${(r.idx % 2) + 1}`}
								</td>
							</tr>
						))}
					</tbody>
				</table>
				{!rows.length && <p>没有匹配的记录，请更换筛选条件。</p>}
			</div>
			{current && (
				<aside className={s.aside}>
					<h3>{samples ? "样本来源" : `${d.object}详情`}</h3>
					{detail.map(([k, v]) => (
						<div key={k}>
							<span>{k}</span>
							<b>{v}</b>
						</div>
					))}
					<Link className={s.jump} to={windPath(domain, samples ? "analysis" : "samples")}>
						{samples ? "查看分析" : "查看样本库"}
						<ArrowRight size={15} />
					</Link>
				</aside>
			)}
		</div>
	);
}

function Plots({ view, domain }: Props) {
	const compare = view === "compare";
	const options = compare
		? domain === "test"
			? ["实测与传动链代理模型", "预测误差"]
			: ["设计与试验代理模型", "模型偏差"]
		: domain === "design"
			? ["参数关联", "敏感性排序"]
			: domain === "test"
				? ["振动特征", "疲劳响应"]
				: ["运行工况聚类", "机组状态分布"];
	const [mode, setMode] = useState(0);
	const labels = compare
		? ["低载荷", "中载荷", "额定载荷"]
		: domain === "design"
			? ["纵向风速", "风轮转速", "桨距角", "发电机扭矩"]
			: domain === "test"
				? ["主轴", "齿轮箱", "发电机"]
				: domains.operation.groups;
	const bars = mode ? [54, 29, 17, 12] : [89, 76, 51, 36];
	const legend = domain === "test" ? ["实测扭矩", "预测扭矩"] : ["设计代理模型", "试验代理模型"];
	return (
		<div className={s.plot}>
			<div className={s.switches}>
				{options.map((label, i) => (
					<button key={label} type="button" aria-pressed={mode === i} onClick={() => setMode(i)}>
						{label}
					</button>
				))}
			</div>
			{compare && !mode ? (
				<>
					<p>
						归一化响应随时间变化　·　<span style={{ color: "#0985b3" }}>━ {legend[0]}</span>　
						<span style={{ color: "#13987f" }}>━ {legend[1]}</span>
					</p>
					<svg role="img" aria-label={options[0]} viewBox="0 0 720 155" className={s.plotArea}>
						{[12, 53, 94, 135].map((y) => (
							<path key={y} d={`M25 ${y}H710`} stroke="currentColor" opacity=".15" />
						))}
						{[0, 1].map((i) => (
							<polyline
								key={i}
								points={Array.from({ length: 100 }, (_, j) =>
									[25 + j * 6.9, 75 + 28 * Math.sin(j / 7) + 19 * Math.cos(j / 3) + i * 9 * Math.sin(j / 2)].join(","),
								).join(" ")}
								fill="none"
								stroke={i ? "#13987f" : "#0985b3"}
								strokeWidth="2"
							/>
						))}
					</svg>
				</>
			) : (
				<>
					<p>
						{compare
							? "不同载荷水平的绝对偏差"
							: domain === "design"
								? "目标变量为发电功率，展示参数相对强度"
								: domain === "test"
									? "按测点对比归一化特征值"
									: "按机组状态查看样本数量"}
					</p>
					{labels.map((label, i) => (
						<div className={s.bar} key={label}>
							<span>{label}</span>
							<div>
								<i style={{ width: `${bars[i]}%` }} />
							</div>
							<b>{domain === "operation" ? bars[i] : bars[i] / 100}</b>
						</div>
					))}
				</>
			)}
		</div>
	);
}

function Scenario({ domain, view }: Props) {
	const d = domains[domain];
	const [index, setIndex] = useState(0);
	const specs: Record<string, [string, string[], string]> = {
		exchange: ["成果类型", ["参数敏感性报告", "WeMoLab 模型文件", "专业软件数据接口"], "成果预览"],
		prepare: ["处理步骤", d.steps, "处理配置"],
		algorithms: ["算法类型", ["高斯过程回归", "随机森林", "多层感知机"], "算法信息"],
		workspace: ["开发环境", ["JupyterLab", "Notebook"], "环境配置"],
		deploy: ["部署对象", domain === "operation" ? ["轻量化大模型", "现场运行代理模型"] : d.targets, "服务配置"],
		models: ["模型类型", d.targets, "版本信息"],
		training: ["训练方向", d.targets, "训练配置"],
	};
	const [label, items, heading] = specs[view];
	const fields: Record<string, string[][]> = {
		exchange: [
			["输入", "设计参数与模型版本"],
			["输出", ["敏感性排序与图表", "WeMoLab 文件包", "设计参数映射"][index]],
			["交付检查", ["参数版本一致", "目标软件加载", "接口格式校验"][index]],
		],
		prepare: [
			["输入", domain === "design" ? "RES 仿真序列" : "多测点时间序列"],
			[
				"处理规则",
				(domain === "design"
					? ["相邻时刻间隔 0.1 s", "统计零值与空值数量", "力采用 kN，力矩采用 kN·m", "按通道缩放至 0–1"]
					: ["标记异常与缺测", "按统一时间戳对齐", "关联试验件与测点坐标", "按统一频率切分窗口"])[index],
			],
			["输出", "处理记录与样本版本"],
		],
		algorithms: [
			["任务", "连续值预测"],
			["可调参数", ["核函数、噪声水平", "树数量、最大深度", "隐藏层宽度、学习率"][index]],
		],
		workspace: [
			["开发工具", items[index]],
			["运行语言", "Python"],
			["计算资源", "按专业选择训练节点"],
		],
		deploy: [
			["模型版本", "V1"],
			["推理方式", index === 0 ? "在线服务" : "批量推理"],
			["部署检查", "模型加载、推理验证"],
		],
	};
	return (
		<div className={s.split}>
			<div className={s.choices}>
				<h3>{label}</h3>
				{items.map((item, i) => (
					<button type="button" key={item} aria-pressed={i === index} onClick={() => setIndex(i)}>
						<SlidersHorizontal size={16} />
						<span>{item}</span>
						{i === index && <Check size={16} />}
					</button>
				))}
			</div>
			<div className={s.detail}>
				<h3>{heading}</h3>
				<p>{items[index]}</p>
				<dl>
					{(
						fields[view] ?? [
							["输入特征", d.features[index]],
							["预测目标", d.outputs[index]],
							["计算节点", d.node],
							["评估指标", d.outputs[index] === "运行状态" ? "准确率、召回率" : "RMSE、MAE、R²"],
						]
					).map(([k, v]) => (
						<div key={k}>
							<dt>{k}</dt>
							<dd>{v}</dd>
						</div>
					))}
				</dl>
				{view === "prepare" && (
					<Link className={s.jump} to={windPath(domain, "training")}>
						查看训练方向 <ArrowRight size={15} />
					</Link>
				)}
			</div>
		</div>
	);
}
export function WindPreview(props: Props) {
	switch (props.view) {
		case "intake":
			return <Intake {...props} />;
		case "samples":
		case "cases":
			return <Records {...props} />;
		case "analysis":
		case "compare":
			return <Plots {...props} />;
		default:
			return <Scenario {...props} />;
	}
}
