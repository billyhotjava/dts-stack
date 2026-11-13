# 2026-11-13 模型修复工作记录

远程开发目录 /opt/prod/s10/v2.2.4，分支 v2.2.4。用户授权按 review 核验判断修复/验证/交付；未授权部署/升级。客户离线环境不可连接。
用户明确：每次是所属项目/科室完整台账。ODS保留历史，各范围取最近完整批次，预算另保留业务快照日期。
没有改运行数据库或大屏，只在私有 PostgreSQL 测试容器执行验证。

## 提交和当前状态
- ed1c80b93：解析/日期/并发初始化 RED 测试（44 failure、29 error，含新 unit 参数缺失）。
- 6b956c2a5：共享业务解析宏修复，5组 GREEN。
- 2d0616126：完整快照、预算键/当前期、实际金额单位、未知状态、当前日 ageing 等模型 RED，14组30 failure。
- 后续约78文件仍未提交，详见 git diff；14组模型测试现已PASS。原S10DC-401另一会话已提交6a2b4ce6f，不能夹带别人的改动。

## 当前未提交实现
- dts_latest_snapshot：项目/科室（预算加snapshot_date）选最近execution/batch；缺失则回退导入时间；静态fixture标记不当作新执行ID。
- PJM 10 STG：可编辑源 _tools/pjm/staging-templates，由 render_staging.py 生成仅config/ref的1107 SQL；已去生成尾空格。
- Finance 5 STG、Research-contract和Patent按完整批次取数；Patent专利号占位符归空，缺号不会跨批次累积。
- EQP新技术STG stg_eqp__snapshot_scope：先按设备编号唯一化父级查找，确定历史设备所属项目/科室；4个STG按该范围取批，避免父连接扇出。新增SQL/YAML都technicalOnly。
- 实际金额调用明确元/万元；科研经费屏全部错误/10000已移除。
- NULL个人余额归UNKNOWN/unknown，借贷余额保留NULL，不再SETTLED/zero；字典和枚举已同步。
- PJM预算ID加project_no；新增boolean is_latest_snapshot，YAML已同步。预算屏尚未使用这个标记！
- PJM DWD ageing/overdue用current_date，last_update_time仍保留。
- 未识别签署文本不写回标准列，不计为已提出需求。
- Finance/EQP etl_time及YAML改timestamp；3包补custom schema宏。
- Research-contract源码ODS和契约从已验证正式ZIP回写，解决源/包分叉。
- PJM file-ods-contract改text，含source_file。
- Finance STG排除明确合计/总计/小计标签。
- 旧test_staging_sql不再要求旧坏表达式逐字相等，验证模板/生成文件新鲜度。

## 验证证据
- test_parsers.py：5组PASS；test_models.py：14组PASS；test_staging_sql.py：2 PASS。
- /var/tmp/dts-model-fixes-20261113/qa_current.py 复制当前源到仓库 builds/offline/model-fixes-qa-20261113，5项目run ODS、CSV fixture、build、docs全exit0。
- PJM73模型+158测试全PASS，Finance29+87，Patent7+19，Research4+14全PASS。
- EQP24模型+63测试有3 WARN；旧正式包本来就是3 WARN（旧58 pass+24success+3warn），不是本轮新增，不能说全部PASS。
- 注意docs generate会改写target/run_results.json，正式builder必须在build后立即保存结果；QA原build日志保留准确WARN。
- 私有PG dts-model-fixes-test-20261113，postgres17.6，network none，tmpfs，seccomp unconfined（该旧Docker需要）；不得清理别人的测试容器。
- 日志/影响证据 /var/tmp/dts-model-fixes-20261113。diff --check已零尾空格。
- GitNexus重建索引过；宏/SQL仍UNKNOWN，不按无影响处理。正式manifest反向图：PJM45、Finance18、EQP16模型受影响，HIGH，已告知用户。detect-changes对SQL/Jinja无符号覆盖，重复仍not clean；初次测试索引后识别15 Python符号。不能宣称图检查全绿。

## 下一步
1. 预算4屏按is_latest_snapshot取当前期，零预算健康分不报100；补查询回归。
2. 修已确认的PJM质量/风险/技术存量、月中筛选、战略风险漏项、12多列卡valueField；保留布局和组件ID。旧核验工件在本机/tmp/pjm-r6-review-20261113。
3. 元数据/交付缺失项：handbook、77/93指标数、EQP克隆元数据、字段绑定等。
4. 正式打包时需要把所有本地辅助宏展开为仅config/ref的SQL，不只PJM。新宏含set/if/SELECT/CTE，1107安全宏解析器不支持直接调用；不能改Java白名单绕过。最终项目剔除不再调用的清洗宏，保留schema-only、custom schema、日期bootstrap、tests宏。记录编译输入SHA/文件哈希、生成规则/模板，防无追溯源包分叉。
5. 公共服务日期宏仍旧：services/dts-dbt/macros/ensure_date_helpers.sql 和 services/dts-dbt/dbt_model/macros/ensure_date_helpers.sql。需先补运行目录宏RED，再同步6b幂等/年月修复。
   - 宏来自运行目录bind mount，不在dbt镜像中。单重建镜像无效，不要造无必要镜像。
   - DbtScopedProjectService复制workspace dbt_project.yml/macros；ensure_date_helpers为保留宏，包不能替换。
   - 从1107基线创建干净release worktree，仅带公共日期宏修复，通过仓库 builds/dts-build.sh --pack --no-images --output ... 正式运行文件包交付。核验入口/清单，不直接拷/data/dts-stack，部署升级需用户确认。
6. 新正式5包构建入口从canonical目录取源，必须clean SHA。v2.2.3旧generator只读参考，PJM支持v224源而EQP/Finance仍读旧输入，不能让旧工具覆盖新源。
7. 正式两轮构建/重传幂等、manifest/catalog、ZIP/校验和、1107实际SQL授权检查、交付清单，不能从未提交改动出正式包。
8. commit & push v2.2.4，最终报告分源码/正式交付/部署/页面。未做客户部署或真实UI验收。
9. 业务定义未决的健康分截零、归零事件/队列、里程碑到期/全部、父子金额/合同分摊、授权历史/有效保持现定义。
