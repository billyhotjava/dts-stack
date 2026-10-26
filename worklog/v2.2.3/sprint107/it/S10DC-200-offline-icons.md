# S10DC-200：菜单图标离线显示修复

日期：2026-10-26。范围：dts-platform-webapp 公共图标组件。

## 原因和复现

旧鲲鹏 116.204.25.38 的 06patch 页面使用 solar、eva、carbon 等图标名称，
运行时由 @iconify/react 向 api.iconify.design、api.simplesvg.com、api.unisvg.com 下载 SVG 数据。
本地图标只注册了 local 前缀。公网不可用时，图标槽位仍有宽高，但内部没有 SVG，刷新或新隐私会话无效。

在实际旧版页面使用独立浏览器会话、1366×768 视口实测：

| 条件 | 抽查的 8 个目录菜单 |
|---|---|
| Chrome 95.0.4638.0，允许公网 | 8 个有图标 |
| Chrome 95.0.4638.0，仅屏蔽公网、后端正常 | 1 个有图标，刷新后不变 |
| Chrome 154.0.8037.97，同样屏蔽公网 | 1 个有图标，刷新后不变 |

联网图标接口返回 200，屏蔽公网时菜单接口正常，页面无 JavaScript 异常。
复现记录在本机 /tmp/s10dc200-comparison.json 和 /tmp/s10dc200-chrome95-*.png。
v2.2.3 源码的公共组件有同样的公网加载方式。

## 修改

- Icon 和 registerLocalIcons 使用同一个 @iconify/react/offline 存储与渲染器，不再自动请求图标公网 API。
- bundled-icons.json 内置两个分支前端与内置菜单实际使用的 95 个图标，覆盖 8 个第三方图标集。
  没有新增 npm 依赖，也没有修改 lockfile。构建与部署不需要补下载图标。
- 未识别的命名空间或图标名称回退为 local:ic-menu；既有本地 SVG、裸名称 Lucide、name 别名、
  空值、显式 url: 图片、尺寸与颜色行为保留。
- 两个旧名称在官方图标集中不存在：solar:cube-bold-duotone 使用 solar:box-bold-duotone，
  solar:function-bold-duotone 使用 solar:calculator-bold-duotone。保留旧名称兼容，未修改数据库菜单。
- bundled-icons.LICENSE.md 记录第三方作者、许可全文/链接、npm 包精确版本及 integrity。
- 新增 offline-icons.test.tsx，检查离线导入、各图标集实际 SVG 渲染、未知名称兜底、旧调用方式，
  并扫描前端和内置菜单定义，防止已有图标名称漏打包。

编辑前已执行两个分支 Icon、registerLocalIcons 的 GitNexus 上游分析。
结果为 UNKNOWN、未解析到上游调用；这不能说明公共组件无使用者。
人工核对主入口注册、本地 SVG 注册、菜单图标和页面公共图标，提交前再执行 staged detect-changes。
未修改菜单业务结构、业务数据、模型 ZIP、其他会话的甘特图及表格改动。

## 源码验证

v2.2.3：23 项图标回归、3 项相邻菜单回归，共 26 项通过；TypeScript tsc --noEmit 通过。
原始日志：/tmp/s10dc200-final-unit.log、/tmp/s10dc200-typecheck.log。

已使用 Biome 检查本次代码及图标 JSON，git diff --check 通过。
测试时先确认原实现不能通过新增离线回归（20 失败、3 通过），修复后通过。
测试依赖安装使用 frozen lockfile，不改依赖版本或锁文件。

## 构建、部署与后续验收

用户于 2026-10-26 明确选择“先完成修复提交，稍后再构建部署”。
本次不执行前端生产构建、镜像构建、交付打包或容器升级；保留现场原镜像和运行容器。
修复后的真实页面验收尚未执行，Jira 不应标记已解决。

后续在对应分支干净的开发目录通过 builds/dts-build.sh 只构建 dts-platform-webapp，
镜像名称与完整 tag 必须读取各自分支 imgversion.conf。在 /data/dts-stack 使用原 Compose 发布。
发布后以 Chrome 95 独立新会话屏蔽三个图标公网域名，检查菜单、展开箭头、常用页面、刷新，
同时确认无图标公网请求、无空白图标。1366×768 和窄视口分别截图留证，再更新 Jira 状态。
