# 专利离线台账与大屏

本目录以正式 Excel [9259_专利测试数据_20260204.xlsx](../../02-ingestion/patent/9259_专利测试数据_20260204.xlsx) 为输入：Sheet1 共 100 条、12 列，原文件 SHA256 为 `c08778ba818f074620d3f2ed782bb5ff0f214885236406807b28b80752bafce4`。Sheet2 只有日期列，无业务表头，不重复接入。

- [正式模型包](../../06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip)，源码提交 `5f61a71550933ff109f0814897a5b2652ced191a`。
- [当前 dbt 源码](../../03-modeling/patent/dbt/README.md)：7 个 SQL 节点、6 个可导入模型，含 1 张文件 ODS；无外部 source，无 dbt 依赖包。
- [大屏 JSON](../../05-applications/patent/current/s10-patent-overview.json)：复用既有专利大屏的指标、三列图表和三列明细布局，51 个标准组件、15 条真实查询。
- [Excel 字段映射](../../02-ingestion/patent/excel-mapping.json)、[数据画像与指标口径](../../04-quality/patent/domain-profile.md)、[验证记录](../../06-delivery/acceptance/patent/VERIFICATION.md)。

类型按用户确认的“发明、实用类型、新型、其他”四类分别统计，不合并。当前基线为申请总量 100、已授权 77、已受理未授权 23、授权占比 77%、有首次公开日 61、待核对记录 61。61 条首次公开日晚于授权日，保留原值并提示待核对，不自动修正。缺少受理日及期限规则，不计算受理超期。

## 导入顺序

1. 正式模型包经构建登记后，在逆向建模上传包，确认 PATENT 对应的目标数据域、规划映射及维度定义兼容性。
2. 构建 `ods_patent_register` 空表；按字段映射接入 Sheet1，开启自动 ID，保留来源文件、工作表和接入时间。
3. 构建下游模型；查看日期 WARN，核对 100/77/23 与四类数量。
4. 在“导入大屏”上传 JSON，选择查询数据库替换 `{{DATABASE_ID}}`，按现场要求选择密级和数据域。
5. 验证部门、类型、申请年度筛选及空结果；保存、发布、现场页面验收分别记录。

模型源码和测试在远程 `/opt/prod/s10/v2.2.3` 维护。正式包必须来自干净、已提交的 `v2.2.3` 检出，构建入口为上层 `build_other_domain_packages.py --domain patent`；构建镜像逐字读取该提交的 `imgversion.conf`。部署和重跑 init 仍需用户确认。

旧 `models/dbt_model/` 与 20260907、20261020-r2 ZIP 是历史回归输入，保留原字节，不再作为本次业务台账导入入口。
