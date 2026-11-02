# 财务大屏（S10DC-195/196/197/198）

四张大屏按 Jira 示意图制作：蓝色渐变标题栏（筛选条件在右上方）、浅色底白卡片，只用标准组件。每个 SQL 数据源的数据库是 `{{DATABASE_ID}}`，导入时绑定目标环境的数据源；密级先写为 `INTERNAL`，导入时按实际要求确认。

| 文件 | 大屏 | 内容 | 筛选 |
|---|---|---|---|
| [s10-fin-budget-execution.json](current/s10-fin-budget-execution.json) | 预算执行看板（195） | 预算总额、已执行金额、预算执行率；重大项目序时进度与执行率；各科室执行率；执行率倒数 10 项目；明细 | 项目号、科室、重大项目 |
| [s10-fin-research-fund.json](current/s10-fin-research-fund.json) | 科研项目经费大屏（196） | 总经费、总支出、剩余经费、已结题欠拨、已收款、待收经费；渠道雷达；重大项目经费与执行；欠拨明细；在研明细 | 研制周期（年度）、研究室、重大项目 |
| [s10-fin-personal-balance.json](current/s10-fin-personal-balance.json) | 辅助余额表_个人维度（197） | 各科室借方/贷方/净余额；个人借贷明细与财务关注 | 部门、职工、科目 |
| [s10-fin-contract-balance.json](current/s10-fin-contract-balance.json) | 辅助余额表_合同维度（198） | 各科室预付/应付余额；辅助余额明细 | 部门、费用类别、合同状态 |

## 和示意图不同的地方

- **195**：
  - 示意图的“所属子课题”筛选在新 Excel 里没有对应列，改为“科室”和“重大项目”；
  - 顶部的 PJM 导航按钮去掉；
  - 背景改为白色，与其他财务大屏一致。
- **196**：
  - 示意图指标卡下的“较上期 +12.6%”没有历史期数据，改为口径说明；
  - “研制周期”筛选按年度：选某年时，显示研制周期覆盖该年的项目。
- **197**：
  - 源数据没有借方、贷方发生额，柱子改为“借方余额（个人欠款）/ 贷方余额（应付个人）/ 净余额”；
  - “财务关注”按规则判定，见模型 README；同一职工有多条科目时，取最需要关注的一条。
  - 不同科目不轧差（借款要还，不因单位欠薪而免除）；判为“大额借款”或“借款未还”且单位另欠该职工时，财务关注后附“单位另欠 X 元，可核对抵扣”，金额随筛选范围变化。客户暂无更明确的口径，2026-10-25 按此确认。
- **198**：明细表多了一列“合同状态”。

## 生成与验证

```bash
python3 build_finance_screens.py      # 写 current/*.json 与 SHA256SUMS，检查越界、重叠、未声明变量
python3 verify/run_screen_sql.py <PG 容器> <库> verify/sql-results.json current/*.json
FIXTURES=verify/sql-results.json PLAYWRIGHT_CORE=... CHROME=... DIST=... \
  node ../../demo/preview/render_previews.cjs preview current/*.json
```

- **SQL**：
  - 在一次性 PostgreSQL 17.6 上建财务模型并导入 78 行测试数据，32 条 SQL 共执行 165 次，全部成功；
  - 每条 SQL 先在全部筛选为空时执行，再把每个筛选单独设为真实选项各执行一次，最后全部筛选同时设值执行一次；
  - 结果见 [verify/sql-results.json](../../06-delivery/acceptance/finance/verify/sql-results.json)，其中只保存筛选为空时的结果。
- **预览**：
  - 用 v2.2.3 前端 `a4a23d837` 的构建产物，在 Chromium 95.0.4638.0、1920×1080 下渲染；
  - 每条查询都用上面的真实执行结果应答，4 张图没有脚本错误，也没有未应答的请求，见 [preview/render-report.json](../../06-delivery/acceptance/finance/preview/render-report.json)；
  - 从 `a4a23d837` 到当前 HEAD，大屏目录只改了草稿密级逻辑，渲染器没有变化。
- **未执行**：导入任何环境，以及登录后的真实页面验收。

![预算执行看板](../../06-delivery/acceptance/finance/preview/s10-fin-budget-execution.png)

![科研项目经费大屏](../../06-delivery/acceptance/finance/preview/s10-fin-research-fund.png)

![辅助余额表_个人维度](../../06-delivery/acceptance/finance/preview/s10-fin-personal-balance.png)

![辅助余额表_合同维度](../../06-delivery/acceptance/finance/preview/s10-fin-contract-balance.png)

## 已知限制

- **雷达图需要占位数据**：雷达图在数据返回前用 3 个占位指标渲染，因为 ECharts 遇到空指标会报错。渠道少于 3 个时，图形会退化。
- **倒数 10 项目图的 X 轴标签**：项目较多时，ECharts 会隔一个显示 X 轴标签，配置里控制不了间隔，完整名称看悬浮提示。
- **数字会随日期变化**：序时进度和项目阶段按查询当天计算，预览里的数字以 2026-10-25 为准。

## S10DC-204/205 更新

四张大屏的查询条件统一放入蓝色标题栏右上方，保留查询绑定与组件 ID。科研经费渠道雷达图改为“各渠道总经费 / 当前筛选范围全部渠道总经费 × 100%”，坐标上限 100，不截断前六个渠道；空金额合计返回 0，空结果不产生虚构渠道。图例/提示以百分比说明。本次不改模型 ZIP 或 Excel。

本段更新后的 JSON 已重新校验分支的导入契约，并在一次性 PostgreSQL 17.4 上验证全量、单项/组合筛选、7 个渠道、零金额和空结果。前文预览图片与 sql-results.json 是此前版本的证据，不能代表本次更新后的页面。正式构建、容器部署、导入后真实页面验收尚未执行。
