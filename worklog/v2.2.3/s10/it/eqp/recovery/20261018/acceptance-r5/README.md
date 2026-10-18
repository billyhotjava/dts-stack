# EQP 删除后重新导入修复与实测验收（2026-10-18）

结果：原 ZIP 导入成功 14、新建 14、跳过 0、失败 0、阻断 0；开发环境构建 14/14 成功，目标关系 14/14 已核验。现有 3 张 ODS 表共 151 行数据前后指纹相同。使用真实 Chrome 95 原生登录、上传、恢复、重试和构建按钮完成验收。

原因及处理：归档模型的恢复操作误用了普通编辑授权，导致恢复取消失败；异步导入任务没有建立当前用户身份，导致后台创建失败。程序已修复恢复专用授权并保留租户、对象权限和候选状态约束，同时按每个模型重建并校验服务端当前用户身份，任务结束清理线程身份。原 ZIP 的文件内容未修改。

导入成功后的首次实际 dbt 构建另遇现有 ODS 表与 ZIP 的结构声明不一致。经用户明确授权，使用已提交脚本将 50 个 varchar 字段放宽为 text、补充 3 个 id 主键、调整 3 个来源默认值。脚本含事务、结构/数据漂移检查、锁和执行超时；精确正向与回退脚本在临时副本演练通过，真实执行前已备份 3 表及各自序列。构建完成后再次确认所有原始行保留。详见 [结构调整和回退](../physical-alignment-r5/README.md)。

| 验证阶段 | 结果与证据 |
|---|---|
| 源码与测试 | 后端 470 项通过，失败/错误/跳过均为 0；前端 75 项、API 契约 5 项和 TypeScript 检查复用未变源码结果；详见上级 regression-r5.json |
| 正式构建与交付 | builds/dts-build.sh 正式构建，契约检查 27 项通过；两份 ARM64 镜像 TAR、版本清单、镜像 ID、JAR 与包校验已核对 |
| 容器部署 | r5 后端健康、前端运行；仅更新这两个服务，保留其余服务、挂载和数据；详见 deployment-verification.json |
| 真实页面 | 原包 14 个模型新建成功；同一构建候选第二次执行 BUILT，14 个关系 VERIFIED；Chrome 95 页面异常 0；1366×768 和 390×844 已截图检查，窄屏表格可横向滚动 |

应用镜像源码：`c646ac9f813ed184b4d7c4666e531d5420ad021b`；镜像版本：`2.2.3-eqp-import-20261018-r5`。结构调整脚本提交：`a12ed2899b127dee22f45930cca740177d249c66`。后续资料提交只涉及 worklog，应用源码与正式镜像保持一致。

导入批次：`b851854f-8d2d-438b-b64e-4d8877f7da7e`；成功尝试：`cc9d8e2f-c132-40b1-bc6e-9f0b86e8c4e5`。构建候选：`0181b54f-2479-4cab-ac5e-3ab04957a38d`，版本 5、尝试 2、环境 dev；Airflow 执行：`dts_rc_0181b54f24794cabac5e3ab04957a38d_a2`。

[完整验收数据](acceptance.json)、[导入结果](import-result.json)、[构建工作区](build-workspace.json)、[逐模型关系核验](materializations.json)、[数据保留验证](ods-after-verification.json)、[实际关系行数](relation-counts.json)。跟踪中的 r5 构建前回归记录所标注的 PENDING 状态由本次页面验收结果补齐。

[导入成功截图](import-success.png)、[构建与核验截图](build-verified-top.png)、[下游模型核验截图](build-verified-bottom.png)、[窄屏截图](narrow-390.png)。本次完成导入及开发环境构建，模型发布审批不在此次验收范围。

远程部署审计及原始数据备份：`/data/dts-stack/logs/eqp-import-r5-20261018175623/`。备份不进入 Git；原 ZIP SHA256：`d21230bd8c7773ae411ba18c4c3fcbcf85eda2a30c65237f0ff4aa0dd69e9edf`。
