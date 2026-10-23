# 财务大屏第一版（浅灰商务）

四张可导入的财务大屏 JSON，配色用[浅灰商务](../README.md)，v2.2.3 和 06patch 用同一份文件。06patch 的副本和它自己前端的预览图放在 06patch 分支的 `worklog/06patch/demo/finance/`。

这是第一版示例，还没有导入任何环境验收。验收通过后再移到 `../../finance/screens/` 正式交付。

| 导入文件 | 大屏 | 指标 | 筛选 | 主要来源表 |
|---|---|---|---|---|
| [s10-fin-own-fund-light](screens/s10-fin-own-fund-light.json) | 自有资金表 | 年初余额、本年增加、本年使用、年末余额、同比增长率（万元） | 年度（留空为最新年度） | `biz_ads_own_fund_kpi`、`biz_dws_own_fund_yearly` |
| [s10-fin-project-fund-light](screens/s10-fin-project-fund-light.json) | 项目经费表 | 总经费、总支出、剩余经费、超支金额、已收款、待收经费（万元） | 无 | `biz_ads_project_fund_kpi`、`biz_dwd_project_fund` |
| [s10-fin-aux-balance-light](screens/s10-fin-aux-balance-light.json) | 辅助余额（合同维度） | 余额合计（元）、科目数、合同数、涉及部门 | 部门；按科目 / 合同 / 费用类别搜索 | `biz_dwd_aux_balance` |
| [s10-fin-personal-balance-light](screens/s10-fin-personal-balance-light.json) | 辅助余额（个人维度） | 净余额、借方余额、贷方余额（元）、涉及职工、涉及部门 | 部门、职工；按姓名 / 部门 / 科目搜索 | `biz_dwd_aux_balance_personal` |

## 之前为什么没有财务大屏

- **只有编辑器模板，没有导入文件**：前端只内置了四个编辑器模板（`screenTemplates.ts` 中的 `fin-own-fund`、`fin-project-fund`、`fin-auxiliary-balance`、`fin-personal-balance`），没有可直接导入的 JSON。
- **配色改不了**：模板用的是 `finance-kit` 插件组件，颜色写死在 `financeShared.tsx` 里（蓝色渐变标题栏 `#2e73d6`），JSON 层面无法换配色。
- **v2.2.3 新建出来没有数据**：v2.2.3 从模板新建大屏时，会主动去掉模板里的原生 SQL（`withoutRawSqlDataSource`），新屏需要作者自己绑定数据源。06patch 会保留 SQL。
- **模板 SQL 和当前模型包对不上**：在当前财务模型包上，模板 SQL 有一部分取不到数，详见下文。

## 这一版怎么做

