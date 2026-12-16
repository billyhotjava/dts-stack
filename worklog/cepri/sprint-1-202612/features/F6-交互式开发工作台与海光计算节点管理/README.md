# F6 交互式开发工作台与海光计算节点管理

[CEPRI Sprint 1](../../README.md) · 交互式研发与算力底座 · 平台/运维架构 · `IN_PROGRESS` · 里程碑 M3

算法工程师与数据分析人员可在「数据开发与运维 → Data Studio → 脚本开发」内按需启动 JupyterLab 或 Jupyter Notebook，在 CPU 规格与 BW100 单卡/多卡规格、不同训练节点之间切换且已保存的工作区文件不丢失；系统管理员可在管理端统一维护海光计算节点与全闪存储节点硬件档案，并实时查看各节点负载与逐卡资源占用。

## 场景与子任务

| Story | 牵头 | Task | 人日 | 关键输入 | 状态 |
|---|---|---:|---:|---|---|
| [S1 在管理端维护海光计算节点与硬件档案](stories/S1-在管理端维护海光计算节点与硬件档案/README.md) | 管理端与平台开发 | 4 | 7 | 海光节点硬件清单、`AdminInfraResource` 既有模式 | IN_PROGRESS |
| [S2 部署 JupyterHub 海光多节点底座与双视图接入](stories/S2-部署%20JupyterHub%20海光多节点底座与双视图接入/README.md) | 运维与平台后端 | 4 | 8.5 | 各节点 Docker Engine 与 mTLS 证书、BW100 官方 DTK+PyTorch 镜像、全闪存储与准入契约 | IN_PROGRESS |
| [S3 在脚本开发页集成工作台与承载节点切换](stories/S3-在脚本开发页集成工作台与承载节点切换/README.md) | 平台全栈 | 4 | 7.5 | S1 节点只读接口、S2 JupyterHub 调度接口、`ScriptStudioPage` | IN_PROGRESS |

共 3 个 Story、12 个 Task，早期估算 23 人日（2026-12-15 因现场无 K8s 改为平台自管 Docker 调度：S2/T02 由 2.5 调为 3.5，S3/T01 由 2 调为 2.5），12 项均为 `IN_PROGRESS`，其中 3 项 T04 仅完成部分本机测试，尚未联合验收。归属独立候选里程碑 **M3**。确认硬件、接入与调度方案后复估，并单独确认日期和人员容量。该能力为后续 D2/T2/R2 代理模型训练与轻量化大模型微调提供研发与算力底座。

## 关键架构决策与边界

### 1. 节点管理落位：`dts-platform` 持有节点与卡位，`dts-admin` 提供管理界面（ADR-08）

现场没有 K8s 调度器，卡位分配、维护闸门和会话只能由平台在同一个事务里仲裁。因此节点档案、规格、卡位分配和会话表都放在 `dts-platform`。`dts-admin` 只承担 `SYSADMIN` 界面、脱敏和审计，经新增的平台内部接口读写，需扩展 `ServiceDependencyAuthenticationFilter.java:174` 的 dts-admin 白名单。这与数据湖配置的分工相反：数据湖由 admin 持有（`InfraAdminService` → `InfraDataSourceRepository`），再经 `PlatformInfraClient` 推送给平台。差异理由记入 ADR-08。

