# 导入→保存往返的允许差异

用于 TC01。`s10/it/check_screens.cjs` 对 `content-index.json` 里的每张大屏执行：规范化 → 生成保存请求体 → 再规范化 → 再生成请求体。两次请求体必须完全一样；请求体和原 JSON 相比，只能出现下表的差异。清单之外的差异按缺陷处理，脚本直接失败。

清单在脚本里是 `ALLOWED_DIFF`，改清单要同时改本文档。

| 差异 | 原因 | 2026-10-28 出现的屏数（共 25） |
|---|---|---|
| `removed $.id` | 文件顶层 `id` 不进保存请求，大屏 ID 由后端生成；S1 把它另存为导入来源标识 | 25 |
| `changed $.schemaVersion` | 写成本分支前端的 `SCREEN_SCHEMA_VERSION`（1）；文件写的是 2 | 7 |
| `added $.pages` | 单页大屏保存时写空页面列表 | 25 |
| `added $.components[].dataSource.sourceType` | 从 `dataSource.type` 复制（都是 `sql`） | 8 |
| `added $.components[].config.smooth` | 折线图默认值 `true` | 2 |
| `added $.components[].config.startVariableKey` | 日期范围筛选默认变量 `dateFrom` | 2 |
| `added $.components[].config.endVariableKey` | 日期范围筛选默认变量 `dateTo` | 2 |

修复前还有一项 `removed $.globalVariables[].dependsOn`（5 张设备跟踪演示屏），是缺陷，S0-T01 已修复，不在清单里。
