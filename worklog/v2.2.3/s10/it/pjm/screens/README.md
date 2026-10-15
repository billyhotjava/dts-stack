# PJM 大屏

| 目录 | 数量 | 状态 |
|---|---:|---|
| current/project-management/ | 12 JSON | 原 v4 项目管理屏，适配 schemaVersion 2 |
| current/eqp/ | 1 JSON | 设备任务层级、节点与资金驾驶舱 |
| candidates/ | 2 JSON | v5 战略总览浅色/深色候选，未选作默认 |
| prototypes/ | HTML | 固定数据视觉原型 |

15 份 JSON 的数据库均为 {{DATABASE_ID}} 占位符，187 条 SQL 的引用表已核对所选 77 模型。前一阶段通过当前服务端 ScreenSpecValidator 本地格式检查；后续设备屏更新已同步，需重新进行页面验收；这些检查不等于真实平台页面验收，也不覆盖全部查询列与交互行为。

部署后在副本中绑定实际数据库 ID，并检查导入产生的页面 ID/导航目标。主线先使用 current/，候选只供选版。原 v4 战略页的白底白字、表格空间及导航问题仍见 ../../REVIEW.md，未在本次 ODS 功能中静默关闭。

HTML 原型使用固定 2026-10-14 数据，筛选项可能只是展示；vendor 缺失时还会访问 CDN。历史 Chrome 154 截图不能当作 Chrome 95 验收。客户 Chrome 95 的平台大屏仍需真实页面验证；本次没有修改前端源码。
