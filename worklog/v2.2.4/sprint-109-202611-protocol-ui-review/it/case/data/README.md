# 合成测试数据与独立预期

数据版本：`s109-f2-f3-cases-v1`。所有组织、编码、金额、日期及身份别名均为合成。这里只准备源数据，不插入 DTS 模型、权限、部署、批次等产品元数据；产品对象必须经真实操作创建。`expected.json` 是人工指定的业务对账值，生成器不从 DTS 编译器/执行结果反推预期。

## 数据清单和规则

| 数据组 | 文件 | 核对值及用途 |
| --- | --- | --- |
| 完整范围快照 | [10 月 v1](files/period-2026-10-v1.xlsx)、[v2](files/period-2026-10-v2.xlsx)、[v3](files/period-2026-10-v3.xlsx) | ORG_A/2026-10：A10+B20=30；A10+B25=35；仅 A10=10 |
| 保留范围/另一任务 | [11 月](files/period-2026-11.xlsx)、[另一任务](files/other-task.xlsx) | ORG_A/11 月 C40+D50=90；T-B/ORG_B Z99=99，范围更正不得影响 |
| 追加 | [追加文件](files/append-2026-10.xlsx) | E5+F7=12；基线30追加后42 |
| 多 Sheet | [多 Sheet 文件](files/multi-sheet.xlsx) | Sheet `2026-10` 两行30；`2026-11` 两行90；总120；表头均在第1行 |
| 正常零行 | [空数据文件](files/empty.xlsx)、[CSV](files/empty.csv) | 只有表头；是否允许按完整范围清空须显式选择，不能与解析失败混淆 |
| 公式缓存 | [公式文件](files/formula-input.xlsx) | Data!D2 为 SUM(E2:F2)，E2=10、F2=20，导出缓存值30；仅用于已声明缓存读取策略 |
| 清洗 | [正常原值](files/cleaning-good.xlsx)、[混合原值](files/cleaning-mixed.xlsx) | 正常5行、4个非空金额13195.00；混合9行中4条异常，见[规则](cleaning-rules.md) |
| 结构坏样本 | [缺列 CSV](files/invalid-structure.csv) | 缺 item_code/amount 等当前用例映射必需字段，必须失败而非发布空批次 |
| 去重 | [六行输入](files/dedup-input.csv) | 按明确排序保留D03/D05/D06：13+21+30=64 |
| 步骤/关联 | [顺序输入](files/step-order.csv)、[唯一维度](files/dim-code.csv)、[重复维度](files/dim-code-duplicate.csv) | 先过滤再去重=30；相反顺序=0行；重复维度用于声明多对一关系的拒绝/错误提示 |
| 数据库来源 | [种子](sql/01-seed.sql)、[双事务步骤](sql/02-incremental-and-races.sql)、[只读核对](sql/03-source-controls.sql) | 初始30；同水位迟提交后42；更晚行纳入后47；北京时间10月边界只包含id101/金额1 |
| API 来源 | [normal 第1页](api/normal-page-1.json)、其余页及 [服务](api/serve.py) | 每页2条，3页共5条，15→20；第二页失败保留旧15 |
| 状态/版本 | [事实语义样本](fact-scenarios.json)、[版本变体](model-variants.json)、[覆盖声明](coverage-contract.json) | 仅供建立真实场景或组件fixture，**不是可 POST 的产品请求体** |
| 对账/摘要 | [人工预期](expected.json)、[文件清单](manifest.json)、[Excel 内容描述](workbooks.json) | manifest 记录每份数据的字节和 SHA256；workbooks.json描述原始行与公式，不是额外业务记录 |

CSV 为 UTF-8、逗号分隔、第一行为表头。普通金额使用数值单元格；清洗样本的金额/日期故意使用业务原始文本，编码故意使用文本以保留前导零；空单元格表示正常 NULL。XLSX 不设置主键、不增加隐含业务行。源行标签不是数据库主键，也不代替产品生成的 `sourceRowRef`。

范围替换样本显式约定 `ORG_A + period` 为完整范围，业务含义仅适用于本套测试。替换本任务、按范围替换、追加须分别创建前置状态，不可混跑：

| 路径 | 前置 | 操作后总金额 | 行数 |
| --- | --- | ---: | ---: |
| 基线 | T-A十月30+十一月90；T-B99 | 219.00 | 5 |
| 替换本任务 | 基线后T-A仅导入十月v2 | 134.00 | 3 |
| 按范围v2 | 基线后仅替换ORG_A/十月 | 224.00 | 5 |
| 按范围v3 | 上行后完整v3覆盖同范围 | 199.00 | 4 |
| 追加 | 独立目标仅十月30，追加新12 | 42.00 | 4 |

