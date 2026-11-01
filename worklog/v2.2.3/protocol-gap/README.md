# 技术协议差距复核

本目录以 `docs/req/dts.pdf` 原件为协议依据。功能源码、自动化测试、正式交付包、部署及甲方验收分别取证；不凭菜单、文件名或计划状态认定完成。

## 当前版本

- [Excel 工作簿：汇总、分类筛选、P0复核与证据索引](protocol-gap-review-20261101.xlsx)
- [2026-11-01：v6 原文回核与当前实现更新](protocol-gap-review-20261101.md)
- [原文编号核对表：85 条 CSV](protocol-clause-matrix-20261101.csv)
- [只读基线与运行证据快照](evidence/20261101-baseline.json)

v6 覆盖 37 个功能编号项、24 个其他要求、12 类技术文件及 12 条实施/交付/验收记录。状态是证据分层，不是合同完成率；一个编号项可能包含多个功能。

本轮只更新复核文档，未修改产品代码、构建、部署或执行客户业务验收。主体基线为 b2a2d62，另追加核对 2aefe8718 的审计源码增量；均未据此宣称现场验收通过。

## 历史版本

- [2026-08-29：v5 增量复核](protocol-gap-review-20260829.md)
- [2026-08-21：v4 增量复核](protocol-gap-review-20260821.md)
- [2026-06-08：v3 底稿](../archi/sprint-36-202606/assets/protocol-gap-analysis-v3.md)
- [历史缺口登记册](../archi/sprint-99-202608-protocol-compliance-gap-closure/assets/protocol-gap-register.md)

历史报告保留原样；其计数、路径和实现判断以当时基线为准，不应用来覆盖新证据。
