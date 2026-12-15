# F6/S2/T01 封装海光CPU与BW100离线镜像

[部署 JupyterHub 海光多节点底座与双视图接入](README.md) · 运维与平台开发 · 2 人日 · `DRAFT`

**输入**　硬件供应商交付的 BW100 官方 DTK + PyTorch 离线基础镜像、`imgversion.conf`、`builds/dts-build.sh`、`builds/offline-deps.manifest`。遵循 [Sprint 共同约定](../../../../README.md#共同约定)。

**工作内容**　
1. 在 `builds/` 下新增三套镜像构建目录并严格登记到仓库根目录 `imgversion.conf`（不生成未声明标签）：
   - `IMAGE_DTS_JUPYTERHUB`（`dts-jupyterhub`）：JupyterHub 核心服务 + `KubeSpawner` + `DockerSpawner` + `jupyterhub-idle-culler` + 自定义 DTS Header/OIDC 认证器；
   - `IMAGE_DTS_JUPYTER_CPU`（`dts-jupyter-cpu`）：基于标准 `linux/amd64` `python:3.11`，预装 `jupyterlab>=4`、`notebook>=7`、`jupyterhub-singleuser`、`papermill`、`numpy/pandas/scipy/scikit-learn/matplotlib/plotly/seaborn/psycopg/sqlalchemy` 及轻量 `dts_env` 数据连接辅助模块；
   - `IMAGE_DTS_JUPYTER_DCU`（`dts-jupyter-dcu`）：以 BW100 匹配宿主机驱动版本的官方 DTK + PyTorch 镜像为基线，仅薄封装 `jupyterlab>=4`、`notebook>=7`、`jupyterhub-singleuser`、`papermill` 及风电时序/代理模型常用依赖，不重新编译底层 HIP/PyTorch。
2. 统一配置 `jupyter_server_config.py`：允许同源 iframe（`Content-Security-Policy: frame-ancestors 'self'`）、默认同时开启 `/lab` 与 `/tree` 入口、禁用运行期联网下载依赖。
3. 锁定依赖版本清单（`requirements.lock`），将三套镜像纳入离线构建与导出校验脚本，记录镜像体积预算与 SHA256。

**完成条件**　三套镜像在离线环境下可复现构建、启动并自检通过（`jupyter lab --version`、`jupyter notebook --version`、`python -c "import torch, pandas, scipy"`），镜像名与标签与 `imgversion.conf` 逐字一致。

**验证记录**　尚未执行。在 [C14](../../../../it/README.md#c14) 下登记基础镜像 digest、DTK 版本号、产物镜像 ID 与离线自检日志。
