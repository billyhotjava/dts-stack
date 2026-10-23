# 财务大屏实例（首版示例）

四张大屏与本目录的财务模型及 58 行 Excel 测试数据配套。仍属于待现场验收的示例，不把预览图当成已上线验收。

| 文件 | 内容 |
|---|---|
| [examples/s10-fin-own-fund-light.json](examples/s10-fin-own-fund-light.json) | 自有资金表：年度与资金余额、增减和趋势 |
| [examples/s10-fin-project-fund-light.json](examples/s10-fin-project-fund-light.json) | 项目经费表：总经费、执行、收款与待收 |
| [examples/s10-fin-aux-balance-light.json](examples/s10-fin-aux-balance-light.json) | 合同辅助余额：部门、合同、费用与余额 |
| [examples/s10-fin-personal-balance-light.json](examples/s10-fin-personal-balance-light.json) | 个人辅助余额：部门、职工、借贷与净额 |

全部使用标准组件和浅灰主题。已修正自有资金总计编码 `ALL`、空年度处理和辅助余额按数值排序。每个 SQL 数据源保留 `{DATABASE_ID}` 占位符。

当前业务目录副本与 ../../demo/finance/screens/ 已提交来源逐字节一致。完整生成和隔离 SQL/Chrome 95 预览证据见 [示例说明](../../demo/finance/README.md)。
