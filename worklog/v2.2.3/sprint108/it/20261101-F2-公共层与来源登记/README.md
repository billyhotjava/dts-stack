# F2：部门公共层与 ODS 来源登记第一批修复

日期：2026-11-01。范围：v2.2.3 前端的小范围修复；不是整个 F2 完成验收。

## 已确认的根因

现场只读排查发现，规划部（1204）的公共层记录名称为 `ods_progress_measure_v2`，幂等键为 `modeling-context:dept:1204:v1`，ID 为 `324fe76e-0dd4-4581-ada9-1e467a4cc97d`。它是被首张 ODS 来源表名误命名的部门公共层记录；物理 ODS 表是其独立来源绑定，并没有变成规划对象。

旧的来源登记弹窗首次调用 `createWarehousePlan`，将所选资产表名作为规划名称；后端统一到部门公共层幂等键时保留了这个名称。逆向导入同时列出所有可读规划并默认选择第一条，管理员因此可能进入其他部门的公共层。

## 本次改动

1. 首次登记输入源表先调用现有的部门公共层初始化接口，再独立登记并确认目录来源。已有公共层直接复用；新来源不再决定公共层名称。
2. 初始化返回不可写公共层时停止登记。已有来源保持绑定；首次登记失败后，重试沿用已初始化的公共层。
3. 逆向导入通过当前选定建模部门的 `creation-context` 获取公共层，再核对记录 ID 和所属部门。读接口不创建公共层；没有本部门公共层时不选择其他可读记录。
4. 离线开发包区域改称“部门公共层”，按部门名称展示；保留真实记录 ID。列表变化时，校验本地选择仍然有效，避免下载继续使用旧部门 ID。

本次没有重命名数据库中的历史记录，没有移动或删除模型、公共层、来源绑定，没有修改 ODS 表结构、测试数据或 dbt ZIP。历史名称通过显示层兼容；记录 ID、模型归属和引用保持原样。仅需后续重建、部署 `dts-platform-webapp` 即可应用本批代码，后端镜像和数据库迁移不在本批交付范围。

## GitNexus 与代码检查

- 修改前对 `ModelSourceInventoryDialog`、`register`、`listModelingImportContexts`、`ReverseImportOfflineKit` 做 upstream impact，单项 LOW，见本目录四份 impact 记录。
- 来源弹窗影响字段设计、加工配置，以及手工核对的逆向导入 lazy 入口；导入上下文影响逆向页面。
- 提交前 detect-changes 聚合为 MEDIUM、3 条逆向导入调用流程，见 [change-impact.txt](change-impact.txt)。其中 `resolveDefaultModelingContextId`、`SourcePageLoader` 和 `download` 是相邻 diff 行导致的映射，函数体未修改。
- 完成 `git diff --check`、四个修改文件的 Biome format 检查。测试使用 Vitest 动态发现，图中的 0 流程不代表测试覆盖为零。

## 源码、测试与静态生产构建

- 基线：`a2aecfc8affe88932f6d24bcf293e2be89ab70ec`。
- RED 检查点：`2762292c8`，旧实现复现错误，见 [unit-red.log](unit-red.log)。随后去掉两项重复源码文本断言；失败重试用例验证调用次数和成功回调，不依赖自动重载期间短暂出现的错误提示。
- 修复源码：`f7d78f16d17c62a4a22b0fba894f0346f15c650e`。
- 当前 11 文件、40 项相关测试全部通过，含 12 项新行为用例：当前部门选择/归属核对/只读/读取失败、初始化与独立登记、保留已有来源、失败重试、离线下载范围更新；同时回归原来源确认、导入初始化、重新预览、字段绑定及来源分页。见 [unit-green.log](unit-green.log)。
- 在远程开发目录、已提交干净工作区中，以既有 `node:20.17.0-alpine3.20` ARM64 镜像、禁用网络执行仓库 `npm run build`（package.json 的 TypeScript + Vite legacy 正式脚本），退出 0，Vite 1 分 51 秒。见 [生产静态构建日志](production-static-build.log) 和 [源码构建清单](source-build-manifest.json)。
- 本项是前端静态生产构建，不是 DTS 应用镜像或正式交付包。未构建、导出、部署任何应用镜像。

## 浏览器隔离检查

使用外部 Chrome 156，访问远程该次 `dist` 的 Vite preview；由于 SSH 禁止 TCP 转发，通过只读 SSH HTTP 桥接读取同一远程预览，未把本机目录当作开发或构建目录。所有 `/api/` 请求均由 Playwright 拦截模拟，禁止转发真实写入。

| 场景 | 独立预期 | 结果 |
|---|---|---|
| 历史公共层名称是 ODS 表名 | 显示“规划部公共层”，下载请求仍传原模拟公共层 ID | PASS |
| 768 宽度 | 页面无横向溢出，按钮和选择框可读；实际 scrollWidth/clientWidth 均 768 | PASS |
| 财务部尚无公共层 | 显示显式创建入口，不显示规划部离线开发包 | PASS |
| 显式创建财务部公共层 | 初始化请求传部门 1202，成功后仅显示“财务部公共层” | PASS |

检查路由：`/#/data-modeling/dimensions/reverse`。页面异常、console error、请求失败均为 0，见 [browser-evidence.json](browser-evidence.json)。

截图：[规划部桌面](planning-desktop.png)、[规划部窄屏](planning-narrow.png)、[财务部未初始化](finance-uninitialized.png)、[财务部初始化后](finance-initialized.png)。模拟的“下载成功”只验证下载目标 ID，不验证真实离线包内容。

## 分阶段结论与剩余范围

| 阶段 | 结果 |
|---|---|
| 源码 / 相关测试 | PASS：40 项 |
| 正式静态前端编译 | PASS：TypeScript + legacy Vite，ARM64 Node20 |
| 应用镜像 / 正式交付包 | NOT_RUN |
| 容器部署 | NOT_RUN |
| 真实部署页面 / 真实 ZIP 应用与构建 / 业务验收 | NOT_RUN；本次浏览器为隔离接口检查 |
| Chrome95 / HTTP 现场 / 离线现场 | NOT_RUN；legacy 目标编译不替代真实 Chrome95 验收 |

专利草稿跨部门可见性、逻辑维度与物理模型的混合目录、跨公共层重复导入的 ownership/CAS 冲突及模型构建链路仍需独立修复和实测，本批不宣称解决。ODS 兼容迁移/重建、dm 原型工作区补齐仍按 F2 原计划推进。

F2 现有 Story/Task 状态与 ODS-TC01–TC22、DM-TC01–TC24、历史 88 项页面审计结果均不改写。
