# F2 本机全量开发回归（2026-11-17）

本轮按用户要求延后 MQ、JSON、日志接入，验证数据库、API、Excel/CSV 及共享执行、取消、恢复、权限和前台运行历史。当前不能宣称全仓绿色或完整 F2 业务验收完成。

受测副本为 `/tmp/f2-full-regression-20261117`，最初从 `cc7a6ea6785a8915d9d4177def52a8aa0b6328cd` 建立，提交前快进整合其他 session 已提交的两项变更至 `d1e7261074132881565bde772903af21184bd906`，仅覆盖本会话文件；未混入其他 session 未提交的 F3 或构建工具改动。测试代码和产品修复均在本机仓库维护，再复制到验证副本。正式交付不能使用这个未提交副本构建。

## 结果

| 验证 | 结果和边界 |
| --- | --- |
| ingestion 单元/组件测试 | 888 项通过；包含真实 PostgreSQL API 分页暂存、全资源回滚、提交回执、HTTP 草稿维护及生命周期投影 |
| ingestion PostgreSQL 集成测试 | 156 项通过；覆盖真实事务、并发准入、取消和提交恢复、主键水位、文件批次与来源位置、迁移回滚和索引中断恢复 |
| 公共模块 | 45 项通过 |
| admin 单元测试及失败复查 | 同步上游后 437 项通过；首次 Docker API 不兼容和并发扫描超时已处理后重跑，没有把忽略失败的 Maven 返回码当作通过 |
| admin PostgreSQL 集成测试 | 47 项中 30 项通过、17 项报错；无本批 F2 改动的同 SHA 基线完整复现这 17 项，不能标记整仓通过 |
| platform 接入接口 | 44 项任务代理、10 项来源行代理、6 项历史文件权限检查通过；历史文件自身密级和摘要不能被当前任务低密级替代 |
| 原生 Addax 补丁 | CSV、稀疏 Excel、多 Sheet/缓存公式及 PostgreSQL 日期/严格类型入口通过；写入补丁以实际打包 JAR 为类路径执行，仍非 ARM64 正式镜像验收 |
| 前台全量 Vitest | 初轮 2655 项：2629 通过、21 失败、5 跳过；16 个失败文件在未加入本批 F2 的基线上全部复现 |
| 前台 Node 测试 | 827 项：790 通过、37 失败；37 个失败名称与基线一致，含旧源码/证据契约和测试运行边界失败 |
| 运行历史新增组件回归 | 17 项通过：固定执行 ID、重试子执行 ID、关闭后忽略迟响应、拒绝其他执行的成功响应和原有取消/质量状态 |
| 类型与兼容构建 | TypeScript 通过；`LEGACY_BROWSER_BUILD=1 pnpm build` 通过。首次 3 GiB Node 堆不足，增至 5 GiB 后完成 |
| Chrome 156 / 真 Chromium 95 | 新运行历史场景双浏览器通过：原值/空字符串、留存期内禁回收、固定编号轮询及 1366×768 / 390×844 布局。接口为明确的合成 fixture，不能当作真实后端整栈功能通过 |
| 仓库契约 | 31 项全部通过 |
| 正式 ARM64 构建/交付包、部署、整栈功能验收 | 当前记录为 NOT_RUN；后续必须 commit/push → 84.99 同 SHA → 正式构建与受控部署，不沿用旧运行实例证明本轮代码 |

整合记录见 [upstream-integration.json](full-regression-20261117/upstream-integration.json)。最终统一 Maven verify 及提交图检查的机器结果见 [verification.json](full-regression-20261117/verification.json)。截图：[Chrome 95 桌面运行历史](full-regression-20261117/chrome95/f2-history-1366x768.png)、[原值桌面](full-regression-20261117/chrome95/f2-original-row-1366x768.png)、[原值窄屏](full-regression-20261117/chrome95/f2-original-row-390x844.png)、[运行文件留存](full-regression-20261117/chrome95/f2-artifact-retention-1366x768.png)、[固定执行状态](full-regression-20261117/chrome95/f2-submitted-execution-1366x768.png)。

## 缺陷与修复

