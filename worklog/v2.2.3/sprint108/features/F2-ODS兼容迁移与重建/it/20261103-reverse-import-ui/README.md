# 逆向 ZIP 导入页面复审验证记录（2026-11-03）

起始源码/页面基线7797af19b；源码期间并入用户的c35490a57。正式运行容器当时均标记7797af19b：

- platform镜像ID：sha256:28f8833c13f583b8c5d51d3b043a415eb50716566abc2c16eafb68cdcc3ca9e5
- webapp镜像ID：sha256:e5acf5d42fbabcf18cf99ec2e986e93ff5d7eb49ef5c9ff028c22e6715103ec4

| 证据 | 实际结论 |
|---|---|
| java-report-red.log | 原投影测试3项中1项失败，0 errors；SAFE_SQL_SUBSET被误写成不满足约束。 |
| java-report-green.log | Projector/Evaluator/Classifier共17通过、0失败/跳过。 |
| frontend-initial-red.log / frontend-blocking-red.log | 首7项新行为复现失败；全局阻断/SQL真阻断另2项先失败再修复。 |
| frontend-focused-green.log / frontend-final.log | 最终先40定向通过，再16文件87项全过、0跳过。 |
| typecheck.log | tsc --noEmit退出0，无输出；运行命令和退出结果见verification.json。 |
| biome-format.log | 8个本轮文件格式检查退出0。 |
| biome-full-check.log / baseline-role-status.txt | 完整check剩1个旧PreviewReadiness role=status错误及7个旧useTemplate info；新ARIA/key/import问题已清零。旧函数与c35490a57基线逐字相同，不能把完整lint写通过。 |
| baseline-import-stable.json / baseline-import-desktop.png / baseline-import-narrow.png | 外部headed Chrome156真实DOM识别专利ZIP，1366×768与900×768；6模型/32辅助节点，无外部来源仍显示登记按钮。tbody DOM行数包含AntD测量行。仅检查到确认页，未生成预览/创建模型。属于7797基线，不是新代码部署验收。 |
| f2-reverse-import-semantics-review-7797af19b.json / f2-reverse-import-final-cross-review-7797af19b.json | 部门/来源/维度/SQL分类与真实后端行为、最终阻断边界的独立只读审查。后者源码hash为ARIA排序微调前快照，不冒充提交后文件hash。 |
| impact-* / f2-import-report-impact-* / gitnexus-query.txt | 实际工具输出，含UNKNOWN、不完整LOW与符号错配；不当作完整影响证明。 |
| gitnexus-detect-staged.txt | 提交前实际detect结果，报告记录限制。 |
| source-sha256.txt / verification-commands.txt / verification.json / unchanged-mapping-ast.json | 最终源码/测试内容校验和与可复核命令、结果。 |

新增界面使用原生details、flex/grid及既有table滚动，未引入Chrome95不支持的新CSS/API；没有Chrome95真机证据。

组件测试日志有既有jsdom环境中未模拟的历史/检查任务读取Network Error，没有将这些日志算成接口验收。实际DTS测试通过外部Chrome表单登录、选部门、选ZIP、点击开始识别完成，未直接调用登录/业务API。

未执行pnpm build、镜像构建、交付包、正式部署、容器补丁或修复后线上页面验收；由用户统一更新后继续做真实页面回归。
