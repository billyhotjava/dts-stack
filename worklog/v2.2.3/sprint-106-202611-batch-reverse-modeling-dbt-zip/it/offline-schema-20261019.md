# Sprint 106 离线 Schema 与规范版本实现

远程：root@116.204.84.99:/opt/prod/s10/v2.2.3；分支 v2.2.3。RED checkpoint：a2fa73253。

- 新增 dbt schema.yml 包装 Schema，模型级/列级/来源级引用均指向随包 Schema；包装 Schema 使用相对标识，避免离线解析转向 dts.local。来源 asset_key/classification 与模型级语义分开定义。
- 开发包增加 Schema 文件和 .vscode/settings.json，使用 models/**/*.yml 和 models/**/*.yaml 关联；dts_project/dts_retire 使用各自 Schema。
- 补充已由读取器支持的 snake_case 别名定义，保留 canonical properties 与 SemanticMetadata 的一致性检查。
- kit-manifest.json 与 dts_project.yml 声明 schemaVersion=1；平台检查以项目声明为准，未声明兼容 v1，较新版本仅警告。未知规则仍拒绝；警告进入归档检查结果，问题列表复用 boundedIssues，并重算 checksum。
- 核对默认模板：STG、DIMENSION/DWD、FACT/DWD、SUMMARY/DWS、APPLICATION/ADS。

影响分析：zip、parse、inspect 及 PackageConventionRules 为 LOW；zip 直接使用方是开发包导出，inspect 直接使用方是离线检查和上传检查。证据：远程 /tmp/s106-gitnexus-evidence/f1-*。

验证：首轮 28 项通过；追加真实 ZIP 警告与 checksum 断言后，相关 53 项通过，无失败或跳过。用服务器已有 jsonschema 3.2.0 在本地引用注册表中验证嵌套/别名/来源样例通过，非法模型类型与来源密级被拒绝；全程无网络。该验证不能代替 VS Code 插件实测。

正式构建/交付包：NOT_RUN；容器部署：NOT_RUN；VS Code 与真实页面：NOT_RUN。最终提交前范围检查见命令日志。

## PJM 旧版 STG 元信息兼容

实包核查发现 10 个技术节点仍用 meta.dts.modelType: STG，平台转换器已支持，但原补全 Schema 会误报。模型级原始元信息 Schema 现补充这一兼容值并说明仅用于技术节点；业务模型类型保持原有边界。离线 Python 校验 PJM 全部 63 个模型元信息，修正前 10 项枚举错误，修正后 0 错误。IDE 实机验收与正式交付仍未执行。

相关 Schema、离线开发包、归档检查共 27 项 Maven 测试通过，无跳过（/tmp/s106-stg-schema-final.log）。新增测试同时确认业务 ModelType 枚举不含 STG。