1. 草稿快照会把 paused/deleted/failed 任务显示为 draft。补充五种生命周期、详情/列表/指定修订三个读取视图的回归；只让修订投影配置，保留任务生命周期。先复现三个失败，再修复通过。
2. 外部触发成功、本地 running 提交失败时，兜底会把缺少停止协议的已发布运行误标 failed。增加已持久化开始时间判断，保留运行身份给观察器收敛；真实延迟约束触发器故障注入验证通过。
3. 并发索引构建失败会留下无效同名索引，原迁移无法重试。三个真实无效索引先复现失败，再补充归属校验、2 秒锁等待上限的清理和并发重建；回滚与重试均通过。

旧测试夹具同步到新契约：异步接口直接返回持久化执行编号；API 所有资源整批发布；原值预检使用同一次受管解密缓冲；队列等待不先占工作线程；替换写入目标互斥与追加任务并发分开验证。删除了针对已删除私有公式预检方法的两个反射测试，由原生解析及真实发布测试承接相关行为，没有放宽产品失败条件。

## 全仓既有失败

platform 最新仍有 141 个失败用例（43 assertion failures、98 errors），在纯基线按相同条件复测，失败集合完全相同，本批没有新增失败。包含建模发布/固定运行作用域、缺少 `DbtImplementationDraftRejectionAudit` 的 MVC 夹具等。前台 23 个 Vitest 失败条目（含两个加载失败）与 37 个 Node 失败名称也与基线一致。

admin 的 16 项 Spring 上下文报错由缺少审计字典签名 sidecar 的测试前提引起；另 1 项是菜单测试 15 秒超时且含未翻译占位条目断言。纯 `d1e7261074132881565bde772903af21184bd906` 基线以相同三类测试复现全部 17 项，没有关闭签名验证或放宽产品断言。

旧浏览器场景预期 `/#/explore/etl/orchestration` 重定向至接入概览，实际 URL 保持不变；纯基线浏览器同样复现。此次没有修改路由或产品信息架构来掩盖它。详细清单见 [baseline-failures.json](full-regression-20261117/baseline-failures.json)。这些结果应由对应模块继续处理，不能把整仓结果标为 PASS。

## 环境与复现

本机 Java 21、Maven 3.9.13、Node 24，独立合成 PostgreSQL fixture。Docker daemon 最低 API 为 1.40，测试显式使用 `-Dapi.version=1.44`。初轮为避免外网拉取不确定性，临时测试配置将旧 `postgres:17.4` fixture 显式映射到已缓存 PostgreSQL 17.6，Ryuk 使用已缓存 0.14.0；F6 自带的 `f6.postgres.image` 选择同一 17.6。上游 `8d77bc29c` 已将仓库夹具统一为 `postgres:17.6`，整合后的最终 ingestion verify 不再使用版本替换。没有重打任何镜像标签，没有替换 DTS 应用镜像；这是本机数据库版本的验证范围，不能等同现场或 ARM64 验收。

单测与真实数据库入口：`mvn -f source/pom.xml -pl dts-ingestion -am verify`，数据库集成通过 `DTS_F2_PG_URL/USER/PASSWORD` 指向以 `f2_` 开头的独立测试库。共用目标事务、约束和回执使用真实数据库，HTTP/外部源及平台权限消费方按测试分别使用显式 mock。

提交前按仓库 Biome 规则仅格式化本批前端文件，9 个文件有排版调整，13 个本批 TypeScript 文件排版前后编译 JavaScript 完全一致，见 [format-equivalence.json](full-regression-20261117/format-equivalence.json)。此过程不改变行为，不因此重复全量编译。GitNexus 对前端组件名/文件名未能解析调用者（UNKNOWN），已核对实际 import 和页面消费点；不把空调用图当作无影响证据。

CSS 构建扫描为 28 个文件、0 个原始 `@layer`，23 个独立 transform 声明对应 23 个负条件回退块，见 [legacy-css.json](full-regression-20261117/legacy-css.json)。原生补丁的测试依赖为固定 Addax 6.0.8 与 PostgreSQL JDBC 42.3.9；目标正式镜像仍须在 84.99 按 `imgversion.conf` 构建。

TC-F2-19（MQ）和 TC-F2-20（JSON/日志）依用户指令延后。TC-F2-21 的实时 CDC 及真实源协议、现场容量画像/性能和跨模块真实联调仍为 NOT_RUN，未从本次合成数据推断为通过。任务索引的交付/验收状态保持诚实，未批量改 DONE。

发布与回滚边界见 [F2 发布计划](../../features/F2-数据集成完善与稳定性治理/assets/release-plan.md)。
