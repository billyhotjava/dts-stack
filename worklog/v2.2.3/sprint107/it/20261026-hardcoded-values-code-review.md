# v2.2.3 第一方代码硬编码问题 Code Review

| 项 | 内容 |
|---|---|
| 日期 | 2026-10-26 |
| 分支 / 基线 | `v2.2.3`，HEAD `cfb56540ba3e1227caa7ee89223ac2e6e7703200`（2026-10-25 提交） |
| 审查对象 | 第一方源码与运行/交付配置，清单见 §2.1 |
| 方法 | 全量启发式扫描 + 高危项逐行人工核验（静态 code review） |
| 验证边界 | **未执行编译、单元测试、集成测试、构建打包、容器部署、页面验收**。本文所有结论只来自源码与配置的静态阅读，未在任何环境复现攻击或运行行为 |
| 代码改动 | 无。本次只新增本文档；工作区中他人已有的未提交改动（`worklog/v2.2.3/sprint-queue.md`、`sprint107/` 下 README、`it/f4-test-plan.md`、`features/F4-*` 等）未被修改、暂存或提交 |

---

## 1. 结论

全量扫描 4,637 个第一方文件，去噪后 5,976 条启发式命中、涉及 1,073 个文件。命中绝大多数是正常产品常量（API 路由、主题色、中文 UI 文案、魔法数），**真正需要处理的是 29 项，其中 P0 5 项、P1 7 项**：

1. **P0-1（最严重，新增发现）**：`DATA_STANDARD_ENCRYPTION_KEY` 在三个 compose 里被写死为固定值，而它同时是 PKI 登录票据 `pki_session_ticket` 和浏览器 `browser_id` Cookie 的 HMAC-SHA256 签名密钥兜底。密钥公开即可伪造任意 username/roles 的 PKI 登录票据换出正式 portal 会话，属可直接利用的身份冒用。
2. **P0-2（新增发现）**：`ForwardAuthResource` 对用户名 `opadmin` 无条件补 `ROLE_OP_ADMIN`，而该 forward-auth 正是 Traefik 保护 Airflow / analytics / OpenMetadata 的入口，与 Sprint-15 已经删除"用户名回退"的决策直接矛盾。
3. **P0-3（新增发现）**：两个 webapp 的 `koalPkiClient.ts` 写死厂商 demo `appID/token`，随交付分发。
4. **P0-4 / P0-5**：`DEFAULT_INITIAL_PASSWORD = "sa"`（Sprint-78 F1 已按 ADR-78-09 决策放弃治理）与三个入库的 `keystore.p12`（Sprint-78 F2 READY 未实施），代码事实仍在，本次重新登记。

P1 7 项集中在**交付一致性**（dbt 镜像 tag 与 `imgversion.conf` 不一致）、**默认失败开放**（数据库口令弱默认兜底、MDM 网关默认开启且默认自动建账号）和**离线可用性**（地图组件依赖外网 aliyun CDN）。

**修复优先级建议**：P0-1 → P0-2 → P0-3 属于本 Sprint 可独立 hotfix 的安全项；P1-1（镜像 tag）是交付纪律问题，应在下一次正式构建前处理；P0-4、P0-5 已有独立 worklog 条目（Sprint-78 F1/F2），需产品层面给出"维持放弃 / 恢复治理"的再决策，不建议在本次 review 中夹带。

---

## 2. 范围与方法

### 2.1 扫描范围（第一方）

| 纳入 | 说明 |
|---|---|
| `source/`（除下表排除项） | dts-admin、dts-platform、dts-ingestion、dts-analytics、dts-platform-webapp、dts-admin-webapp、dts-common、dts-session-core、dts-airflow-om |
| `services/dts-airflow/dags/`、`plugins/`、`extra/dts_runtime/`、`runner/src/` | Airflow 第一方 DAG 与运行时 |
| `services/dts-dbt/models/`、`macros/`、`rt01/` | dbt 工程第一方模型与宏 |
| `builds/`、`scripts/`、`bin/`、`opmanager/src/` | 构建与部署脚本 |
| `docker-compose-app.yml`、`docker-compose.dev.yml`、`docker-compose.legacy.yml`、`init.sh`、`imgversion.conf`、`config/mdm/mdm-gateway.yml` | 交付根配置 |

| 排除 | 原因 |
|---|---|
| `node_modules`、`.pnpm-store`、`dbt_packages`、`public/vendor` | 第三方依赖 |
| `target/`、`dist/`、`build/`、`coverage/` | 构建产物 |
| `src/test/`、`*.test.*`、`*.spec.*`、`__tests__`、`testdata`、`fixtures` | 测试代码与测试数据 |
| `worklog/` | 文档 |
| `services/dts-airflow/extra/openmetadata_managed_apis/`、`extra/metadata/` | OpenMetadata vendored 代码 |
| `src/main/resources/static/`、`locales/` | 已单独人工核验（见 P3-7），避免污染统计 |
| `source/dts-analytics-webapp/` | 该目录 5,987 个 tracked 文件中 5,985 个是 `.pnpm-store` 内容，仅 `README.md` 与 `server.mjs`（412 行）为第一方；`server.mjs` 已人工核验，只有 env 可覆盖的 `http://dts-analytics:3000` 默认值与哨兵 `http://local`，不纳入统计 |

扫描方式：`git ls-files` → 按前缀过滤 → 逐行跑 17 类正则（规则全文见附录 A）→ 输出 JSON。脚本与结果留在 `/tmp/opencode/hardcode_scan2.py`、`/tmp/opencode/hardcode_scan2.json`（临时目录，若需复现请按附录 A 重建）。

### 2.2 去噪规则

原始 38,441 条命中里，`cn-any`（任意连续中文，绝大多数是正常的中文 UI 文案）就有 28,772 条，必须剔除。最终用于统计的去噪规则是：

1. 剔除 `cn-any` 类全部命中；
2. 剔除文件名含 `lock` 的依赖锁文件；
3. 剔除 `source/*/src/main/resources/config/liquibase/changelog/*.xml`（迁移脚本，天然带表名/列名/日期）；
4. 剔除 `source/*/src/main/resources/config/audit-*.json`（审计动作/按钮目录，中文标签是其数据本身）；
5. 剔除 `source/dts-analytics/src/main/resources/project-cockpit/*.tsv`（客户样例数据，另在 P3-4 单列）。

去噪后：**5,976 条命中 / 1,073 个文件**。去噪只是统计口径，被剔除的项若本身是问题，仍按条目列入分级清单。

### 2.3 分级口径

| 级别 | 口径 | 数量 |
|---|---|---:|
| **P0** | 可被直接利用的安全问题：身份冒用、提权、仓库内私钥、公开的口令/凭据 | 5 |
| **P1** | 交付一致性、离线可用性、默认失败开放（fail-open 到弱值） | 7 |
| **P2** | 环境耦合与重复常量：同一事实多处硬编码、路径/地址写死导致漂移 | 10 |
| **P3** | 示例数据、死代码、脚手架遗留默认值 | 7 |

**不纳入缺陷**（设计常量，见 §8）：API 路由字符串与前端路径、主题色与 1920×1080 画布尺寸、中文 UI 文案与 i18n 键、分页/超时等有明确业务含义的默认数值本身（"默认值存在于某处"不构成缺陷，见 P2-5 的补充条件）、坐标与时间步长、端口号与容器内固定挂载点（作为产品约定时）。

---

## 3. 统计总览

### 3.1 模块分布（去噪后）