| 端与菜单落点 | 面向角色 | 负责能力 | 边界约束 |
|---|---|---|---|
| **管理端 (`dts-admin`)**<br>系统管理 → **计算节点管理**（`/admin/compute-nodes`） | `SYSADMIN` | 登记/编辑/启停/维护计算与存储节点；维护静态硬件档案（CPU/内存/BW100 卡数/NVMe/100G 网卡/OS 与 DTK 版本/共享存储路径）；一键探活与自动同步硬件及逐卡实时监控；强制回收异常或长期闲置会话 | 仅 `SYSADMIN` 可写；集群接入 Token/TLS 凭据脱敏保存并纳入管理端审计 |
| **管理端 (`dts-admin`)**<br>计算节点管理 → **接入设置**页签 | `SYSADMIN` | 配置 JupyterHub 内部地址、API Token、单用户服务器端口段、默认空闲回收时长，并测试连通性 | 不复用 `/api/admin/infra/settings/{service}`：该接口转发到 `dts-ingestion`，服务名白名单固定（`InternalServiceRequestPolicy.java:59`）。参数由 `dts-platform` 保存，页面可复用 `infra-settings.tsx` 的表单样式 |
| **业务平台端 (`dts-platform`)**<br>数据开发与运维 → Data Studio → **脚本开发**（`/explore/etl/scripts`） | 数据工程师 / 算法工程师 | 保留「我的脚本」页签；新增「交互式工作台（Notebook / Lab）」页签，只读展示可用节点、硬件摘要与实时空闲卡数，提供节点/规格/卡数选择、Lab/Notebook 视图切换、全屏打开与会话启停 | 业务端不可修改节点配置或查看底层集群凭据；不替换原有 SQL/Python/Shell 轻量脚本功能 |

### 2. 海光硬件基线与多节点调度方案（ADR-09）

对应现场硬件配置清单：
- **训练节点 × 3**：单台 `Hygon 7491 × 2`（x86_64） / `DDR5 5600 32G × 24`（768 GB） / `BW100-E5x16 64GB 双宽 × 8`（单机 512 GB 显存，集群共 24 卡） / `7.68T NVMe × 2` / `双口 100G QSFP56 × 2`。
- **专用定位**：采购规范把三台训练节点分别定为设计、试验、运行数据专用（§1.3、§3.1～3.3），节点档案记录 `data_domain`。是否允许跨数据域使用算力待用户确认。
- **存储节点 × 4**：单台 `Hygon 7470 × 2` / `512 GB DDR5` / `7.68T NVMe × 20` / 双口 100G 互联，组成全闪分布式共享存储集群。
- **底座架构**：
  - **双视图统一底座**：现场采用较新浏览器（不受 Chrome 95 限制），直接部署 **JupyterHub + JupyterLab 4（内置 Notebook 7）**，同一容器通过 `/lab` 与 `/tree` 路径切换视图。
  - **跨节点调度（平台自管 Docker，不引入 K8s）**：现场没有 K8s 环境（2026-12-15 确认），不引入 K3s、Swarm 等编排器。各承载节点只安装 Docker Engine、海光驱动/DTK、全闪存储客户端和 `dcu-exporter`。Docker 远程 API 只在内网监听 `2376` 并强制 mTLS，防火墙只放行 DTS 管控主机。JupyterHub 随 Compose 部署在管控主机，用自定义 `DtsNodeDockerSpawner`（继承 `DockerSpawner`）按平台下发的节点标识连接对应节点。细节见 S2/T02。
  - **卡位由平台分配**：没有调度器，`dts-platform` 是卡位的唯一权威。启动时在一个事务内锁定节点，挑选具体卡号写入分配表（同一张卡同一时刻只有一条未释放记录），再把卡号下发给 Spawner。容器只透传 `/dev/kfd` 和所分配卡的设备节点，不透传整个 `/dev/dri`，不使用 `--ipc=host`。Spawner 启动前回调平台核验，未经平台分配的启动一律拒绝。空闲卡数 = 可用卡数 − 未释放分配数（已分配但空载的卡也计为占用），`dcu-exporter` 只用于监控。
  - **CPU 规格**：采购清单没有独立的 CPU 分析节点。CPU 规格（0 卡）默认运行在训练节点上，受 CPU 和内存限额约束。现场若另有 CPU 服务器，按同样方式登记为 `CPU_ANALYSIS` 节点。
  - **共享存储漫游**：全闪存储集群通过 100G 网络以 POSIX/NFS 统一挂载到全部承载节点的 `/mnt/dts-shared`，容器内统一映射 `/mnt/dts-shared/jupyter/users/{username} → /home/jovyan/work` 与 `/mnt/dts-shared/datasets → /home/jovyan/datasets`。切换前保存文件，新节点就绪后交接可写工作区，失败时保留原会话。切换细节由 F6/S3/T01 定稿。

