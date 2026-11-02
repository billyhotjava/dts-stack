# F2 全流程复审验证记录（2026-11-03）

基线：ff856c0f176c95d16ba2e9c8266caebbfdde7423，远程 /opt/prod/s10/v2.2.3，v2.2.3。仅源码测试与隔离数据库回归，未构建镜像、生成交付包或部署。

| 文件 | 结果与含义 |
|---|---|
| java-final-green.log | 23 类 325 项，0 failures/errors/skipped；包含实际 PostgreSQL 查询及Liquibase在隔离测试schema的执行。不是完整应用部署验收。 |
| java-project-proof-red.log | 新证明/旧项目拒绝6个行为失败、0测试错误，验证修复前缺口。 |
| dbt-existing-target-baseline.log | 真实旧物化对照32项/13失败：已有表、视图及排队出现的目标会被替换；非测试基础设施错误。 |
| dbt-create-only-green.log | 真实 dbt 1.10.22、隔离PG17.6，32项全部通过。 |
| wrapper-project-red.log / wrapper-project-green.log | 同一wrapper边界26项，修复前20失败、修复后0失败。使用fake dbt/verifier记录调用，SQL及用途篡改、旧证明在dbt前拒绝。 |
| frontend-regression.log | 4文件45通过、5个既有跳过；jsdom getComputedStyle提示不代表真实Chrome95验收。 |
| baseline-evidence.json / ff-five-model-build-state.json / .png | 用户部署ff856c0f1后的外部headed Chrome DOM只读证据；五模型结构就绪，新源码尚未部署。 |
| final-cross-review.json | 对证据、KEEP、接入、等待与普通数据路径的独立源码交叉审查；测试结果引用root执行。 |
| impact-*.json / ods-reservation-impact.txt | 实际落盘的GitNexus输出。UNKNOWN/notfound、错误图CRITICAL均如实保留，不能作为工具通过。其他agent只有会话工具记录，未伪造原始日志。 |
| gitnexus-detect-staged.txt | 提交前detect_changes实际结果，结合人工diff核对理解；索引重建两次失败，未宣称图已修好。 |
| source-sha256.txt | 本轮修改的生产、测试及运行脚本文件内容校验和；提交本身可从git log --本目录追踪。 |

Java最终命令使用已有工具镜像、离线Maven缓存，数据库只访问显式配置的隔离测试库。数据库凭据文件不进入Git或附件：

```sh
docker run --rm --memory=3g --network f2-test-20261102 \
  --env-file /var/tmp/f2-page-review-tests.env \
  --security-opt seccomp=unconfined -e JAVA_HOME=/opt/java/openjdk \
  -e MAVEN_OPTS=-Xmx1200m \
  -v /opt/prod/s10/v2.2.3:/opt/prod/s10/v2.2.3 -v /root/.m2:/root/.m2 \
  -w /opt/prod/s10/v2.2.3/source maven:3.9.9-eclipse-temurin-21 \
  mvn -o -B -pl dts-platform -am \
  -Dtest=ModelStructureBuildServiceTest,ModelCheckServiceTest,ModelMaterializationRunArtifactServiceTest,ModelReleaseProgressServiceTest,ModelBuildWaitServiceTest,ModelStructureEvidencePostgresIT,ModelReleaseProgressRepositoryPostgresIT,ModelIngestionTargetServiceTest,ModelIngestionTargetPostgresIT,RematerializationEvidenceAggregationContractTest,OdsPreparationServiceTest,DbtScopedProjectServiceTest,ModelMaterializationDispatchServiceTest,ModelMaterializationRuntimeSpecServiceTest,FrozenDbtBundleArtifactRecoveryTest,ModelSchemaDependencyArtifactsTest,ModelPinnedStructureEvidencePostgresIT,PlanOperationalRunServiceTest,PlanOperationalRunArtifactServiceTest,PlanOperationalRuntimeSpecServiceTest,ModelBuildWaitPostgresIT,OdsPreparationExecutorTest,OdsPreparationPostgresIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

两份dbt测试脚本读取仓库正式imgversion.conf并检查现有镜像，未build或pull。前者创建独立临时PG容器/内部网络，结束只清理自己的容器和网络；后者不连接数据库：

```sh
bash builds/dts-dbt/tests/structure-create-test.sh --baseline  # 预期exit1、32 checks / 13 failures
bash builds/dts-dbt/tests/structure-create-test.sh             # exit0、32 / 0
bash builds/dts-dbt/tests/structure-project-contract-test.sh   # exit0、26 / 0
```

未执行完整Spring应用CandidatePublicationRepositoryIT、正式镜像构建/交付、部署或修复后页面验收。五模型截图属于基线版本；没有直接调用登录/业务API。旧结构任务须从模型重新发起，不能为旧bundle手动补证明。