| 模块 | 命中数 | 说明 |
|---|---:|---|
| dts-platform-webapp | 2,600 | 其中 `screenTemplates.ts` 320 条，属示例大屏数据（P3-1） |
| dts-platform | 953 | `application.yml` 40、`IngestionTaskProxyResource` 31、`application-prod.yml` 等 |
| 部署根配置 | 703 | 三个 compose（630）+ `init.sh`（64）+ `imgversion.conf`（9） |
| dts-admin-webapp | 485 | `change-diff-viewer.tsx` 56、审批/权限视图 |
| dts-admin | 451 | `AdminApiResource.java` 119、`KeycloakApiResource` 42、`AdminUserService` 31 |
| dts-analytics | 362 | `bootstrap-default.json` 112、`ProjectCockpitService` 75 |
| dts-ingestion | 212 | `AirflowDagService` 34 |
| builds | 113 | `dts-build.sh` 33 等构建脚本 |
| services/dts-dbt | 27 | 客户业务模型（P2-10） |
| scripts/bin | 22 | |
| dts-common | 17 | |
| services/dts-airflow | 12 | 含 `dbt_task_factory.py` |
| opmanager | 10 | |
| `source/` 其他 | 5 | |
| `config/` | 4 | `config/mdm/mdm-gateway.yml` |
| **合计** | **5,976** | |

### 3.2 类目分布（去噪后）

| 类目 | 含义 | 命中 |
|---|---|---:|
| cn-business | 含业务关键词（部门/项目/集市/角色/管理员等）的中文字面量 | 1,958 |
| magic-limit | limit/max/batch/size/threshold 等魔法数值 | 1,567 |
| schema-literal | `public`/`ods`/`dwd`/`dts_platform` 等 schema/库名 | 560 |
| abs-path | `/opt`、`/data`、`/var`、`/etc` 等绝对路径 | 447 |
| url-literal | http(s) URL | 384 |
| role-literal | `ROLE_*`/`ADMIN` 等角色字面量 | 340 |
| localhost | localhost / 127.0.0.1 / host.docker.internal | 202 |
| magic-timeout | timeout/retry/ttl 等时间魔法数 | 118 |
| date-literal | 2022–2039 的日期字面量 | 110 |
| port-literal | 3000–9999 端口字面量 | 103 |
| image-tag | `dts-*:x.y.z` 镜像 tag | 68 |
| jdbc-literal | `jdbc:` 连接串 | 39 |
| secret-literal | `password/token/secret = "…"` 形式 | 34（人工核验：真正敏感的只有 `koalPkiClient.ts` 两条 demo token，已列 P0-3；其余是密级中文标签"秘密"、SQL 编辑器 token 名、shell 变量等误报） |
| ipv4 | IPv4 地址 | 33 |
| default-credential | `password = admin/root/airflow/changeit` 等 | 8 |
| uuid-literal | UUID 字面量 | 5 |
| **合计** | | **5,976** |

客户标识专项扫描（21 个客户词根：苍穹导航、北斗信号、导航室、馨懿诚、`xycyl_flowerbiz`、`AURORA/BEACON` 等）命中 **52 行、4 个文件**，全部收敛在 P2-10 与 P3-4。

---

## 4. P0：可直接利用的安全问题

### P0-1 固定密钥被用作 PKI 登录票据与浏览器 Cookie 的签名密钥（身份冒用）

**证据**

| 位置 | 事实 |
|---|---|
| `docker-compose-app.yml:1356`、`docker-compose.dev.yml:1497`、`docker-compose.legacy.yml:540` | `DATA_STANDARD_ENCRYPTION_KEY: MDEyMzQ1Njc4OWFiY2RlZg==`（Base64 解码即 ASCII `0123456789abcdef`），**硬编码字面量，不含 `${}` 插值，`.env` 无法覆盖** |
| `init.sh` 全文 | 只生成 `DTS_INFRA_ENCRYPTION_KEY`（`:1051`）和 `DTS_ADMIN_INFRA_ENCRYPTION_KEY`（`:1055`），**不生成也不写入 `DATA_STANDARD_ENCRYPTION_KEY`**，即部署期不会被刷新 |
| `docker-compose-app.yml:1358`、`docker-compose.dev.yml:1499` | `DTS_INFRA_ENCRYPTION_KEY: ${DTS_INFRA_ENCRYPTION_KEY:-${DATA_STANDARD_ENCRYPTION_KEY:-}}` —— 该固定值同时是基础设施密钥的兜底 |
| `source/dts-platform/src/main/java/com/yuzhi/dts/platform/config/SecurityConfiguration.java:154` | `browser-cookie-signing-secret:${DATA_STANDARD_ENCRYPTION_KEY:}` |
| `source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/session/PkiSessionTicketService.java:77` | `pki-ticket.signing-secret:${DATA_STANDARD_ENCRYPTION_KEY:}` |
| `PkiSessionTicketService.java:203-211` | `resolveSigningSecret` 先 Base64 解码 → 拿到固定密钥字节 `0123456789abcdef`；`:192-200` 用它做 `HmacSHA256`；`:161-190` 的 `decodeTicket` 用 HMAC 校验票据 |
| `source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/session/PortalSessionCookieService.java:150-158` | 同一密钥对 `browser_id` Cookie 做 `HmacSHA256` 签名/校验 |
| `source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/DataStandardSettingsResource.java:87` | 数据标准附件加密同样依赖该 key |
| `source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/KeycloakAuthResource.java:568-573` | `POST /pki-session` **不做证书校验**，只凭 `pkiSessionTicketService.resolve(request, username)` 认定身份；`:598-605` 的 roles、permissions（含 `portal.manage`、`catalog.manage`）全部取自票据内的 `user` map |

**影响**

- 任何读到本仓库（或拿到交付包里 compose 文件）的人，可以自行构造 `pki_session_ticket = base64url(payload) + "." + HMAC(0123456789abcdef, payload)`，指定任意 `sub`/`roles`，调用 `/pki-session` 换取正式 portal 会话与权限。**这是完整的认证绕过**，前提是现场启用了 PKI 登录路径。
- `browser_id` Cookie 签名同理可伪造，跨现场同密钥，用户画像可跨部署拼接。
- 数据标准附件在同一固定密钥下加密，交付物里已存的附件可被任意第三方解密。

**建议**

1. `init.sh` 用既有 `generate_aes_key` 生成 `DATA_STANDARD_ENCRYPTION_KEY` 并写入 `.env`（与 `DTS_INFRA_ENCRYPTION_KEY` 同一处理方式）。
2. compose 三处改为 `${DATA_STANDARD_ENCRYPTION_KEY:?DATA_STANDARD_ENCRYPTION_KEY is required}`，去掉一切兜底。
3. `SecurityConfiguration:154`、`PkiSessionTicketService:77` 去掉 `${DATA_STANDARD_ENCRYPTION_KEY:}` 内层兜底，缺参时启动即失败（`PortalSessionCookieService` 已有 `browser_cookie_signing_secret_missing` 的失败先例，保持一致）。
4. 存量部署的轮换策略：PKI 票据 TTL 120 秒、`browser_id` 仅影响画像，均可直接失效重签；数据标准附件需双密钥过渡或确认可重新加密。
5. 补一条负向用例：用自签票据访问 `/pki-session`，预期 401。

**分级理由**：密钥公开 + 签名算法与密钥推导过程全部公开 + 消费端直接换出正式会话，构成可直接利用的越权链路，列 P0。

---

### P0-2 forward-auth 按用户名 `opadmin` 无条件提权

**证据**

