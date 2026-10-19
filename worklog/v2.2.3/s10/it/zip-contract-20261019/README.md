# 2026-10-19 dbt ZIP 检查排队修复与模型清单更新

程序已从正式构建镜像部署到鲲鹏测试环境，运行源码提交为 `c13aebab9812106ecf3ac6e82e62bdd4cde6a21b`；镜像 ID、配置及挂载核对见 deployment-verification.json。模型清单生成源码为 `4071bfb4bcd40edab69135bb6f7d0b4c73905643`。

生产 Hikari 配置 auto-commit=false，持久化作业的领取、进度、租约恢复和清理原先缺少事务，状态写入在连接归还时回滚。现已为作业存储操作及取消操作补齐短事务。18 项后端回归通过（含 4 项生产连接配置下的数据库回归），27 项正式构建检查通过；两个 ARM64 平台容器已更新，其他容器、部署配置及挂载保持不变。没有重跑 init、制作升级包或备份，也没有手工更新业务数据库。

原排队作业已自动恢复执行，随后因旧 EQP ZIP 的清单与拆包后的 manifest 不一致而返回 FAILED。旧 EQP/PJM 清单仍沿用了拆分前的业务模型及技术 SQL 节点统计。修复了生成脚本，并通过已提交、干净的源码入口重新生成两个 ZIP。新增包位于：

- ../eqp/models/eqp-dbt-model-20261019-integrated.zip
- ../pjm/models/pjm-dbt-model-20261019-integrated.zip

每包只有 package-contract.yml 发生变化，其余 SQL、宏、测试、manifest、catalog 及其他成员字节均与 20261018 包一致，见 inventory-refresh-evidence.json 及同名 .sha256。旧包作为历史文件保留；新一轮检查请使用 20261019 包。

使用 xiezm 在 Chrome 95 实际登录、上传并点击“开始识别”：

| 包 | 后台检查 | 页面识别 | 可导入 | 阻断 |
| --- | --- | --- | --- | --- |
| EQP 20261019 | SUCCEEDED | 14 | 14 | 0 |
| PJM 20261019 | SUCCEEDED | 53 | 53 | 0 |

两个页面均进入“确认模型信息”，结果暂存及 IMPORTABLE 状态已通过真实接口核对，见 successful-inspections.json 和页面记录。EQP 的技术 SQL 模型数为 3，PJM 为 20；页面技术节点还包含宏，分别显示 67 与 192，不能与技术 SQL 模型数混用。

验收范围止于 ZIP 检查和模型映射页面，未应用、发布或构建业务模型。当前运行环境尚未认证；离线构建读表预检另报 MODELING_SOURCE_READ_SET_UNVERIFIABLE：EQP 4 项、PJM 10 项，Finance 原包 17 项。这些问题没有通过放宽读表安全规则或改写业务 SQL 绕过；后续构建阶段仍需单独处理，不能据本记录宣称完整离线构建验收通过。

如需复现清单更新，从干净的 v2.2.3 开发工作区运行：

```sh
python3 -B worklog/v2.2.3/s10/it/refresh_integrated_inventory.py --output-dir builds/offline/model-packages/inventory-refresh-new
```

输出目录中的 ZIP 不允许被原地覆盖。图分析已对正式生成入口执行，风险 LOW；提交前均执行了变更范围检查。新增重打包入口首次未被索引收录，另以源码调用核查和真实归档回归补充验证。
