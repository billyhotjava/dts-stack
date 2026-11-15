# 2026-11-16：任意设计修订只读比较

F3/S3/T02子范围。唯一开发目录为116.204.84.99:/opt/prod/s10/v2.2.4、分支v2.2.4；父基线3e2975bab。F2与F1其他session的变更不纳入提交。

## 结果与边界

在原版本记录弹窗的已保存设计列表下增加比较区。后端使用同一快照读取与权限策略，返回精确修订/checksum；剔除生命周期属性，按编码对齐字段，并单列顺序变化。结构、密级、引用、规则原因分别呈现；全量总数/需关注项在分页前计算，复杂字段值可展开。

只读设计比较没有DDL、dbt、质量或目录写入副作用。物理部署/加工实现/数据版本比较与部署约束尚待后续Task，完整S3/T02未完成。

## 验证方式

本目录归档144项后端、20项前端与Chrome156/95实际版本弹窗的组件证据。原前端套件有5项既有skip，未计为通过。最初9项规则用例有8项红测试，再实现比较规则。类型变化保守要求核对，未引入适配器类型推断。

浏览器使用远程构建的实际版本弹窗、设计列表、比较区、CompactTable和原data-modeling.css/modeling-workbench.css及主题根类，固定API样例；只隔离未打开的构建/发布依赖。第一轮验证页漏载基础样式，截图复核发现后补齐并重新测试；最终证据以包含固定弹窗、页头/关闭按钮、正文滚动和页脚的结果为准。不是认证产品页面或业务后端验收。

正式legacy web构建/交付包：NOT_RUN；容器部署：NOT_RUN；真实业务页面验收：NOT_RUN。并行工作区保持其他session改动，未从脏工作区构建正式包。

## 最终验证记录

[144项后端](backend.log)覆盖规则、两份快照权限、404/参数错误、同一版本单次读取、精确checksum、原Codec及Application/Resource回归；[20项前端通过](frontend.log)，另5项原有skip未计入通过。见[汇总](test-summary.json)。[最初9项规则用例](initial-red.log)为8失败/1通过，实现后9项全通过。

直接tsc --noEmit退出0；[Biome](biome.log)无error，保留2项可简化fragment的info；未应用无关unsafe修复。[源码哈希](source-hashes.json)标识实际验证文件。

实际版本弹窗、原基础CSS和主题上下文的最终结果：[Chrome156](browser-current/result.json)、[Chromium95](browser-chrome95/result.json)。覆盖原设计列表/查看回调、分页与全量关注计数、复杂值展开、403清除旧差异、404不变空成功、相同定义明确返回、仅GET请求、1366×768和390×844窗口/表格滚动；预期403/404由固定样例模拟，意外网络及控制台错误为0。

截图：[初始弹窗](browser-current/dialog-top.png)、[桌面差异](browser-current/desktop.png)、[Chrome95初始弹窗](browser-chrome95/dialog-top.png)、[Chrome95窄屏](browser-chrome95/mobile.png)、[窄屏右侧列](browser-chrome95/mobile-scrolled.png)。截图人工核对后确认页头、滚动与关闭入口可达；早期漏载样式的结果不作最终布局证据。

[验证入口](review.tsx)、[远程组件构建脚本](bundle.cjs)、[检查脚本](browser-check.cjs)仅用于固定样例复核，不是正式web构建或交付包。日志只移除ANSI颜色/行末空白，原始日志在/tmp保留；正式构建、部署与认证页面仍NOT_RUN。

## 调用图与提交范围

[图检查复核](graph-review.json)保留编辑前Application CRITICAL、Codec HIGH风险；本片只加只读方法，原写入/校验/hash链不变，144项后端回归覆盖原行为。精确方法调用链见[impact](graph/impact-compareRevisions.json)、[Codec](graph/impact-definitionForComparison.json)、[前台](graph/impact-ModelDefinitionComparison.json)。Resource为UNKNOWN，已用GetMapping和HTTP测试确认入口，未按无调用判为无影响。

[staged](graph/detect-staged.json)与[all](graph/detect-all.json)递归未发现partial/truncated=true；all包含其他session工作。全仓包目录/Java通配归属/执行链排序深度上限仍存在，global_process_analysis=UNRESOLVED；零affected不作无影响结论。F3 Markdown链接检查为0断链，11个源码文件哈希与验证时一致。
