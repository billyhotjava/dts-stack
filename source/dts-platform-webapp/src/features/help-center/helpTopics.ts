export type HelpBlocker = {
	problem: string;
	action: string;
};

export type HelpQuickLink = {
	label: string;
	to: string;
};

export type HelpTopic = {
	id: string;
	title: string;
	section: string;
	summary: string;
	keywords: string[];
	routePrefixes: string[];
	quickLinks?: HelpQuickLink[];
	prerequisites: string[];
	steps: string[];
	blockers: HelpBlocker[];
	relatedTopicIds: string[];
};

export const HELP_TOPICS: HelpTopic[] = [
	{
		id: "overview",
		title: "DTS 产品总览",
		section: "开始使用",
		summary: "了解 DTS 从多源数据接入、数仓规划与建模、标准与质量治理到安全管控、BI 分析和运维审计的完整路径。",
		keywords: ["DTS", "产品", "新手", "入门", "角色", "流程", "帮助"],
		routePrefixes: [],
		quickLinks: [
			{ label: "进入工作台", to: "/workbench" },
			{ label: "数仓规划", to: "/data-architecture" },
			{ label: "数据接入", to: "/foundation/data-sources" },
			{ label: "资产门户", to: "/catalog/assets" },
			{ label: "BI 大屏", to: "/bi/screens" },
		],
		prerequisites: ["已获得 DTS 账号", "账号已分配与岗位相符的菜单和数据权限"],
		steps: [
			"从工作台查看个人待办、运行异常、审批事项与最近使用的业务入口。",
			"通过多源接入（数据库/信创库、REST API、Kafka、离线文件或数据填报）将数据稳定引入平台。",
			"在数仓规划中维护多层级主题域与数据集市，并在数据建模工作区完成模型设计、编排加工与上线。",
			"在数据标准、元数据/非结构化资产库、质量清洗与数据安全模块建立统一治理与权限防线。",
			"通过指标体系、探索分析、报告工厂、多页大屏与开放 API 向业务交付数据成果，并在运维审计页持续闭环监控。",
		],
		blockers: [
			{ problem: "页面或操作入口不可见", action: "联系管理员核对现有角色的菜单与数据权限，确认目标功能已授权。" },
			{ problem: "不确定从哪里开始", action: "先进入工作台查看待办和首要阻塞，或按顶部搜索框直达对应模块与帮助主题。" },
		],
		relatedTopicIds: ["workbench", "data-integration", "construction-planning", "data-modeling"],
	},
	{
		id: "workbench",
		title: "工作台与待办",
		section: "工作台",
		summary: "查看个人待办、审批流转、运行异常和跨模块任务，并从统一入口继续处理。",
		keywords: ["工作台", "待办", "审批", "任务", "异常", "建设计划", "单点登录", "外部待办"],
		routePrefixes: ["/workbench"],
		quickLinks: [
			{ label: "工作台总览", to: "/workbench" },
			{ label: "待办中心", to: "/workbench/todo" },
		],
		prerequisites: ["账号已登录", "至少拥有一个业务模块的查看权限"],
		steps: [
			"在工作台查看数据管理、消费服务视图切换及个人待办、告警与最近访问入口。",
			"进入待办中心处理数据填报审核、标准附件替换审批、资产发布/销毁审批及数据集访问授权申请。",
			"点击任务条目直达对应业务页面完成处置，完成后返回工作台确认状态已刷新。",
		],
		blockers: [
			{ problem: "待办没有更新", action: "刷新页面并确认对应审批或填报操作已成功提交。" },
			{ problem: "点击后没有操作权限", action: "保留当前任务编号与页面路径，联系管理员核对岗位角色与数据范围。" },
		],
		relatedTopicIds: ["overview", "data-filling", "assets", "operations"],
	},
	{
		id: "data-integration",
		title: "多源数据接入与集成",
		section: "数据接入",
		summary: "统一配置 JDBC/信创数据库、REST API、Kafka 流式及 5 类离线文件接入任务，支持增量断点与策略校验。",
		keywords: [
			"数据源",
			"连接器",
			"采集",
			"同步",
			"ETL",
			"转换",
			"任务",
			"JDBC",
			"信创库",
			"达梦",
			"人大金仓",
			"高斯",
			"REST API",
			"快照",
			"Upsert",
			"Kafka",
			"SSL",
			"离线文件",
			"Excel",
			"CSV",
			"JSONB",
			"XML",
			"Log",
		],
		routePrefixes: [
			"/foundation/data-sources",
			"/foundation/connections",
			"/foundation/connectors",
			"/explore/etl",
		],
		quickLinks: [
			{ label: "数据接入工作台", to: "/foundation/data-sources" },
			{ label: "新建接入向导", to: "/foundation/data-sources/access/new" },
			{ label: "连接配置", to: "/foundation/connections" },
			{ label: "ELT 控制台", to: "/explore/etl" },
		],
		prerequisites: [
			"准备目标数据库、REST API、Kafka 或离线文件连接与认证信息",
			"网络策略、驱动与账号已允许 DTS 访问源端并写入目标 ODS 表",
		],
		steps: [
			"在连接配置或接入向导选择来源类型：支持 PostgreSQL、达梦、人大金仓、高斯/openGauss、MySQL、Oracle、SQL Server、ClickHouse 等 JDBC 源并自动识别方言与驱动。",
			"JDBC 增量同步支持水位线增量与主键（PK）有界回看 + Upsert 防同水位低主键漏采；无主键表支持分页排空（PG）或全量与删行跟踪策略。",
			"配置 REST API 接入时，可选择分页全量快照或按业务主键 Upsert 入湖，填写鉴权凭据、分页参数与字段映射后先预览采样。",
			"配置 Kafka 流式接入时，填写 Broker、Topic、消费组、JSON Path 字段映射及可选 TLS/SSL 证书鉴权，启停实时采集并监控消费位点。",
			"离线文件接入支持 Excel（.xlsx/.xls）、CSV/TSV、JSON/NDJSON（含 JSONB 半结构化入湖）、XML 与文本/Log 日志 5 类格式直采解析。",
			"执行连接测试和首次采集，核对同步策略矩阵、记录数、技术批次列与运行日志。",
		],
		blockers: [
			{ problem: "JDBC 连接或信创库驱动识别失败", action: "核对地址、端口、白名单网络及驱动管理中是否已上传对应数据库驱动包。" },
			{ problem: "Kafka 启用 SSL 后无法消费", action: "确认安全协议（SSL/SASL_SSL）、信任库/密钥库凭据与 Topic 读权限配置完整。" },
			{ problem: "任务运行成功但无新增或存在重复", action: "核对增量水位列、业务主键 Upsert 配置、分页游标及源端是否有新变更。" },
		],
		relatedTopicIds: ["data-filling", "visual-pipeline-sandbox", "data-modeling", "operations"],
	},
	{
		id: "data-filling",
		title: "轻量数据填报与汇总",
		section: "数据接入",
		summary: "通过可视化表单设计、部门任务派发、Excel/CSV 导入校验与审核汇总，将线下台账规范化入湖。",
		keywords: ["数据填报", "表单设计", "任务派发", "Excel", "CSV", "导入校验", "审核", "汇总", "ODS"],
		routePrefixes: ["/foundation/data-sources/filling"],
		quickLinks: [
			{ label: "进入数据填报", to: "/foundation/data-sources/filling" },
			{ label: "查看待办审核", to: "/workbench/todo" },
		],
		prerequisites: [
			"已明确线下台账字段结构、数据类型、必填规则及填报责任部门",
			"账号具备填报模板管理、任务派发或部门填报提交权限",
		],
		steps: [
			"在表单设计中选择新建表单，选择平台数据库或有权限的 PostgreSQL 数据源，再选择目标 Schema。",
			"选择新建 ODS 表时，输入表名并设计字段。保存后点击发布创建物理表，以后可用同步表结构补充新增字段。",
			"选择写入已有 ODS 表时，搜索表名，核对自动生成的字段和目标列。发布只校验映射，审核通过后追加数据，保留表结构和历史记录。",
			"用已发布表单下发任务，指定周期、截止时间和填报部门或人员。已发任务沿用下发时的目标表及字段映射。",
			"填报人可在线录入或导入 Excel/CSV。未配置审核节点时提交后自动通过，已配置节点时由审核人员处理。草稿和驳回记录不写入 ODS。",
		],
		blockers: [
			{ problem: "Excel/CSV 导入被拦截", action: "查看逐行错误提示，修正缺失必填列、非法日期或布尔/枚举值后重新导入；原已保存草稿不会被覆盖。" },
			{ problem: "看不到其他部门的填报数据", action: "填报任务默认按责任部门隔离，仅模板管理员或跨部门授权审核人可查看全量汇总。" },
		],
		relatedTopicIds: ["data-integration", "workbench", "construction-planning"],
	},
	{
		id: "data-modeling",
		title: "数据建模",
		section: "数据建设",
		summary: "在独立的数据建模工作区完成数仓规划、标准绑定、维度/事实/汇总模型、指标和关系图设计。",
		keywords: ["建模", "标准", "维度", "模型", "指标", "关系图", "数据建设"],
		routePrefixes: ["/data-modeling"],
		quickLinks: [
			{ label: "数据建模工作区", to: "/data-modeling" },
			{ label: "维度建模", to: "/data-modeling/dimensions" },
			{ label: "数据指标", to: "/data-modeling/metrics" },
		],
		prerequisites: ["至少有一个可用数据源", "已明确业务目标或现有数据范围"],
		steps: [
			"在数仓规划中确认业务分类、数据域、主题域层级和数据集市范围。",
			"绑定来源数据，完成来源盘点与 ODS/DWD/DWS/ADS 数仓分层规划。",
			"在维度建模与加工工作台设计维度、明细、汇总和应用模型。",
			"完成编译、质量检查和构建验证。",
			"发布模型并核对版本、血缘、资产登记及下游指标与大屏影响。",
		],
		blockers: [
			{ problem: "阶段显示有阻塞", action: "展开阻塞详情，先完成当前阶段要求的必需记录或检查项。" },
			{ problem: "模型无法构建或发布", action: "检查依赖、编译日志、质量门禁、跨源目标围栏和当前版本状态。" },
		],
		relatedTopicIds: ["construction-planning", "model-center", "visual-pipeline-sandbox", "sql-modeling"],
	},
	{
		id: "construction-planning",
		title: "数仓规划、主题域与数据集市",
		section: "数据建设",
		summary: "统一规划数据域、业务过程、数仓分层、多层级主题域树与数据集市，构建清晰的数据架构目录。",
		keywords: [
			"数仓规划",
			"分层",
			"数据域",
			"业务过程",
			"数据集市",
			"主题域",
			"多层级",
			"主题域树",
			"数据架构",
		],
		routePrefixes: ["/data-architecture", "/data-modeling/planning", "/governance/subjects"],
		quickLinks: [
			{ label: "进入数仓规划", to: "/data-architecture" },
			{ label: "进入数据建模", to: "/data-modeling" },
		],
		prerequisites: ["已明确本次建设的业务目标或首批来源数据", "账号具备规划查看权限；新建和编辑还需规划维护权限"],
		steps: [
			"进入数仓规划或数据架构页面，维护业务分类、数据域、业务过程及数仓分层规范。",
			"在数据集市与主题域管理中新建集市，并按树形结构维护多层级父子主题域（系统自动校验编码唯一性、层级深度与父子防环约束）。",
			"调整主题域层级归属时使用受控移动操作；存在子主题域或已绑定模型时需先解除依赖再停用或删除。",
			"在建设计划工作台查看当前阶段、首要阻塞和已有记录，点击主动作跳转专业模块完成配置并复核状态刷新。",
		],
		blockers: [
			{ problem: "主题域无法删除或调整父级", action: "检查是否存在未迁移的子主题域、已挂载模型或循环引用，先解除关联再重试。" },
			{ problem: "指定规划不可用或阶段状态未知", action: "不要切换成其他规划；先重试并按恢复动作重新读取后台记录，同时核对账号权限。" },
		],
		relatedTopicIds: ["data-integration", "model-center", "governance", "metric-workbench"],
	},
	{
		id: "model-center",
		title: "维度建模",
		section: "数据建设",
		summary: "在模型工作台中设计维度、贴源、明细、汇总和应用模型，支持逆向生成草稿与跨页批量发布。",
		keywords: ["模型中心", "维度表", "明细表", "汇总表", "应用表", "逻辑设计", "模型版本", "批量发布"],
		routePrefixes: ["/data-modeling/dimensions"],
		quickLinks: [
			{ label: "进入维度建模", to: "/data-modeling/dimensions" },
			{ label: "数据建模总览", to: "/data-modeling" },
		],
		prerequisites: ["已经选择建设计划和数据域", "已明确模型表达稳定对象、业务事件、聚合结果还是消费输出"],
		steps: [
			"根据业务目的选择维度表、明细表、汇总表或应用表，或从物理表逆向建模生成草稿。",
			"填写模型名称、粒度、数据域和字段，维护主键、字段作用与数据标准关联。",
			"进入加工配置，选择结构化配置、多目标编排或高级 SQL/dbt 代码模式。",
			"构建与质量检查通过后执行单模型或跨页批量发布；失败项将保留明细供修复重试，报表和数据服务仍单独授权。",
		],
		blockers: [
			{ problem: "当前建设计划只读", action: "可以继续查看模型；新建或修改需要规划维护权限。" },
			{ problem: "不能安全修改模型类型或删除模型", action: "已有加工配置、下游引用或发布记录时保留历史版本，按页面预检结果处理。" },
		],
		relatedTopicIds: [
			"construction-planning",
			"model-definition",
			"model-implementation",
			"model-verification",
			"model-delivery",
			"visual-pipeline-sandbox",
			"sql-modeling",
			"governance",
		],
	},
	{
		id: "model-definition",
		title: "模型定义",
		section: "数据建设",
		summary: "明确模型类型、业务粒度、主键和字段口径，形成可保存的逻辑设计。",
		keywords: ["模型定义", "逻辑设计", "模型类型", "粒度", "主键", "字段", "时间字段"],
		routePrefixes: [],
		prerequisites: ["已选择建设计划和数据域", "已明确模型服务的业务对象或业务事件"],
		steps: [
			"根据用途选择维度、贴源、明细、汇总或应用模型。",
			"填写模型名称、数据域和数据粒度。",
			"维护主键、字段及其业务口径，并绑定适用的数据标准。",
			"仅选择具有业务时间含义的字段，例如订单时间。选择后字段作用设为“时间”，不转换字段类型或已有数据；普通明细模型可以不选择时间字段。",
			"保存逻辑设计，处理页面提示的必填项或字段约束。",
		],
		blockers: [
			{ problem: "模型类型或粒度不明确", action: "先确认模型表达的是稳定对象、业务事件、聚合结果还是消费输出。" },
			{ problem: "无法保存逻辑设计", action: "检查模型名称、主键、必填字段和标准绑定提示。" },
		],
		relatedTopicIds: ["model-center", "model-implementation", "governance"],
	},
	{
		id: "model-implementation",
		title: "模型加工配置",
		section: "数据建设",
		summary: "按模型类型配置稳定的数据来源、结构化转换和必要的加工参数。",
		keywords: ["模型加工配置", "数据来源", "物理源", "上游模型", "日期生成", "固定维度", "时间字段", "白名单"],
		routePrefixes: [],
		prerequisites: ["模型逻辑设计已保存"],
		steps: [
			"来源方式以当前模型的可选项为准：维度表可读取输入源表或生成日期维度，明细表可读取输入源表或引用上游模型，汇总和应用表引用上游模型。",
			"仅创建表结构时无需数据来源：选择普通表和全量策略，保留空的映射、转换及分区配置。目标已存在时停止，不覆盖原表。",
			"日期维度也可选择生成标准日期数据；保存加工配置后执行构建。",
			"引用维度模型会固定所选修订；引用失效时重新选择，不自动替换成其他版本。",
			"可视化转换仅支持结构化白名单，不接收自由 SQL；复杂逻辑请切换到代码模式或脚本沙箱维护。过滤条件会按字段类型转换，并由服务端安全转义。",
		],
		blockers: [
			{ problem: "没有可选来源", action: "先确认物理表已采集，或上游模型已保存并在当前建设范围内可用。" },
			{
				problem: "日期生成配置不完整",
				action: "检查生成策略是否已配置，按当前页面提示选择日期维度生成方式或处理加工限制。",
			},
		],
		relatedTopicIds: ["model-definition", "model-verification", "visual-pipeline-sandbox", "model-center"],
	},
	{
		id: "model-verification",
		title: "模型构建",
		section: "数据建设",
		summary: "按当前设计和加工配置创建目标表并校验落库结果，构建成功即完成建模。",
		keywords: ["模型构建", "空表", "结构", "目标表", "落库"],
		routePrefixes: [],
		prerequisites: ["当前版本的模型设计和加工配置已保存"],
		steps: [
			"选择目标环境并查看当前版本的构建条件与目标源边界检查。",
			"执行构建，等待运行成功及目标表核验结果。",
			"建模完成后返回模型列表，或进入数据管理办理写数、治理、发布及分析准备。",
		],
		blockers: [
			{ problem: "目标表已存在", action: "空表模式不会覆盖原表；核对目标身份，通过模型修订处理结构变更。" },
			{ problem: "当前版本缺少成功记录", action: "查看构建错误或版本变化，修复后重试，不把历史成功当作本次结果。" },
		],
		relatedTopicIds: ["model-implementation", "model-delivery", "assets"],
	},
	{
		id: "model-delivery",
		title: "模型交付",
		section: "数据建设",
		summary: "确认模型发布结果，并分别完成资产登记、指标建设和分析服务准备。",
		keywords: ["模型交付", "发布确认", "资产登记", "分析准备", "数据服务"],
		routePrefixes: [],
		prerequisites: ["模型验证结果已确认", "已明确交付对象和后续使用场景"],
		steps: [
			"确认模型发布状态、版本和相关记录已经满足当前职责范围的要求。",
			"核对模型输出资产是否已登记；已登记的资产可维护负责人和业务说明。",
			"按分析或服务使用场景，分别准备指标、报表、大屏和数据服务等后续内容。",
			"分别核对发布确认、资产登记和分析准备的完成状态。",
		],
		blockers: [
			{ problem: "发布状态未确认", action: "先核对模型版本、验证结果和发布记录，再处理后续交付。" },
			{
				problem: "资产或分析准备尚未完成",
				action: "查看实际失败环节与原因；分析准备失败不等于目标表构建失败，避免重复构建。",
			},
		],
		relatedTopicIds: ["model-verification", "assets", "metrics-bi", "services-products"],
	},
	{
		id: "sql-modeling",
		title: "数据加工与上线",
		section: "数据建设",
		summary: "完成 SQL/dbt 模型编写、编译校验、数据测试与受控 Airflow 上线和重建。",
		keywords: ["SQL", "dbt", "编译", "测试", "上线", "Airflow", "DAG", "selector", "full-refresh", "重建"],
		routePrefixes: [],
		quickLinks: [
			{ label: "数据建模工作区", to: "/data-modeling" },
			{ label: "运维任务实例", to: "/ops/instances" },
		],
		prerequisites: ["ODS 或其他来源表已准备完成", "dbt 工作区、Profile 和目标数据源配置可用"],
		steps: [
			"需要快速起步时，从来源表生成 DWD、DWS 或 ADS 模型模板。",
			"在模型树选择模型，在 SQL 编辑器修改逻辑并保存。",
			"点击“编译”检查 SQL 与依赖，再点击“测试”执行数据质量检查。",
			"在数据预览中核对模型输出；异常时先查看编译、测试和运行日志。",
			"提交上线前核对 DAG 就绪、质量门禁和发布门禁。",
			"门禁通过后由系统把受控 selector 和 target 交给 Airflow 执行 dbt build，并把结果同步回操作记录。",
			"需要重建表时使用“数据输出 → 重建”；系统执行受控 full-refresh，失败时保留原有数据。",
		],
		blockers: [
			{
				problem: "DAG 未就绪",
				action: "等待 Airflow 完成注册并刷新状态；不要手工填写 DAG、selector、target 或运行凭据。",
			},
			{ problem: "质量或发布门禁阻断", action: "先修复编译、测试、依赖或版本问题，再重新提交。" },
			{ problem: "执行超时或预览为空", action: "在操作记录中核对 Airflow 日志和最终运行状态，成功后再加载预览。" },
		],
		relatedTopicIds: ["model-center", "visual-pipeline-sandbox", "operations", "quality-security-lineage"],
	},
	{
		id: "visual-pipeline-sandbox",
		title: "多目标编排与脚本沙箱",
		section: "数据建设",
		summary: "通过图形化多目标加工编排与受限脚本沙箱，安全完成复杂清洗、跨节点融合与受控执行。",
		keywords: [
			"图形化建模",
			"多目标编排",
			"脚本沙箱",
			"Python",
			"SQL脚本",
			"QUERY",
			"SCRIPT",
			"BULK_LOAD",
			"流水线",
			"源边界围栏",
		],
		routePrefixes: ["/explore/etl/scripts", "/data-modeling/tools"],
		quickLinks: [
			{ label: "进入脚本工作台", to: "/explore/etl/scripts" },
			{ label: "进入维度建模", to: "/data-modeling/dimensions" },
			{ label: "ELT 控制台", to: "/explore/etl" },
		],
		prerequisites: [
			"上游源表或已发布模型就绪，且账号拥有加工编排或脚本提交执行权限",
			"多目标写入前已确认各输出目标所在数据源与授权边界",
		],
		steps: [
			"在图形化加工流水线中编排多目标输出，按需组合 QUERY 查询转换、SCRIPT 受限脚本与 BULK_LOAD 批量装载节点。",
			"系统自动执行目标数据源围栏校验（防止未授权跨源写入或非受控目标覆盖），核对上下游血缘与目标表配置。",
			"在脚本工作台编写 Python 或 SQL 清洗脚本，先保存提交通过静态安全检查后再触发受限沙箱执行。",
			"查看节点级执行状态、标准输出日志与写入行数，验证通过后纳入调度或发布流程。",
		],
		blockers: [
			{ problem: "脚本被沙箱安全策略拦截", action: "移除受限模块调用（如系统命令、越权网络或宿主机文件读写），仅使用平台白名单 API 与数据集输入输出。" },
			{ problem: "多目标编排校验提示跨源受限", action: "确认输入与目标数据源均在当前规划允许范围内，必要时先通过数据接入落地至目标库后再融合。" },
		],
		relatedTopicIds: ["model-center", "model-implementation", "sql-modeling", "data-integration"],
	},
	{
		id: "metric-workbench",
		title: "数据指标与扩展属性",
		section: "分析应用",
		summary: "维护原子指标、派生指标、复合指标与修饰词的统一口径，支持自定义扩展属性与版本发布。",
		keywords: [
			"数据指标",
			"复合指标",
			"派生指标",
			"原子指标",
			"修饰词",
			"时间周期",
			"扩展属性",
			"指标商店",
			"指标词典",
		],
		routePrefixes: [
			"/data-modeling/metrics",
			"/governance/indicators",
			"/governance/indicator-center",
			"/governance/indicator-list",
			"/governance/indicator-store",
			"/governance/indicator-dashboard",
			"/governance/indicator-templates",
			"/governance/my-indicators",
		],
		quickLinks: [
			{ label: "数据指标工作台", to: "/data-modeling/metrics" },
			{ label: "指标词典", to: "/governance/indicators/dictionary" },
		],
		prerequisites: ["用于创建指标的模型已经发布", "指标口径、计量单位、责任人及扩展属性规范已经明确"],
		steps: [
			"在“定义与发布”维护指标口径、维度、计量单位与版本；所级数据管理员面向全局，部门数据管理员维护所属部门指标。",
			"在“从模型创建”选择已发布模型及度量字段快速生成原子指标草稿，或基于指标模板复用稳定定义。",
			"按需配置指标自定义扩展属性（文本、数值、枚举等业务补充字段），随指标定义版本化留存并支持检索筛选。",
			"完成口径校验并发布后，在运行看板、指标商店和我的订阅中持续跟踪指标消费与跨部门分子分母重算状态。",
		],
		blockers: [
			{ problem: "不能从模型创建指标", action: "确认模型已发布、字段可作为度量，并检查计量单位与部门管理权限。" },
			{ problem: "不能关联指标版本或扩展属性保存失败", action: "仅已发布指标支持稳定版本关联；检查自定义扩展属性类型与必填约束后重新保存。" },
		],
		relatedTopicIds: ["model-center", "construction-planning", "metrics-bi", "services-products"],
	},
	{
		id: "governance",
		title: "数据标准、批量导入与附件审批",
		section: "数据治理",
		summary: "覆盖术语、数据元、码表、计量单位全生命周期，支持 Excel/CSV 批量导入与标准附件受控替换审批。",
		keywords: [
			"治理",
			"数据标准",
			"标准",
			"术语",
			"数据元",
			"码表",
			"计量单位",
			"Excel导入",
			"CSV导入",
			"批量导入",
			"附件",
			"替换审批",
			"标准同步",
		],
		routePrefixes: [
			"/data-modeling/standards",
			"/governance/standards",
			"/governance/templates",
			"/foundation/standard-package",
			"/governance/asset-ownership",
		],
		quickLinks: [
			{ label: "数据元标准", to: "/governance/standards/elements" },
			{ label: "标准文件", to: "/data-modeling/standards/documents" },
			{ label: "业务术语", to: "/governance/standards/glossary" },
			{ label: "参考码表", to: "/governance/standards/reference" },
			{ label: "计量单位", to: "/governance/standards/units" },
			{ label: "标准包管理", to: "/foundation/standard-package" },
		],
		prerequisites: ["已明确标准维护责任人与适用数据域", "已准备业务口径、参考码表或制度附件文档"],
		steps: [
			"在术语、数据元、参考码表和计量单位页维护标准全生命周期（草稿、审批、发布、修订、停用），并绑定至模型字段与资产。",
			"在独立「标准文件」工作台一站式管理数据管理制度、数据规范与操作规程文档，支持上传送审、行内更新版本、版本历史追溯及与字段标准的双向依据关联。",
			"批量建标时先下载官方导入模板，上传原生 Excel（.xlsx/.xls）或 CSV 文件预览校验结果，确认无错误行后一键落库。",
			"上传或替换标准制度附件时自动进入替换审批流：待审附件在审批通过前默认隐藏隔离，提交人可撤回，审批通过后原子生效并保留历史追溯。",
			"启用标准与质量规则联动同步，将非空、值域、码表等约束自动下发至质量规则并定期核查未绑定与冲突项。",
		],
		blockers: [
			{ problem: "Excel/CSV 批量导入部分行失败", action: "下载或查看逐行校验错误，修正重复编码、非法类型或缺失必填列后重新导入。" },
			{ problem: "替换标准附件后他人暂不可见", action: "新附件处于待审批状态，须审核通过后正式替换生效；如需修改可先撤回待审附件再重新提交。" },
			{ problem: "标准不能发布或字段无法绑定", action: "补齐责任人、业务口径、版本号与审批信息，并确认标准处于已发布状态。" },
		],
		relatedTopicIds: ["construction-planning", "data-modeling", "assets", "quality-security-lineage"],
	},
	{
		id: "metadata-unstructured",
		title: "元模型管理与非结构化文件资产",
		section: "资产目录",
		summary: "支持自定义元模型实体、扩展属性与关系配置，并统一纳管文档、图纸、报告等非结构化业务文件资产。",
		keywords: [
			"元数据",
			"元模型",
			"自定义属性",
			"实体关系",
			"结构采集",
			"非结构化",
			"文件资产",
			"业务文件",
			"文档库",
		],
		routePrefixes: ["/catalog/metadata-management", "/catalog/metadata", "/catalog/unstructured-assets"],
		quickLinks: [
			{ label: "元数据管理与元模型", to: "/catalog/metadata-management" },
			{ label: "数据源结构采集", to: "/catalog/metadata" },
			{ label: "非结构化文件资产", to: "/catalog/unstructured-assets" },
		],
		prerequisites: [
			"已完成基础数据源配置（结构化元数据采集）或准备好待归档的业务文件",
			"账号具备元数据管理、元模型维护或非结构化文件资产登记权限",
		],
		steps: [
			"在“数据源结构采集”定期拉取关系型与信创数据库的库、表、字段及注释元数据，核对表映射状态。",
			"切换至“元数据管理 → 元模型管理”页签，自定义元模型实体类型、扩展属性（文本/数值/枚举/布尔）及关联关系，并在具体资产详情中维护扩展属性值。",
			"打开“数据治理 → 数据地图与资产 → 非结构化文件资产”，上传并登记文档、图纸、报告、音视频等业务文件，补充数据域、密级、业务标签、责任部门与版本说明。",
			"对已纳管文件资产执行在线预览、受控下载、新版本替换、归档或下线治理，所有访问均纳入安全分级与审计留痕。",
		],
		blockers: [
			{ problem: "元模型实体或属性无法删除", action: "该定义已被现存资产实例引用；请先清理关联属性值或将其置为停用而非直接删除。" },
			{ problem: "非结构化文件上传或下载被拒绝", action: "核对文件格式/大小限制、目标数据域密级及当前账号的密级与部门下载授权。" },
		],
		relatedTopicIds: ["assets", "governance", "data-security-backup"],
	},
	{
		id: "assets",
		title: "资产全生命周期、销毁与目录检索",
		section: "资产目录",
		summary: "基于统一目录海量检索盘点数据资产，规范审批发布、归档、临时/永久销毁全生命周期治理。",
		keywords: [
			"资产",
			"目录",
			"台账",
			"数据集",
			"负责人",
			"检索",
			"生命周期",
			"审批",
			"归档",
			"临时销毁",
			"永久销毁",
			"回收站",
		],
		routePrefixes: ["/catalog/assets", "/catalog/datasets", "/catalog/search", "/catalog/data-products"],
		quickLinks: [
			{ label: "资产门户总览", to: "/catalog/assets" },
			{ label: "数据资产检索", to: "/catalog/search" },
			{ label: "元数据管理", to: "/catalog/metadata-management" },
		],
		prerequisites: ["数据源已完成元数据采集或模型已发布登记", "账号拥有对应资产的查看、维护或审批权限"],
		steps: [
			"在资产门户或统一数据资产检索中按关键词、数据域、密级、治理状态与标签分页检索（服务端 SQL 下推支持超大规模目录，无 5,000 条截断）。",
			"进入资产详情核对字段契约、血缘关系、质量评分、实时数据量、责任人与扩展属性，并可发起权限申请。",
			"遵循受控生命周期流转（草稿 → 审批发布 → 归档/下线 → 临时销毁 → 永久销毁）：发布与消费按角色分级放行，归档时自动收回活跃访问权限。",
			"执行临时销毁时系统防止重复销毁覆写原状态并保留恢复入口；确需永久销毁时须提交高权审批，完成后留存不可抵赖审计证据。",
		],
		blockers: [
			{ problem: "搜索不到资产或无法预览数据", action: "确认元数据采集成功、资产已发布，并检查账号的数据密级与部门访问授权。" },
			{ problem: "无法直接执行永久销毁或重复临时销毁报错", action: "资产须先按生命周期进入归档/临时销毁态并完成审批，系统会阻止重复临时销毁以保护历史状态。" },
		],
		relatedTopicIds: ["metadata-unstructured", "governance", "data-security-backup", "services-products"],
	},
	{
		id: "data-security-backup",
		title: "数据安全、脱敏与备份恢复",
		section: "治理控制",
		summary: "统一管控跨通道行列权限、敏感字段扫描、批量脱敏任务以及隔离 Schema 备份与恢复演练。",
		keywords: [
			"数据安全",
			"分级分类",
			"行级权限",
			"列级权限",
			"脱敏",
			"敏感扫描",
			"批量脱敏",
			"备份",
			"恢复",
			"隔离Schema",
			"授权",
		],
		routePrefixes: [
			"/security",
			"/governance/asset-grants",
			"/my/asset-grants",
			"/governance/permission-audit",
			"/ops/backup-recovery",
		],
		quickLinks: [
			{ label: "分类分级", to: "/security/classification" },
			{ label: "敏感识别", to: "/security/sensitive-detection" },
			{ label: "脱敏管理", to: "/security/masking" },
			{ label: "操作权限矩阵", to: "/security/permission-matrix" },
			{ label: "安全保密基线", to: "/security/baseline" },
			{ label: "访问审批管理", to: "/security/dataset-access-approval" },
			{ label: "权限审计", to: "/governance/permission-audit" },
			{ label: "备份与恢复", to: "/ops/backup-recovery" },
		],
		prerequisites: ["目标数据集已登记元数据与分类分级信息", "账号具备安全管理员或对应审批权限"],
		steps: [
			"在数据安全中心维护数据集密级映射、安全字段（如部门范围 resp_dept_code）与列级脱敏策略（HASH、PARTIAL、PHONE_MASK、ID_CARD_MASK、EMAIL_MASK、NULLIFY、REDACT），由统一策略引擎跨 SQL IDE、BI、大屏、API、预览与导出 6 类通道一致生效。",
			"在“敏感字段扫描”绑定真实数据源执行采样识别，复核命中字段后一键纳管并生成脱敏规则。",
			"在“批量脱敏任务”选择源数据集、脱敏算法与已授权写入的目标表，执行离线脱敏并核对实际写入行数与任务日志。",
			"打开“数据开发与运维 → 运维中心 → 备份与恢复”，定期执行数据库、元数据及应用数据备份快照，按需通过隔离 Schema 执行恢复演练与完整性校验。",
		],
		blockers: [
			{ problem: "用户无法查看敏感字段或跨部门数据", action: "检查人员密级、部门编码范围与有效授权审批是否匹配，必要时提交数据集访问申请。" },
			{ problem: "批量脱敏写入被拦截", action: "目标表须具备明确写授权且与源表绑定一致；核对目标库连接及写权限后重试。" },
			{ problem: "恢复演练担心影响生产数据", action: "平台默认使用隔离 Schema 执行恢复验证，请勿手工覆盖在线生产 Schema。" },
		],
		relatedTopicIds: ["assets", "quality-security-lineage", "operations", "administration"],
	},
	{
		id: "quality-security-lineage",
		title: "数据质量、告警清洗与血缘",
		section: "治理控制",
		summary: "执行全量质量规则核查、自动告警与恢复、问题工单指派处置、规则驱动清洗及血缘影响分析。",
		keywords: [
			"质量",
			"质量规则",
			"质量监控",
			"告警",
			"自动恢复",
			"工单",
			"转派",
			"清洗",
			"规则清洗",
			"血缘",
			"影响分析",
			"门禁",
		],
		routePrefixes: ["/governance/quality", "/governance/rules", "/catalog/lineage", "/catalog/quality"],
		quickLinks: [
			{ label: "质量大盘", to: "/governance/rules" },
			{ label: "质量规则目录", to: "/governance/rules/catalog" },
			{ label: "质量监控任务", to: "/governance/rules/monitors" },
			{ label: "运行与清洗", to: "/governance/rules/runs" },
			{ label: "问题工单", to: "/governance/rules/issues" },
			{ label: "质量报告", to: "/governance/quality" },
			{ label: "血缘影响分析", to: "/catalog/lineage" },
		],
		prerequisites: ["目标数据集或模型已经构建", "已明确质量核查阈值、告警责任人与处置流程"],
		steps: [
			"在质量规则目录新建规则或从模板/数据标准一键同步（支持完整性、唯一性、值域、准确性与一致性全量 SQL 核查，无默认行数截断），并绑定至质量监控任务定时执行。",
			"规则触发违规时系统自动产生质量告警并派发问题工单至责任人，支持工单转派与处置反馈；当后续检查通过时自动标记告警恢复并记录恢复时间。",
			"针对运行记录中命中的异常数据，打开“规则驱动清洗”先预览待修改样本与影响范围，确认后再执行受控清洗并留存记录。",
			"在血缘分析页查看表级与字段级上下游血缘及变更影响，结合发布质量门禁阻断带病模型上线。",
		],
		blockers: [
			{ problem: "质量门禁未通过导致发布受阻", action: "打开失败规则与运行明细，修复源数据、执行规则清洗或按流程评审调整阈值后重跑验证。" },
			{ problem: "工单无人处理或需要切换责任人", action: "在质量问题单详情使用转派功能指定新处置人，并在处理完成后触发复检闭环。" },
		],
		relatedTopicIds: ["governance", "data-security-backup", "assets", "operations"],
	},
	{
		id: "metrics-bi",
		title: "BI 分析、多页大屏与导出",
		section: "分析应用",
		summary: "构建探索分析、仪表板、多页可视化大屏与正式报告，内置离线地图、素材库、自适应缩放与多格式导出。",
		keywords: [
			"指标",
			"BI",
			"报表",
			"看板",
			"大屏",
			"多页大屏",
			"模板",
			"素材库",
			"离线地图",
			"GeoJSON",
			"自适应",
			"联动高亮",
			"PDF",
			"Word",
			"Excel",
			"报告工厂",
			"分析",
			"语义模型",
		],
		routePrefixes: ["/metrics", "/bi"],
		quickLinks: [
			{ label: "BI 驾驶舱与大屏", to: "/bi/screens" },
			{ label: "数据门户", to: "/bi/portal" },
			{ label: "仪表板", to: "/bi/dashboards" },
			{ label: "自建分析与卡片", to: "/bi/questions" },
			{ label: "报告工厂", to: "/bi/report-factory" },
		],
		prerequisites: ["模型或指标已经发布且可查询", "访问账号具备对应数据源与部门范围权限"],
		steps: [
			"在探索分析、自建卡片和仪表板中选择已发布模型或指标搭建图表，支持直接导出卡片/报表为 PDF、Excel 或 CSV。",
			"在报告工厂组合指标、图表与文字模板，一键生成并导出规范化 Word、PDF 或 Excel 业务报告。",
			"在大屏设计器从多页模板画廊与图片素材库快速搭建驾驶舱，按需添加内置 36 套离线 GeoJSON 地图（全国及各省区，无需公网访问）。",
			"配置组件联动高亮、全局变量筛选、条件可见性规则与定时刷新；在预览和公开屏中按终端屏幕切换等比缩放、铺满或宽度适配等自适应模式。",
			"支持通过服务端真图渲染导出高清大屏 PDF/图片，或发布至数据门户供授权角色按部门数据权限隔离查看。",
		],
		blockers: [
			{ problem: "指标或大屏查询结果为空", action: "检查模型构建状态、部门权限范围参数（deptCodes）、时间筛选条件与语义模型绑定。" },
			{ problem: "离线环境下地图或导出异常", action: "确认地图组件已选用内置离线 GeoJSON 资产，且服务端渲染组件处于健康状态。" },
			{ problem: "看板或公开屏无法访问", action: "核对发布状态、访问令牌及查看者的菜单与数据范围授权。" },
		],
		relatedTopicIds: ["metric-workbench", "data-modeling", "data-security-backup", "services-products"],
	},
	{
		id: "services-products",
		title: "数据服务与数据产品",
		section: "数据交付",
		summary: "将已发布模型、资产和指标封装为受控开放 API、数据产品或共享推送任务，保障跨通道安全消费。",
		keywords: ["API", "开放接口", "数据服务", "数据产品", "共享", "推送", "订阅", "消费", "令牌"],
		routePrefixes: ["/services"],
		quickLinks: [
			{ label: "API 服务管理", to: "/services/apis" },
			{ label: "访问令牌管理", to: "/services/tokens" },
			{ label: "数据产品目录", to: "/catalog/data-products" },
		],
		prerequisites: ["待交付的数据资产、模型或指标已经发布", "已明确消费方、用途、访问令牌及权限范围"],
		steps: [
			"选择已发布资产、模型或指标作为交付对象，配置服务协议、字段范围、返回格式（JSON/CSV/XML）及限流策略。",
			"绑定统一行列权限与脱敏策略；若开放受控写入接口，须先绑定目标数据源并配置写权限校验，未授权请求零写入拦截。",
			"生成访问令牌并执行发布前预检，确认源版本、字段授权和运行连通性全部通过。",
			"在调用日志、订阅统计和告警中持续监控服务可用性与异常调用。",
		],
		blockers: [
			{ problem: "服务预检失败", action: "检查来源版本、字段授权、绑定数据源和脱敏策略配置。" },
			{ problem: "消费方调用返回 403 或数据被脱敏", action: "核对访问令牌有效性、IP/限流策略以及消费账号对应的密级与行列权限。" },
		],
		relatedTopicIds: ["assets", "data-security-backup", "metrics-bi", "operations"],
	},
	{
		id: "operations",
		title: "运维监控、自定义告警与全链路审计",
		section: "平台运营",
		summary: "监控组件健康、运行实例与自定义告警规则，开展受控补数并核查全链路审计证据与发布门禁。",
		keywords: [
			"运维",
			"监控",
			"健康探测",
			"实例",
			"告警",
			"自定义告警",
			"恢复",
			"日志",
			"补数",
			"审计",
			"全链路审计",
			"发布门禁",
		],
		routePrefixes: ["/ops", "/platform"],
		quickLinks: [
			{ label: "运维总览", to: "/ops/overview" },
			{ label: "任务实例", to: "/ops/instances" },
			{ label: "告警日志与规则", to: "/ops/alerts" },
			{ label: "数据补数", to: "/ops/backfill" },
			{ label: "审计证据", to: "/ops/audit-evidence" },
		],
		prerequisites: ["拥有平台运维、告警配置或审计查看权限"],
		steps: [
			"在运维总览实时查看核心服务健康探测、组件端口状态与运行指标，在任务实例页检索采集、建模与调度执行日志。",
			"在告警中心维护自定义阈值告警规则、生效时间窗口与通知责任人，跟踪触发、静默与自动恢复闭环。",
			"历史任务失败或数据补录时，通过数据补数页按时间区间发起受控重跑并跟踪进度。",
			"在审计证据、平台事件与发布治理页核查登录、授权、查询、导出、发布与销毁的全链路不可抵赖审计留痕。",
		],
		blockers: [
			{ problem: "不能重试或发起补数", action: "确认任务当前状态允许重跑，并核对账号的运维操作权限。" },
			{ problem: "告警未及时恢复或错误原因不明确", action: "按规则 ID 核对告警时间窗口与最新探测结果，并结合实例编号联查平台事件日志。" },
		],
		relatedTopicIds: ["workbench", "data-integration", "quality-security-lineage", "administration"],
	},
	{
		id: "administration",
		title: "系统管理与安全策略加固",
		section: "管理配置",
		summary: "按三员分立管理组织、用户、角色菜单、JDBC 驱动及认证安全策略基线。",
		keywords: [
			"管理",
			"用户",
			"角色",
			"菜单",
			"组织",
			"驱动",
			"JDBC驱动",
			"配置",
			"安全策略",
			"口令策略",
			"防爆破",
			"加固",
		],
		routePrefixes: ["/settings", "/admin", "/foundation/jdbc-drivers"],
		quickLinks: [
			{ label: "JDBC 驱动管理", to: "/foundation/jdbc-drivers" },
			{ label: "个人设置", to: "/settings/profile" },
		],
		prerequisites: ["已获得相应的系统管理或安全管理权限", "变更范围、回滚方案和责任人已经明确"],
		steps: [
			"确认用户所属组织编码（对齐主数据部门编码）与岗位职责，按最小权限原则分配角色菜单和数据范围。",
			"在 JDBC 驱动管理上传并维护信创及异构数据库驱动，核对连接器与平台运行参数。",
			"配置并核验认证安全策略基线（口令长度与复杂度规则、定期更换、连续失败锁定防爆破及会话超时），严禁关闭审计校验。",
			"变更完成后使用目标角色账号登录复核页面可见性、数据范围与受限操作边界。",
		],
		blockers: [
			{ problem: "分配角色后权限未生效", action: "核对角色菜单与部门数据范围，并让用户退出重新登录后复核会话权限。" },
			{ problem: "安全策略或运行配置影响范围不明确", action: "暂停生产变更，先核对关联租户、服务与加固脚本基线并留存审批记录。" },
		],
		relatedTopicIds: ["overview", "data-security-backup", "operations"],
	},
];

