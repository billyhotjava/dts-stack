# F2 页面重写复审验证

复审意见：[20261103-F2页面重写复审](../../review/20261103-F2页面重写复审.md)。

baseline/ 为用户更新平台后、仍运行0fa9b691d的外部Chrome证据，不是本轮修复验收。实际浏览器Chrome156，Chrome95真机未执行。

- 后端94项通过。
- 前端45 passed / 5 skipped，TypeScript通过。
- PostgreSQL独立f2_ods_probe：8例RED为5失败，GREEN为8/8通过（进度服务另32/32复跑通过）。
- 正式构建、部署、修复后Chrome待完成后补充。

全部页面验证使用DOM和可见控件，不调用API、不注入令牌或mock。凭据文件及密码不入仓库。