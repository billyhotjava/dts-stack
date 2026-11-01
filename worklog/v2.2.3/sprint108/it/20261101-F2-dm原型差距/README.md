# dm原型与当前DTS差距审阅（2026-11-01）

归属：[F2 数据建模工作区完善与ODS兼容迁移重建](../../features/F2-ODS兼容迁移与重建/README.md)；方案：[设计04](../../assets/04-dm原型差距与建模工作区补齐设计.md)。

## 本轮完成的工作

1. 在84.99 `/opt/prod/s10/v2.2.3` 分支v2.2.3核对 `worklog/prototype/dm/` 的index.html、app.js、prototype-data.js、styles.css、说明及截图清单；原型最近提交466f78ee28fa9aaf355c316b2fa62a199faacb10，勘察HEAD为2aefe871862ac3dde0b5cc52fe36b2fea5c77f33。
2. 只读取回四个原型运行文件，在临时loopback预览，用外部有界面Google Chrome156.0.8078.79浏览35个状态、临时截图12张，无pageerror/产品API请求；另做两项控件探查。不是在用户C盘执行，也未连接/修改DTS业务实例。
3. 以[上一轮UI88实测](../20261101-F2-建模页面审计/README.md)和本轮现有源码作对照：已有六类模型、SQL/YAML创作、标准/指标/图/API均复用；未实测的新源码路径不当部署验收。
4. 形成DM-G01–G24差距、DM-R01–R15与DM-TC01–TC24，新增S3（6Task）、S4（5Task）、S5（4Task）；F2原S0–S2/9Task及状态不重置。
5. F2累计6Story/24Task（2 IN_PROGRESS、22 DRAFT）；整个Sprint2Feature/11Story/54Task（3 DONE、13 IN_PROGRESS、3 READY、35 DRAFT）。新增15Task全部DRAFT，没有虚构工期和实现结果。

## 原型审阅的关键观察

| 项目 | 可观察结果 | 使用边界 |
|---|---|---|
| 工作台 | 多栏对象目录、单个模型标签外观、紧凑基础信息/字段表和短工具栏 | 作为交互目标；原型不是实际多标签草稿实现 |
| 字段列设置 | 勾选“描述”、取消“类型”后确认，表头仍是原8列 | 由控件探查及handler证明是占位；DTS补真正列配置 |
| 模型保存 | 临时把account_code输入为QA_PROTO_ONLY_NOT_PERSISTED，点击保存后变回account_code，同时提示“当前输入已保留” | 只说明原型未持久化；不得把toast抄为产品成功 |
| 指标 | 五类型+域目录+编辑三栏，字段随类型切换 | 引用和计算是静态，DTS现有固定版本计算要保留 |
| 发布/物化 | 弹层内发布与物化两个分区、默认覆盖目标表 | 只借短流程交互，DTS不采用默认覆盖和先发布再物化 |
| 逆向 | 四步标题，但只实现第一页；下一步仅提示 | 真实DTS四步与作业恢复保留，不倒退为占位向导 |
| 标准/规划/图/工具 | 静态列表/图线、跨模块切换、多数工具仅toast，历史为固定数据 | 必须保留真实owner/权限/版本/状态，补闭环不复制假数据 |

## 本轮证据

- [精简浏览器审阅记录](prototype-browser-review.json)：35状态的标题/按钮与两项控件探查；其中“请求为0”特指产品API，不是说HTML/JS/CSS没有加载。
- [原型源码身份与校验和](prototype-source.json)；来源为仓库已提交文件，原型/图片未被本轮修改。
- 选存三张新截图：[工作台](screenshots/01-prototype-model-editor.png)、[指标三栏](screenshots/metric-原子指标.png)、[物化弹层](screenshots/05-prototype-materialize.png)。其余原型截图可在[原目录](../../../../prototype/dm/SCREEN-INVENTORY.md)查看。
- GitNexus query正常退出但未返回执行流，提示FTS禁用，已定向核对现有组件/路由；本轮不改程序符号，修改程序前仍需impact。提交前检查结果另列于[verification.md](verification.md)。
- 新DM24用例、原ODS22用例均NOT_RUN；本记录不回填产品用例结果。前轮UI88/截图/校验文件保持原样，未把本轮原型审阅当重新部署页面测试。

## 未执行和边界

本轮只更新F2方案、Story/Task、验收设计和索引；未改源程序/原型、未改库、未构建正式镜像或交付包、未部署，未再创建测试业务对象。
开发目录中其他会话的admin/协议/专利文件和已暂存项保留；本轮只提交所属文档。
G0/G1仍GAP，关键目录/标签/周期/文件协议及体量/容量待Task冻结；新功能源码/测试、正式包、容器部署、Chrome95/HTTP/离线与业务验收均未执行。
