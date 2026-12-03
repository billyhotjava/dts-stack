# T04：预设地图离线 GeoJSON 内置化与断网渲染闭环

- **唯一标识**：`V225-F1/S9/T04`
- **原事项 / Jira**：`PG-130` / [S10DC-376](https://jira.yuzhicloud.com/browse/S10DC-376)
- **协议条款**：`2.3.2.8-2`（PDF p.9，**GAP-42**）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

### 1. 源码核验根因（基线 `4f6238c41`）

- `geoJsonCache.ts:6-47` 将中国地图、世界地图及 34 个省级行政区划的 GeoJSON 地址全部硬编码为公网 URL `https://geo.datav.aliyun.com/areas_v3/bound/...`，且 `source/dts-platform-webapp/public/` 下**无任何本地 GeoJSON 静态资源**；
- 在离线/内网交付环境中，公网拉取必然失败并触发降级逻辑（`useEChartsLoader.ts:94-118`、`specialCharts.tsx:227,368-442`），导致地理地图退化为卡片网格列表，无法满足离线地图可视化要求。

### 2. 极简离线化实现方案（原则一 + 原则二，零公网依赖）

1. **静态离线资产内置**：
   - 将中国地图、世界地图及 34 个省级行政区划 GeoJSON 静态文件统一内置到 `source/dts-platform-webapp/public/assets/geojson/` 目录，随前端生产构建直接打入离线 Docker 镜像与正式交付归档包（不依赖部署期联网下载，也不新建后台地理存储服务）。
2. **默认切换为同源本地加载（`geoJsonCache.ts`）**：
   - 将 `geoJsonCache.ts` 默认地图路径全部改为同源相对路径 `/assets/geojson/<file>.json`（保留可选的 `runtime-config.js` 基路径覆盖项以便现场定制扩展），彻底切断对 `https://geo.datav.aliyun.com` 的默认外网请求；
   - 保持无外部依赖与 State-Pull 零耦合（`S9/T01` 大屏服务端 PDF 地图轮廓渲染可独立复用同套离线 GeoJSON 资产）。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：
  1. 静态核对 `public/assets/geojson/` 下中国、世界及 34 省全部 GeoJSON 文件存在且为合法 JSON；
  2. 断网（禁用全部外网访问）场景下验证预设中国/世界/省级地图正常加载 ECharts 地理图层，不再回退为卡片列表；
  3. 前端 `tsc --noEmit`、Vitest 回归及 Chrome 95 生产构建（`LEGACY_BROWSER_BUILD=1`）通过，并核对离线构建产物完整打包 `assets/geojson/`。
