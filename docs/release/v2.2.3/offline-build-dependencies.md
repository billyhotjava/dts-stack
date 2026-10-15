# 构建机离线依赖目录（S10DC-180）

适用：开发与构建目录 `/opt/prod/s10/v2.2.3`（鲲鹏 ARM64 构建机，Docker 18.09，外网极慢）以及任何运行 `builds/dts-build.sh` 的机器。

## 1. 原则

- 现场是离线环境：交付镜像在启动和作业运行时**不得**访问外网（不下载模型、pip/npm 包、dbt 包、驱动等）。
- 构建可复现：同一提交 + 同一离线依赖 ⇒ 同样的镜像内容，并能通过 sha256 追溯。
- 镜像构建过程**不再自行下载**第三方制品。Dockerfile 只 `COPY` 构建上下文中的本地文件，不再 `ADD <URL>`（远程 `ADD` 每次构建都会重新下载，层缓存无效；2026-10-15 的 `-all --legacy` 构建即因 github 下载 spaCy 模型 `unexpected EOF` 失败）。
- 缺少离线制品或校验和不符时，`dts-build.sh` 在预检阶段立即失败（在任何镜像构建之前），并给出准备命令。联网下载只在显式开启时发生，默认关闭。

## 2. 清单与目录

| 项 | 位置 |
|---|---|
| 清单（入库） | `builds/offline-deps.manifest`：镜像、文件名、sha256、字节数、来源 URL、可选覆盖变量 |
| 工具（入库） | `builds/offline-deps.sh`：`list` / `verify` / `fetch` / `import` / `ensure` / `stage` |
| 制品目录（不入库） | `DTS_OFFLINE_DEPS_DIR`，默认 `<仓库>/builds/offline/deps`（`builds/offline/` 已被 `.gitignore` 和 `.dockerignore` 排除，`git pull` 不会删除，也不会被发送到根目录构建上下文） |

当前清单内容：

| 镜像 | 文件 | sha256 | 字节数 | 来源 | 覆盖变量 |
|---|---|---|---|---|---|
| dts-airflow-om | `en_core_web_md-3.7.1-py3-none-any.whl` | `6a0f857a2b4d219c6fa17d455f82430b365bf53171a2d919b9376e5dc9be032e` | 42778935 | github spacy-models release | `AIRFLOW_MODEL_URL` |
| dts-addax | `addax-6.0.8.tar.gz` | `52b0c34fd2b0bdc544bbc83e147e731b6b3cccd4befe4784d7ee16805dd54775` | 776842872 | github wgzhao/Addax release | `ADDAX_RELEASE_URL` |

大文件不入 git；git 中只保存清单（版本 + sha256 + 大小）。

## 3. 在构建机上准备离线目录

任选一种方式。三种方式都会先写入临时文件、校验大小和 sha256 通过后才以正式文件名出现；校验失败的文件会被删除。

**方式 A：在有外网的机器下载，再拷贝到构建机（推荐，构建机外网很慢时）**

```bash
# 有外网的机器（任意 Linux，同一仓库提交）
DTS_OFFLINE_DEPS_DIR=/tmp/dts-offline-deps builds/offline-deps.sh fetch
sha256sum /tmp/dts-offline-deps/*     # 与上表核对
# 拷贝到构建机（U 盘 / scp 均可），然后在构建机：
cd /opt/prod/s10/v2.2.3
builds/offline-deps.sh import /path/to/dts-offline-deps
builds/offline-deps.sh verify
```

**方式 B：构建机上已有缓存文件（例如上次手工下载的 wheel）**

```bash
cd /opt/prod/s10/v2.2.3
builds/offline-deps.sh import /path/to/en_core_web_md-3.7.1-py3-none-any.whl /path/to/addax-6.0.8.tar.gz
builds/offline-deps.sh verify
```

**方式 C：从内网 HTTP 源或本地路径拉取（显式覆盖）**

```bash
AIRFLOW_MODEL_URL=http://172.17.0.1:8000/en_core_web_md-3.7.1-py3-none-any.whl \
ADDAX_RELEASE_URL=file:///data/cache/addax-6.0.8.tar.gz \
  builds/offline-deps.sh fetch
```

`builds/offline-deps.sh fetch` 不带覆盖变量时直接从清单中的 github 地址下载，只在确有外网时使用。

**校验**

```bash
builds/offline-deps.sh verify            # 全部；或 verify dts-addax
builds/offline-deps.sh list              # 打印清单和当前目录
```

`verify` 输出 `OK` / `MISSING` / `MISMATCH`，任一非 OK 返回非 0，并打印期望路径、sha256、字节数和准备命令。

如需把目录放在仓库外（例如多个工作树共用），设置 `export DTS_OFFLINE_DEPS_DIR=/opt/prod/s10/offline-deps`；`dts-build.sh` 与 `offline-deps.sh` 都读取这个变量。目录与仓库在同一文件系统时，暂存使用硬链接，不额外占用磁盘。

## 4. dts-build.sh 如何使用离线目录

1. **预检**（`preflight_offline_deps`）：本次要构建的镜像中凡在清单内的（`-all` 时为 dts-airflow-om、dts-addax），执行 `offline-deps.sh ensure`。缺失或校验不符 → 打印 `offline build dependencies are not ready; no image was built.` 并退出，不会先跑 Maven/前端构建再失败。
2. **暂存**（`stage_offline_deps`）：构建该镜像前，把校验通过的文件硬链接（不同文件系统时复制）到构建上下文的 `offline-deps/`，并对上下文中的那份文件再做一次 sha256 校验。
   - dts-airflow-om：使用 `builds/offline/.dts-airflow-om-context.*` 下的独立小上下文（仅 Dockerfile + offline-deps/），不再把整个仓库作为上下文发送给 Docker。
   - dts-addax：暂存到 `builds/dts-addax/offline-deps/`（已忽略）。
   - 构建结束或脚本退出时清理暂存目录。