```java
// source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/ForwardAuthResource.java:101-105
List<String> roles = new ArrayList<>(authorities(authentication));
// Ensure opadmin always carries ROLE_OP_ADMIN regardless of token content
if ("opadmin".equalsIgnoreCase(username) && !roles.contains("ROLE_OP_ADMIN")) {
    roles.add("ROLE_OP_ADMIN");
}
```

- 同仓库 `source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/SecurityUtils.java:177-184` 的 `isOpAdminAccount()` 注释明确写着 "the legacy `username == opadmin` username fallback was removed in Sprint-15 … was a soft-spot for any deployment that ever provisioned a non-admin account named `opadmin`" —— 两处实现互相矛盾。
- 该 forward-auth 是实际生效的入口：`docker-compose-app.yml:550`（airflow）、`:644/656/662`（analytics）、`:969`（openmetadata）都挂 `platform-forward-auth@file`。
- 账号名同时被 `TriadAccountRegistry` 配置化（`dts.security.triad-display.op-admin`，默认 `opadmin`），但这里仍写死字面量 —— 现场改名后此逻辑静默失效；反过来，任何在 Keycloak 里建出的、用户名为 `opadmin` 的账号都会自动获得运维管理员角色。

**影响**：用户名即可提权，且提权结果通过 `X-DTS-Roles` 下游注入，保护的是 Airflow、OpenMetadata、BI 这些高权限控制台。

**建议**：删除该 if 分支，完全由 `authorities(authentication)` 决定；若确需兼容历史账号，改为从 `TriadAccountRegistry` 读取配置名，并把它纳入 `TriadAccountRegistry` 的单一事实来源。补一条负向用例：token 无 `ROLE_OP_ADMIN` 但用户名 `opadmin`，forward-auth 不得返回该角色。

---

### P0-3 前端写死第三方 PKI 的 demo `appID/token`

**证据**

| 位置 | 代码 |
|---|---|
| `source/dts-platform-webapp/src/api/services/koalPkiClient.ts:491-495` | `const credentials = { appName: "ZF-App", appID: "<厂商 demo 值>", token: "<与 appID 同值>" }`（原值见源码该行，按“令牌不进文档”不在此重复） |
| `source/dts-admin-webapp/src/api/services/koalPkiClient.ts:310-315` | 同值，注释写着 `// Use the same vendor demo credentials as platform-webapp` |
| `koalPkiClient.ts:19`（platform）、`:73-74`（admin） | 默认端点 `https://127.0.0.1:16080`、`http://127.0.0.1:18080` |

调用点不是死代码：`source/dts-platform-webapp/src/pages/sys/login/login-form.tsx:235` 与 admin 侧 `login-form.tsx:233` 都会 `KoalMiddlewareClient.connect()` 走 PKI 登录。

**影响**：厂商 demo 应用凭据随交付分发到所有现场；`GLOBAL_CONFIG` 已经为端点提供了 `koalPkiEndpoints` 运行时注入通道，却没有为 `appID/token` 建同款通道。

**建议**：把 `appName/appID/token` 移到 `window.__RUNTIME_CONFIG__` 下发（与 `koalPkiEndpoints` 同构），仓库内只保留明显占位值（如 `REPLACE_ME`），缺配置时明确报"PKI 未配置"而不是静默用 demo 凭据登录。

---

### P0-4 新建用户默认口令 `sa` 且不强制改密（已有决策，登记事实）

**证据**

- `source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/user/AdminUserService.java:113`：`private static final String DEFAULT_INITIAL_PASSWORD = "sa";`
- 同文件 `:4053`：`keycloakAdminClient.resetPassword(target.getId(), DEFAULT_INITIAL_PASSWORD, false, accessToken)` —— `temporary=false`，即首登不强制修改，口令永久有效。
- 三员管理账号常量紧邻其上（`:115-119`）。

**既有决策**：Sprint-78 F1 已按 **ADR-78-09** 判定"部分现场仅企业 PKI 登录、不可本地新建用户，初始口令治理失去作用对象"，Feature 状态 ABANDONED；账本 #1/#2 保留备查（`worklog/v2.2.3/archi/sprint-78-202607-p0-security-stability-hardening/README.md`）。

**本 review 结论**：代码事实与 Sprint-78 记录一致，无新增信息。风险降级的前提是"现场确实没有本地建用户流程"这一假设，该假设目前**没有任何代码或部署层面的强制**——只要有人从 UI/API 建出本地账号，默认口令就是公开口令。

**建议（不重启 F1 决策，只补兜底）**：加一条静态检查（quality-gate 脚本或单测），断言 `DEFAULT_INITIAL_PASSWORD` 为随机生成或常量被删除，防止后续再被改弱；若未来恢复本地账号流程，按 ADR-78-01（SecureRandom + `temporary=true`）执行。

---

### P0-5 三个 `keystore.p12` 入库且口令明文 `password`（Sprint-78 F2 READY 未实施）

**证据**

| 位置 | 事实 |
|---|---|
| `source/dts-admin/src/main/resources/config/tls/keystore.p12`、`source/dts-common/src/main/resources/config/tls/keystore.p12`、`source/dts-platform/src/main/resources/config/tls/keystore.p12` | 三份 PKCS12 私钥均被 `git ls-files` 追踪（各 2,752 字节） |
| `source/dts-platform/src/main/resources/config/application-tls.yml:12-14`、`source/dts-admin/.../application-tls.yml:12-14` | `key-store: classpath:config/tls/keystore.p12`、`key-store-password: password` |
| `docker-compose-app.yml:100/621/1436` | `SPRING_PROFILES_ACTIVE: ${DTS_PROFILE:-prod}`，**默认不激活 tls profile**；TLS 由 Traefik 终止 |

**已知状态**：Sprint-78 ADR-78-04/05 已把该问题定为 P0，F2/T01 状态 READY（暂缓），账本 #7/#8/#9 记录完整，本次确认**截至 `cfb56540b` 仍未实施**（`git ls-files | grep -i keystore` 仍有三份命中）。

**影响**：`src/main/resources` 会在编译时打包进 JAR，因此私钥进了每一版交付镜像。运行期暴露面有限（tls profile 默认关闭），但仓库分发后私钥即视为已泄露，一旦现场启用 tls profile 口令 `password` 也是公开的。

**建议**：按 Sprint-78 F2/T01 执行 `git rm --cached` + 加 `.gitignore` + `application-tls.yml` 改 `SERVER_SSL_KEY_STORE` / `SERVER_SSL_KEY_STORE_PASSWORD` 环境变量注入；Git 历史按 ADR-78-04 视同已泄露，随部署期证书轮换处理。本 review 不代替该 Feature 的实施与验收。

---

## 5. P1：交付一致性、离线可用性、默认失败开放

### P1-1 `dts-dbt` 镜像 tag 三处与 `imgversion.conf` 不一致

| 位置 | 值 |
|---|---|
| `imgversion.conf:48` | `IMAGE_DBT=dts-dbt:1.10.0`（唯一依据） |
| `docker-compose.legacy.yml:1238` | `image: ${IMAGE_DBT:-dts-dbt:1.11.2}` —— 与配置不同的默认值 |
| `init.sh:1613`、`:1630` | legacy 分支兜底 `ensure_env IMAGE_DBT "dts-dbt:1.11.2"` |
| `builds/dts-build.sh:1014` | legacy 分支 `IMAGE_DTS_DBT="${IMAGE_DTS_DBT:-${IMAGE_DBT:-dts-dbt:1.11.2}}"` |

