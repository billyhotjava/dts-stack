# Addax 6.3.0：84.99 ARM64 验证（2026-11-18）

仅构建并导出 Addax 镜像，未制作整栈交付包，未部署。镜像名以已提交的 `imgversion.conf` 为准。

| 验收项 | 实测 |
|---|---|
| 构建路径与入口 | `/opt/prod/s10/v2.2.4`，干净的 `v2.2.4`；`DTS_BUILD_EXPECTED_SHA=<下列源码 SHA> builds/dts-build.sh --legacy --image dts-addax` |
| 已验收源码 SHA | `f6d422020bc7ebe5d23ff1542422c58877a01f5c` |
| 正式镜像 | `dts-addax:6.3.0`，`linux/arm64`，ID `sha256:9f030bf62c2cd94718a6312a71c620930a5e3e9777786fc490e16e8cf1360dad`，revision 与源码一致 |
| 已验收归档 | `builds/legacy-dist/dts-addax_6.3.0-20261118161831.tar`，SHA-256 `7c5f624e47510b68d9b651ae188b8c93e5f8ed0d7ec5e73f41cce2ad7336be68`；已核对归档内 tag 和配置 ID |
| 旧镜像 | `dts-addax:6.0.8`，ID `sha256:19c78a752324f1a67d3b6f3c9a46b762740b30965ffca1b08a5fdb08acc836cc`，验证前后未变 |

**不要发布批次 20261118161323。** 首轮镜像编译成功，但正式断网作业失败：精简 JRE 不含 `jdk.random`，streamreader 无法实例化 `Xoroshiro128PlusPlus`。修复使用与编译阶段同一份固定摘要的 Temurin 17 JDK，并检查运行模块。新批次从 Git 重新正式构建，未对旧容器或镜像打补丁。

## 功能验证

- 本机：真实 PostgreSQL 17.6 与两版引擎，覆盖合法/非法日期、空值、历史输入重复执行、逻辑行号和引擎计数。新增版本的普通 JDBC 作业还验证了 boolean、前导零 bit(3) 和 JSONB。31 项仓库契约、22 项 Airflow 算子测试和 10 项接入服务运行控制测试通过。
- 独立旧脚本 `tests/test_dts_build_addax_runner.sh` 的模拟仓库缺少 `bin/lib/dts-runtime-files.sh`，在升级前基线也同样失败，未将其计为通过。实际 runner 已在本机和 ARM64 正式镜像中执行。
- 84.99：正式镜像内三个一次性容器均使用 `--network none`。原生 stream 作业读写 3 条，错误 0。另两个作业经镜像内 `addax-env-runner.jar` 启动：CSV 返回两条、引号内逗号保留、空字段为 NULL、原始行号 2/3；Excel 选择第二张工作表，中间空列不左移、跳过空行后物理行号为 2/4。两者都是 2 条、0 错，runner 退出码 0。
- 已比较验证前后运行中 `dts-stack` 的容器 ID，无变化。未切换 Airflow/DTS 生产任务的镜像引用，未验证现场历史模板和真实页面；留至单独授权的部署阶段。

原始验收输出在 84.99 的 `/tmp/dts-addax630-f6d422020/`；正式构建清单同目录副本已归档。
