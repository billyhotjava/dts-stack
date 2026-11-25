# F9/S4：用友 ERP 明细接口配置接入与端到端验收

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0 · 依赖：S1～S3

---

## 1. 使用场景与配置蓝图

验证在不写任何一行用友专属业务代码的前提下，仅通过 DTS 托管连接与 API 接入向导配置，即可完整拉取用友 `nccloud/api/pim/bi/queryData` 接口返回的 `example.json` 数据并落库到 PostgreSQL ODS 表：

- **托管连接配置（连接管理）**：
  - 连接器：`HTTP API`；`baseUrl`：`http(s)://{ERP_HOST}:{PORT}`；按现场协议设置 `allowHttp` / 自签 CA；
  - 鉴权方式：`yonbipOpm`；按现场交付填写 `tokenPath`（默认 `/nccloud/opm/accesstoken`）、`bizCenter`、`clientId`、`clientSecret`、`publicKey`、`secretLevel`（默认 `L0`）、`extraHeadersJson`（默认 `{"repeat_check":"Y","ucg_flag":"y"}`）；
  - 运维配置（`.env`）：将现场 ERP 主机/网段加入 `DTS_INGESTION_API_ALLOWED_PRIVATE_HOSTS` / `DTS_INGESTION_API_ALLOWED_PRIVATE_CIDRS`。
- **API 采集任务配置（数据接入向导）**：
  - 来源系统：`erp`；资源标识：`budget_exec_details`；目标表：`ods_api_erp_budget_exec_details`；
  - 请求方法：`POST`；资源路径：`/nccloud/api/pim/bi/queryData`；请求体模板：`{}`；记录路径：`data.datas`；
  - 业务响应校验：`successPath=$.success`、`successValues=[true]`、`codePath=$.code`、`successCodes=["1000000000"]`、`messagePath=$.message`；
  - 同步模式：`full_refresh`；落库模式：`replace_snapshot`（应对当前样例无主键/无 `ts` 场景，后续用友补齐主键与增量后可直接切换）。

---

## 2. Task 列表

| Task | 内容摘要 | 状态 |
|---|---|---|
| [T01](T01-Mock-OPM服务端与example.json全链路集成测试.md) | 搭建协议级 Mock OPM 服务端（完整验签/解密/L0～L4/Token 过期模拟），加载真实 `example.json` 跑通 `dts-ingestion` → PostgreSQL ODS 落库与二次全量覆盖端到端测试 | DRAFT |
| [T02](T02-用友真实环境联调四阶段交付与数据核对.md) | 严格按四阶段边界完成：本机全量回归 → 远程鲲鹏（`116.204.84.99`）正式构建 → 经确认部署 → 真实页面配置与用友 ERP 联调核对，并归档数据质量与字段缺口反馈单 | DRAFT |

---

## 3. 测试方法（四阶段分层验证）

严格遵守 `AGENTS.md` 中的四阶段验证报告边界，未执行的阶段不得宣称完成：

