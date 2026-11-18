# Sprint 109 F2/F3 合并及鲲鹏部署记录（2026-11-18）

## 已完成

- 已将修复 d0849bd2a 与 v2.2.4 的部门维度表重构/交付记录 2d2744466 合并，功能合并提交 **37628e99e0c9db8fa0c9e0a255038a3ef1015bea**，已推送 origin/v2.2.4。
- 已删除本机独立分支 `fix/s109-f2-f3-review`（该分支未单独推送到远程）。主工作区原有 22 份未提交差异经暂存保护、合并后恢复，归一化差异逐项一致；未将它们夹带进提交或正式构建。
- 84.99 从干净 v2.2.4 经 `fetch`、`merge --ff-only` 更新到同一功能 SHA，再从正式入口构建 dts-ingestion、dts-platform、dts-platform-webapp 三个 ARM64 镜像和正式交付包。
- 从核验后的包内镜像归档导入镜像，使用 `/data/dts-stack` 的现有 `docker-compose.legacy.yml`、项目 `dts-stack`，依次 `up -d --no-build --no-deps --force-recreate` 三个服务。每项实际 HTTP 健康检查通过后才更新下一项。
- 更新完成时间：2026-11-18 09:46:24（Asia/Shanghai）。后续再次核对三项 HTTP 200、后端健康 UP、重启次数 0，未发现手动恢复错误列或本轮观测仓库/端点异常栈。

## 构建和包一致性

命令：`DTS_BUILD_EXPECTED_SHA=37628e99e0c9db8fa0c9e0a255038a3ef1015bea bash builds/dts-build.sh --image dts-ingestion dts-platform dts-platform-webapp --legacy --opmanager-output /var/tmp/dts-release/s109-f2f3-merged-20261118`。

构建前、构建后远程源码均为上述 SHA 且工作区干净。镜像 tag 逐字匹配已提交的 imgversion.conf，SHA256 为 `8bee06f80137e55e58746828b6d9c5e925315c82298455dfb8ef1697f7e530ef`；没有增加临时标签或覆盖版本配置。

| 正式 tag | 已运行的镜像 ID（均 linux/arm64，revision 均为功能合并 SHA） |
| --- | --- |
| `dts-ingestion:1.0.0` | `sha256:76cdb03a06f4e53299634c97e194b2d3330bd9989834fd49187c168bbeca200a` |
| `dts-platform-webapp:1.0.0` | `sha256:dae1c701534cd4e5a543772b1bee0d54e6e52042cea22b8a591dd79f6e3a2f34` |
| `dts-platform:1.0.0` | `sha256:8a90f3f7d8b07cf520b434010ce954aedf14a650b7de33c99523a567ea57fce8` |

交付包：`/var/tmp/dts-release/s109-f2f3-merged-20261118/dts-opmanager-upgrade-20261118-093404.tar.gz`，1043340044 字节。

包 SHA256：`6e52d0ae78fac4d1c68337976efeefc021ed9907913dce6abc5d09dbcb2562aa`。

已核对包内 imgversion.conf、release-manifest、所有运行文件校验和、三个镜像归档校验和、归档内 Config/image ID、RepoTags、源码 revision、架构，以及实际 Docker 镜像。正式 `dts-upgrade-lite plan` 通过。详见 [包核验](evidence/package-verification.json)。

本轮按三个应用镜像选择发布，未执行会停启整栈的全包 apply，未单独复制包内运行脚本到部署目录。

## 合并与本机验证

两处文本冲突均在工作台状态选项，保留四态过滤及部门维度表重构。补齐三处历史测试预期：目录仓库不再按旧模型状态过滤，页面不再要求共享定义的保存/创建/确认入口；原有搜索、可见域、分页和模型操作检查继续保留。

| 验证 | 结果 | 证据 |
| --- | --- | --- |
| 标准 Maven 全部平台/接入测试源码编译 + 定向回归 | 平台 96、接入 14，通过，无跳过 | [Maven](evidence/merged-maven.log) |
| 前端回归 | 其它 20 文件 281 项通过；共享定义旧断言更新后源码契约 9 项通过，共 290 项覆盖 | [整组首轮](evidence/merged-frontend-tests.log)、[源码契约补验](evidence/merged-source-contract.log) |
| TypeScript + Chrome95 legacy 生产构建 | PASS | [前端构建](evidence/merged-frontend-build.log) |
| 仓库交付契约 | 31 PASS | [交付契约](evidence/merged-shell-contracts.log) |
| 合并提交前 GitNexus | HIGH，67 个已索引符号，8 条流程；无 partial/truncated，显式绑定修复 worktree | [图变更](evidence/merge-detect.json) |

没有宣称全仓全部测试通过；前轮已在原始基线复现的扩展 ODS 准备失败另见 [修复阶段报告](../f2-f3-review-fix-20261118/README.md)。

## 部署与运行态验证

- 三个新容器的镜像 ID 和 revision 均与核验后的正式包一致；平台、接入的 `/management/health` 返回 HTTP 200 / UP，前端首页 HTTP 200。
- 新增批量观测端点使用平台服务身份请求，返回 HTTP 200，并读到实际最近执行；无认证请求返回 403。
- `20261118-01-department-dimension` 已执行一次。共享定义仍为 CURRENT 18 个；模型状态仍为 DRAFT 25 个、PUBLISHED 46 个。没有退役共享定义或清理模型/仓库业务数据。
- 原 `.env`、imgversion.conf、Compose 的文件 hash 及三个容器挂载保持一致，其余容器的 ID / image ID 保持一致。未操作 25.38 模拟现场服务器。
- 后台任务在用户追加“不用备份，直接更新容器”指示前已完成；之后仅进行只读运行态复核，没有再新增备份或重复重建。已有操作记录保留，数据库 dump 未复制进仓库。

详见 [部署结果](evidence/deployment-result.json)。完整远程构建、校验、部署日志位于 `/var/tmp/dts-release/s109-f2f3-merged-20261118/`。

本轮已完成源码/开发测试、ARM64 正式构建/交付包、三个应用容器重建和运行态 smoke。完整真实业务页面验收、现场退役和实际回滚演练未执行，不据此宣称 Sprint 全部验收或 G3 全部通过。
