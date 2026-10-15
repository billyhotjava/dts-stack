# PJM 模型

先导入并构建 [ods/dbt_model](ods/dbt_model/README.md) 的 13 张 SOURCE/ODS 空表，再接入测试文件，最后导入 [pjm-dbt-model-20261014.zip](pjm-dbt-model-20261014.zip) 的 77 个下游模型。正式 ODS ZIP 名为 ods/pjm-ods-model.zip，通过根目录 ods_package.py build 生成，提交及校验和记录在 ../../ods-release.json。

既有下游包 SHA256 保持 0ce54d5f6e9288fa19a5d0a381cc9c8c3e4218f26f1199dfc9bef058b25ab8f7；使用该包内匹配的 77 节点 manifest/catalog，不使用 v4 源目录过期的 76 节点 target。dbt_model/ 是匹配解包源码，含 63 个项目管理节点、14 个设备采购节点。原包说明中的历史计数以本入口为准。

设备采购来源是 ods_eqp_project_info、ods_eqp_node_plan_import、ods_eqp_payment_plan。客户宽表“项目节点计划”先经离线工具转为“项目节点计划-导入”，再映射长表字段。

[metric-handbook.md](metric-handbook.md) 与 [metric-registry.json](metric-registry.json) 保留 93 个指标编码。预算已执行 = 预付 + 账面成本 + 应付；设备付款金额按客户万元口径，未付款缺失时先按合同减已付补算，再逐级汇总。完整设备口径来源为 ../../../202610/eqp-screen-metric-rules.md。

业务字段使用 text 保存原始值；不是在 ODS 提前强制金额和日期类型。旧版 numeric/serial 表与新结构不一致时会阻断，应在明确的测试 schema 中建立新表或另作经确认的迁移。
