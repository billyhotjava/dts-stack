# S10DC-199～205 构建、部署与页面验收（2026-10-26）

服务器：116.204.84.99；开发/构建目录：/opt/prod/s10/v2.2.3；部署目录：/data/dts-stack。
实际构建提交：`2e96db9394145d0e75a203323ffc1d1fd8b2588f`，分支 `v2.2.3`。

## 正式构建与镜像

源码构建前后提交一致且工作区干净；镜像名称/tag 均取本分支已提交 imgversion.conf，部署 .env 和 Compose 最终解析一致。所有归档已核验配置摘要、镜像 ID、linux/arm64 和 SHA256；未制作升级包。

| 服务 | 正式标签 | 镜像 ID |
|---|---|---|
| dts-admin | `dts-admin:1.0.0` | `sha256:175a8a388be37177c165c19a2971b689ea31259701af88fbf179b621a90a0d92` |
| dts-platform-webapp | `dts-platform-webapp:1.0.0` | `sha256:c1c009bb8ce304646dc94fcf5271ee1c264b9a09024b91a22002e6ca74a4be78` |

归档及校验和详见 [release-record.json](release-record.json)，实际文件保存在本服务器 `builds/legacy-dist/`。两台服务器标签相同但镜像/分支不同，不可互换归档。

正式入口：`DTS_BUILD_EXPECTED_SHA=2e96db9394145d0e75a203323ffc1d1fd8b2588f bash builds/dts-build.sh --image dts-admin dts-platform-webapp --legacy`。构建前另一会话推送了仅含部署文档的 2e96db939；预期提交校验阻止使用旧 SHA，核对后改用最新提交。修复代码与 abe245225 一致。镜像 OCI revision 与正式构建清单均指向 2e96db939。

管理服务健康接口返回 UP；门户菜单记录 ID 5 标题为“数据大屏”；Liquibase `20261026-01-screen-menu-label` 已于 22:37:14 执行。

## 容器部署

仅在 `/data/dts-stack` 使用现有 `docker-compose.legacy.yml` 和项目名 `dts-stack`，执行 `up -d --no-build --no-deps --force-recreate`。新版先升级 dts-admin，健康后升级前端；旧版仅升级前端。

所选容器均运行本次镜像，前端 HTTP 200；其他容器 ID 未变化，原挂载、.env、imgversion.conf、Compose 文件均保留。详见 [deployed-containers.json](deployed-containers.json)。旧镜像仍可按 ID 找到，回滚依据见 [rollback-image-references.json](rollback-image-references.json)。未执行环境初始化、数据备份、手工业务 DDL 或 dbt 构建；新版管理服务随正常启动执行 Liquibase 升级。

## 真实页面验收

- 浏览器 Chrome 95.0.4638.0，实际登录部署站点，无接口替身。
- 新设备 JSON 只在验收副本中绑定现有数仓数据源，未覆盖用户原大屏；临时验收副本已删除，验收前后大屏列表 ID 一致。
- 逾期查询实际完成，六列含责任人，2 行逾期天数为 56/26；页面表格正常。
- 甘特图宽 1816px，不显示设备总数；底部依次为逾期/节点/资金；详情弹窗显示 56d 和风险列表。
- 1366×768 与 375×768 的管理页和菜单已检查；窄屏打开菜单再检查。主动阻断外部 Iconify 服务，实际请求数为 0，图标正常，无脚本错误。

设备/API：[equipment-browser.json](equipment-browser.json)；菜单：[menu-browser.json](menu-browser.json)。

![设备交付实例](equipment.png)

![管理页](menu-1366.png)

![窄屏菜单](menu-375.png)

普通未组合组件的多选、同时缩放、相对比例、一次撤销和同时移动，均通过真实鼠标操作验收。测试仅使用两块静态矩形；临时大屏已删除。详见 [designer.json](designer.json)。

![实际设计器多选缩放](designer.png)

## Jira 状态与验收边界

S10DC-199～203 已完成本轮验收并转为“已解决”（完成）。204、205 的代码和实例已发布到 Git，前端镜像已部署，但两版本完整财务数据链路尚未验收，保持“开放”；新版数据库 `public.biz_ads_research_fund_status` 不存在，旧版存在，见 equipment-browser.json 的 modelPresence（依次为财务/设备）。

已有大屏配置不会随容器升级自动改写。测试布局/SQL 更新时，需要重新导入对应分支 IT 目录的设备/财务 JSON，或在已有实例中应用同样配置。dbt ZIP 和 Excel 未改，未为验收重建业务表。

部署站点：https://bi.test.yuzhicloud.com。