**缓解事实（需要准确说明）**：`init.sh:64-78` 的 `load_img_versions` 先 `set -a` 加载 `imgversion.conf` 并同步进 `.env`，随后 `:1612` 与 `:1617` 的判断条件里 `IMAGE_DBT == "dts-dbt:1.11.2"` 不成立，因此**走完整 init 流程时最终仍是 1.10.0**。落到 1.11.2 的路径是：绕过 `init.sh` 直接 `docker compose up`、或交付物里 `imgversion.conf` 缺失。

**影响**：绕过 init 的路径会拉取一个不在正式配置里的 tag，违反"`imgversion.conf` 是镜像命名唯一依据"的交付边界；同一批交付出现两种 dbt 镜像。

**建议**：`docker-compose.legacy.yml:1238` 与 `builds/dts-build.sh:1014`、`init.sh:1613/1630` 的兜底改为 `${IMAGE_DBT:?}` 或与 `imgversion.conf` 完全一致的值；legacy 分支若确实需要 1.11.2，应通过**提交修改 `imgversion.conf`** 来表达，而不是在三处各自兜底。

---

### P1-2 数据库与中间件口令默认值失败开放（fail-open 到弱口令）

| 位置 | 兜底值 |
|---|---|
| `docker-compose-app.yml:89`、`docker-compose.dev.yml:122` | `${PG_PWD_DTADMIN:-dts_admin}` |
| `docker-compose-app.yml:617` | `${PG_PWD_ANALYTICS:-dts_analytics}` |
| `docker-compose-app.yml:810`、`:1432` | `${PG_PWD_DTPS:-dts_platform}` |
| `docker-compose-app.yml:1164`、`docker-compose.dev.yml:1347` | `${PG_PWD_AIRFLOW:-airflow}` |
| `docker-compose-app.yml:1170` | `${PG_PWD_OPENMETADATA:-openmetadata}` |
| `docker-compose-app.yml:775/940/1371`、`docker-compose.dev.yml:950/1175/1503` | `${DTS_AIRFLOW_PASSWORD:-airflow}` |
| `docker-compose-app.yml:81`、`:1416` | `trustStorePassword=${TRUSTSTORE_PASSWORD:-changeit}` |
| `source/dts-platform/src/main/resources/config/application.yml:328` | `password: ${DTS_AIRFLOW_PASSWORD:airflow}` |
| `source/dts-admin/src/main/resources/config/application.yml:384` | `password: ${PG_PWD_BIADMIN:}`（空口令兜底） |

**缓解事实**：`init.sh:862-983` 会用 `generate_aes_key`/`SECRET` 生成随机口令并写入 `.env`，正常 init 后 `.env` 有值，兜底不会生效。

**影响**：兜底生效的条件恰恰是**最脆弱的场景**——`.env` 缺项、被手工裁剪、离线现场手工起 compose。此时系统不是"启动失败要求补配置"，而是静默用公开弱口令连库。Truststore 的 `changeit` 是 JDK 通用默认值。

**建议**：对承载业务数据的库（`dts_admin`、`dts_platform`、`dts_analytics`）与 airflow/openmetadata 改为 `${PG_PWD_XXX:?required}`；确需开发便利的场景，把弱默认只留在 `docker-compose.dev.yml`，`docker-compose-app.yml` 与 `docker-compose.legacy.yml` 走强制缺失即失败。

---

### P1-3 MDM 网关默认开启、默认自动建 Keycloak 账号，且三处上游地址不一致

| 位置 | 事实 |
|---|---|
| `source/dts-admin/src/main/resources/config/application.yml:325-327` | `auto-provision-users: ${…:true}`、`auto-provision-roles: ${…:EMPLOYEE}`、`auto-provision-enable-login: ${…:true}` |
| `config/mdm/mdm-gateway.yml:4-7` | `enabled` 默认 `true`，上述三项同样默认 `true`/`EMPLOYEE` |
| `source/dts-admin/src/main/java/com/yuzhi/dts/admin/config/MdmGatewayProperties.java:39` | 代码默认 `autoProvisionUsers = true`（`:43` `autoProvisionRoles = "EMPLOYEE"`、`:47` `autoProvisionEnableLogin = true`） |
| `MdmGatewayProperties.java:126` | upstream 默认 `http://example-mdm-upstream` |
| `application.yml:336` | upstream 默认 `http://mdm-upstream.example.com` |
| `config/mdm/mdm-gateway.yml:23` | upstream 默认 `http://localhost:28080`（`docker-compose-app.yml:88` 会 `optional:file:/opt/dts/config/mdm/mdm-gateway.yml` 导入） |
| `MdmGatewayProperties.java:20/26` | 代码默认 `storagePath = "../../data/mdm"`、`logPath = "../../logs/dts-admin/mdm-gateway.log"` 相对进程 CWD；`application.yml:323-324` 与 `config/mdm/mdm-gateway.yml:11,13` 的 env 兜底同样仍是 `../../` 相对路径（仅多套一层 `${DATA_ROOT:-…}`） |

**影响**：三个互不相同的上游默认值意味着"配置里读到的地址"取决于加载顺序，现场排查极易误判；网关默认开启 + 默认自动建用户 + 默认可启用登录，等于默认配置下导入通道一旦可达就具备账号创建能力。

**建议**：upstream 统一为一个占位符并在未配置时拒绝启动；`auto-provision-users` 默认改 `false`（或要求显式 `DTS_MDM_GATEWAY_AUTO_PROVISION_USERS=true` 才打开）；相对路径改为 `${DATA_ROOT:-/opt/dts}/mdm` 形式的绝对兜底。

---

### P1-4 地图组件依赖外网 CDN，离线现场不可用

**证据**：`source/dts-platform-webapp/src/analytics/pages/screens/renderers/shared/geoJsonCache.ts:7-8` 与 `:13-46` 共 36 条硬编码 URL，全部指向 `https://geo.datav.aliyun.com/areas_v3/bound/...`（中国全图、世界地图、34 个省级/直辖市/特别行政区边界）。

**影响**：离线交付现场地图类大屏渲染空白或长时间挂起，属离线可用性缺陷；同时是产品对外部站点的单点依赖。

**建议**：把 36 个 geojson 放进 webapp 静态资源（本地打包），或提供 `GEO_JSON_BASE_URL` 运行时配置并保留外网作为可选源；至少要有加载失败的降级提示。

---

### P1-5 开发机路径进入生产兜底链

| 位置 | 事实 |
|---|---|
| `source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ExternalJdbcDriverLoader.java:43-46` | 依次尝试 `/opt/dts/jdbc`、**`/opt/prod/s10/dts-stack/services/dts-platform/drivers`**、`../dts-platform/drivers`、`drivers` |
| `source/dts-platform/src/main/resources/config/application.yml:409` | `drivers-dir: /opt/dts/drivers`，**没有 `${…}` 环境变量兜底**（`load-external-drivers: true` 已默认开启） |

**影响**：`:44` 是本仓库开发机的绝对路径，被写进生产代码兜底链；若某台机器存在同路径目录会静默加载其下 JAR。`drivers-dir` 无 env 通道意味着现场换目录必须改配置文件或重新构建。

**建议**：删除开发机路径条目；`drivers-dir` 改 `${DTS_JDBC_DRIVERS_DIR:/opt/dts/drivers}`；容器内只保留配置项这一个来源，"多候选目录猜测"逻辑改为显式配置。

---

### P1-6 运行时生成的 DAG / 容器参数与宿主路径写死

