# DTS 本机开发、远程验证与部署边界

- 本机 `v2.2.5` 开发目录为 `/opt/prod/s10/v2.2.5`（工作分支 `v2.2.5`）；`v2.2.4` 开发目录为 `/opt/prod/s10/s10-stack`（工作分支 `v2.2.4`）。代码和文档编写、静态检查、review、开发期测试（单元测试、组件/数据库集成测试、前端类型与组件测试、仓库契约脚本检查）及 `commit & push` 均在本机完成。此约定替代此前“本机只读、远程编码或把常规开发测试搬到远程执行”的做法。
- **`v2.2.5` 远程构建与部署服务器（旧鲲鹏）**：`116.204.25.38`（登录用户 `root`，用户名与密码同 `116.204.84.99`，本机已配置 SSH 密钥免密登录，目标架构 `linux/arm64`）。其开发和编译同步目录为 `/opt/s10-stack/v2.2.5`（工作分支 `v2.2.5`），纯部署目录为 `/data/dts-stack`。不在远程修改业务源码，也不把本机即可完成的单元/组件/前端测试搬到远程挤占运行内存；远程功能测试发现的问题回到本机修复、测试、提交并推送后再同步验证。
- **`v2.2.4` 远程鲲鹏构建与验证服务器**：`116.204.84.99`（登录用户 `root`，目标架构 `linux/arm64`），编译同步目录为 `/opt/prod/s10/v2.2.4`，部署目录为 `/data/dts-stack`。

- 远程验证前先确认目标分支（`v2.2.5` 或 `v2.2.4`）且工作区干净，再执行 `git fetch origin` 和 `git merge --ff-only origin/<branch>`，核对远程 `HEAD` 与本次本机已推送的目标 SHA 一致；仅 `fetch` 不代表工作区已更新。若存在未提交改动或分支分叉，先保全并处理，不得用 `reset --hard`、强制覆盖或直接复制源码绕过同步。
- 使用仓库正式入口在远程完成鲲鹏环境正式构建、打包与运行态功能测试；正式构建前再次核对分支、干净工作区和源码 SHA，不得用未提交改动产出交付包。远程产生的验证记录带上实际 SHA，回到本机归档并提交。本机测试不能替代远程鲲鹏（ARM64）构建与整栈功能验证。
- `/opt/prod/s10/v2.2.3` 及 `v2.2.3` 分支已冻结，仅作历史基线只读核对；不得在其中创建或修改 v2.2.4 文件。
- 部署目录固定为远程鲲鹏服务器上的 `/data/dts-stack`，是纯部署目录：只通过正式交付包和部署目录的 Compose/交付配置发布。一般情况下不得直接修改、复制或覆盖其中的文件（包括从新交付包中单独取出的文件），也不得在其中编译或改代码；确需变更时先修改开发目录源码并重新正式构建，部署、升级或重跑 init 前须经用户确认。
- 禁止通过 `docker cp`、容器内改代码/JAR/静态资源/依赖、`docker commit`、临时 hotfix 镜像或开发目录 bind mount 给测试容器打补丁。修复必须进入 Git，再走开发与构建目录的正式构建流程和部署目录的正式发布流程。
- 正式容器由部署目录的 Compose/交付配置管理；不得从开发目录启动另一套同用途容器。迁移现有容器前核对项目名、持久化数据和挂载，禁止为了清理镜像顺带重建或迁移运行环境。
- **DTS 镜像名称与标签必须严格匹配 `imgversion.conf`。** 所有构建、导出、打包和部署的 DTS 产物镜像，以对应分支已提交的仓库根目录 `imgversion.conf` 为唯一命名依据；镜像仓库名与完整 tag 均须逐字一致。此规则涵盖 `IMAGE_DTS_*` 应用镜像，以及 `IMAGE_DBT`、`IMAGE_AIRFLOW`、`IMAGE_ADDAX` 声明的 DTS 自有镜像；06patch 与 v2.2.3 分别读取各自分支配置，不跨分支套用标签。
- 禁止通过临时复制的版本配置、`IMGVERSION_FILE` 指向其他文件、环境变量覆盖或手写 `docker build -t` / `docker tag`，生成正式 `imgversion.conf` 未声明的 DTS 标签；禁止自行附加日期、任务号或修复后缀，也不得回退到配置外的 `:local` / `:latest` 默认标签。如需更换镜像名称或版本，先修改并提交正式 `imgversion.conf`，在干净工作区通过仓库正式入口构建。
- 构建前核对所选 DTS 镜像与正式配置一致；构建后逐项核对实际镜像 tag、镜像 ID、源码 SHA、构建清单和归档/发布清单。部署时对应 `.env`、部署版本配置及 Compose 最终解析出的镜像，必须与本次正式构建所用 `imgversion.conf` 一致；任何不一致均不得继续导出、打包或部署。只检查所选服务，保留其他现场配置；同一 tag 的不同构建仍须依靠镜像 ID 和源码 SHA 区分并保留回滚依据。
- 在线和离线测试环境必须使用同一提交对应的正式交付包和镜像；记录提交 SHA、镜像 ID/digest、版本清单及包校验和。包内包含声明的 dbt 模型路径、DAG、脚本和依赖，不依赖本机补丁、构建缓存或部署时联网补装来补齐运行功能。重打标签不等于完成一致性验证。
- 删除镜像前检查所有运行及停止容器引用、正式部署配置、构建基础镜像和离线交付依赖。仅清理已确认淘汰的镜像；禁止 `docker system prune -a`、强制删除被使用的镜像或顺带删除数据卷。
- 验证结果分别报告：源码/测试、正式构建/交付包、容器部署、真实页面验收。未执行的阶段不得宣称完成。上述路径约束优先于通用技能中的原地构建建议。
- 输出语言：回复、审查报告、进度说明和总结优先使用中文；代码、命令、路径、标识符保持原样，提交信息可沿用仓库现有英文惯例。