3. **Dockerfile**：`COPY offline-deps/<文件>`，随后在 `RUN` 中按固定 sha256 再校验一次（Addax 使用 `COPY` 而不是 `ADD`，避免本地 tar 包在校验前被自动解包）。`COPY` 的缓存键是文件内容，同一文件的后续构建可以命中层缓存。
4. **追溯**：镜像带标签 `com.yuzhi.dts.offline-deps=<文件>@sha256:<值>`；`builds/legacy-dist/build-manifest-<时间戳>.conf`（或 `builds/dist/...`）记录 `OFFLINE_DEP=<镜像>|<文件>|<sha256>`。

**显式联网（默认关闭）**

- `DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD=1 builds/dts-build.sh ...`：缺失时允许从清单 URL 下载（仍校验 sha256）。
- `AIRFLOW_MODEL_URL` / `ADDAX_RELEASE_URL`：保留原接口，但含义变为“该制品的显式来源”，由构建机上的 `offline-deps.sh` 下载并校验后放入离线目录；不再作为 `--build-arg` 传给 docker build。可以是 `http(s)://`、`file://` 或本地路径。

## 5. 更新某个离线制品的版本

1. 修改 `builds/offline-deps.manifest` 中对应行（文件名、sha256、字节数、URL）。
2. 同步修改使用它的 Dockerfile（文件名 / `ARG ADDAX_VERSION` / `ARG ADDAX_SHA256` / spaCy 行内 sha256）。
3. `bash tests/test_offline_build_deps.sh`：检查清单与 Dockerfile、`OFFLINE_DEP_IMAGES` 一致。
4. 按第 3 节准备新文件，`builds/offline-deps.sh verify` 通过后再正式构建。旧文件可保留在目录中，不影响构建。

新增一个需要外部制品的镜像时：在清单加一行、Dockerfile 用 `COPY offline-deps/...`、把镜像名加入 `dts-build.sh` 的 `OFFLINE_DEP_IMAGES` 和 `build_image_ctx` 的暂存分支。契约测试禁止任何 Dockerfile 使用 `ADD <URL>` / `ADD ${变量}` 或在 `RUN` 中 curl/wget 外网。

## 6. 运行时零网络检查

- 静态契约（无 Docker、无网络，已加入 `tests/run-contract-tests.sh`，`dts-build.sh` 预检会执行）：`tests/test_offline_build_deps.sh`
  - Compose 不得设置 `PIP_ADDITIONAL_REQUIREMENTS` / `_PIP_ADDITIONAL_REQUIREMENTS`，不得含 `pip install`、`dbt deps`、`apk add`、`apt-get`、`git clone`，curl/wget 只能访问 127.0.0.1/localhost/dts-* 内部服务；
  - 入口脚本与运行时脚本（`builds/*/docker-entrypoint.sh`、dbt entrypoint/verify、`services/dts-dbt/*.sh`、OpenMetadata ingestion 脚本、`dts_runtime`、Airflow 插件）同样禁止安装/下载；
  - 生成的 Addax DAG 不得 `force_pull=True`、不得使用 virtualenv/pip；
  - dts-dbt 与 dts-airflow-om 镜像必须设置 `DBT_SEND_ANONYMOUS_USAGE_STATS=false`。
- 镜像实测（需要 Docker 和已构建镜像，构建后、打包前在构建机执行）：

```bash
bash tests/verify_offline_runtime_images.sh \
  --airflow dts-airflow-om:2.9.3-om --dbt dts-dbt:1.10.0 --addax dts-addax:6.0.8
```

  以 `docker run --network none` 运行：Airflow 管理 API 启动时的全部导入、`spacy.load("en_core_web_md")`、OpenMetadata PII 引擎加载（模型缺失时上游代码会尝试 `spacy.cli.download`）、DockerOperator、dbt；镜像环境中无 `_PIP_ADDITIONAL_REQUIREMENTS`；dts-dbt `--version` 与 `verify-dbt-runtime --verify-install`；dts-addax 跑一个 streamreader→streamwriter 作业。

## 7. 仍依赖构建机网络/镜像源的部分（未纳入离线目录）

这些在构建时经由镜像源获取，版本由锁文件或显式版本固定，并由 Docker 层缓存复用；在依赖输入不变时不会重复下载：

| 镜像 | 构建时获取 | 固定方式 |
|---|---|---|
| dts-dbt | pip（`PIP_INDEX_URL`） | `requirements.lock` + `--require-hashes`，基础镜像 digest 固定 |
| dts-airflow-om | pip 三步（`PIP_INDEX_URL`） | 顶层包版本固定；传递依赖由解析器在构建时决定（后续可改为 constraints/wheelhouse） |
| dts-admin-webapp / dts-platform-webapp | npm 安装 pnpm、`pnpm install --frozen-lockfile`（`NPM_REGISTRY`）、`apk add nginx` | pnpm-lock.yaml（含 sha512 integrity）；apk 包为 Alpine 3.20 分支最新 |
| 后端 JAR（Maven 容器） | Maven 依赖（`MAVEN_MIRROR_URL`，缓存在 `~/.m2/repository`） | pom 版本固定 |
| 基础镜像 / 第三方镜像 | `docker pull`（`builds/pull-images.sh`） | 标签（dbt、Addax JDK 为 digest） |

legacy 后端镜像（`Dockerfile.offline`）构建时不联网。第三方镜像不在本交付包的 `images/` 中，按既有方式单独离线交付。