## 数据库来源准备

只在为本轮创建的**隔离源数据库**运行，连接信息由执行者安全提供，不写入 Git 或报告：

```sh
psql "$S109_SOURCE_DSN" -v ON_ERROR_STOP=1 -f data/sql/01-seed.sql
psql "$S109_SOURCE_DSN" -v ON_ERROR_STOP=1 -f data/sql/03-source-controls.sql
```

命令工作目录为 `it/case`。种子在一个事务中创建 `s109_case`；若 schema 已存在会报错，不覆盖/清空已有对象。用实际受支持的来源账号授予该 schema 所需的最小读取权限，随后在接入页面配置来源。所有目标由产品创建；legacy 表仅用于隔离组件集成，不伪造其“已部署模型”身份。

双事务步骤文件开头故意 `\quit`，防止把多连接竞态误当顺序 SQL 直接执行。打开两个独立 psql 连接，复制 Session A 的 BEGIN/INSERT并保持事务，Session B插入后提交；执行一轮真实增量后，A再COMMIT并执行下一轮。保留真实提交与水位冻结证据，不以固定 sleep 猜时序。

清理前核对 schema 注释、`fixture_owner` 版本和本轮连接库，再确认没有活动测试任务。通过产品正常入口清理本轮目标和对象。来源 `s109_case` 只在确认属本轮后手动删除，脚本不自动 DROP，不动公共 schema 和其他会话数据。

## API 来源准备

在可访问的隔离测试来源主机运行标准库脚本，默认仅监听本机，不启动 Docker 或 DTS 服务：

```sh
python3 data/api/serve.py --port 18091 --slow-seconds 3
curl 'http://127.0.0.1:18091/normal?page=1'
```

从容器发起的请求不能直接使用宿主机 `127.0.0.1`。执行者按测试网络配置一个明确可达地址；确需对外监听时显式传 `--host`，仅暴露合成服务。不修改正式 Compose 或业务网络来绕过约束。结束时停止本次脚本 PID。

| 路径 | 行为 |
| --- | --- |
| `/normal?page=N` | 固定三页，金额1/2/3/4/5，合计15 |
| `/corrected?page=N` | 第五行改为10，合计20 |
| `/fail-page-2?page=N` | 正常返回更正数据第一页，第二页始终503；用于证明暂存不发布 |
| `/slow-page-2?page=N` | 第二页延迟指定秒数，其他页正常；超时阈值以产品有效配置记录 |
| `/empty?page=N` | 合法空items、total=0 |
| `/bad-json?page=N` | HTTP200但响应体非法，不能计为正常空数据 |
| `/denied?page=N` | HTTP401拒绝 |

接入配置使用实际支持的 PAGE 分页：请求参数 `page`，起点1，页面大小2；记录路径 `data.items`，总数路径 `data.total`，字段 id/org_code/period/amount。源服务固定每页2条；不猜产品 DTO 名称，以页面实际字段映射。合法超过最后一页返回空items；page只接受1～100，避免模拟服务无界分页。源服务不执行重试，产品重试次数/超时独立记录。

## 可选规模数据与再生成

默认仅生成小样本，不创建千万级文件或运行压测。需要时先确认资源/规模预算，再使用独占创建的输出路径：

```sh
python3 data/generate-scale.py --rows 10000 --output /tmp/s109-scale-10000.csv
```

每行1元，N行的独立预期为N元、N个不同编码。生成器流式写出、上限一千万行，已存在输出会失败；大量数据不纳入 Git。本例CSV不代替大XLSX、真实厂商驱动或现场容量验收。

`generate-fixtures.py` 仅重建同名合成 CSV/JSON 和摘要，不连接产品，也不重建 XLSX；XLSX已经交付，可直接上传。修改数据后须同步人工预期并重新制作/校验对应 XLSX，再刷新 manifest，不能只改 CSV 留下不一致的文件。校验过程见本目录上层的 `fixture-validation.json`，它只证明测试资产有效，不代表产品用例已运行。

无需安装 Python 第三方包即可复核本目录，校验器只读取文件并临时启动一个本机合成 HTTP 源，不连接 DTS 或数据库：

```sh
PYTHONDONTWRITEBYTECODE=1 python3 data/validate-fixtures.py
```