- **标准组件重建**：用标题、形状、指标卡、折线 / 柱 / 饼图、表格、筛选框、说明文字这些标准组件重建，版式和设备大屏一致：顶部标题加筛选，一排指标卡，中排三块，下排明细加摘要。两个分支的前端都支持这些组件。
- **配色**：用浅灰商务。主题必须是 `glacier`，原因见[配色说明](../README.md#怎么用)。
- **指标和 SQL**：取自四个模板，在 20261020-r2 财务模型包上逐条执行核对。
- **导入时要做的事**：每个数据源的数据库都写成 `{{DATABASE_ID}}`，导入时绑定目标环境的数据源。密级先写为 `INTERNAL`，导入时按实际要求确认。

### 相对模板的 SQL 修正

| 位置 | 模板的问题 | 修正 |
|---|---|---|
| 自有资金：全部指标、趋势、摘要 | 当前模型里「全部基金」的编码是 `ALL`，模板写的是 `'全部'`。5 个指标和趋势图都返回 0 行，摘要显示「暂无数据」 | 改用 `'ALL'` |
| 自有资金：年度 | 默认写死 2026，清空年度会因 `CAST('' AS INTEGER)` 报错 | 年度留空时取数据中的最新年度，选中某年时取该年 |
| 辅助余额：科目余额明细 | 先 `TO_CHAR` 再 `ORDER BY balance`，按文本排序，`432,000.00` 排在第 7 位 | 改为按数值 `base.balance` 排序 |
| 辅助余额：合同数 | `[[ AND has_contract = TRUE ]]` 是不含变量的可选段，平台怎么处理没有明确规定 | 改成普通条件 |

其他调整：
- 状态格改为「关注项 / 结果 / 说明」三列表格，去掉只用于插件着色的 tone 列；
- 三张明细表去掉 `LIMIT 8`，显示全部行；
- 排名表显示 5 到 6 行；
- 趋势图的年度转为文本作横轴；
- 「超支金额」用常规颜色，避免为 0 时显示红色。

## 验证

- **建库**：一次性 PostgreSQL 17.6 容器，用 `dts-dbt:1.11.2` 构建 `../../finance/models/current/`（20261020-r2 包按原字节展开的源码），建表和下游构建各 111 项全部通过，导入 [58 行测试数据](../../finance/testdata/README.md)。脚本见 [verify/fin-db.sh](verify/fin-db.sh)。
- **SQL 执行**：44 条 SQL 全部执行成功，结果在 [verify/sql-results.json](verify/sql-results.json)。变量取默认值：可选段在变量为空时去掉，`{{变量}}` 替换为字面量，见 [verify/run_screen_sql.py](verify/run_screen_sql.py)。
- **与 ODS 原始行核对**：辅助余额合计 2,218,800 元（17 行）；个人净余额 −65,400 元；项目总经费 / 已收款 / 待收经费为 33,600 / 16,000 / 12,600 万元。
- **模板原 SQL 对照**：同一个库上，模板原 SQL 40 条都能执行，但自有资金的 5 个指标和趋势图返回 0 行，辅助余额明细排序错误。这一版两处都已修正。
- **预览**：两个前端各渲染 4 张，SQL 都用上面的真实执行结果应答，Chromium 95.0.4638.0、1920×1080，没有脚本错误，也没有未应答请求。
  - v2.2.3：前端 `a4a23d837`，到 `dc4ba4e9c` 之间渲染相关代码没有变化；
  - 06patch：读取 116.204.25.38 正在运行的镜像 `dts-platform-webapp:1.0.0`（`sha256:022f244a…`）。
  - 构建身份和入口包哈希见 [preview/render-report.json](preview/render-report.json)。
- **未执行**：导入任何环境、登录后的真实页面验收、正式构建和部署。

## 预览（v2.2.3 前端，测试数据）

![自有资金表](preview/s10-fin-own-fund-light.png)

![项目经费表](preview/s10-fin-project-fund-light.png)

![辅助余额（合同维度）](preview/s10-fin-aux-balance-light.png)

![辅助余额（个人维度）](preview/s10-fin-personal-balance-light.png)

## 重新生成与验证

```bash
python3 build_finance_screens.py                 # 写 screens/*.json 与 screens/SHA256SUMS，并检查越界和重叠
bash verify/fin-db.sh                            # 构建机：一次性 PostgreSQL + dts-dbt 构建财务包并导入测试数据
python3 verify/run_screen_sql.py s10-fin-screen-pg fin verify/sql-results.json screens/*.json
FIXTURES=verify/sql-results.json PLAYWRIGHT_CORE=... CHROME=... DIST=... \
  node ../preview/render_previews.cjs preview screens/*.json
```

`fin-db.sh` 需要加 `--security-opt seccomp=unconfined`：构建机是 Docker 18.09，默认 seccomp 配置会拦截 PostgreSQL 17 和 dbt 镜像创建线程。用完删除容器 `s10-fin-screen-pg` 和网络 `s10-fin-screen-net`。

## 已知限制

- **年度筛选的写法未在真实平台验证**：把可选段写在 `CASE` 表达式里（`CASE WHEN TRUE [[ AND year_num = … ]] …`），本地是按平台的变量规则模拟执行的。导入后要实测「留空 / 选某年」两种情况。
- **X 轴标签会隔一个显示**：项目、部门较多时，ECharts 会自动隔一个显示 X 轴标签，配置项里控制不了间隔，完整名称看悬浮提示。
- **单位沿用模型**：辅助余额（合同、个人）是元，自有资金和项目经费是万元。
- **预览数字是测试数据**：预览里的数字来自 58 行测试数据，不是业务数据。

## 当前业务交付入口（2026-10-23）

v2.2.3 已在 [finance/screens/examples/](../../finance/screens/README.md) 提供相同字节的业务目录副本，仍为首版示例。06patch 的当前导入副本在其分支 worklog/06patch/it/finance/screens/，通过旧版正规化器输出 v1；旧版 demo/ 中的同源设计稿仍保留。因此实际交付不应再跨分支直接复制 JSON，SQL 与业务布局保持对应。