| 位置 | 事实 |
|---|---|
| `source/dts-ingestion/.../etl/AirflowDagService.java:780`、`:883` | `docker_url="unix://var/run/docker.sock"`（直接操作宿主 Docker） |
| 同文件 `:791/894` | `Mount(source=ADDAX_JOB_DIR, target="/opt/addax/jobs", type="bind")` |
| 同文件 `:1193` | DAG 目录兜底 `"/opt/airflow/dags"` |
| 同文件 `:1202-1205` | Addax 作业路径兜底 `/opt/addax/jobs/job.json` |
| 同文件 `:1212` | 镜像兜底 `"dts-addax:6.0.8"`（**Java 代码里的镜像 tag**，与 `imgversion.conf:53` 当前恰好相同，但会漂移） |
| 同文件 `:1244` | 无目标库配置时兜底 `localhost:5432/postgres` |
| `services/dts-airflow/extra/dts_runtime/dbt_task_factory.py:92-100` | `docker.sock`、`dts-dbt`、`/opt/dbt`、`/run/dts-dbt-runtime` 全部模块级常量 |
| `source/dts-ingestion/src/main/resources/application.yml:90` | `image: ${IMAGE_ADDAX:dts-addax:6.0.8}`（有 env 通道，兜底与配置一致） |

**影响**：`AirflowDagService` 会把这些值序列化进 DAG Python 代码，路径或镜像变更时错误只在调度阶段暴露；`:1212` 的镜像 tag 是 `imgversion.conf` 之外的第二个来源（虽然当前值一致）。

**建议**：路径统一走 `AddaxProperties`/新增的挂载配置类（`application.yml:90` 已有 env 通道的先例）；镜像只从 `IMAGE_ADDAX` 读取，代码里不再出现具体 tag；`docker.sock` 若必须保留，写进配置项并在部署文档里显式声明该权限。

---

### P1-7 JHipster 遗留的 `localhost:8761` 配置中心与 `admin/admin` 默认口令

| 位置 | 事实 |
|---|---|
| `source/dts-platform/src/main/resources/config/application-prod.yml:27`、`:53` | `http://admin:${jhipster.registry.password}@localhost:8761/eureka/`、`…@localhost:8761/config` |
| 同文件 `:61-63` | `jdbc:postgresql://localhost:5432/dtsPlatform`、`username: dtsPlatform` |
| 同文件 `:114` | `jhipster.registry.password: admin` |
| `source/dts-admin/src/main/resources/config/application-prod.yml:27/:53/:115` | 同构 |
| `source/dts-platform/.../config/bootstrap.yml:8`、`bootstrap-prod.yml:22`、`application-dev.yml:88` | `jhipster.registry.password: admin`（admin 模块 `:8/:22/:89` 同构）。扫描中 `default-credential` 类目的 8 条命中全部在此 |
| `source/dts-platform/.../config/bootstrap-prod.yml:8,13`、`bootstrap.yml:20-21` | `spring.cloud.config.fail-fast: true`（prod）+ `uri: http://admin:${jhipster.registry.password}@localhost:8761/config` —— bootstrap 上下文在配置中心不可达时会**直接中断启动**（admin 模块 `:8/:13` 同构） |
| `docker-compose-app.yml:87/:616/:1431` | `SPRING_CLOUD_CONFIG_ENABLED: "false"` —— 部署期靠它关掉配置中心 |
| `docker-compose-app.yml:80/:610/:1415` | `EUREKA_CLIENT_ENABLED: "false"`，并由 env 覆盖数据源 |

**影响**：`spring-cloud-starter-bootstrap` 在 `pom.xml:401`（platform）与 `:336`（admin）已引入，bootstrap 上下文默认生效；当前靠 compose 的 `SPRING_CLOUD_CONFIG_ENABLED: "false"` 与 `EUREKA_CLIENT_ENABLED: "false"` 关闭，属于"未爆的默认值"。一旦有人脱离 compose 用 `--spring.profiles.active=prod` 启动（排查问题时常见），bootstrap 会以 `admin/admin` 去连 `localhost:8761` 的配置中心，`fail-fast: true` 时直接启动失败；数据源也会落到 `localhost:5432/dtsPlatform`，行为与现场部署假设完全不符。

**建议**：清理 JHipster 脚手架遗留段（`eureka`/`spring.cloud.config`/`jhipster.registry`）与 `bootstrap*.yml` 中的配置中心地址，或至少全部改为 `${...:?}` 显式要求注入；`application-dev.yml` 里的同款默认值一并清理。

---

## 6. P2：环境耦合与重复常量

### P2-1 三员/运维账号名在 5 处重复硬编码，`TriadAccountRegistry` 未被统一使用

`source/dts-admin/src/main/java/com/yuzhi/dts/admin/security/TriadAccountRegistry.java:15-18` 的类注释自己就写明"Before this registry the same data was duplicated across … Renaming a triad account in production required edits in 3+ files"。截至目前仍有：

| 位置 | 内容 |
|---|---|
| `source/dts-admin/.../web/rest/platform/PlatformDirectoryResource.java:44` | `PROTECTED_USERNAMES = Set.of("sysadmin","authadmin","auditadmin","opadmin")`，`:296` 消费 |
| `source/dts-admin/.../service/user/AdminUserService.java:115-119` | `sysadmin/authadmin/auditadmin` 展示名 + `HIDDEN_USERNAMES_IN_USERLIST` 四账号 |
| `source/dts-admin/.../web/rest/AdminApiResource.java:257-263` | `SYSTEM_ACCOUNT_DISPLAY_NAMES`（sysadmin/authadmin） |
| `source/dts-admin/.../security/AuthAuditListener.java:569-578` | `BUILTIN_LABELS` 四账号 |
| `source/dts-admin/.../web/rest/AuditEntryResource.java:466` | `Set.of("auditadmin")` 可见性范围 |

**影响**：现场按 `dts.security.triad-display.*` 改名后，以上 5 处仍按旧名生效，保护名单/隐藏名单/可见性范围全部失配。

**建议**：全部改走 `TriadAccountRegistry`，并加一条"改名配置后行为一致"的集成测试。

### P2-2 `getCurrentUserLogin().orElse("sysadmin"/"authadmin")` 9 处伪造操作者

| 位置 | 兜底 |
|---|---|
| `source/dts-admin/.../service/ChangeRequestService.java:78` | `orElse("sysadmin")` |
| `source/dts-admin/.../web/rest/WorkflowConfigResource.java:170` | `orElse("sysadmin")` |
| `source/dts-admin/.../web/rest/AdminUserResource.java:129`、`:146` | `orElse("sysadmin")` |
| `source/dts-admin/.../web/rest/AdminApiResource.java:1938`、`:1985`、`:2025` | `orElse("sysadmin")` |
| `source/dts-admin/.../web/rest/AdminApiResource.java:2143`、`:2214` | `orElse("authadmin")` |

**影响**：无认证上下文时（内部调用、异步、集成测试），变更单的 `requestedBy/decidedBy/actor` 会被记成 `sysadmin`/`authadmin`，审计归属失真；与 `TriadAccountRegistry` 的可配置账号名也不一致。

**建议**：改为抛 `IllegalStateException` 或兜底固定为 `"system"`，让审计里能看到"非交互上下文"而不是冒名。

### P2-3 单点脱敏 UUID 前后端各写一份，且替换值不一致

| 位置 | 替换 |
|---|---|
| `source/dts-admin/.../web/rest/AdminApiResource.java:6951-6960` | `SENSITIVE_KEYCLOAK_ID = "7f3868a1-9c8c-4122-b7e4-7f921a40c019"`，`raw.replace(…, "")` → **空串** |
| `source/dts-admin-webapp/src/admin/views/approval-center.tsx:352`、`:426` | `replaceAll("7f3868a1-…", "***")` → **`***`** |

