# 专利批量构建来源核验修复记录（2026-11-02）

## 结论与现场证据

- 发布单 `f8a615e5-3576-4354-866d-d6e7d440c7a5`（v5）两次调度均在来源核验阶段被阻断，未提交 dbt 执行。
- 当前 r3 包为 `models/patent-dbt-model-20261101-r3-integrated.zip`，SHA256：`a6a068ef855d2e1d6fe28207ad34a1fe5fde8e22c768e63695f50319923e925d`。
- 使用现场平台镜像中的正式离线检查器，只发现 `biz_dws_patent_monthly` 一处 ERROR：月度键中的 `md5(json_build_array(...)::text)` 被建模函数白名单拒绝。
- `ModelMaterializationDispatchService.dispatchNext` 在提交调度前统一检查整批 `CandidateBuildScope`。任一模型失败会阻断该批次，因此维表、ODS 行也显示同一错误。
- 只读核对候选产物确认：日期运行时 hook 未进入此次候选依赖；现有官方 schema 宏已经受到精确内容校验。本次无需扩展宏信任或重做逆向建模。

## 修复及影响范围

- `QualitySqlScopeValidator.SecurityTablesFinder.MODEL_FUNCTIONS` 只增加 PostgreSQL 内置表达式函数 `json_build_array`，沿用现有参数 AST 遍历。
- 未声明物理表、嵌套危险函数、带 schema 的自定义函数、表函数和不支持的附加子句仍被拒绝；质量规则使用独立严格清单。
- 消费查询复用建模基础表达式清单；已纳入消费 SQL 来源解析与兼容性回归。
- GitNexus 对白名单属性未解析出调用边（UNKNOWN），不能据此认定无影响；结合实际使用点与 `modelingReadTables` 上游分析，发现 2 个直接调用者、9 个受影响符号，风险 HIGH，涉及模型预检、草稿验证、调度和离线检查。提交前的变更检测与人工 diff 均核对预期范围。
- 本次不改数仓规划、r3 模型、Excel 数据或大屏；不涉及数据库迁移、回填、API 契约和其他服务镜像。

## 验证

在远程鲲鹏开发目录、JDK 21 Maven 容器中离线执行：

```text
mvn -o -pl dts-platform -am \
  -Dtest=PatentBuildReadSetCompatibilityTest,ModelingJsonArrayReadSetTest,ModelingSqlReadSetGuardTest,ModelingIdentityFunctionReadSetTest,ModelingNowReadSetTest,QualitySqlScopeValidatorTest,QualitySqlScopeValidatorDisplayAliasTest,ModelOdsRuntimeCompatibilityTest,ModelPackageOfflineCheckTest,PatentOfflineDeliveredPackageTest,ModelMaterializationDispatchServiceTest,DbtScopedProjectServiceTest,ConsumerSqlSourceResolverTest,ConsumerSqlCompatibilityTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

- RED：新增 13 项检查，3 项按预期失败（当前包、整批候选、JSON 表达式）；根模型单独核验和安全负例通过。检查点：`97e1517885d51cbeef91398cd4702ff91b502da0`。
- GREEN：14 个测试类共 144 项通过，0 失败、0 错误、0 跳过。修复提交：`cf51f8603dcdc329b8233c00a1e4ce7c665de0bc`。
- JaCoCo：变更所在第 317 行覆盖 132 条指令，未覆盖 0；该数字仅说明变更行覆盖，不代表全模块覆盖率。
- 测试日志、XML、覆盖报告和提交前影响检测保存于开发目录 `builds/offline/patent-read-set-20261102/verification/`。

## 单服务发布与回滚计划

1. 提交并推送全部源码，在干净 `v2.2.3` 工作区核对 SHA，使用正式入口：
   `DTS_BUILD_EXPECTED_SHA=<SHA> bash builds/dts-build.sh --image dts-platform --legacy --opmanager-output <交付目录>`。
2. 名称与完整 tag 严格使用已提交 `imgversion.conf` 的 `IMAGE_DTS_PLATFORM=dts-platform:1.0.0`；核对镜像 ID、arm64、OCI revision、构建清单及发布包校验和。
3. 用本次正式镜像运行离线检查器复核同一 r3 包。此步骤不启动业务服务，不修改部署目录，不代替真实构建和页面验收。
4. 经用户确认后，按正式升级入口仅升级 `dts-platform`；先核对现场该服务的 Compose 最终镜像及持久化挂载，再重试当前发布单。核对实际 dbt 执行、关系验证及批量构建页面。
5. 回滚准备：原运行镜像 ID `sha256:24a1989f07dcb018600bf0d58a439ae76807100430bdc6dc04d1641cff6749d1`，源码 `99a77ce626b382cceec00dc3044c615f0c22b6c6`。已按正式 tag 导出 `builds/offline/patent-read-set-20261102/rollback/dts-platform-1.0.0-before.tar`，SHA256 `79d01d92ef22c271bcc352677e719d9dd95d6d11c63f2c49120b5f4ac36b902b`；已检查归档中的 tag 和配置 ID。
6. 回滚执行采用现有部署升级入口恢复该镜像并仅重建该服务；实际容器切换/回滚演练尚未执行，记为 GAP。重试构建会物化模型，不能将程序回滚等同于撤销业务表数据。

本记录证明源码修复与回归结果。正式构建与交付证据以同一提交生成的构建清单、发布清单和校验和为准；容器升级及真实页面验收必须单独记录，当前未执行。
