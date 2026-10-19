# 2026-10-20 dbt 数据质量检查统一降为 WARN（r2）

06patch 在 2026-10-19（提交 `f8e8a5434`）把 EQP 包的全部数据质量检查统一为 WARN：数据异常只记录告警，构建继续；字段结构检查和 SQL 执行错误仍会阻止构建。本轮把 `worklog/v2.2.3/s10/it` 四个数据域的模型包对齐到同一规则，并从同一提交重新正式生成 `20261020-r2` 包。上一轮 `20261020` 包保留为历史文件。

## 降级前的测试级别

| 包 | dbt 测试总数 | 原为 ERROR | 已为 WARN | 原为 ERROR 的测试 |
|---|---|---|---|---|
| PJM | 155 | 73 | 82 | 7 个显式 `severity: error`，66 个使用 dbt 默认 ERROR |
| EQP | 47 | 11 | 36 | 4 个显式 `severity: error`（`task_no` 唯一、节点名称取值、`level_no` 非空、状态编码取值），加上节点数量检查 `test_eqp_milestone_frame_complete`，正是 06patch 降级的 5 项；另有 3 张 ODS 表 `id` 的非空和唯一共 6 项，使用默认 ERROR |
| 财务 | 83 | 83 | 0 | 75 个显式 `severity: error`，8 个使用默认 ERROR |
| 专利 | 5 | 5 | 0 | 全部使用默认 ERROR |

## 改动

- 新增 `quality_warn.py`，由两个正式生成脚本在组包后调用：
  - 每个通用测试都写上 `config: {severity: warn}`，原有参数保留；
  - 单数测试在 SQL 开头写上 `{{ config(severity='warn') }}`。
- 解析后的 manifest 里只要还有 ERROR 级测试，生成即失败。证据文件 `testSeverity` 记录降级数量和测试总数。
- 级别写在每个测试上，而不是写在 `dbt_project.yml` 里。原因是导入平台（包括 06patch）只复制包内的 YAML，不读取包里的 `dbt_project.yml`。
- 模型 SQL、宏、ODS 结构声明均未改动。ODS 首次建表及重复构建时的结构校验（`dts_schema_only`）和 SQL 执行错误，仍会阻止构建。

## 影响范围

- **包自身的隔离构建，以及任何直接执行包内测试的环境**：例如 06patch 这类把包内 YAML 复制进工作区后执行 `dbt build` 的环境。检查失败时记为 WARN，构建继续。
- **v2.2.3 平台**：导入时测试只按节点名记录为元数据，构建时不执行包内测试。用平台导入检查对比降级前后的包，可导入模型完全一致，重新导入不会显示模型变更；变化只在测试类技术节点记录的配置上。
- **降级不会修正数据**：重复编号、缺失父级、非标准节点名称或状态仍会改变下游统计。06patch 的隔离测试已给出示例：节点名称改为非标准值后统计节点从 82 降到 70；重复一条设备编号后台账从 20 行增到 27 行。

## 生成结果

在鲲鹏开发目录 `/opt/prod/s10/v2.2.3` 生成（v2.2.3 分支，工作区干净，HEAD = `bee8dacaa`）。先在同一提交运行 `FileOdsContractTest`，导出 ODS 接入契约；再用 `--package-date 20261020-r2` 运行两个正式生成脚本。输出目录为 `builds/offline/model-packages/quality-warn-20261020/`。dbt 镜像（`a2406e76…`）与 PostgreSQL 镜像都与 20261020 轮相同。

| 包 | SHA256 | 测试（降级 / 原已 WARN） | 两次 build | 业务对账 |
|---|---|---|---|---|
| pjm-dbt-model-20261020-r2-integrated.zip | `6870a52309ebd5f43a4cf050b60652610d891cdcd218f9988ca26f7019811395` | 155（73 / 82） | 155 pass, 74 success | 11 项 PASS |
| eqp-dbt-model-20261020-r2-integrated.zip | `04ea7db4e94131e6e81385a5b1ec0d4909929aed084536afb2c49ad6158f47b3` | 47（11 / 36） | 44 pass, 18 success, 3 warn | 528 项 PASS |
| finance-dbt-model-20261020-r2-integrated.zip | `7c9530b028d574c8e3872806527213fa3b2d1464ae21f33036aca918e817927e` | 83（83 / 0） | 83 pass, 28 success | 93 项 PASS |
| patent-dbt-model-20261020-r2-integrated.zip | `5a1d4d5367bca7865e99d309aac83f386672bda84d40e77b41beb613dc3cca42` | 5（5 / 0） | 5 pass, 1 success | 静态维度 PASS |

- **测试级别**：每个包解析后的 manifest 都已断言不存在 ERROR 级测试。
- **构建与对账**：结果与 20261020 包一致。样例数据下原本通过的测试仍然通过，EQP 原有的 3 个 WARN 来自刻意构造的异常样例。
- **与 20261020 包逐成员比对**：
  - 模型 SQL、宏、ODS 声明都没有变化；
  - yml 中只有测试的级别配置变了（PJM 3 个、EQP 3 个、财务 6 个、专利 1 个文件）；
  - 单数测试只多了 `config(severity='warn')`（PJM 1 个、EQP 1 个）；
  - 其余变化仅为契约、证据中的源提交和构建元数据。

## 平台侧检查

用 `bee8dacaa` 的平台代码检查：

| 包 | 离线校验（可导入 / 技术节点 / 错误） | 与 20261020 包相比的可导入模型差异 |
|---|---|---|
| PJM | 53 / 192 / 0 | 0 / 53 |
| EQP | 14 / 67 / 0 | 0 / 14 |
| 财务 | 24 / 100 / 3 | 0 / 24 |
| 专利 | 1 / 12 / 0 | 0 / 1 |

- 财务的 3 项仍是原有的构建前读表核验问题（两处 `substring … from … for` 解析误报，一处 `split_part` 不在白名单），与测试级别无关。
- 平台测试 `ModelArchiveDeliveredPackagesTest` 已改为校验四个 r2 包。

## 验证边界

- **源码/测试**：通过。新增 `test_quality_warn.py` 共 3 项；生成前已在本地用同版本 dbt 完整演练四个包。
- **正式生成/交付包**：通过。产物来自干净的已提交源码，经正式入口生成。
- **容器部署**：不涉及。没有构建或部署镜像，没有修改部署目录或运行中的数据库。
- **真实页面验收**：未执行。r2 包尚未在运行中的平台上导入或构建。
