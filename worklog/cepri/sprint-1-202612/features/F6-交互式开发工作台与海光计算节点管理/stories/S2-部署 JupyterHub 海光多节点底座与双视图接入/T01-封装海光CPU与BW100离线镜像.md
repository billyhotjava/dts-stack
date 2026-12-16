# F6/S2/T01 封装海光CPU与BW100离线镜像

[部署 JupyterHub 海光多节点底座与双视图接入](README.md) · 运维与平台开发 · 2 人日 · `IN_PROGRESS`

**输入**　硬件供应商交付的 BW100 官方 DTK + PyTorch 离线基础镜像、`imgversion.conf`、`builds/dts-build.sh`、`builds/offline-deps.manifest`。遵循 [Sprint 共同约定](../../../../README.md#共同约定)。

**工作内容**　
1. 在 `builds/` 下新增三套镜像构建目录并严格登记到仓库根目录 `imgversion.conf`（不生成未声明标签）：
   - `IMAGE_DTS_JUPYTERHUB`（`dts-jupyterhub`）：JupyterHub 核心服务 + `DockerSpawner` 及自定义 `DtsNodeDockerSpawner`（见 T02）+ `jupyterhub-idle-culler` + 自定义 DTS Header/OIDC 认证器；
   - `IMAGE_DTS_JUPYTER_CPU`（`dts-jupyter-cpu`）：基于标准 `linux/amd64` `python:3.11`，预装 `jupyterlab>=4`、`notebook>=7`、`jupyterhub-singleuser`、`papermill`、`numpy/pandas/scipy/scikit-learn/matplotlib/plotly/seaborn/psycopg/sqlalchemy` 及轻量 `dts_env` 数据连接辅助模块；
   - `IMAGE_DTS_JUPYTER_DCU`（`dts-jupyter-dcu`）：以 BW100 匹配宿主机驱动版本的官方 DTK + PyTorch 镜像为基线，仅薄封装 `jupyterlab>=4`、`notebook>=7`、`jupyterhub-singleuser`、`papermill` 及风电时序/代理模型常用依赖，不重新编译底层 HIP/PyTorch。
2. 统一配置 `jupyter_server_config.py`，开启 `/lab` 和 `/tree`，禁用运行期联网补装依赖。iframe 的 CSP 与 T03 接入设计一起确认。
3. 建立镜像架构矩阵。Hub 跟随 Compose 管控宿主架构（ARM64 现场对应 `linux/arm64`），CPU 镜像与训练节点同为 `linux/amd64`（现场若另有 CPU 服务器再核对其架构），DCU 镜像为 `linux/amd64`。逐项确认构建主机、正式入口、离线依赖和部署宿主。各交付包使用同一已提交源码，按仓库配置归档。
4. 锁定依赖版本并纳入离线构建和导出校验。记录源码 SHA、平台架构、镜像 ID/digest、包 SHA256 及回退版本。

**完成条件**　三套镜像按构建矩阵离线构建并在各自目标架构启动。Hub 验证服务与 Spawner 启动，CPU/DCU 镜像验证双视图及分析依赖，DCU 镜像另验证 DTK/PyTorch。包内标签与 `imgversion.conf` 逐字一致，产物身份与包校验和可复核。

**验证记录**　2026-12-15　已有 Hub、CPU、DCU 镜像定义。已核对 Compose 解析的三项镜像引用与 imgversion.conf 一致，并加载固定版本的 Hub Python 依赖。待确认官方 DTK 基础镜像和离线依赖，完成正式构建、清单、校验与断网加载。 现场结果登记到 [C14](../../../../it/README.md#c14)。
