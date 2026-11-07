# S10DC-231 页面验收补修：空用途说明的版本校验

运行基线为 96361d08dcf203883ae74ff91ca5463c7d65bd35，包含此前前端修复 0b2acc2dc。2026-11-07 用外部 Chrome 156、测试账号 xiezm 从“数仓规划 → 主题域”新建 QA231_20261107，用途说明保持空。页面已移除必填标记，但真实提交返回 HTTP 500、“主题域保存失败”，没有创建成功。未直接调用 DTS 登录或业务 API 测试；HTTP 结果由页面操作产生的浏览器响应被动读取。

根因是 SubjectDomainApplicationService.withChecksum 仍用 List.of 构建校验内容，其中 purpose 可合法为 null。创建、将说明清空后的编辑，以及对空说明对象确认/停用都会抛 NullPointerException。前一轮仅覆盖前端表单和输入契约，遗漏了应用服务的真实校验值计算；前端测试通过不足以表示整个操作成功。

最小修复仅将该集合改为 java.util.Arrays.asList，保留字段顺序、JSON null 表达以及 SHA-256 算法。非空说明的已有校验值不变，不改数据库、权限、版本比对、幂等或审计规则，不添加 catch 或重试。

新增服务层行为测试：null/空串/空格说明创建，已有说明清空，两种状态变更，过期版本拒绝，以及原有非空说明校验值不变。RED 为7项中6条 NullPointerException、1条过期版本拒绝通过；增加非空值兼容断言后，GREEN 为服务8项、输入契约3项共11项通过。

修改前 GitNexus upstream impact 返回 UNKNOWN，索引缺失不能当低风险。源码人工调用链核对为 create、update、confirm/retire → transition → withChecksum；不影响其他对象的校验规则。提交前执行精确 staged detect-changes，异常图谱结果保留。证据在远程 /var/tmp/s10dc-acceptance-20261107/，浏览器证据在本机 /tmp/s10dc-acceptance-20261107/。

Jira已追加页面失败及补充根因，暂不解决票据。后续只需正式重建 dts-platform:1.0.0 并从 /data/dts-stack 现有 Compose 重建 dts-platform 服务；不生成交付包，不复制容器补丁，其他镜像保持当前已部署版本。构建部署和最终页面复验需分别以实际结果记录。
