# PJM 存量 ODS 长文本扩容

用于已有 ODS 表仍为 varchar(500)，导入新包提示 ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW 的情况。新建空环境直接导入新包即可。

## 执行

先暂停项目管理相关的文件接入和模型构建。在部署服务器的 root 终端执行：

~~~bash
cd /root/Downloads/20261112      # 换成实际存放目录
bash migrate-pjm-ods-text.sh check
bash migrate-pjm-ods-text.sh apply
~~~

默认自动识别正在运行的 dts-pg 容器，连接 biadmin。需要指定时可使用：

~~~bash
PG_CONTAINER=实际PG容器名 PG_DATABASE=biadmin bash migrate-pjm-ods-text.sh check
PG_CONTAINER=实际PG容器名 PG_DATABASE=biadmin bash migrate-pjm-ods-text.sh apply
~~~

只处理清单中 10 张项目管理 ODS 表里现存的 varchar(500) 字段。缺失的表交由后续模型导入创建，其他业务表不在本脚本范围。脚本不删除模型或接入任务。

执行前备份相关 ODS 表的结构及数据，以及依赖的 STG 视图；随后在同一事务内移除直属 STG 视图、扩容字段，再用 pg_dump 保存的定义恢复视图及其权限、所属人、注释和选项。完成后逐表核对数据摘要再提交。事务内步骤报错则整个事务回滚。遇到其他报表视图、物化视图或更深层依赖会停止，不使用 CASCADE。

执行期间会短暂获取表锁；等锁超过 10 秒或扩容主体语句超过 5 分钟则报错。不要与导入数据或模型构建同时执行。

## 备份和恢复

每次实际扩容会生成 /var/tmp/pjm-ods-text-时间-随机值/，终端显示实际路径：

- before.dump：扩容前相关 ODS 表的结构及数据、STG 视图，PostgreSQL custom 格式。
- views.sql：原视图定义及权限等信息。
- migration.sql、apply.log：本次执行语句与日志。

失败且未提交时无需还原；事务自动回滚。成功后，若确需恢复扩容前的数据和结构，应先停接入、停构建，并核对备份后的新增数据。恢复会覆盖备份对象当前内容；不要直接对仍在写入的数据库操作：

~~~bash
docker exec -i 实际PG容器名 sh -c 'exec pg_restore --exit-on-error --clean --if-exists --single-transaction -U "$POSTGRES_USER" -d biadmin' < /var/tmp/pjm-ods-text-实际目录/before.dump
~~~

恢复后还需同步匹配的旧模型定义及接入绑定。超过 500 字符的新数据不能直接缩回旧类型。

## 完成后

1. 返回逆向建模，重新上传 pjm-dbt-model-20261113-r5-integrated.zip 并生成新预览；不要继续使用旧的阻断预览。
2. 核对 ODS 模型定义为 text，完成更新和结构确认/构建。若有维护方式冲突或旧批次占用，按预览提示先处理。
3. 原接入任务重新选择当前模型表并保存绑定，再导入 Excel。
4. 按依赖顺序构建 DWD、DWS、ADS。

脚本解决本次数据库字段扩容与直属 STG 视图依赖，不修改平台的依赖检查规则。平台页面编辑模型的问题另行修复。