const HELP_TOPIC_MAP = new Map(HELP_TOPICS.map((topic) => [topic.id, topic]));
const FALLBACK_TOPIC = HELP_TOPICS[0];
const MODEL_WORKBENCH_STEP_TOPIC_IDS: Record<string, string> = {
	definition: "model-definition",
	implementation: "model-implementation",
	verification: "model-verification",
	delivery: "model-delivery",
};

export const HELP_SECTIONS: string[] = Array.from(new Set(HELP_TOPICS.map((topic) => topic.section)));

export function getHelpTopicById(topicId?: string | null): HelpTopic | undefined {
	if (!topicId) return undefined;
	return HELP_TOPIC_MAP.get(topicId);
}

export function searchHelpTopics(
	topics: readonly HelpTopic[],
	query?: string | null,
	section?: string | null,
): HelpTopic[] {
	const normalizedQuery = (query || "").trim().toLocaleLowerCase();
	const normalizedSection = (section || "").trim();
	return topics.filter((topic) => {
		if (normalizedSection && topic.section !== normalizedSection) {
			return false;
		}
		if (!normalizedQuery) return true;
		const searchableText = [
			topic.id,
			topic.title,
			topic.section,
			topic.summary,
			...topic.keywords,
			...topic.steps,
			...topic.blockers.flatMap((blocker) => [blocker.problem, blocker.action]),
		]
			.join(" ")
			.toLocaleLowerCase();
		return searchableText.includes(normalizedQuery);
	});
}

