# F6 交互式开发工作台与海光计算节点管理

[CEPRI Sprint 1](../../README.md) · 交互式研发与算力底座 · 平台/运维架构 · `DRAFT` · 里程碑 M3

算法工程师与数据分析人员可在「数据开发与运维 → Data Studio → 脚本开发」内按需启动 JupyterLab 或 Jupyter Notebook，在轻量 CPU 分析与海光 BW100 多卡训练节点间自由切换且工作区文件不丢失；系统管理员可在管理端统一维护海光计算节点与全闪存储节点硬件档案，并实时查看各节点负载与逐卡资源占用。

## 场景与子任务

| Story | 牵头 | Task | 人日 | 关键输入 | 状态 |
|---|---|---:|---:|---|---|
| [S1 在管理端维护海光计算节点与硬件档案](stories/S1-在管理端维护海光计算节点与硬件档案/README.md) | 管理端与平台开发 | 4 | 7 | 海光节点硬件清单、`AdminInfraResource` 既有模式 | DRAFT |
| [S2 部署 JupyterHub 海光多节点底座与双视图接入](stories/S2-部署 JupyterHub 海光多节点底座与双视图接入/README.md) | 运维与平台后端 | 4 | 7.5 | BW100 官方 DTK+PyTorch 镜像、全闪存储挂载路径、Traefik `forward-auth` | DRAFT |
| [S3 在脚本开发页集成工作台与承载节点切换](stories/S3-在脚本开发页集成工作台与承载节点切换/README.md) | 平台全栈 | 4 | 7 | S1 节点只读接口、S2 JupyterHub 调度接口、`ScriptStudioPage` | DRAFT |

共 3 个 Story、12 个 Task、21.5 人日，全部 `DRAFT`。归属独立扩展里程碑 **M3**，不阻塞 F1～F5 的 M1/M2（RES 手动导入与追溯）交付门禁，同时为后续 D2/T2/R2 代理模型训练与轻量化大模型微调提供统一研发与算力底座。

## 关键架构决策与边界

### 1. 节点管理落位：`dts-admin` 管控配置 + `dts-platform` 只读消费（ADR-08）

沿用仓库既有基础设施分工模式（`dts-admin` 经 `AdminInfraResource` 维护数据湖、集成设置与凭据，`dts-platform` 在业务页只读消费）：

| 端与菜单落点 | 面向角色 | 负责能力 | 边界约束 |
|---|---|---|---|
| **管理端 (`dts-admin`)**<br>系统管理 → **计算节点管理**（`/admin/compute-nodes`） | `SYSADMIN` | 登记/编辑/启停/维护计算与存储节点；维护静态硬件档案（CPU/内存/BW100 卡数/NVMe/100G 网卡/OS 与 DTK 版本/共享存储路径）；一键探活与自动同步硬件及逐卡实时监控；强制回收异常或长期闲置会话 | 仅 `SYSADMIN` 可写；集群接入 Token/TLS 凭据脱敏保存并纳入管理端审计 |
| **管理端 (`dts-admin`)**<br>系统管理 → **集成设置**（`/admin/infra-settings` 新增 `jupyter` 页签） | `SYSADMIN` | 配置 JupyterHub 地址、内部 API Token、调度器类型（K3s / Docker）、默认空闲回收策略与一键连通性测试 | 复用既有 `infra-settings.tsx` 服务配置框架，不新建孤立配置页 |
| **业务平台端 (`dts-platform`)**<br>数据开发与运维 → Data Studio → **脚本开发**（`/explore/etl/scripts`） | 数据工程师 / 算法工程师 | 保留「我的脚本」页签；新增「交互式工作台（Notebook / Lab）」页签，只读展示可用节点、硬件摘要与实时空闲卡数，提供节点/规格/卡数选择、Lab/Notebook 视图切换、全屏打开与会话启停 | 业务端不可修改节点配置或查看底层集群凭据；不替换原有 SQL/Python/Shell 轻量脚本功能 |

### 2. 海光硬件基线与多节点调度方案（ADR-09）