### 阶段 1：本机源码与 Mock 全链路集成测试
1. **后端 Mock OPM + PostgreSQL 端到端集成测试**（加载 `worklog/v2.2.4/s10/req/erp/demo/src/example.json`）：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test \
     -Dtest="YonbipOpmExampleJsonIntegrationTest,com.yuzhi.dts.ingestion.service.etl.api.**.*Test"
   ```
2. **前端全量类型检查、单测、源码契约测试与构建**：
   ```bash
   pnpm --dir source/dts-platform-webapp exec tsc --noEmit && \
   pnpm --dir source/dts-platform-webapp test && \
   pnpm --dir source/dts-platform-webapp test:contracts && \
   pnpm --dir source/dts-platform-webapp build
   ```
3. **GitNexus 变更影响复核**：提交前执行 `node .gitnexus/run.cjs detect-changes --scope all --repo .`，确认无未覆盖的高危回归。

### 阶段 2：远程鲲鹏（ARM64 `116.204.84.99`）正式构建与校验
- 在远程确认分支 `v2.2.4` 干净且 `git merge --ff-only origin/v2.2.4` 后 `HEAD` 与本机已推送 SHA 一致；
- 通过仓库正式构建入口严格按 `imgversion.conf` 构建受影响服务镜像（`dts-ingestion`、`dts-platform-webapp` 等）；
- 在鲲鹏 ARM64 JDK 21 环境下复跑 `YonbipOpmCryptoParityTest`，验证 ARM64 平台 `SHA1PRNG` + RSA + AES 签名结果与 x86_64 100% 一致；
- 记录源码 SHA、镜像 tag、镜像 ID 与构建清单。

### 阶段 3：容器部署与运维配置核对（须经用户确认）
- 仅在用户确认后通过 `/data/dts-stack` 正式发布流程升级容器，并在 `.env` 配置受控私网白名单（仅放行目标 ERP 地址）；
- 核对容器运行镜像 ID、健康检查 `/actuator/health`、`/api/ingestion/api/auth-providers` 响应包含 `yonbipOpm`。

### 阶段 4：真实页面验收与用友 ERP 联调对账
按以下手工/半自动走查步骤逐项留存截图、脱敏请求响应与数据库查询证据至 `sprint-110/it/`：

| 用例编号 | 验收环节 | 操作与验证点 | 通过标准 |
|---|---|---|---|
| **S4-TC01** | 托管连接创建与探活 | 在【连接管理】新建 HTTP API 连接，选 `yonbipOpm`，填入用友测试凭据保存，点击“测试已保存连接” | 返回连接成功且认证通过；数据库密文存储密钥，重新编辑不回显明文 |
| **S4-TC02** | API 接入配置与小样本预览 | 在【数据接入 → 新建 API 接入】选择该连接，配置 `POST /nccloud/api/pim/bi/queryData`、Body `{}`、`recordPath=data.datas`、`responsePolicy`、`replace_snapshot`，点击“测试并预览小样本” | 页面返回 `connected=true`，预览展示真实业务明细前 5 条样本，39 个字段清晰可见 |
| **S4-TC03** | 首轮全量采集与落库核对 | 执行采集任务，查询目标表 `ods_api_erp_budget_exec_details` | `COUNT(*)` 等于接口返回的 `data.total`（Mock 场景精确为 115 条）；随机抽检 5 行 39 个字段 JSON 值与 ERP 原文一致（含中文、小数金额、`null` 字段） |
| **S4-TC04** | 二次重拉快照一致性 | 变更 1 条记录金额、删除 1 条记录、新增 1 条记录后再次执行全量任务 | `replace_snapshot` 模式下目标表精确反映最新快照，无新旧行混杂；模拟 ERP 返回 `success=false` 或断网失败时任务报错且旧快照完整保留 |
| **S4-TC05** | 扩展性验证（零代码接入新接口） | 复用同一 `yonbipOpm` 连接，新建第二个资源任务指向模拟 PBS/项目预算端点（不同路径、不同 `recordPath`、不同 `bodyTemplate`） | 无需修改任何前后端代码即可完成预览与独立表落库 |
| **S4-TC06** | 数据质量核查单归档 | 针对真实返回跑一次只读 SQL 剖析（检查主键唯一性、1:N 重复膨胀、`ct_code`/`req_dept`/计划日期/PBS 缺失率） | 生成结构化核对报告交用友与甲方确认，作为下游模型与大屏开发的前置依据 |

---

## 4. 完成标准

- [ ] Mock OPM + `example.json` 全链路集成测试（115 条 × 39 字段 + 二次快照替换 + 异常回滚）本机全绿；
- [ ] 四阶段证据（源码/测试、鲲鹏正式构建、容器部署、真实页面验收）分别归档至 `worklog/v2.2.4/sprint-110-202611-open-mdm-api/it/`。
