# F3 平台宏源码与交付调整

日期：2026-11-17。范围：S5/T02 加工产物及 S6 受控运行所需的平台数据物化模板；本记录不表示 F3 编码或验收全部完成。

## 已核对的原有边界

- `services/dts-dbt/macros/` 是根运行工程的宏目录。发布、升级覆盖范围由 `bin/lib/dts-runtime-files.sh` 中的平台宏白名单决定；同目录的其他文件仍归业务所有。
- `services/dts-dbt/dbt_model/macros/` 属于业务工程。根 `dbt_project.yml` 只加载 `macros/`，没有将业务宏目录整体加入运行工程。模型导入宏仍跟随不可变实现版本。
- 本次不移动已有默认宏、业务宏，不改工程的 `macro-paths`，不改变普通业务宏既有的校验及覆盖规则。

## 本次代码

1. 新增模板的唯一源码为 `services/dts-dbt/macros/dts_data_run.sql`；移除之前放在 Java `src/main/resources/dbt-runtime/` 下的源文件，SQL/Jinja 内容不变。
2. `source/dts-platform/pom.xml` 原样复制这一文件到 `target/classes/dbt-runtime/dts_data_run.sql`，随 JAR 交付；在 `prepare-package` 检查该资源存在。Java 继续读取 classpath 中固定内容，不读取可编辑工作目录。
3. 执行包使用同一相对路径 `macros/dts_data_run.sql`，不再额外生成 `_dts_managed_data_run.sql`。校验固定内容与 SHA-256；冻结工程中的不同版本不能被静默替换，需要明确重新部署。
4. 业务文件不能占用平台模板路径、重定义 `dts_data_run` 物化或 `dts_data_run_abort` 辅助宏；正常业务宏仍沿用原有处理。
5. 扩展已有发布白名单和必需文件检查。Maven 构建容器仅额外挂载这一源码文件；Docker 构建上下文仅放行这一平台文件，其他 `services/` 内容继续排除。相关容器挂载仅用于构建，不是运行容器补丁。
6. 一并将受控运行已新增的 `run-with-plan.py` 登记到既有运行文件白名单，使打包后升级流程能够安装该必需文件。

## 检查与待验证项

- 本机 `v2.2.4`：`mvn -pl dts-platform -am -Dmaven.test.skip=true -DskipTests=true compile` 通过，2026-11-17 00:23:28 +08:00；日志 `/tmp/f3-macro-source-compile.log`。
- Maven 资源复制结果与唯一源码逐字节一致，SHA-256：`5cc2e7255a70f9792233b80a255e8ae2ee14c4e37154b31ad3bf21a47a01d609`。未生成正式 JAR 或交付包。
- `bash -n` 与本次文件的 `git diff --check` 通过；POM XML 可解析。
- `ManagedDbtDataMaterializationTest` 已补充单一模板、业务目录隔离、业务覆盖拒绝及冻结版本不一致用例；`tests/test_dts_runtime_files.sh` 已补充平台文件与业务文件边界断言。遵照“全部编码完成后再运行测试”，这些测试尚未执行、测试源码尚未编译。
- GitNexus 编辑前：`DbtScopedProjectService` HIGH，27 个直接引用、58 个关联符号；构建脚本 File LOW。新加载类、Shell 函数及配置文件的查询为 UNKNOWN/未索引，已核对源码引用及构建、升级调用位置，不能将其解读为无影响。
- GitNexus `detect_changes` 对共享工作区的 all/compare 查询无 partial/truncated 标记，报告 336 个改变符号、65 个文件、17 条受影响流程、critical。此统计包括并行 F2 与已有 F3 大量未提交代码，并非本次小范围迁移的独立风险结论；证据 `/tmp/f3-macro-source-detect-0.json` 至 `-2.json`。
- 待全部编码完成后执行相关 Java/Shell 测试；正式 ARM64 构建、离线包升级与 dbt 实际执行尚未验证。