对应现场硬件配置清单：
- **训练节点 × 3**：单台 `Hygon 7491 × 2`（x86_64） / `DDR5 5600 32G × 24`（768 GB） / `BW100-E5x16 64GB 双宽 × 8`（单机 512 GB 显存，集群共 24 卡） / `7.68T NVMe × 2` / `双口 100G QSFP56 × 2`。
- **存储节点 × 4**：单台 `Hygon 7470 × 2` / `512 GB DDR5` / `7.68T NVMe × 20` / 双口 100G 互联，组成全闪分布式共享存储集群。
- **底座架构**：
  - **双视图统一底座**：现场采用较新浏览器（不受 Chrome 95 限制），直接部署 **JupyterHub + JupyterLab 4（内置 Notebook 7）**，同一容器通过 `/lab` 与 `/tree` 路径切换视图。
  - **跨节点调度（推荐 K3s 方案）**：DTS 管控服务继续保留现有 `docker-compose-app.yml` 不迁移；3 台海光训练节点部署轻量 **K3s + 海光官方 DCU Device Plugin + `dcu-exporter`**，由 JupyterHub `KubeSpawner` 按节点标签与整卡资源（如 `hygon.com/dcu: 1/2/4/8`）调度，原生避免 24 张卡冲突并支撑后续训练作业与大模型部署。若现场禁止引入 K3s，按 S2/T02 保留纯 Docker 多节点 Spawner（透传 `/dev/kfd`、`/dev/mkfd`、`/dev/dri`、`--shm-size`、`--ipc=host`、`HIP_VISIBLE_DEVICES`）兜底方案。
  - **共享存储漫游**：全闪存储集群通过 100G 网络以 POSIX/NFS 统一挂载到全部承载节点的 `/mnt/dts-shared`，容器内统一映射 `/mnt/dts-shared/jupyter/users/{username} → /home/jovyan/work` 与 `/mnt/dts-shared/datasets → /home/jovyan/datasets`，实现切节点零拷贝漫游。

### 3. 本期安全与权限边界（ADR-10）

- 本期暂不受密级管控与细粒度数据权限限制，工作台容器可直接挂载共享数据目录并读取指定业务库/样本库。
- 为后续平滑补齐密级与权限管控，本期保留 3 项低成本架构抓手：
  1. 身份与目录始终按 DTS 登录用户名隔离（经 Traefik `platform-forward-auth` 或 Keycloak OIDC 免登，严禁共享匿名目录）；
  2. 数据源连接信息通过容器环境变量/薄封装 `dts_env` 注入，避免在 `.ipynb` 中硬编码凭据；
  3. 节点清单、允许镜像与规格配额由服务端集中表管控，后续按角色或密级准入只需在启动拦截层增加校验。

### 4. 硬件与离线交付前置清单（实施前需硬件供货方确认）

1. 训练节点 OS 与海光 DCU 驱动 / DTK 交付版本号；
2. 匹配该 DTK 版本的 **BW100 官方离线 Docker 基础镜像**（含 PyTorch HIP/DTK 支持及单卡/多卡自检脚本）；
3. 海光官方 `k8s-device-plugin`（确认资源键名及设备节点清单）与 `dcu-exporter` 离线包；
4. 全闪分布式存储的 100G 客户端安装包与统一挂载协议参数。

## 联合验收

在 `dts-admin` 完成 3 台海光训练节点、轻量分析节点与存储节点硬件建档，实时刷新显示 8 卡 BW100 显存与温度；算法工程师在 `dts-platform`「脚本开发 → 交互式工作台」免登进入 JupyterLab / Notebook，先在轻量 CPU 节点新建 `.ipynb` 读取样本画图并保存，再一键切换至指定海光 BW100 节点申请 1 卡/多卡验证 GPU 加速计算，原文件完整可见，释放会话后管理端实时同步空闲卡数；原有「我的脚本」SQL/Python/Shell 功能无回归。

逐项核对[验收册](../../it/README.md) C13～C15，记录硬件环境版本、未解决问题及影响。所有场景通过并完成联合核对后再关闭 Feature。
