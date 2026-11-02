# F2 正式构建与部署记录（2026-11-02）

状态：镜像构建及测试环境部署完成，关键页面冒烟完成；F2 业务验收仍为 IN_PROGRESS。

## 源码与构建

- 目标：116.204.84.99，linux/arm64。
- 开发目录：/opt/prod/s10/v2.2.3，分支 v2.2.3。
- 正式构建提交：948f65a2b34835d31ef9d937883cc1bfdae80a0b，已推送；构建前后源码工作区干净。
- 合并了另一会话的审查及原型任务文档，保留两边内容。合并后源码无业务逻辑变化。
- 第一轮构建在 Modernizer 拦截三个 Optional.get() 后停止，未部署失败制品。仅修改三个取值为 orElseThrow()，16 项相关回归通过；影响分析及提交前 detect-changes 均为 LOW。
- 第二轮正式命令：DTS_BUILD_EXPECTED_SHA=<上述提交> MAVEN_SECURITY_OPT=seccomp=unconfined MAVEN_MEMORY_LIMIT=4g bash builds/dts-build.sh --image dts-platform dts-ingestion dts-admin dts-platform-webapp --legacy。实际使用 --bg 运行，日志路径见 log-checksums.json。
- 正式入口完成静态契约检查、三个后端 JAR 编译打包、前端 TypeScript 检查和生产构建；打包阶段按入口跳过测试，不冒称重新跑过所有单元测试。
- 名称与完整 tag 逐字匹配已提交 imgversion.conf；没有自定义标签或另制升级包。

## 镜像与归档

镜像归档位于 /opt/prod/s10/v2.2.3/builds/legacy-dist/，本轮时间戳 20261102180613。

| 镜像 | 镜像 ID 前缀 |
|---|---|
| dts-platform:1.0.0 | fe135832c8a4 |
| dts-ingestion:1.0.0 | 7fa313d7bbd4 |
| dts-admin:1.0.0 | a95c83b80521 |
| dts-platform-webapp:1.0.0 | d502a4b0c599 |

完整 ID、源码 SHA、ARM64 架构、归档路径/大小/SHA-256 均见 image-verification.json。逐个读取 docker save 归档 manifest/config，核对归档内 tag、配置 ID、架构和源码标签与实际镜像一致。平台镜像中的 dts-dbt-check.zip 已在 --network none 的一次性校验容器内通过 SHA-256 检查；这不等同于完整离线业务验收。

## 部署与迁移

在 /data/dts-stack 使用原 docker-compose.legacy.yml，通过 docker-compose up -d --no-deps，按 platform → ingestion/admin → platform-webapp 发布；项目名维持 dts-stack。部署前再次确认没有排队/运行的接入执行及模型调度。

- 三个后端均 healthy，前端 running（原配置没有容器健康检查），四个容器重启次数均为 0。
- 四个容器实际镜像 ID 与归档一致。Compose/.env/imgversion.conf 的 SHA-256 未变，挂载集合未变，其他服务未升级。
- 三项 20261102 元数据迁移成功，新增五张 modeling_ods_* 表；未执行业务 ODS 的归属确认、ALTER、重建或回填。
- 重建开关保持 dts.modeling.ods-rebuild.enabled=false。
- 旧镜像仍可按 before-containers.json 中完整 ID 定位，没有清理镜像/卷，没有备份业务数据库。
- 应用回退边界：本次仅新增元数据表，保留新增表和历史记录；依据旧镜像 ID 通过正式 Compose 回退指定服务。未执行实际应用回退演练，G3 对应项仍为 GAP，不标 PASS。

## 外部 Chrome 冒烟

浏览器：实际 Google Chrome 156，1366×768；另检查 768×900，未冒称 Chrome95 真机通过。

通过：
1. xiezm 账号登录；从模型工作台选择规划部，可见 6 个专利模型草稿及 2 个共享维度定义。
2. 打开 ODS 模型，显示原有字段与加工配置；切换第二模型形成独立标签。
3. 点击“导出当前修订与字典”，HTTP 200 application/zip；ZIP 完整性正常，含 XLSX、JSON、HTML 字典及 manifest。导出包 SHA-256 为 8d4262164272229ad2b3dc40fe0a336689de5cda81bfb8f9b1016afb59210074。
4. 选择部门后从工作台进入逆向建模，创建上下文接口两次均 200/writable=true；“快速开始”可打开四步向导，上传入口正常显示。
5. 数仓规划业务过程列表正常显示专利台账；窄屏表格可横向滚动，操作按钮可见。

上述稳定场景监听未发现脚本异常或失败接口；截图和分步结果随本记录保存。自动化的 CDP download.saveAs 首次出现临时下载路径 ENOENT，随后通过真实按钮触发并保存 HTTP 响应体完成 ZIP 校验；此错误属于测试工具文件提取，不记成产品导出失败。

待完善与未执行：
- 直接刷新逆向页、尚无部门上下文时，观察到一次 creation-context 400，随后页面显示仅查看权限。重新进入工作台选部门后恢复正常。没有在此轮修改该场景，也未充分定位根因；应补充缺少部门时的引导及刷新回归，不能报告所有页面路径已通过。
- 未重新上传 ZIP、应用导入或构建业务表；未做文件/API/数据库全来源接入恢复、重建启用/恢复演练、完整 Chrome95/离线现场验收。
- 本记录证明正式制品与容器一致及列出的页面冒烟，不将全部 Story/Task 标记 DONE。
