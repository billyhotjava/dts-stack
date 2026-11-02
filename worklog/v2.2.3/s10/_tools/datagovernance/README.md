# 数据治理准备与校验工具

工程代码集中在这里，业务资料从 [数据治理入口](../../datagovernance/guide.html) 阅读。

| 位置 | 用途 |
|---|---|
| manage.py、domain_layout.py、ods_package.py 及辅助模块 | 历史回归、规划和 ODS 准备 |
| generators/ | 业务模型、Excel、大屏准备及正式打包、交付登记 |
| validators/ | 当前内容、来源、大屏导入标准和独立业务对账 |
| tests/ | 回归与迁移检查，业务载荷保持原 SHA，规划 CSV 仅允许路径列变化 |
| legacy-inputs/ | 仍有构建或回归依赖的旧 ZIP、合并项目、编译元数据及旧清单 |
| reports/legacy/ | 历史技术记录 |
| migration-map.json | 迁移、去重、退役清单及原提交追溯 |

历史屏生成器继续按原说明限制使用，不能直接覆盖冻结交付配置。正式构建只在远程指定开发目录及隔离检出、v2.2.3 分支、干净且已提交的工作区运行。镜像名称与标签严格读取对应提交的 imgversion.conf。

## 校验

在仓库根目录用正式 dbt 工具镜像的 Python 环境（含 PyYAML、psycopg2）。先通过仓库 Maven 入口运行 FileOdsContractTest 生成真实文件落库契约，再执行：

```sh
python -B -m unittest discover -s worklog/v2.2.3/s10/_tools/datagovernance/tests -p 'test_*.py'
python -B worklog/v2.2.3/s10/_tools/datagovernance/validators/check_content.py --origins
node worklog/v2.2.3/s10/_tools/datagovernance/validators/check_screens.cjs
```

大屏校验使用本分支前端真实校验器。manage.py check 保留旧集成样本口径，当前交付以 content-index.json 和 check_content.py 为准。

## 正式模型入口

在工具目录运行：

```sh
python generators/pjm/build_integrated_package.py --help
python generators/build_other_domain_packages.py --help
python generators/deliver_model_packages.py --help
```

PJM/EQP 从已登记合并输入拆分，财务仍读取历史包，专利从当前项目准备。旧输入有实际依赖，删除前应解除引用。

本次退役 26 个 demo/原型文件，合并 19 份重复副本。历史 target 元数据仍被测试读取，移入 legacy-inputs 保留。专利旧 r2 样本从原提交恢复，只用于历史兼容回归。原业务数据、SQL、大屏与 ZIP 不变，本次不部署或重打包。

## 业务资料页面

直接打开 [数据治理首页](../../datagovernance/index.html)。32 份业务说明已转为 HTML，四个部门业务各有六个治理环节；后续直接维护 HTML，不再维护业务目录内的 Markdown 副本。html_documentation.py 仅记录本次一次性转换方法，不作为日常编辑入口。

模型 SQL、配置、工作簿、大屏及正式 ZIP 均未改变。四个建模工程的 README 以 HTML 提供，页面内保留原文来源，交付清单明确登记了这一展示转换；check_documentation.py 会逐项还原并对照 ZIP 中的原文，不能把 HTML 文件哈希当作包内 README 原文哈希。

```sh
python3 -B worklog/v2.2.3/s10/_tools/datagovernance/validators/check_documentation.py
```

该检查验证菜单与文档链接、32 份原文内容、200 个源快照文件和业务文件改动范围。浏览器回归见 validators/documentation-browser.cjs：使用真实 Chrome，通过 SSH 只读访问远程页面，报告与截图保存在指定远程 evidence 目录，不需要修改现场服务。

## 附录资料阅读页

操作手册侧栏的附录子菜单提供七个 HTML 阅读页。原始 JSON 继续作为数据来源；更新清单后在仓库根目录运行以下命令生成阅读页，再执行文档校验并更新业务校验和。

    python3 -B worklog/v2.2.3/s10/_tools/datagovernance/generators/render_planning_references.py
    python3 -B worklog/v2.2.3/s10/_tools/datagovernance/validators/check_documentation.py

配置文件的下载用于后续导入，正文阅读不再进入原始 JSON 页面。生成过程不改写来源清单和正式模型包。