### 3. 本期安全与权限边界（ADR-10）

- ADR-10 的暂缓范围是工作台对指定业务库、样本库及共享数据的密级和细粒度数据授权。连接信息经环境变量或 `dts_env` 注入。工作台入口、会话、工作目录和算力规格仍需授权。
- F6/S2/T03 与 F6/S3/T01 拟沿用现有脚本开发权限 `CATALOG_MAINTAINERS`。网关校验用户准入，Hub 和平台 API 用可信身份校验会话归属，包括 WebSocket、文件访问、启停、切换和归档。个人工作目录绑定该身份。
- 服务端从已启用规格解析镜像、节点组、CPU、内存和卡数，Spawner 按允许清单与配额复核。仅平台内网服务可发起调度。业务端提交规格标识和可选节点。
- 同源 iframe 作为候选。有开发权限的受信用户可用，关闭跨用户服务器共享，固定用户服务器镜像与配置，并在 G1 明确与平台敏感功能的信任边界。若评审要求浏览器源隔离，S2/T03 改用隔离域与 SSO 新窗口方案并同步 S3 和 C14/C15。

## 硬件与离线交付前置

排期前指定各项负责人和到位日期。以下日期与具名负责人均待确认。

| 输入或产出 | 责任角色 | 最晚条件 | 关联任务 |
|---|---|---|---|
| 是否另有 CPU 服务器及其架构、训练节点 OS/驱动/DTK、卡号与设备节点映射、全闪挂载参数 | 硬件供货方、现场运维 | M3 排期确认前取得硬件清单和到位日期 | F6/S1/T01、F6/S2/T02 |
| BW100 官方离线基础镜像与自检脚本、`dcu-exporter`、100G 存储客户端、锁定的镜像依赖 | 硬件供货方、构建运维 | 对应构建或现场联调前核对版本及校验和 | F6/S2/T01～T02 |
| 各节点 Docker Engine 版本、远程 API 的 mTLS 证书签发与防火墙放行、管控主机到节点端口段的连通 | 现场运维 | S2/T02 开工前 | F6/S1/T02、F6/S2/T02 |
| Hub、CPU、DCU 三套镜像的正式构建环境、部署架构、离线包清单和回退版本 | 构建与交付负责人 | 正式构建前确认矩阵和入口，部署前核对批准的配置与产物 | F6/S2/T01、F6/S2/T03 |
| 可用现场、授权与受限账号、验证时间及 C13～C15 的执行责任 | 测试牵头、现场运维、业务验收人 | 排期时确认人日和联调窗口，执行前登记环境与受测版本 | F6/S1/T04、F6/S2/T04、F6/S3/T04 |

