# 2026-11-16：已保存设计版本列表

F3/S3/T01子范围。远程唯一开发目录116.204.84.99:/opt/prod/s10/v2.2.4，分支v2.2.4。父基线含76c4205c4结构/自动试算拆分与另一session的F2提交；本片不修改F2或共享F1静态稿。

## 结果与验证边界

原“版本记录”弹窗新增已保存设计列表，保留原生命周期事件和产物。后端直接读取原修订快照，先检查当前模型权限，再逐历史快照检查数据域/规划权限；默认20、上限100，固定本次头修订上界并使用严格修订游标。历史记录保存时间来自修订表created_date，不取可能随发布变化的快照updatedAt。

本目录将记录最终源码测试、Chrome95/现代Chrome组件截图与影响分析。组件浏览器使用远程构建的生产组件/实际CompactTable和固定API样例，生成物只读复制到本机临时目录验证；不是正式web构建、交付包、登录产品页面或客户业务数据验收。

## 保留边界与后续

现有发布和分级门禁为CRITICAL影响，本片不改其行为；ModelSpecRepository与ApplicationService的CRITICAL影响也未按共享轴降级。只增加版本读取方法和路由，原写入、来源校验、权限、编译、发布与部署接口保留。

原始持久化快照由既有ModelSpecReader校验；历史失败不能当成空列表。新列表及旧事件在组件中分别呈现，任一请求失败不把另一部分隐藏。无新增菜单或角色权限。

完整父修订、说明/操作者展示、版本差异、恢复和独立定义发布仍未完成。个人来源映射草稿不冒充不可变历史。本Task保持IN_PROGRESS。

正式构建/交付包：NOT_RUN；容器部署：NOT_RUN；真实登录业务页面验收：NOT_RUN。工作区有F1/F2并行改动，未从脏工作区进行正式构建。

## 最终源码与组件结果

- [125项后端测试](backend.log)，其中5项真实PostgreSQL SELECT/游标/租户/固定修订上界验证，0跳过；[用例与阶段汇总](test-summary.json)。
- [11项前端测试通过](frontend.log)，包括8项新增场景；原发布弹窗测试有5项既有skip，未计入通过数。
- 直接tsc --noEmit退出0；[4个新增文件Biome检查](biome.log)退出0。原ModelWorkbenchDialog只插入2行，不顺带重排已有格式。
- Chrome 156与Chromium95的1366×768、390×844、表格横向滚动、翻页/重试/错误恢复和无意外控制台/网络异常通过：[现代浏览器](browser-current/result.json)、[Chrome95](browser-chrome95/result.json)。预期的两次503由固定样例模拟并单独记录。
- [初始红测试](initial-red.log)包含未实现行为失败及2处后续修正的Mockito夹具问题，保留原记录；最终125项无失败/错误。

截图：[现代桌面](browser-current/desktop.png)、[现代窄屏](browser-current/mobile.png)、[Chrome95桌面](browser-chrome95/desktop.png)、[Chrome95窄屏](browser-chrome95/mobile.png)、[Chrome95横向滚动](browser-chrome95/mobile-scrolled.png)。人工查看截图后确认表格列、按钮和窄屏滚动可达。日志仅规范化颜色与行末空白。

[生产源码哈希](source-hashes.json)、浏览器[样例入口](review.tsx)、[远程构建脚本](bundle.cjs)、[浏览器检查脚本](browser-check.cjs)可用于复核。正式legacy web构建仍受干净提交/正式入口约束，本轮未执行，不能据组件检查声称完整现场兼容性验收。

## 提交前review

[图分析与源码review](graph-review.json)：已重建索引，新方法调用链得到解析。Resource HTTP入口仍为UNKNOWN，保留并以注解/MockMvc核对。全仓流程枚举受入口排名、分支预算及语言绑定上限影响，global_process_analysis仍为UNRESOLVED；detect_changes返回0条流程不能作为无影响证明。精确查询和staged/all变更结果未返回partial/truncated，但不据此豁免预先报告的两个CRITICAL核心类风险。

[原弹窗Biome基线对照](biome-baseline.json)为相同1项既有格式诊断，未新增诊断；已单独调整新增import位置，没有为清理旧格式扩大代码改动。F3文档/证据链接检查无断链。开发测试库qa_wait_*及qa_revision_* schema已清理为0。
