# 1107 全层模型质量检查临时放行镜像

本次基于 1107 正在运行的 dts-platform 源码提交 `643b9e5b4e0acac22ffcc3bbfe8456a172fd17ae` 构建，只交付一个 `dts-platform:1.0.0` 镜像，架构为 linux/arm64。修复代码合入 v2.2.4；镜像使用“1107 基线 + 本次修复”的独立提交，避免带入后续建模重构。实际源码提交、镜像 ID 和包校验和以交付目录的构建清单为准。

## 行为

- 默认启用 `dts.modeling.publication.quality-bypass=true`，统一适用于 ODS、维度表、DWD、DWS、ADS。
- 构建、dbt 运行及目标表核验完整成功后，点击质量检查会直接完成；不再等待资产登记任务或治理质量规则，放行依据写入原有发布单审计，标记 `MODEL_RELEASE_QUALITY_BYPASSED`。
- 已停留在 QUALITY_RUNNING 的发布单，若已有完整成功的构建核验记录，升级后会在定时核对中自动完成。
- 已结束的构建若缺少完整核验记录，明确转为检查失败，不再永久显示运行中。SQL/构建执行失败仍按原错误处理。
- 检查中的发布单增加“取消发布单”，维持原有模型维护权限。取消后按现有流程释放模型占用，不删除业务表。
- 已验证 ODS 的接入目标解析独立于发布质量状态；不改接入镜像、接口、目标表或模型包。字段扩容仍使用已交付的 r3 项目管理包。

这是用户明确授权的临时放行策略。若恢复原质量流程，可以使用原 1107 镜像；本镜像也支持 JVM 参数 `-Ddts.modeling.publication.quality-bypass=false`。开关只影响后续检查，已临时放行的记录不会自动撤销；需要重新核验时，应重新生成一轮构建/检查记录。

## 验证

见 [test-evidence.json](test-evidence.json)：

- 97 项单元测试和 26 项真实 PostgreSQL 目标绑定测试通过，总计 123 项，零失败、零跳过。
- 单模型与 53 模型批次均验证临时放行，且不调用资产登记或治理质量等待逻辑。
- 验证开关默认开启、显式关闭恢复原规则；执行人的授权失效时仍拒绝写入。
- PostgreSQL 测试验证 QUALITY_RUNNING、QUALITY_FAILED、QUALITY_PASSED、CANCELLED 四种状态不使既有 ODS 物理目标绑定失效；旧版本、错误对象、错误环境和未核验目标仍拒绝接入。
- 质量核对服务行覆盖率 92.4%，发布状态枚举行覆盖率 100%。数据库仅使用临时 f2_quality_recovery，未使用业务库。

真实页面、Excel 上传及运行容器升级验收尚未执行。源码/测试、正式构建/包校验、部署、页面验收分别记录，不以测试结果代替现场验收。

## 构建与交付

在 84.99 的干净修复提交上，通过仓库正式入口生成：

```bash
MAVEN_UNRESTRICTED=1 bash builds/dts-build.sh --image dts-platform --legacy \
  --opmanager-output /root/Downloads/20261112/platform-1107-quality-recovery/release
```

镜像标签严格使用该提交的 imgversion.conf；同标签的不同构建以镜像 ID 和源码提交区分。保留生成的构建清单、源码提交、镜像 SHA256 和交付包 SHA256。交付目录同时提供 README、测试证据和旧镜像回滚文件。

## 已生成文件

交付目录：84.99 的 /root/Downloads/20261112/platform-1107-quality-recovery/。

- 直接装载镜像：dts-platform.tar，配套 dts-platform.tar.sha256。
- 正式完整包：release/dts-opmanager-upgrade-20261112-170000.tar.gz。
- 镜像：dts-platform:1.0.0，ID 为 sha256:1ed0027864f2b421ec6a16902c495e2423573f81142846ca857ade733111ff30。
- 镜像源码提交：5532a7f27ee46066c3a085504ae442c880be354d。完整校验信息见 [delivery-evidence.json](delivery-evidence.json)。
- 原 1107 镜像：rollback/dts-platform-1107.tar。

只更新后端时，携带 dts-platform.tar、dts-platform.tar.sha256 和 README 即可。先在镜像文件所在目录执行 sha256sum -c dts-platform.tar.sha256，再按下方步骤装载实际文件路径。

## 现场升级

仅更新 dts-platform 服务。先保存现场实际使用的旧镜像和 ID，再装载正式交付镜像。以下“新镜像归档”应替换为交付清单中声明的实际 images/*.tar 文件：

```bash
cd /data/dts-stack
docker image inspect dts-platform:1.0.0 --format '{{.Id}}'
docker save -o /var/tmp/dts-platform-before-quality-recovery.tar dts-platform:1.0.0
docker load -i 新镜像归档
docker-compose -f docker-compose.legacy.yml up -d --no-deps --force-recreate dts-platform
```

启动后核对健康状态、镜像 ID、平台会话接口。保留现有 r3 模型和业务数据；对卡住的发布单先刷新查看结果，再按需运行质量检查或取消。ODS 结构可用后继续使用“追加写入已有模型表”接入数据。r3 更新后，已有接入任务应重新选择当前模型表并保存绑定，再导入 Excel；随后按维度表、DWD、DWS、ADS 验证构建和发布。

## 回滚与风险

- 变更类型：应用逻辑与可选配置开关。没有数据库结构迁移或数据回填，API 字段保持不变；前端、接入服务继续使用 1107 镜像。
- 消费方：1107 模型工作台、发布单 API、定时质量核对任务、贴源表接入目标接口。新增取消动作使用前端原已支持的动作名。
- 状态机影响分析为 CRITICAL（148 个关联符号）；实际只增加 QUALITY_RUNNING 到 CANCELLED 的转换及已有取消动作，相关权限、状态和目标绑定回归通过。
- 已验证旧、新镜像归档均能恢复声明标签，运行容器身份保持不变，见 delivery-evidence.json。运行容器与业务流程的升级回滚演练仍记为 GAP，尚未执行。

现场回滚：

```bash
cd /data/dts-stack
docker load -i /var/tmp/dts-platform-before-quality-recovery.tar
docker-compose -f docker-compose.legacy.yml up -d --no-deps --force-recreate dts-platform
```

镜像回滚不撤销已提交的发布单和审计记录。业务数据与现有绑定不通过清库或还原 PG data 回滚。