**影响**：同一个敏感 ID 在前后端两处独立维护，替换结果不同（空串 vs `***`），任一处遗漏就是泄露点；该 UUID 本身也是客户环境的具体对象 ID，不应进仓库。

**建议**：把脱敏规则下沉到后端返回前统一处理，前端只做展示；配置项化该 ID，仓库内不出现客户真实 UUID。

### P2-4 dbt / Addax / Airflow 路径常量分散在 6 个文件、9 处

| 位置 | 常量 |
|---|---|
| `source/dts-platform/.../config/DbtProperties.java:9-11` | `/opt/dts/upload/dbt-config.json`、`/opt/dts/dbt`、`/opt/dts/dbt-profiles` |
| `source/dts-platform/.../service/etl/DbtDagService.java:135` | `/opt/airflow/dags` |
| `source/dts-platform/.../service/etl/DbtConfigService.java:712` | `/opt/dts/upload/dbt-config.json` |
| `source/dts-platform/.../service/etl/DbtSourceService.java:239` | `/opt/dts/dbt` |
| `source/dts-platform/.../service/governance/DbtIndicatorGenerator.java:1631` | `/opt/dts/dbt` |
| `source/dts-platform/.../service/infra/ExcelImportService.java:80-81` | `DEFAULT_BASE_DIR=/opt/airflow/dags`、`DEFAULT_CONTAINER_DIR=/opt/addax/jobs` |

**影响**：同一物理路径在 6 个文件里各写一份（共 9 处字面量），改挂载点需要同时改 Java、Python、compose；`DbtProperties` 已经是配置类，却仍有服务类绕过它写死。

**建议**：全部收敛到 `DbtProperties`（并加 env 通道），服务类只读属性。

### P2-5 前端超时/轮询/分页魔法数分散

| 位置 | 值 |
|---|---|
| `source/dts-platform-webapp/src/api/apiClient.ts:21` | `timeout: 50000` |
| `source/dts-admin-webapp/src/api/apiClient.ts:109` | `timeout: 50000`（同一常量两份） |
| `source/dts-platform-webapp/src/features/data-quality/MonitorPages.tsx:93`、`:583` | `setInterval(…, 5_000)` |
| `source/dts-platform-webapp/src/pages/data-modeling/prototype/useReverseImportInspection.ts:83`、`:121` | `1500` / `5000` 轮询 |
| `source/dts-platform-webapp/src/pages/data-modeling/prototype/useModelDeliveryStatus.ts:41` | `5000` 轮询 |
| 两个 webapp 全仓 `pageSize` | 244 处字面量（10/20/50/200 混用），仅 `adminApi.ts:42`、`audit-center.tsx:288` 抽了常量 |

**说明**：默认值本身不是缺陷（见 §8），这里列 P2 的原因是**同一语义的值被复制多份且各自维护**，后端网关超时与前端 50s 之间也没有对齐依据。

**建议**：抽 `src/config/timing.ts` / `pagination.ts` 单点定义；轮询间隔按接口语义命名（`QUALITY_MONITOR_POLL_MS` 等）。

### P2-6 `http://dts.local` 哨兵 origin 分散在 5 个文件、7 处非测试代码

`source/dts-platform-webapp/src/features/modeling/navigation/modelingReturnPath.ts:20-21`（还用于 `url.origin` 比较）、`features/modeling/navigation/warehousePlanViewModel.ts:275`、`pages/governance/standardOwnerNavigation.ts:16`、`routes/constants.ts:44`、`api/services/modelingRelationshipGraphService.ts:65`、`:69`。测试文件里的同值属正常测试基建，不计。

**影响**：哨兵值一旦调整需要改 5 个文件，漏改会造成返回路径解析不一致（`modelingReturnPath.ts:21` 的 origin 比较直接决定是否返回 undefined）。

**建议**：抽 `SENTINEL_ORIGIN` 常量单点导出。

### P2-7 行业大屏模板默认连接地址全是 `127.0.0.1`

`source/dts-analytics/.../ScreenIndustryPackResource.java:884/893/905/914`：`host=127.0.0.1`、`tcp://127.0.0.1:1883`、`opc.tcp://127.0.0.1:4840`、`jdbc:postgresql://127.0.0.1:5432/postgres`。

**影响**：现场照抄模板即指向自身容器/主机，属于会误导实施人员的默认值；建议改为显式占位（`<MQTT_HOST>`）并在保存时校验。

### P2-8 Keycloak issuer / client-secret 默认值写死

`source/dts-platform/src/main/resources/config/application.yml:197` 与 `source/dts-admin/src/main/resources/config/application.yml:197`：`issuer-uri: http://dts-keycloak:8080/realms/S10`（无 env 通道）；`:201` `client-secret: ${OAUTH2_PLATFORM_CLIENT_SECRET:internal}` / `${OAUTH2_ADMIN_CLIENT_SECRET:internal}`。

**影响**：realm 名与内部域名无法通过 env 改（换 realm 必须改配置文件）；`internal` 作为 secret 兜底出现在生产配置里。

**建议**：issuer 改 `${OIDC_ISSUER_URI:http://dts-keycloak:8080/realms/S10}`，secret 去掉弱兜底。

### P2-9 其余环境写死项（休眠但需登记）

| 位置 | 事实 |
|---|---|
| `source/dts-platform/.../config/application.yml:395-398` | `hive.enabled: false` 时仍写死 `jdbc:hive2://dts-hive:10000/default` + 空口令 |
| `source/dts-analytics/.../ExternalJdbcDriverLoader.java:43` | `/opt/dts/jdbc` 等候选路径（已并入 P1-5） |
| `opmanager/src/main/java/com/yuzhi/dts/opmanager/config/OpManagerProperties.java:11-15` | 默认 `/opt/dts-opmanager/data`、`/opt/dts-opmanager/packages`、`/opt/dts-stack`（`@ConfigurationProperties` 可覆盖，风险较低） |
| `source/dts-ingestion/.../SqlFieldNameResolver.java:328-363` | 中文"专利名称（中文）/部门/专利权人"→列名的同义词映射写死在 Java 里，新增业务术语需改代码重编译 |
| `source/dts-analytics/.../ScreenAiGenerationService.java:96-173` | 关键词到维度/主题的判定列表硬编码（"销售/生产/设备…"、"深色/暗色…"） |

### P2-10 客户业务模型进入产品主干 dbt 工程

| 位置 | 事实 |
|---|---|
| `services/dts-dbt/models/xycyl_flowerbiz_sources.yml:4-12,45-46` | `馨懿诚绿植租摆（xycyl）报花域 ODS 源表声明`，schema `xycyl_ods`，表 `ods_ptr_mysql_p_customer` |
| `services/dts-dbt/models/xycyl_flowerbiz_schema.yml`、`xycyl_flowerbiz_stg.yml` | 同名业务域模型，`governed_package: xycyl-flowerbiz` |
| `services/dts-dbt/macros/ensure_date_helpers.sql:2` | `CREATE OR REPLACE FUNCTION public.dts_try_to_date(…)` —— schema `public` 写死在宏里 |
| `services/dts-dbt/models/pm_*.yml`、`fin_*.yml` | 同类命名（项目管理 / 财务域），共 8 个文件（`pm_*` 5 个、`fin_*` 3 个）；`models/` 目录合计 11 个 yml + 1 个 `stg/` 子目录 |

