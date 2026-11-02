# 验证命令与阶段

源码基线：后端检查点1f6557e9a、前端检查点0a62a574d。审查前集中检查使用7ba16d23d之上的未提交改动，不能归为已提交正式制品；审查后尚未复验。

历史命令类别（凭据仅由测试环境变量传入）：

    mvn -o -B -pl dts-platform,dts-ingestion -am '-Dtest=*Ods*Test,*Ods*IT,ModelMetadata*Test,ModelMaterialization*Test,ModelIngestion*Test,ModelDraftSaveApplicationServiceTest,*ModelTargetGuardTest,*ManagedModelWriterGuardTest' -Dsurefire.failIfNoSpecifiedTests=false test

前端工作目录source/dts-platform-webapp：

    node_modules/.bin/tsc --noEmit
    node_modules/.bin/vitest run --maxWorkers 1

远程工具镜像、隔离网络f2-test-20261102与数据库f2_ods_probe均按实施记录执行。上述为历史复查入口；当前源码在审查编码完善后统一执行，不能把未重跑的命令记为PASS。

后续日志使用/var/tmp并固化到本it目录；摘要保存原日志SHA256和结果。正式镜像、归档、部署及真实页面验收未执行。
