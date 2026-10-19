# EQP 存量 ODS 表与 20261019 包对齐（待用户确认执行）

## 现象

2026-10-19 15:49，用 `8242f5c72` 镜像导入 `eqp-dbt-model-20261019-integrated.zip` 后构建：

- 3 个 ODS 模型失败，报错 `MODEL_SCHEMA_STRUCTURE_MISMATCH: seq_no`；
- 下游 9 个模型因依赖失败被跳过；
- 2 个维度模型的 dbt 构建成功，但所在构建批次失败。

构建前读表核验已经通过，这次失败发生在 dbt 的 `dts_schema_only` 结构复用校验阶段。

## 原因（不是平台代码缺陷）

`biadmin.public` 中这 3 张表早已存在，共 151 行数据。复用已有表时，结构必须与包声明完全一致。

| 时间 | 表结构 | 包声明 |
|---|---|---|
| 接入任务最初建表 | `varchar(n)`，无主键 | — |
| 10-18 r5 人工对齐（见 `../20261018/physical-alignment-r5`） | 放宽为 `text`，补 `id` 主键 | 1017 包为 `text` |
| 现在 | `text` | 1018、1019 包改回 `varchar(n)` |

逐字段只读核对的结果：唯一的差异是 50 个字符串字段的类型（`text` 对 `varchar(n)`）。列数、可空、`id` 序列、`CURRENT_TIMESTAMP` 默认值、主键全部一致。现有数据的最大长度都没有超过声明长度，最长是 64 字符的哈希值，对应 `varchar(128)`。数据指纹与 r5 记录完全相同，说明自 10-18 以来数据没有变化。

如果在空环境中由 dbt 建表，1019 包可以正常构建，所以本次只需要处理这个测试环境里的存量表。

## 文件

- `snapshot.json`：调整前后的结构、行数和数据指纹，不含行明文。
- `align-ods-to-package.sql`：把 50 个字段由 `text` 改为包声明的 `varchar(n)`。执行前校验结构和数据指纹，有任何漂移就拒绝；单事务执行，锁等待 5 秒、语句超时 60 秒；执行后按包声明复核结构，并确认数据指纹不变。默认只预检并回滚，加 `-v apply_changes=true` 才真正提交。
- `rollback-ods-to-text.sql`：反向改回 `text`，无损。
- `dry-run-temp.sql`：在会话临时副本上演练正向和回退，真实表只读。2026-10-19 已执行，结果为 `DRY RUN OK`。
- `gen_align.py`：根据 ZIP 包和快照生成以上脚本。

## 执行（需用户确认）

```sh
docker exec -i -u postgres dts-stack_dts-pg_1 psql -X -v ON_ERROR_STOP=1 -d biadmin < align-ods-to-package.sql
docker exec -i -u postgres dts-stack_dts-pg_1 psql -X -v ON_ERROR_STOP=1 -v apply_changes=true -d biadmin < align-ods-to-package.sql
```

第一条命令只做预检，第二条才真正执行。执行前用 `pg_dump` 备份这 3 张表，备份文件不进 Git。执行后在页面上对同一批模型重新发起构建。