**影响**：客户专有业务命名（连同客户词根扫描命中的 4 个文件）随产品交付到其他现场；`public` schema 写死使多 schema 目标库不可用。若这些是产品演示模板应明确命名为 demo 并在交付文档标注，若是客户交付物则不应进主干。

**建议**：把客户模型移出产品主干 dbt 工程（改为可选包/示例目录），或统一改为中性 demo 命名；宏里的 schema 改用 `target.schema`。

---

## 7. P3：示例数据、死代码与脚手架遗留

### P3-1 内置大屏模板带大量示例日期与人员

| 位置 | 规模 |
|---|---|
| `source/dts-platform-webapp/src/analytics/pages/screens/screenTemplates.ts` | 3,334 行，其中 70 处日期字面量（2023 年 16、2024 年 20、2025 年 30、2026 年 4），`:554-559` 连续多条 `2024-01-30 14:32:15` 日志样例、人名与"专利数据中心"等模板文案 |
| `source/dts-platform-webapp/src/analytics/pages/screens/componentLibrary.ts` | 1,575 行 |
| `source/dts-platform-webapp/src/analytics/pages/screens/projectManagementCommandCenterTemplate.ts` | 1,331 行，含 `pmcc-tree-subprojects` 等 |

**影响**：模板本身是产品功能，示例数据可接受；问题在于样例日期会随交付年份过期（现在已是 2026 年，模板里仍有 2024 年数据），且与客户真实数据混在一起难分辨。

**建议**：样例日期改为相对当前年份生成（如 `today-1d`），或集中在单个 `sampleData.ts` 并标注"演示数据"。

### P3-2 财务套件写死 `2026-03-30`

`source/dts-platform-webapp/src/analytics/pages/screens/plugins/custom/finance-kit.manifest.json:42`（`"数据日期：2026-03-30"`）、`:51`（`defaultValue` 同值）、`plugins/custom/financeShared.tsx:241`（回退值同值）。

**建议**：改为占位或相对日期；三处同一值应共享一个常量。

### P3-3 `data-security.tsx` 硬编码演示数据，且是无引用的死页面

`source/dts-admin-webapp/src/pages/security/data-security.tsx:15-19`：`销售订单数据集 / 销售分析部 / 2024-03-18 / 128000` 等 5 条演示资产。

**核验**：`grep -rn "data-security" source/dts-admin-webapp/src`（排除文件自身）**零命中**，该页面未被任何路由或菜单引用。

**建议**：确认后删除文件；若计划上线则补路由并把数据改为接口返回。

### P3-4 `project-cockpit` 客户样例 TSV 仍打包进 JAR

`source/dts-analytics/src/main/resources/project-cockpit/{major-projects,subprojects,nodes}.tsv`，共 51 行客户词根命中，例如 `major-projects.tsv:2` `major-aurora AURORA 苍穹导航综合工程 项目 导航室 李总 A 2026-01-01 …`、`nodes.tsv` 含北斗信号增强工程、导航室/通信室/雷达室等。

**核验**：全仓（排除 worklog）无 `major-projects.tsv` / `nodes.tsv` / `subprojects.tsv` 的读取引用，`ProjectCockpitService` 的数据来自数据库；这些文件目前**只被 classpath 打包，不被代码加载**。

**建议**：删除或移入 `src/test/resources`；如果未来要用作种子数据，改名为 `demo-*.tsv` 并在文档中声明。

### P3-5 `dev-access-*` 前端兜底 token 的环境门禁不统一

| 位置 | 现状 |
|---|---|
| `source/dts-platform-webapp/src/utils/devAuthTokens.ts:1-15` | 定义 `dev-access-`/`dev-refresh-` 前缀与 `isDevFallbackAllowedHost()`（仅 `localhost`/`127.0.0.1`/`::1`/`*.local`） |
| `source/dts-platform-webapp/src/store/userStore.ts:281-286` | **三重门禁**：`VITE_DEV_LOGIN_FALLBACK=true`（默认 false）+ `import.meta.env.DEV` + 白名单域名，缺一不生效 |
| `routes/components/login-auth-guard.tsx:33/43/238`、`components/auth/session-manager.tsx:182`、`pages/sys/login/index.tsx:24/123` | 只判断 token 是否 `dev-access-` 前缀，**不判断构建模式**（`:33` 注释"Dev tokens are not JWTs; treat them as always valid"） |

**已知缓解**：Sprint-22、Sprint-36 F2/T03 已针对该机制做过治理并加了 `bypass-guard.source-contract.test.ts`、`prod-reject-bypass.e2e.ts` 回归用例（见 `worklog/v2.2.3/archi/sprint-36-202606/`），且后端不接受这类 token。

**影响**：仅剩一致性问题——前端会把任何 `dev-access-` 前缀 token 当作"永远不过期"，依赖后端拒绝作为最后一道防线。

**建议**：`isDevFallbackAccessToken` 内部加 `import.meta.env.DEV` 判断，使 `login-auth-guard`、`session-manager`、`sys/login` 三处共 6 个消费点自动获得门禁。

### P3-6 `DevDataSeeder` 受配置开关保护（登记，不构成缺陷）

`source/dts-admin/src/main/java/com/yuzhi/dts/admin/config/DevDataSeeder.java:26`：`@ConditionalOnProperty(prefix = "dts.admin.seed", name = "demo-data", havingValue = "true")`。演示数据在主代码中，但需显式开启。**建议**：保持现状，仅在默认 profile 的配置里确认不会默认 `true`。

### P3-7 静态首页仍展示 `admin/admin`

`source/dts-admin/src/main/resources/static/index.html:99`、`source/dts-platform/src/main/resources/static/index.html:99`：`<code>admin/admin</code>`。

**影响**：JHipster 默认欢迎页文案，不是可执行凭据，但会给现场造成"默认凭据是 admin/admin"的错误印象（真实 Keycloak 口令由 init 生成）。

**建议**：随脚手架页面清理一并删除。

---

## 8. 明确不纳入的问题（设计常量）

以下被扫描大量命中，经人工核验属于正常产品设计，**不作为缺陷**，在此登记以免后续重复提出：

| 类别 | 示例 | 说明 |
|---|---|---|
| API 路由与前端路径 | `/api/...`、`/screens/...` | 路由字符串是对外契约，硬编码即契约 |
| 主题色与画布尺寸 | 主题色值、1920×1080 | 大屏产品的固定规格 |
| 中文 UI 文案 | "系统管理员"、"数据标准" | i18n 文案本身；只在"同一实体多处定义"时才升级（见 P2-1） |
| 端口号与容器内固定挂载点 | `5432`、`/opt/dts/upload` | 容器编排层面的既定约定，且多为 compose 变量引用 |
| 数值常量（超时/分页/批次） | `timeout: 50000`、`pageSize: 20` | 默认值存在不构成缺陷；**同一值被复制多份且无单点**才列 P2-5 |
| 客户词根以外的业务关键词 | "部门"、"项目"、"集市" | 数据治理领域词汇表；只有进入产品交付的客户专属数据才列 P2-10/P3-4 |
| 测试文件内的固定值 | `*.test.ts` 里的 `http://dts.local` | 测试基建 |

---

## 9. 修复建议与排序

