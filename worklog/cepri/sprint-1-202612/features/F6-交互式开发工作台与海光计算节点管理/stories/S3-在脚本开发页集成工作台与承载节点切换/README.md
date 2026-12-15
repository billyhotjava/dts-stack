# F6/S3 在脚本开发页集成工作台与承载节点切换

[F6 交互式开发工作台与海光计算节点管理](../../README.md) · 平台全栈 · 4 个 Task · 7 人日 · `DRAFT`

**场景**　数据与算法工程师在「数据开发与运维 → Data Studio → 脚本开发」保留原有「我的脚本」页签的基础上，切换到「交互式工作台（Notebook / Lab）」页签：查看各计算节点实时硬件摘要与空闲 BW100 卡数，选择轻量 CPU 或指定海光训练节点与卡数启动工作台，一键切换 JupyterLab/Notebook 视图或全屏打开，支持在 CPU 节点与 GPU 节点间无缝切换承载节点，并可将 `.ipynb` 归档为受管脚本版本或提交后台运行。

**验收**　在轻量 CPU 节点编写并保存的 `.ipynb` 切换到任意海光 BW100 训练节点后原样可见并可执行加速计算；切换或停止会话后卡资源及时释放；原有「我的脚本」SQL/Python/Shell 创建、版本与沙箱运行无回归。

**前置**　S1 节点只读接口、S2 JupyterHub 调度与免登代理、`ScriptStudioPage.tsx` 与 `ScriptStudioService.java`。参见 [F6 总览](../../README.md) 和 [Sprint 共同约定](../../../../README.md#共同约定)。

## 子任务

| 任务与产出 | 牵头 | 输入或前置 | 人日 | 状态 |
|---|---|---|---:|---|
| [T01 实现平台侧会话编排与节点切换接口](T01-实现平台侧会话编排与节点切换接口.md) | 平台后端 | S1/T02、S2/T02、S2/T03 | 2 | DRAFT |
| [T02 在脚本开发页新增交互式工作台页签](T02-在脚本开发页新增交互式工作台页签.md) | 平台前端 | T01、`ScriptStudioPage.tsx` | 2.5 | DRAFT |
| [T03 打通Notebook归档与后台运行衔接](T03-打通Notebook归档与后台运行衔接.md) | 平台开发 | T01、`ScriptStudioService`、`AirflowScriptExecutionRunner` | 1.5 | DRAFT |
| [T04 端到端联调节点切换与漫游验证](T04-端到端联调节点切换与漫游验证.md) | 测试 | T01～T03、S1、S2 | 1 | DRAFT |

本页 T 编号均指当前 Story。按 [C15](../../../../it/README.md#c15) 核对场景，关联实测版本、异常路径和未关闭缺陷后单独给出验收结论。
