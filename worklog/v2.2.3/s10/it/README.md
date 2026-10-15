# S10 按业务组织的集成测试资产

以业务包为一级目录，每个业务包内统一放置模型、测试数据、大屏和规划映射。设备采购属于项目管理；预算与设备付款沿用 FINANCE 数据域，财务目录与其共享同一个 FINANCE 定义。

```text
it/
├── planning/               数仓规划五类全局清单
├── pjm/
│   ├── models/             77 个下游模型；ods/ 为 13 个 ODS 结构模型
│   ├── testdata/           project-management/ 155 行；eqp/ 151 行
│   ├── screens/            current/ 13 主线；candidates/ 2 候选；prototypes/ 原型
│   └── planning/           资产到数据域、分层、过程、集市、主题的映射
├── finance/
│   ├── models/             24 个下游模型；ods/ 为 4 个 ODS 结构模型
│   ├── testdata/           4 组 CSV/Excel，58 行
│   ├── screens/            当前缺少大屏，说明占位
│   └── planning/
└── patent/
    ├── models/             1 个静态生命周期维度
    ├── testdata/           静态 VALUES，无文件接入
    ├── screens/            当前缺少大屏，说明占位
    └── planning/
```

| 业务包 | 入口 | 下游模型 / ODS 结构 | 测试行 | 大屏 JSON |
|---|---|---:|---:|---:|
| 项目管理（含设备采购） | [pjm](pjm/README.md) | 77 / 13 | 306 | 13 主线 + 2 候选 |
| 财务 | [finance](finance/README.md) | 24 / 4 | 58 | 0 |
| 专利样例 | [patent](patent/README.md) | 1 / 0 | SQL 静态值 | 0 |

合计 102 个既有 dbt 节点、17 个新增 SOURCE/ODS 结构节点，共 119 个 SQL 模型；其中包括技术节点，不能把这个数当成业务模型数。PJM 指标注册表仍为 93 项，本次没有改变业务 SQL 和指标口径。

## 使用顺序

1. 按 [planning/README.md](planning/README.md) 对照平台五个规划功能，建立规划上下文。清单是测试基线，未写入平台数据库，不能直接当作平台 API 请求。
2. 先导入本业务的 ODS 结构 ZIP，配置目标数仓/schema 并构建空表。结构包无外部 source，不要求提前手工建 ODS。
3. 刷新目标数仓采集信息。在文件接入中选择“已有模型表”，选择相应 SOURCE/ODS 模型并映射业务列，再写入测试数据。id、导入时间及追溯列由表结构和接入任务处理。
4. 将对应的既有下游 ZIP 导入，确认其 13/4 个 source 绑定到刚建立的 ODS；按规划映射完成导入和构建。两个阶段使用不同 ZIP，避免首次导入时形成“下游来源尚未建表”的依赖。
5. PJM 大屏绑定实际数据库 ID，再导入 current/ JSON，配置实际导航并验收筛选、金额、节点状态和 Chrome 95 页面表现。

ODS 包只创建空表。重复构建核验结构并保留数据；不兼容表会阻断，不自动改列或删除数据。业务字段按原始文本落地，日期、金额、布尔转换继续由 STG 完成。接入复用既有模型表时只追加，不把“全量同步”解释为清空目标表；同一文件重复接入可能产生重复业务记录，应在接入批次安排中明确处理。

ODS 结构包依赖本次平台导入支持及随包交付的 dbt 宏。旧平台不能仅靠导入新 ZIP 获得完整能力。发布只能通过正式交付包，部署需要确认。

## 验证与重建

在仓库根目录执行静态一致性及失败场景回归：

```sh
python3 -B worklog/v2.2.3/s10/it/manage.py check --origins
python3 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
```

[verification.json](verification.json) 是静态资产检查；[runtime-verification.json](runtime-verification.json) 记录隔离 PostgreSQL 上的实际建表、写入、重复构建、下游执行和选定业务数值对账。它们不代表运行中平台的页面验收。具体覆盖和缺口见 [REVIEW.md](REVIEW.md)。

原始 732 个文件保留在 ../v3、../v4、../202610。[manifest.json](manifest.json) 记录 261 份原资产的来源、转换和哈希；[source-inventory.json](source-inventory.json) 记录全部来源库存；[ods-manifest.json](ods-manifest.json) 记录新增 17 个结构模型及建表宏哈希。修改生成资产时修改来源/生成器，再执行 manage.py sync，禁止手改生成文件。

正式 ODS ZIP 入口仅允许固定开发目录、v2.2.3 分支和干净的已提交工作区：

```sh
python3 -B worklog/v2.2.3/s10/it/ods_package.py build --dbt /path/to/dbt
```

入口使用真实 dbt parse 生成 manifest，不需要连接目标库。包内包含宏、声明、SQL 和 manifest；ods-release.json 记录源提交及包 SHA256。平台和 dbt 镜像另走 builds/dts-build.sh 正式构建入口。

正式运行包核验见 [runtime-release-verification.json](runtime-release-verification.json)：构建提交 9cd27c39b，linux/amd64 离线兼容包，包含平台与 dbt 两个镜像；2567 份运行文件及镜像归档校验通过，ODS 宏与结构包一致，真实镜像 JAR 含新增导入能力。构建 DAG 由平台在派发时生成，统一工厂和生成代码均随包交付，保持环境 DAG 目录为空。容器部署、运行时现场认证及页面验收尚未执行。
