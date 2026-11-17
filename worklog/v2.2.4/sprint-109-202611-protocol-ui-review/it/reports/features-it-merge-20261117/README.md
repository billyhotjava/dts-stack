# features/it 合并至 Sprint it

日期：2026-11-17。按用户指令，将 `features/it` 与 Sprint 根级 `it` 统一；本轮不修改业务代码和部署环境。

## 合并结果

- 旧目录共219个文件，其中217个与根级 `it` 的对应文件逐字节相同。保留根级原件，删除重复副本。
- 两个不同文件为 `README.md` 和 `f2-data-integration/README.md`。根级版本已包含后续更新，保持为当前有效文档；旧版本按原字节归档为下列文本快照，避免覆盖更新或把历史 NOT_RUN 状态重新当成当前结论。
- 没有仅存在于旧目录的新文件。旧目录已移除；对本 Sprint Markdown 链接的迁移前解析没有发现指向旧目录的有效入站链接，因此无需重写现有业务文档。
- 所有历史 JSON、截图、日志、XLSX 和脚本的根级原件保持原始字节；不篡改历史路径、受测 SHA 或校验和。未触及其他 session 的 F4 和 Sprint 索引修改。

| 旧文档 | 当前有效文档 | 原字节快照 |
| --- | --- | --- |
| features/it/README.md | [it/README.md](../../README.md) | [历史文本](legacy/README.md.txt) |
| features/it/f2-data-integration/README.md | [F2 测试计划](../../f2-data-integration/README.md) | [历史文本](legacy/f2-data-integration-README.md.txt) |

## 核验与恢复依据

[manifest.json](manifest.json) 保存219条源路径、目标路径、操作、源/目标 SHA256和冲突归档路径。合并前逐项确认源和目标没有被其他会话修改；合并后再次核对217个目标等于旧副本，两个历史快照等于旧文档，当前两个有效文档保持合并前摘要，旧目录不存在。

GitNexus对219个旧文件分别执行上游 impact：12项LOW，207项UNKNOWN，未出现截断。UNKNOWN不作为“无人使用”的证明；另外以对应文件内容相同、入站链接解析和现有根级副本确认迁移路径。此次是副本去重，不删除唯一实现；提交前另外执行全工作区变更分析。

需要追溯旧目录时按清单或 Git 历史读取，不恢复另一套活动测试目录。原路径出现在旧报告、历史日志和清单中属于历史证据，不表示应重新建立 `features/it`。