export function resolveHelpTopic(
	pathname: string,
	requestedTopicId?: string | null,
	wizardStep?: string | null,
): HelpTopic {
	const requestedTopic = getHelpTopicById(requestedTopicId);
	if (requestedTopic) return requestedTopic;

	const normalizedPath = pathname.length > 1 && pathname.endsWith("/") ? pathname.slice(0, -1) : pathname;
	if (normalizedPath === "/settings/help") return FALLBACK_TOPIC;
	if (normalizedPath === "/data-modeling/dimensions/workbench" && wizardStep != null) {
		const wizardTopic = getHelpTopicById(MODEL_WORKBENCH_STEP_TOPIC_IDS[wizardStep]);
		if (wizardTopic) return wizardTopic;
	}
	let bestMatch: HelpTopic | undefined;
	let bestPrefixLength = -1;
	for (const topic of HELP_TOPICS) {
		for (const prefix of topic.routePrefixes) {
			const matches = normalizedPath === prefix || normalizedPath.startsWith(`${prefix}/`);
			if (matches && prefix.length > bestPrefixLength) {
				bestMatch = topic;
				bestPrefixLength = prefix.length;
			}
		}
	}

	return bestMatch || FALLBACK_TOPIC;
}

export function buildHelpTopicHref(topicId: string): string {
	return `/settings/help?topic=${encodeURIComponent(topicId)}`;
}

export function getRelatedHelpTopics(topic: HelpTopic): HelpTopic[] {
	return topic.relatedTopicIds
		.map((topicId) => getHelpTopicById(topicId))
		.filter((relatedTopic): relatedTopic is HelpTopic => Boolean(relatedTopic));
}
