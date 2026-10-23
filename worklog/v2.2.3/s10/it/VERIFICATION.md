# 当前交付复核（2026-10-23）

输入为 v2.2.3 已提交源码 `58ad8259e28a16a9d4f5c1631d8d878855df7bca`。模型 ZIP 沿用四份正式 20261020-r2 一体化包，与当前 delivery-manifest.json 的哈希一致；本次没有重新生成模型或构建应用镜像。

- 4 ZIP、17 份导入 Excel、364 行样例、24 张当前/候选/示例屏全部通过 content-index.json 覆盖范围内的来源、哈希、ZIP CRC、模型 ref 闭合、Excel/CSV、表头映射及引用表检查。
- 24 张屏按本分支 ScreensPage 实际导入顺序正规化后校验，全部通过，SQL、组件 ID 保留。源 JSON 为 v2；当前前端正规化器提交格式仍为 v1，后端支持 v2 并接受 v1，不能拿原始 JSON 直接套用前端提交格式检查。screens-verification.json 同时记录输入与正规化版本。
- 既有 `manage.py check --origins` 通过：261 个历史资产、93 个指标、17 张 ODS 的既有校验不变。
- 原有交付目录 31 项回归测试通过。使用已存在的 ARM64 `dts-dbt:1.11.2` 中 Python/PyYAML 环境；初次使用纯 Python 镜像缺少 PyYAML，修正测试工具环境后全量通过，没有改测试断言或在运行容器安装依赖。
- 财务新增 4 张示例为已提交 demo/ 文件的字节一致副本；既有 finance/verify 证据已在一次性数据库执行 44 条 SQL，Chrome 95 使用真实 SQL 结果绘制预览。本次不把该预览当成已登录平台的真实导入验收。

仓库根目录复核：

```sh
docker run --rm --network none --security-opt seccomp=unconfined \
  -e PYTHONDONTWRITEBYTECODE=1 -v "$PWD:$PWD" -w "$PWD" \
  --entrypoint python dts-dbt:1.11.2 -B worklog/v2.2.3/s10/it/check_content.py --origins
docker run --rm --network none --security-opt seccomp=unconfined \
  -e PYTHONDONTWRITEBYTECODE=1 -v "$PWD:$PWD" -w "$PWD" \
  --entrypoint python dts-dbt:1.11.2 -B -m unittest discover -s worklog/v2.2.3/s10/it -p 'test_*.py'
docker run --rm --network none --security-opt seccomp=unconfined \
  -v "$PWD:$PWD" -w "$PWD" maven:3.9.9-eclipse-temurin-21 \
  /opt/prod/s10/v2.2.3/builds/offline/jira-20261021-tools/node-v22.18.0-linux-arm64/bin/node \
  worklog/v2.2.3/s10/it/check_screens.cjs
```

Node/TypeScript 只用于构建机离线检查。GitNexus 检查范围仅新增的交付校验脚本，自身调用为 LOW，不触及应用流程。

未执行：本次全部屏的真实平台导入、完整页面/参数/权限验收、正式应用构建和部署。已有模型执行和设备浏览器证据按其原日期与范围保留，不扩写为本次已完成的阶段。
