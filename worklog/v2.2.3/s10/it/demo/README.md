# 大屏配色示例（以设备采购驾驶舱为例）

`s10/it` 下的大屏目前都是整屏饱和蓝。这里以 2026-10-18 版[设备采购项目跟踪驾驶舱](eqp/source/gpmc-eqp-tracking-20261018.json)为例，整理了五套配色，可以直接导入平台对比。五套只改颜色，布局、字号、SQL、变量和数据源都和原大屏相同。

这是示例，不是正式交付。正式的设备大屏仍以 `../eqp/screens` 为准；2026-10-26 按 S10DC-190 调整了布局和指标卡，五套示例没有跟随，原版留在 `eqp/source/` 作为生成输入。

**财务大屏**：浅灰商务第一版已撤下，按 Jira S10DC-195/196/197/198 重做的四张大屏见 [../finance/screens/](../finance/screens/README.md)。

## 现在的蓝色问题在哪

- **底色太艳**：画布是高饱和中蓝 `#115AAD`（HSL 饱和度约 82%），铺满 1920×1080，在大屏和投影上刺眼，看久了累。
- **状态色看不出来**：表格行是 42% 透明的亮蓝，设备甘特内置的行背景也是亮蓝 `#285f96`，“正常”条形同样是蓝色。正常状态和界面底色是同一个颜色，真正的重点（关注、逾期）不够突出。
- **面板没有边界**：面板只叠了一层 18% 透明的深蓝，没有边框，和底色的对比度约 1.15:1。

## 五套配色

| 编号 | 名称 | 内置主题 | 画布 / 面板 | 正常 · 关注 · 逾期 | 适合 | 导入文件 |
|---|---|---|---|---|---|---|
| 1 | 深海蓝 | `dark-command` | `#0A1628` / `#10213A` | `#3E8BFF` · `#F2B33D` · `#F0625A` | 想保留蓝色基调；压暗、降饱和，蓝色只留给数据 | [1-navy](eqp/gpmc-eqp-tracking-demo-1-navy.json) |
| 2 | 石墨灰 | `titanium` | `#14171C` / `#1C2027` | `#4A9EFF` · `#E8B44A` · `#EE6A62` | 指挥室长时间值守；中性灰底，颜色只表示状态 | [2-graphite](eqp/gpmc-eqp-tracking-demo-2-graphite.json) |
| 3 | 墨青 | `enterprise-dark` | `#0B1A1C` / `#11262A` | `#26B5A2` · `#EDB04A` · `#EE6A5C` | 想要深色但不要蓝色 | [3-teal](eqp/gpmc-eqp-tracking-demo-3-teal.json) |
| 4 | 浅灰商务 | `glacier` | `#EDF1F5` / `#FFFFFF` | `#2F6FDB` · `#B9800F` · `#D84B4B` | 办公室投影、白天汇报、截图进文档 | [4-light](eqp/gpmc-eqp-tracking-demo-4-light.json) |
| 5 | 暖白纸感 | `glacier` | `#F2EEE7` / `#FFFCF7` | `#2E6E8E` · `#A87414` · `#C2483A` | 长时间阅读；米白暖灰，饱和度最低 | [5-paper](eqp/gpmc-eqp-tracking-demo-5-paper.json) |

五套共同的规则：

- **底色**：中性或低饱和，颜色只用来表示数据和状态。
- **状态色固定**：正常 / 关注 / 逾期始终是冷色 / 琥珀 / 红，各套只调明暗来保证对比。节点执行图里的按期完成、逾期完成、逾期未完成、待完成也用同一组语义色。
- **对比度**：按 WCAG 公式计算，正文和表格文字不低于 4.5:1，条形和逾期数字不低于 3:1。生成脚本逐套检查，不达标就不写文件。
- **一处布局修正**：「节点执行情况」的顶部边距从 8px 调到 32px。原大屏有数据时，图例会压住第一行「档案归档」，五套都修了这一处。

| 对比度 | 正文/面板 | 说明文字/面板 | 表格文字 | 正常条形 | 关注条形 | 逾期条形 | 逾期数字 |
|---|---|---|---|---|---|---|---|
| 1 深海蓝 | 13.84 | 6.58 | 11.13 | 4.88 | 8.68 | 5.07 | 5.78 |
| 2 石墨灰 | 14.06 | 6.40 | 11.29 | 5.93 | 8.60 | 5.35 | 5.49 |
| 3 墨青 | 13.68 | 7.10 | 10.97 | 6.15 | 8.18 | 5.13 | 5.44 |
| 4 浅灰商务 | 14.93 | 5.70 | 11.46 | 4.75 | 3.41 | 4.18 | 4.64 |
| 5 暖白纸感 | 14.14 | 5.71 | 11.14 | 5.49 | 3.97 | 4.79 | 5.29 |

