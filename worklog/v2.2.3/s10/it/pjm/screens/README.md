# 项目管理大屏

| 目录 | 数量 | 状态 |
|---|---:|---|
| current/project-management/ | 12 JSON | 原 v4 项目管理屏，已适配 schemaVersion 2 |
| current/eqp/ | 1 JSON | 设备驾驶舱的历史兼容路径，当前入口是 [eqp/screens](../../eqp/screens/README.md) |
| candidates/ | 2 JSON | v5 战略总览浅色/深色候选，未选作默认 |
| prototypes/ | HTML | 固定 2026-10-14 数据的视觉原型 |

这些文件的哈希登记在 `../../manifest.json`，修改后运行 `../../manage.py sync`。

- 15 份 JSON 的数据库都是 `{{DATABASE_ID}}`，导入时绑定实际数据库，并检查导入后的页面 ID 和导航目标。
- 更新现有屏时先备份并核对版本，只合并本次组件配置和核对过的数据库绑定，保留客户的名称、布局、密级、数据域等配置。
- 主线用 current/，候选只供选版。
- 静态检查只覆盖格式和引用表，各屏的查询列和交互仍需分别验收。原 v4 战略页的白底白字、表格空间不足和导航问题尚未处理。
- HTML 原型的筛选项可能只是展示，vendor 缺失时会访问 CDN，不能当作 Chrome 95 验收依据。

S10DC-189（2026-10-21）修复了两张项目管理屏，统一了节点完成率 KPI 定义并隐藏样例回退数据，修复在提交 `a414dc2f6`。