| 序 | 条目 | 类型 | 建议动作 | 依赖 |
|---:|---|---|---|---|
| 1 | P0-1 固定签名密钥 | hotfix | `init.sh` 生成 + compose `:?` 强制 + `@Value` 去兜底 + 自签票据负向用例 | 存量轮换策略需确认 |
| 2 | P0-2 `opadmin` 提权 | hotfix | 删除 `ForwardAuthResource:102-104` 的用户名分支，改走 `TriadAccountRegistry` | 无 |
| 3 | P0-3 PKI demo 凭据 | hotfix | `appID/token` 改运行时下发，仓库只留占位 | 需确认现场 PKI 中间件凭据通道 |
| 4 | P1-1 dbt 镜像 tag | 正式构建前 | 三处兜底统一到 `imgversion.conf`；若 legacy 需要 1.11.2，改配置并提交 | 必须在下一次正式构建前完成 |
| 5 | P1-4 外网地图 | 交付前 | geojson 本地化或提供 base URL 配置 | 离线现场验收 |
| 6 | P1-2 数据库口令兜底 | 交付前 | 业务库改 `:?` 失败开放→失败关闭；弱默认只留 dev compose | 需与 init.sh `.env` 生成顺序对齐 |
| 7 | P1-3 MDM 默认开启 | 待定 | `auto-provision` 默认 false + 统一 upstream 占位 | 需确认现场 MDM 现状 |
| 8 | P1-5 / P1-6 / P1-7 | 正式构建后 | 删开发机路径、收敛路径常量、清理 JHipster 遗留 | 可排期 |
| 9 | P2-1 / P2-2 账号名与操作者 | 排期 | 统一 `TriadAccountRegistry`，去掉 `orElse("sysadmin")` | 与改名配置能力绑定 |
| 10 | P2-3 ~ P2-10 | 排期 | 见各条建议 | 无 |
| 11 | P3-1 ~ P3-7 | 清理 | 随日常迭代清理 | 无 |
| 12 | P0-4 / P0-5 | **维持既有 worklog 条目** | 分别对应 Sprint-78 F1（ABANDONED）与 F2（READY），由产品决定是否重启，不在本次 review 夹带 | ADR-78-09 / ADR-78-04 |

---

## 附录 A：扫描规则（可复现）

扫描器：`git ls-files` → §2.1 前缀与排除过滤 → 逐行跳过空行与 `//` `#` `*` `/*` `--` `<!--` 开头的注释行 → 18 类正则匹配（其中 `win-path` 未产生任何命中，故统计里只有 17 类）。规则清单：

| 类目 | 正则要点 |
|---|---|
| `ipv4` | IPv4 字面量（`0.0.0.0`、`127.0.0.1`、`255.255.255.255` 已跳过） |
| `localhost` | `localhost`、`host.docker.internal`、`127.0.0.1` |
| `url-literal` | `https?://[A-Za-z0-9_.:\-\[\]]+` |
| `jdbc-literal` | `jdbc:[a-z0-9]+://…` |
| `secret-literal` | `(?i)(password\|passwd\|pwd\|secret\|token\|api_key\|access_key\|private_key)\s*[:=]\s*["'][^"']{1,120}["']` |
| `default-credential` | 同上，值匹配 `admin\|root\|airflow\|postgres\|internal\|dts\|123456\|changeit\|letmein` |
| `abs-path` | `/(opt\|data\|home\|root\|var\|etc\|usr\|srv\|mnt)/…` |
| `win-path` | `C:\…` |
| `date-literal` | `202x-mm-dd`（`2020-`/`2021-` 已跳过） |
| `uuid-literal` | RFC-4122 v1–v5 形态 |
| `port-literal` | `:3xxx`–`:9xxx` |
| `magic-timeout` | `(timeout\|sleep\|wait\|delay\|retry\|ttl\|lease\|expire)…= <两位数以上>` |
| `magic-limit` | `(limit\|max\|min\|batch\|page\|chunk\|size\|capacity\|threshold\|quota)…= <两位数以上>` |
| `cn-business` | 中文字符串含 `部门\|导航室\|通信室\|雷达室\|光学室\|项目\|大屏\|密级\|主题域\|数据域\|集市\|租户\|角色\|管理员` |
| `cn-any` | 连续中文（仅用于 §2.2 第 1 条剔除） |
| `role-literal` | `"ROLE_*"`、`"ADMIN"`、`"TENANT_ADMIN"`、`"DEPT_*"` 等 |
| `schema-literal` | `"ods"/"dwd"/"dws"/"ads"/"dim"/"dts_platform"/"dtsPlatform"/"public"/"default"/"hive"/"trino"` |
| `image-tag` | `dts-[a-z0-9-]+:<版本>` |

客户标识专项：21 个词根正则 OR 匹配，输出 52 行命中（见 §3.2）。

**局限（必须与结论一起读）**：

- 这是**启发式**扫描：漏报是必然的（例如拼接生成的路径、base64 后的密钥、跨方法传递的常量），本报告不声称"全量穷尽所有硬编码"。
- 去噪规则会影响统计口径：换一组规则数字会变，但 §4–§7 的 29 个条目全部经人工逐行核验，不依赖统计数字。
- 只做静态阅读，**未验证任何条目的运行期行为**：例如 P0-1 的票据伪造链路是读码推导出的，未实际构造请求复现。

---

## 附录 B：与既有 worklog 的关系

| 本报告条目 | 既有 worklog | 关系 |
|---|---|---|
| P0-4 `sa` 默认口令 | `worklog/v2.2.3/archi/sprint-78-202607-p0-security-stability-hardening/`，ADR-78-09、F1 ABANDONED、账本 #1/#2 | 重复登记，**新增信息**：确认截至 `cfb56540b` 代码事实未变，且该决策的"无本地建用户"前提没有代码层强制 |
| P0-5 `keystore.p12` | 同上，ADR-78-04/05、F2 READY（暂缓）、账本 #7/#8/#9 | 重复登记，**新增信息**：确认 F2 至今未实施（`git ls-files` 仍命中三份），并补充"三份 p12 会打包进交付 JAR"的影响面 |
| P3-5 `dev-access-*` 假 token | `worklog/v2.2.3/archi/sprint-22-202604/README.md:139`、`sprint-36-202606/features/F2-session-security-remediation/`（T03/T05 及回归测试） | 已治理，本报告只登记"3 个文件、6 个消费点门禁不统一"的一致性问题 |
| P0-1 / P0-2 / P0-3 | 无既有条目 | **本次新增** |
| P1-1 ~ P1-7、P2 全部 | 无既有条目 | **本次新增** |

---

## 附录 C：验证声明

- 本文档的全部证据来自对 `cfb56540b` 工作区文件的静态读取与正则扫描，`file:line` 均按该提交的文件行号记录。
- **基线漂移说明**：撰写本文档期间本工作区有并发提交，HEAD 已从 `cfb56540b` 前进到 `49d7f72ad`。已逐一核对 `cfb56540b..49d7f72ad` 之间 `source/`、`services/`、`builds/`、`init.sh`、`imgversion.conf`、三个 compose、`config/` 的全部变更，共 10 个文件：8 个 `src/test` 文件（本 review 扫描范围外）、`MetricNote.tsx`（未被本文引用）、`services/dts-dbt/models/xycyl_flowerbiz_sources.yml`（仅第 13 行注释里的一个 worklog 路径，位于 P2-10 引用的 `:4-12`、`:45-46` 之外，行号未位移）。因此本文所有 `file:line` 证据在新 HEAD 下依然有效；新增的 `worklog/` 变更不影响本文结论。
- **未执行**：编译、单元测试、集成测试、镜像构建、离线打包、容器部署、真实页面验收、任何攻击复现。
- **未改动**：任何业务代码、配置、构建脚本；未执行 `git add`/`git commit`/`git checkout`/`git reset`。本次唯一新增文件是本文档，工作区既有未提交改动保持原样。
- 后续若按 §9 实施修复，各条目的验收证据应另建 IT 记录，不回填到本 review 中。
