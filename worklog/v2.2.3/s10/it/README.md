# S10 统一集成测试资产

本目录把项目管理、设备采购、财务及专利样例按同一测试入口组织。它是可重新生成的集成测试快照；原始生成器和历史材料保留在 `../v3`、`../v4`、`../202610`。不要手工维护两份生成资产，修改原始来源后运行 `manage.py sync`，再检查差异。

```text
it/
├── screens/
│   ├── pjm/              12 份项目管理 JSON，适配 schemaVersion 2
│   ├── eqp/              1 份设备采购 JSON，数据库 ID 为占位符
│   ├── candidates/       v5 战略总览浅色、深色候选
│   └── prototypes/       HTML 视觉原型，不能导入平台
├── testdata/
│   ├── pjm/              10 张 ODS，CSV + Excel，共 155 行
│   ├── eqp/              3 张 ODS，CSV + Excel，共 151 行
│   │   ├── templates/    客户项目1014.xlsx
│   │   └── tools/        节点计划离线转换 HTML、原打包清单、Chrome 95 证据
│   └── finance/          4 张 ODS，Excel + 从 Excel 提取的 CSV，共 58 行
└── models/
    ├── pjm/              含设备采购，77 模型 / 13 来源，匹配的 manifest/catalog
    ├── finance/          24 模型 / 4 来源，使用 reverse-import 包
    └── patent/           1 个静态维度，无 ODS 输入
```

| 业务 | 模型入口 | 测试数据 | 大屏 | 本次核验范围 |
|---|---|---|---|---|
| 项目管理 | [models/pjm](models/README.md) | [testdata/pjm](testdata/README.md) | [screens/pjm](screens/README.md) | 文件、SQL/manifest、来源字段、CSV/Excel、大屏引用表 |
| 设备采购 | 同一个 PJM 项目，含任务逐级汇总 | [testdata/eqp](testdata/README.md) | [screens/eqp](screens/README.md) | 长表源、三表数据、原始工作簿、离线转换工具校验和 |
| 财务 | [models/finance](models/README.md) | [testdata/finance](testdata/README.md) | 当前无平台 JSON | 包/源码一致性、4 份 Excel/CSV、字段及金额单位 |
| 专利 | [models/patent](models/README.md) | SQL 内静态 VALUES | 当前无大屏 | 单维度样例包；不扩充不存在的业务链路 |

项目管理与设备采购共享一个 dbt 项目，不能分别当作两个重复包导入。财务项目编号与 PJM 样例不同，不能据此演示跨域项目关联。

集成测试顺序：

1. 运行下面的静态核验，阅读 [REVIEW.md](REVIEW.md) 中未关闭的问题。
2. 在确认的测试环境建立来源映射，使用 [testdata/README.md](testdata/README.md) 指定的文件和工作表。
3. 导入匹配的模型 ZIP；按实际规划上下文完成来源、业务过程、数据集市映射，再构建模型。
4. 将大屏副本中的 `{{DATABASE_ID}}` 绑定到该测试数仓，导入 JSON，配置真实导航目标。
5. 在 Chrome 95 上逐屏验证筛选、数值、表格、导航。目录整理的静态检查不替代这些验收。

在仓库根目录执行（Python 3，仅标准库）：

```sh
python3 -B worklog/v2.2.3/s10/it/manage.py check --origins
python3 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
```

`--origins` 同时检查历史来源文件是否漂移；独立复制 `it` 到其他目录时可去掉此参数，检查快照内部一致性。重新整理仅在固定开发目录、`v2.2.3` 分支执行：

```sh
cd /opt/prod/s10/v2.2.3
python3 -B worklog/v2.2.3/s10/it/manage.py sync
python3 -B worklog/v2.2.3/s10/it/manage.py check --origins
```

[manifest.json](manifest.json) 记录每份生成资产的来源、成员路径、转换规则和 SHA256；[source-inventory.json](source-inventory.json) 记录原目录全部 732 个受 Git 管理文件的去向分类。`sourceCommit` 是读取原始资产时的源码基线，不是本目录通过正式构建或部署的证明。

本次只整理集成资产。正式交付包构建、容器部署、当前平台真实页面与客户 WPS 保存文件验收均需另行执行；既有 Chrome 95 证据仅适用于未改动的离线节点转换工具。