## 预览

截图由真实前端渲染：前端构建自 `a4a23d837`，在 Chromium 95 中打开公开大屏页，SQL 取数用样例数据应答。样例数据以 2026-10-21 为基准日，包含 9 台叶子设备、五级层级和 7 个标准节点，其中逾期 3 项、临期 2 项。数字不是业务数据。

**原版（当前蓝色）**

![原版](preview/gpmc-eqp-tracking-20261018.png)

**1 深海蓝**

![深海蓝](preview/gpmc-eqp-tracking-demo-1-navy.png)

**2 石墨灰**

![石墨灰](preview/gpmc-eqp-tracking-demo-2-graphite.png)

**3 墨青**

![墨青](preview/gpmc-eqp-tracking-demo-3-teal.png)

**4 浅灰商务**

![浅灰商务](preview/gpmc-eqp-tracking-demo-4-light.png)

**5 暖白纸感**

![暖白纸感](preview/gpmc-eqp-tracking-demo-5-paper.png)

## 怎么用

1. **导入**：在平台「大屏」中导入 `eqp/` 下任意一个 JSON。每套的 `id` 和名称都和原大屏不同（如「设备采购项目跟踪驾驶舱（配色1·深海蓝）」），不会覆盖原大屏或已有草稿。导入后把 12 处 `{{DATABASE_ID}}` 绑定到目标环境的数据源，和原大屏一样。
2. **前端版本**：甘特的条形色、表头和行背景字段（`ganttNormalColor` 等）从前端 `a36132111`（2026-10-20）起才支持。更早的前端会忽略这些字段，甘特仍显示内置的蓝色。
3. **浅色方案必须用 `glacier` 主题**：预览页和公开页只把 `glacier` 当作浅色（`ScreenPreviewPage.tsx:435`、`PublicScreenPage.tsx:360`），其他主题都按深色外壳处理。比如用 `enterprise-light` 时，甘特的「全部展开 / 全部收起」按钮会继承白色文字，在白底上看不见。
4. **选定之后**：正式设备大屏不要手改 JSON（见 [EQP 大屏说明](../eqp/screens/README.md)）。把选中的配色合入主线来源，走正式交付，并核对 `../delivery-manifest.json` 的哈希。其他大屏（`pjm/screens` 等）可以沿用同一套颜色值。

## 重新生成

```bash
python3 build_theme_demos.py --check   # 只做对比度和“只改颜色”的校验
python3 build_theme_demos.py           # 写 eqp/*.json 和 eqp/SHA256SUMS
```

配色定义在 `build_theme_demos.py` 的 `SCHEMES` 里。脚本从原大屏派生，原大屏改了布局或 SQL 后重跑即可同步。除颜色、面板边框和上述边距以外，任何差异都会被脚本判为错误。

预览图用 `preview/render_previews.cjs` 生成，需要：同一提交的前端构建产物（`LEGACY_BROWSER_BUILD=1`，官方镜像 `node:20.17.0-alpine3.20`）、Chromium 95 和 playwright-core：

```bash
PLAYWRIGHT_CORE=<playwright-core 目录> CHROME=<Chromium 95> DIST=<webapp dist> \
  node preview/render_previews.cjs preview eqp/source/gpmc-eqp-tracking-20261018.json eqp/gpmc-eqp-tracking-demo-*.json
```

构建身份、入口包哈希、浏览器版本和每张图的脚本错误记录在 [render-report.json](preview/render-report.json)。

设备大屏的预览用脚本内置的样例数据。加上 `FIXTURES=<SQL 执行结果>` 后，每条查询改用真实执行结果应答，财务大屏的预览就是这样生成的，见 [../finance/screens/README.md](../finance/screens/README.md#生成与验证)。

## 已知限制

- **资金计划图太矮**：图只有 106px 高，Y 轴刻度挤在一起；组件配置里没有刻度数量可调，要改需要调整布局，不在这次配色范围内。原大屏同样如此。
- **预览不等于验收**：预览只证明配色在真实渲染器下的效果，不代表登录后的真实页面验收。

## 验证状态

| 阶段 | 结果 |
|---|---|
| 生成与校验 | 5 套 × 12 项对比度全部达标；布局、SQL、变量、数据源与原大屏一致 |
| 真实渲染预览 | `a4a23d837` 干净源码构建；Chromium 95.0.4638.0、1920×1080；6 张截图无脚本错误，无未应答请求 |
| 正式构建 / 交付包 | 未执行（只有示例 JSON 和文档，不涉及镜像） |
| 部署 / 真实页面 | 未导入任何环境，未做页面验收 |
