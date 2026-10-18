# dbt ZIP 检查失败：PostgreSQL varchar 类型别名

用户关联 ID：918de90e-f27f-4e4d-a9fb-8548ed97a00b。Chrome 95 上传 EQP、PJM、Finance 三个原始 20261018 ZIP，均复现 HTTP 400 / MODEL_IMPORT_ARCHIVE_INSPECTION_FAILED。

ZIP 的 CRC、manifest、catalog 及真实 dbt 构建均正常。catalog 使用 PostgreSQL 原生类型 character varying(500)，模型声明使用对应 varchar(500)。程序转换时优先采用 catalog，随后 ODS 检查调用 ModelFieldPhysicalTypeContract；旧实现未识别 character varying，因此抛出异常并被检查服务转换成通用“产物不可读取”提示。

修复仅在既有 requireSupported 中把 character varying（含长度、大小写和空白变体）归一到原来的 varchar 处理规则。原有逻辑类型与物理类型映射、长度上限、SQL 安全限制、ODS 宏及表结构规则不变。不得为绕过检查删除 catalog、改写 ZIP 内原生类型或手工修业务数据库。

影响分析：HIGH，5 个直接调用方、26 个受影响符号，涉及模型编译、建表字段、接入目标和物理类型检查。已执行对应 9 个测试类，共 75 项，失败/错误/跳过均为 0。类型处理类行覆盖率 62/64（96.875%）；分支覆盖率 20/26，不能据此宣称整个项目覆盖率。

新增 13 项类型及非法输入用例，另以 SHA256 锁定三个正式 ZIP，直接通过真实程序检查服务及兼容评估，分别识别 14/53/24 个可导入模型。修复前 16 项新增测试中 8 项报错（5 个合法别名及 3 个真实包）；修复后通过。测试从完整 Git 仓库的 Maven 入口运行，包缺失时失败，不自动跳过。

三个 ZIP 的字节与校验和保持不变；发布只需要重建平台后端镜像。修复源码已提交并推送（ba34dc7f8），75 项相关测试、27 项构建检查及正式镜像归档核验通过。只更新平台后端，健康状态 UP，其余 19 个容器、部署配置和挂载保持一致。Chrome 95 实际登录并逐包上传，三包均 HTTP 200 / IMPORTABLE，分别识别 14/53/24 个可导入模型，无脚本或请求错误；见 browser-verification.json、formal-build-verification.json、deployment-verification.json。此次未应用模型或执行构建 SQL，没有重跑 init、清库或人工修改业务表。
