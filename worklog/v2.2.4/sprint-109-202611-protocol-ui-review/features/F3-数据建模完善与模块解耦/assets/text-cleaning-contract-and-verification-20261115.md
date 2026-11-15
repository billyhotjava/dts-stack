# 文本清洗当前契约与验证边界（2026-11-15）

本批只推进F3，F2由另一session维护。这里是S11/T01、S11/T04的已实现子范围，不替代共同设计，不把整Task或Feature标为完成。当前F3仍有6项IN_PROGRESS、51项DRAFT、0项DONE。

## 唯一配置与职责

原字段映射表内新增“字段清洗”一列。用户按顺序添加去两端空格、空字符串归NULL、转大写、转小写、显式默认文本；同时保留原来源、类型转换、过滤、关联、聚合和去重入口。步骤导航仍定位原表单，没有第二套算子配置或独立加工台账。清洗函数选项取现有能力接口返回的`fieldExpressionFunctions`，后端清单与静态校验使用同一函数定义；前端只编辑表达式，不执行清洗或自己计算SQL。

配置保存在原`ModelImplementation.settings.fieldExpressions`，随原实现版本与作者草稿保存。`INPUT`代表该目标字段现有`fieldMappings`所选来源；没有映射时仍按既有单来源同名映射规则处理。表达式不再复制物理来源字段，改映射后不会留下第二个旧来源。目标字段改名时迁移绑定，显式删除字段时删除对应清洗绑定。

F2继续负责文件物理拆解、贴源原值/行身份与批次提交；本批没有修改F2或在接入侧复制清洗引擎。

## 首批IR与SQL语义

```json
{
  "fieldExpressions": {
    "version": 1,
    "fields": [{
      "targetField": "customer_code",
      "expression": {
        "kind": "CALL", "function": "COALESCE",
        "arguments": [{
          "kind": "CALL", "function": "EMPTY_TO_NULL",
          "arguments": [{"kind": "CALL", "function": "TRIM", "arguments": [{"kind": "INPUT"}]}]
        }, {"kind": "LITERAL", "value": "0001"}]
      }
    }]
  }
}
```

首批输入先显式转换为TEXT，输出为TEXT，再复用原类型转换配置。仅支持以INPUT为起点的函数链；LITERAL只作为COALESCE的第二个文本参数，不支持任意多字段表达式或SQL片段。

| 函数 | 参数/结果 | NULL与空串语义 |
|---|---|---|
| `TRIM` | 一项TEXT → TEXT | 使用PostgreSQL默认trim去两端空格；NULL保持NULL，不声称去掉所有Unicode空白 |
| `EMPTY_TO_NULL` | 一项TEXT → TEXT | 仅精确空串变NULL；不会隐式trim或把“暂无/待定”改写 |
| `UPPER` / `LOWER` | 一项TEXT → TEXT | 使用目标库大小写规则；NULL保持NULL，不自动trim |
| `COALESCE` | TEXT、显式文本常量 → TEXT | 仅NULL时用常量替换；空串要不要归NULL由前序步骤明确指定 |

关联和过滤仍使用既有来源值；清洗发生在字段映射阶段，随后类型转换与去重。若需要“先清洗再过滤/聚合”的多步骤语义，当前应拆成模型，后续由S13的同一IR演进；本批不会悄悄改变既有过滤语义，也不允许清洗与聚合同模型配置。

保存与静态编译不查询业务行、不创建结构、不触发dbt运行。后端`ModelImplementationSettingsContract`校验输入后再冻结配置；`ModelFieldExpressionSupport`在原编译链内验证/生成受控表达式，`ModelImplementationSqlRenderer`渲染原STG。没有引入第二个dbt parser、作业执行器或规则台账。

## 有界与失败行为

- 仅版本1，1～200个目标字段绑定；目标字段合法、存在且不重复。
- 每个表达式最多8层函数、64个节点；默认文本最多1024个字符。先验证深度再做通用不可变复制，过深请求返回配置错误。
- 函数采用白名单与固定元数；首批不接受任意SQL/Jinja、动态来源字段或生成类输入。
- SQL常量使用PostgreSQL转义字符串并转义单引号/反斜线；含NUL或`{{`、`{%`、`{#`的文本拒绝保存/编译，避免SQL引号内仍被Jinja解释。
- 清洗和指定去重排序引用不存在的目标字段时，原后端能力规划返回`IMPLEMENTATION_FIELD_EXPRESSION_TARGET_UNKNOWN`或`IMPLEMENTATION_DEDUPLICATION_FIELD_UNKNOWN`，不会等到调度计算才发现或忽略规则。
- 客户端能力缺失时不提供新增函数；不能由当前编辑器维护的表达式保留原配置并明确显示，用户可显式清除。服务端仍为能力和参数合法性的最终校验方。
- 未新增生产catch/重试/降级；来源权限拒绝沿原调用链传播。6项原单元夹具失败通过补齐`sourceScope`注入修复，并新增授权拒绝传播验证，没有放宽生产权限。

## 实际证据与剩余工作

[本批验证记录](../../../it/f3-modeling/implementation-cleaning-20261115/README.md)包含当前27个F3源码/测试文件SHA、后端88项和前端102项选择性测试、TypeScript/Biome、9组旧完整产物对比、四条实际SQL的临时表事务断言与回滚、Chrome156/Chromium95新增组件检查。浏览器使用固定样本能力清单，未连后台，不是已登录的完整产品页面验收。

当前只校验去重字段与排序配置；稳定排序字段的运行时唯一性、同优先级冲突和业务金额完整性尚未实现，不能把“配置了排序字段”称为所有数据都已确定性去重。CASE、字符串组合/正则、金额单位精度、日期容错、码表、异常行SQL分流、任意DAG、多目标、可证明扫描预算的真实预览仍待后续任务完成。

模型定义发布、结构部署、任务/运行、质量和资产的全面解耦仍未落地；本批不改变其现有事实，也不把静态校验当数据质量通过。现场千万级数据画像和性能测试、全项目回归、正式构建/交付包、部署、真实业务验收均未执行。新增文件与异常图调用边尚未形成完整GitNexus提交门禁，本批未commit/push，不用根索引报告low替代完整检查。
