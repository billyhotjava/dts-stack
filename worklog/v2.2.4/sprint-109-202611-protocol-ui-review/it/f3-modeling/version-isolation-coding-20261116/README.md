# F3版本隔离编码检查（2026-11-16）

范围：定义保存/恢复/发布、候选历史快照、固定上游六项标识及dbt计算命令分离。见F3/assets/implementation-version-isolation-20261116.md。

- Java源码compile：PASS，未运行测试。
- Java test-compile（skipTests=false，仅test-compile阶段）：PASS，940个测试源码编译；未执行测试用例。
- TypeScript tsc --noEmit：PASS。
- 正式dbt脚本sh -n与Airflow Python ast.parse：PASS。
- 全量测试、浏览器、真实数据库功能回归：NOT_RUN，按用户要求在全部代码完成后开展。
- 正式构建/交付包、容器部署、真实页面业务验收：NOT_RUN。

GitNexus scoped检查与索引日志随本目录保留；全仓目录、继承/函数候选、流程排名等索引上限仍为UNRESOLVED。零进程或UNKNOWN不表示无影响。跨语言Shell函数未被图解析，已对脚本白名单、调用位置及Java→Airflow→脚本的命令参数逐项文本核对。

本记录不是Feature完成证明；57项仍为25 IN_PROGRESS、32 DRAFT、0 DONE。