## 静态 Demo 与界面评审约束

- Demo 以当前版本的完整现有界面为基线，在原有页面中补齐缺失内容，最终呈现“现有完整界面 + 缺失内容补齐”的整体结果。
- 保留对应角色原有可见的完整菜单层级、页面、页签、表格字段、操作入口、抽屉/弹窗及业务流程。不得按本轮 Jira、Task 或缺口清单裁剪导航、移除已有功能区，或只展示需要修改的局部页面。
- 已有功能保持原有入口、业务对象关系和操作位置；新增字段、按钮、区块或页签优先嵌入现有页面。确需新增、合并、移动或删除菜单/页面时，先明确原因并取得用户确认，不能借原型整理自行调整产品信息架构。
- 未涉及缺口的现有页面同样属于最终 Demo 的展示范围。不得用菜单标题占位、不可点击入口或统一模板列表冒充完整页面；尚未补齐的部分逐项登记为未完成，不能隐藏或宣称完整。
- 以现有菜单配置、路由、页面组件及可取得的真实页面为依据，逐页对照“原有界面、补充内容、保留功能和最终整体效果”。颜色或组件风格相似、入口子集一致、文件数量及局部检查通过，都不能替代完整界面复核。
- 静态交互可使用明确标注的示例数据；不得因此声称后台、权限执行或业务验收完成。完整界面展示不改变原有角色可见范围或生产权限。

<!-- gitnexus:start -->
# GitNexus — Code Intelligence

This project is indexed by GitNexus as **s10-stack** (192018 symbols, 485452 relationships, 1039 execution flows).

> Index stale? Run `node .gitnexus/run.cjs analyze --index-only` from the project root — it auto-selects an available runner. No `.gitnexus/run.cjs` yet? Bootstrap with `npx`, `bunx`, or `pnpm dlx` — e.g. `bunx gitnexus@latest analyze` (npm 11 npx crash; #1939).

## Always Do

- **MUST run impact before editing.** Use `impact({target: "symbolName", direction: "upstream"})` or `node .gitnexus/run.cjs impact "symbolName" --direction upstream --repo .`; report callers, processes, and risk. Never substitute grep for graph analysis.
- **MUST analyze graph changes before committing.** Use `detect_changes({scope: "all"})` (MCP) or `node .gitnexus/run.cjs detect-changes --scope all --repo .` (CLI fallback). `partial: true` or `truncated: true` is not a clean check — a zero means unseen, not unaffected; re-run it. For regression review: `detect_changes({scope: "compare", base_ref: "main"})` or `node .gitnexus/run.cjs detect-changes --scope compare --base-ref "main" --repo .`.
- MUST warn on HIGH/CRITICAL `risk` pre-edit; never use `riskSharedAxes` to waive a HIGH/CRITICAL `risk` warning. Compare File/symbol: MCP File omits axes; Graph-RAG expands File.
- **MUST treat `risk: UNKNOWN` as unresolved, not as low.** An empty caller set is not evidence the symbol is unused — it can also mean the callers are not resolvable by the index (plain-object property access, dynamic dispatch, cross-language calls). `impact` pairs `UNKNOWN` with a `riskNote` saying so. Confirm with a text search before treating the symbol as safe to change or delete; do not proceed on the strength of a zero.
- **MUST use `query({search_query: "concept"})` for concepts/flows, `context({name: "symbolName"})` for a named symbol, or `impact` for blast radius, on read-only callers, dependencies, imports, or execution flow.** Graph first; text search only for empty/`UNKNOWN`/literals.
- For security review, `explain({target: "fileOrSymbol"})` lists taint findings (source→sink flows; needs `analyze --pdg`).

## Never Do

- NEVER edit a function, class, or method before MCP/CLI impact analysis.
- NEVER ignore HIGH or CRITICAL risk warnings from impact analysis, and never read `UNKNOWN` as an all-clear — it means the walk could not answer, which is the one verdict that requires confirming by other means.
- NEVER rename symbols with find-and-replace — use `rename` which understands the call graph.
- NEVER commit before MCP/CLI graph change analysis.

## Resources

| Resource | Use for |
| --- | --- |
| `gitnexus://repo/s10-stack/context` | Codebase overview, check index freshness |
| `gitnexus://repo/s10-stack/clusters` | All functional areas |
| `gitnexus://repo/s10-stack/processes` | All execution flows |
| `gitnexus://repo/s10-stack/process/{name}` | Step-by-step execution trace |

## CLI

| Task | Read this skill file |
| --- | --- |
| Understand architecture / "How does X work?" | `.claude/skills/gitnexus-exploring/SKILL.md` |
| Blast radius / "What breaks if I change X?" | `.claude/skills/gitnexus-impact-analysis/SKILL.md` |
| Trace bugs / "Why is X failing?" | `.claude/skills/gitnexus-debugging/SKILL.md` |
| Rename / extract / split / refactor | `.claude/skills/gitnexus-refactoring/SKILL.md` |
| Tools, resources, schema reference | `.claude/skills/gitnexus-guide/SKILL.md` |
| Index, status, clean, wiki CLI commands | `.claude/skills/gitnexus-cli/SKILL.md` |

<!-- gitnexus:end -->