G3 和 G4 分别登记正式离线交付、容器部署和业务验收结果。证据与归档入口见 [Sprint Gate Registry](../../README.md#gate-registry)。

## 2026-12-15 开发验证与现场联调条件

本轮按 Docker 方案开发。本机隔离 Maven 测试 17 项、Hub 固定依赖 Python 测试 9 项、探针脚本测试 2 项、工作台组件测试 2 项、管理端组件测试 1 项，共 31 项通过。C13～C15 仍待真实环境联合验收。

| 场景 | 本机验证范围 | 仍需现场验证 |
|---|---|---|
| C13 设备与证书 | Java 模拟 Docker API 验证探针权限、容器清理、卡位分配和对账。Python 用临时 DRM 目录验证按 PCI 地址映射，拒绝用设备序号猜测路径 | 核对实机 DTK、驱动、卡位、设备组权限、显存和监控口径。验证多实例采集、迁移及持久化并发 |
| C14 Hub 接入 | 按 `builds/dts-jupyterhub/requirements.txt` 固定版本加载 Hub 配置，用模拟客户端验证按节点分离、恢复连接、证书缺失拒绝启动和用户目录准备。解析 Compose，核对三项 Jupyter 镜像引用、持久卷、回环端口与专用鉴权路由 | 正式离线构建与部署、私网 ACL、免登与跨账号隔离、内核 WebSocket 连续运行 30 分钟、空闲回收、共享盘实际读写及性能 |
| C15 切换与归档 | 工作台组件验证切换等待时继续展示原会话。Java 模拟 Hub 接受请求后异步就绪、源会话待释放、清理失败保留卡位和归档到脚本 | 真机双视图、多卡计算、文件跨节点漫游、失败回退、归档权限及原脚本功能回归 |

### 接入配置

1. 只在需要工作台时启用 Compose 的 `jupyter` profile。Hub 代理位于平台域名的 `/jupyter/`，平台内部地址默认使用 `http://dts-jupyterhub:8000/jupyter`。原有根地址配置由客户端补齐 `/jupyter`。Hub 状态与 cookie 密钥写入 `dts-jupyterhub-state` 卷。
2. 平台为 `dts-jupyterhub` 签发内部服务令牌，配置到 Hub 的 `DTS_JUPYTERHUB_SERVICE_TOKEN`，仅允许分配核验。另配独立的 `DTS_JUPYTERHUB_API_TOKEN`，通过管理端的工作台接入设置加密保存相同值。页面请求由 Traefik 清除来自浏览器的身份头，再由 `/api/forward-auth/notebooks` 校验开发权限。用户服务器路径还校验登录账号、命名服务器及运行状态。
3. 默认回连端口仅绑定 `127.0.0.1:18081`。跨主机运行时，按获批内网规划设置 `DTS_JUPYTERHUB_BIND_IP`、`DTS_JUPYTERHUB_CONNECT_HOST` 和 `DTS_JUPYTERHUB_API_PORT`，只允许承载节点访问。节点数据网端口段限 Hub 访问。Docker 只接受 2376 双向 TLS，平台管理端登记节点证书，Hub 从 `services/certs/compute-nodes/<nodeCode>/` 只读加载 `ca.pem`、`cert.pem`、`key.pem`。
4. 节点预加载正式清单中的 CPU 与 DCU 镜像。共享盘根目录下须有 `jupyter/users` 和 `datasets`，前者允许 UID 1000 创建用户目录，后者只读。启动前由固定 CPU 镜像以 UID 1000、无网络、无附加能力创建个人目录并检查可用性。此检查不能证明各节点挂载了同一存储，须另做跨节点读写验证。
5. DCU 探针使用 `IMAGE_DTS_JUPYTER_DCU` 指向的预装镜像，先无设备访问读取 DRM 映射，随后只读传入逐项核验过的设备。当前假定 `hy-smi --showbus --json` 输出含带编号的设备对象和 PCI 总线字段，sysfs 提供显存总量。该假设只用合成数据验证。若现场命令、字段或设备权限不同，记录实测输出再适配，禁止放宽为整个设备目录透传。
6. 工作台收到 Hub 的 HTTP 202 后保持启动中。候选就绪后才交接原会话。停止尚未完成或无法确认容器已退出时保留卡位，等待对账。停用时先停止工作台并核对待释放、孤儿容器和占用情况，再按现场变更流程停用 `jupyter` profile，保留共享文件与 Hub 状态卷。

## 联合验收

在 `dts-admin` 建档并核对 8 卡 BW100 监控。授权工程师在「脚本开发 → 交互式工作台」免登进入，先用 CPU 规格保存 `.ipynb`，切到海光节点验证加速计算及文件可见，再归档并停止会话。管理端同步卡位状态，原有「我的脚本」SQL/Python/Shell 功能通过回归。

逐项核对[验收册](../../it/README.md) C13～C15，记录硬件环境版本、未解决问题及影响。所有场景通过并完成联合核对后再关闭 Feature。
