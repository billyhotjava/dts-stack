# F9/S4：用友 ERP 明细接口接入与端到端验收

归属：[F9 用友 ERP 接入](../../README.md) · 状态：**IN_PROGRESS** · 优先级：P0

## 1. 本期交付

打通项目预算执行明细这一个只读接口的完整链路：

- 从 DTS 托管连接出发，经手动及周期采集，进入 PostgreSQL ODS。首期不依赖“测试连接”和预览（ADR-F9-08）。
- 样件接口为 `POST /nccloud/api/pim/bi/queryData`，请求体 `{}`，记录在 `data.datas`。
- 正式配置以用友对 [F9 §6](../../README.md#6-待用友确认联调前) 的答复为准。

T02 的协议确认、授权与连通性预检查可先于 S1～S3 进行。使用 84.99 正式容器的换令牌及取数实测依赖具备相关能力且获准部署的正式包。T01 依赖 S1、S2/T01 完成；页面和正式环境验收依赖 S1～S3 及部署确认。

通用 REST 的分页、失败恢复和并发发布验证沿用 [Sprint109/F2/S7/T03](../../../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S7-API分页落库与取消安全/T03-验证通用REST采集与恢复边界.md)。真实用友联调结果同时回填 [Sprint109/F2/S9/T02](../../../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S9-平台接入验收与业务系统联调/T02-完成ERP实际接入联调与对账.md)（PG-107 / S10DC-353），两处使用同一组证据。

PBS 档案、项目预算档案、采购大屏指标在各自接口、字段和口径确认后另行安排。本期用第二个模拟资源演示“同一连接配置第二个接口、独立落表”。

## 2. 配置示例（以用友答复为准）

完整填写步骤见 [S2/T02 配置说明](../S2-OPM配置方式与凭据工具/T02-OPM连接配置说明与引擎验证.md)。保存后的连接配置大致如下（`<…>` 由 S2/T01 小工具输出）：

```json
{
  "baseUrl": "https://<用友主机>:<端口>",
  "auth": {
    "provider": "jwtLogin",
    "loginUrl": "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=<应用编码>&biz_center=<账套编码>&client_secret={{secrets.password}}&signature=<令牌签名>",
    "loginMethod": "POST",
    "tokenPath": "data.access_token",
    "expiresInPath": "data.expires_in",
    "tokenPlacement": "header",
    "tokenHeaderName": "access_token"
  },
  "secrets": { "password": "<URL 编码后的加密密钥，托管保存>" },
  "defaultHeaders": {
    "client_id": "<应用编码>",
    "signature": "<{} 的业务签名>",
    "repeat_check": "Y",
    "ucg_flag": "y",
    "Content-Type": "application/json;charset=utf-8"
  }
}
```

接入任务：

```json
{
  "method": "POST",
  "path": "/nccloud/api/pim/bi/queryData",
  "bodyTemplate": {},
  "recordPath": "data.datas",
  "responsePolicy": {
    "successPath": "success",
    "successValue": true,
    "codePath": "code",
    "successCode": "1000000000",
    "totalPath": "data.total"
  },
  "landing": { "writeMode": "replace_snapshot", "allowEmptySnapshot": false }
}
```

- 同步模式为全量；手动执行和周期执行使用相同配置。
- 内网可达范围由现场网络规则控制。如部署设置了非空 `private-targets`，目标主机和端口须在名单中（[S1/T01](../S1-采集引擎最小改动/T01-服务端放行内网ERP地址.md)）。
- 首期使用单个无分页资源和空的专用目标表。只有在用友确认只读查询可安全重放且固定 `Idempotency-Key` 不导致跨周期或跨查询复用数据时，才添加 `Idempotency-Key: dts-readonly-query`。

## 3. 任务与验证

| Task | 产出 | 状态 |
|---|---|---|
| [T01](T01-Mock-OPM服务端与example.json全链路集成测试.md) | 本机模拟 OPM 服务端加独立 PostgreSQL 的集成测试：鉴权、每行内容、二次快照、失败保留 | DRAFT |
| [T02](T02-用友真实环境联调四阶段交付与数据核对.md) | 联调准备、四阶段交付、真实接口对账、现场页面与未决业务项留证 | DRAFT |

1. **本机源码与测试**：
   - 后端：`mvn -f source/pom.xml -pl dts-ingestion -am verify`，按 [Sprint109 已核实的运行条件](../../../../../sprint-109-202611-protocol-ui-review/it/f2-data-integration/full-regression-20261117.md#环境与复现) 准备独立测试库，并核对用例确实执行。
   - 前端：执行 [S3 的命令](../S3-连接管理与接入向导补齐OPM配置/README.md#2-验收场景)。
2. **正式构建与交付包**：84.99 按仓库正式入口构建同一提交的 ARM64 镜像和交付包，核对 `imgversion.conf`、实际镜像、清单与校验和。
3. **容器部署与 ARM64 整栈验收**：
   - 经用户确认后，在正式 Compose 环境部署同一交付包。需要额外限制内网目标时，配置 `DTS_INGESTION_API_PRIVATE_TARGETS`。
   - 检查实际镜像和有效配置。
   - 在 84.99 正式镜像的采集容器中，用模拟 OPM 服务端重跑 S2/T02 的引擎验证。
   - 用获准的只读端点检查取令牌、取数和落库；核对业务异常或总数不符时保留旧快照。
   - 25.38 如纳入现场模拟验收，只接收已核验的同批正式交付包。
4. **真实 ERP 与页面验收**：
   - 分别记录真实用友测试账套和现场页面的受测版本、账号权限范围、操作和结果。
   - 删、改、增和故障类测试只在获准的测试账套、由用友配合执行。
   - 客户侧浏览器覆盖 Chrome 95。

| 用例 | 执行环境 | 通过标准 |
|---|---|---|
| S4-TC01 托管连接 | 本机模拟、真实测试账套、现场页面 | 按配置说明保存成功；加密密钥按托管密钥保存，再次打开不回显 |
| S4-TC02 手动执行 | 同上 | 一次手动执行成功取令牌并取数；令牌失败、业务失败时执行记录中的提示可区分，且不含密钥和签名 |
| S4-TC03 首轮全量 | 本机模拟、真实测试账套 | 发布后逐行比对 JSON 内容和出现次数。模拟样本为 115 行 × 39 字段，另含 1 行重复记录：首期快照保留全部 116 行 |
| S4-TC04 当前数据正确 | 本机模拟；真实变更只在获准测试账套、用友配合时执行 | 第二轮改 1 行、删 1 行、增 1 行后，ODS 中完整的记录内容与出现次数均和源数据一致。网络中断及业务或总数校验失败均保留上一成功批次 |
| S4-TC05 第二资源 | 本机模拟 | 同一连接在另一任务配置不同资源路径和记录路径，使用相同的签名请求体并独立落表 |
| S4-TC06 业务范围与差异 | 真实测试账套、业务对账 | 记录组织与期间范围、业务键、金额单位、状态映射；无法取得的字段或签认，登记差异、责任方和待验收项 |

## 4. 完成标准

- [x] T01 的模拟服务端与 PostgreSQL 验证通过，首轮样本、第二轮变更和失败情况均可复核。
- [ ] T02 的四阶段证据归档到 [Sprint110 验收目录](../../../../it/README.md)，Mock、真实测试账套、现场页面和业务结果分开记录。传输验证完成后，PG-107 / S10DC-353 按 Sprint109 原定的业务对账和双方签认条件判断是否关闭。
