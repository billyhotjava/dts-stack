# 原F4门户HTML原型验证记录（历史）

编号说明：2026-11-01原F4已归入F1大屏重构EPIC的S4 Story。本页保留2026-10-31历史浏览器结果和截图；目录路径已调整，新层级的检查见[Sprint整合记录](../../../../../it/20261101-大屏EPIC层级整合.md)。原始资源校验单另存为[evidence/20261031-source-sha256.txt](evidence/20261031-source-sha256.txt)。

执行日期：2026-10-31。范围仅为`demo/`中的独立HTML交互原型。

## 受测来源与方法

- 开发、生成及静态检查：鲲鹏`116.204.84.99:/opt/prod/s10/v2.2.3`，分支`v2.2.3`；开发基线`f0b05c9de45a9259fd0af6cc9c14a66b387d0b3e`。最终源码以包含本记录的提交为准。
- 原型源文件由远程目录复制至本地临时浏览器消费目录；逐项SHA256校验一致后，以`file://`打开，没有用本机同名仓库替代远程开发目录。原型资源校验单见[evidence/source-sha256.txt](evidence/source-sha256.txt)。
- 实际浏览器：**Chrome/156.0.8078.73**，通过Chrome DevTools Protocol执行真实页面点击、输入、选择、刷新、浏览器历史和截图。
- `index.html`与`standalone.html`分别执行同一套16项原型场景，**两套均16/16通过**。结果见[目录版](evidence/browser-results.json)、[单文件版](evidence/standalone-results.json)；两者运行时异常及HTTP失败记录均为空。
- 桌面视口1366×900、1366×768；窄屏390×844。检查无页面横向溢出；明细表在自身容器中横向滚动。

## 原型场景结果

这里的PR编号与产品TC编号分别记录；以下PASS不代表TC35–TC58通过。

| 编号 | 检查内容 | 目录版／单文件版 |
|---|---|---|
| PR01 | 领导默认总览、12个当年项目及四项指标 | PASS／PASS |
| PR02 | 切换2025年后下钻部门／项目，返回保留条件 | PASS／PASS |
| PR03 | 明细刷新、页面返回和浏览器后退／前进恢复上下文 | PASS／PASS |
| PR04 | 部门负责人进入本部门首页、隐藏其他部门入口 | PASS／PASS |
| PR05 | 未共享示例仅创建人／系统管理员可见；编排身份无额外读取权 | PASS／PASS |
| PR06 | 别名保存及刷新持久化，原屏名称和ID保持独立 | PASS／PASS |
| PR07 | 同屏多入口、排序和角色首页选择 | PASS／PASS |
| PR08 | 新增分组及绑定、目录默认页；拒绝相同条件的重复引用 | PASS／PASS |
| PR09 | 模拟revision冲突，保留未提交输入并可读取新配置 | PASS／PASS |
| PR10 | 撤销共享后清空当前画面，移除同屏的各个别名入口 | PASS／PASS |
| PR11 | 无权部门链接、未声明的databaseId参数被模拟拒绝 | PASS／PASS |
| PR12 | 尚未编排、无内容、失败、加载及重试状态 | PASS／PASS |
| PR13 | 离线阅读Feature和十个Task，完整任务文本可打开 | PASS／PASS |
| PR14 | 未授权身份无隐藏目录／项目名称；管理列表为空 | PASS／PASS |
| PR15 | 两种桌面视口和窄屏无页面横向溢出；窄屏目录可操作 | PASS／PASS |
| PR16 | 无运行时异常／HTTP失败；页面资源来自本地文件或data URL | PASS／PASS |

## 静态与生成检查

在远程开发目录执行，均通过：

```sh
cd /opt/prod/s10/v2.2.3/worklog/v2.2.3/sprint108/features/F3-大屏门户与管理一体化/stories/S4-数据门户分层浏览与领导首页/demo
for source in *.js *.cjs; do node --check "$source"; done
node build-demo.cjs
cd ..
sha256sum -c demo/evidence/source-sha256.txt
```

另检查入口的相对资源存在、没有CDN或运行时请求；Feature和T01–T10的嵌入文本逐字对应源Markdown；单文件版没有外部样式／脚本引用。重复生成`prototype-docs.js`和`standalone.html`的校验和一致。

Chrome95静态检查未发现`:has`、容器查询、`color-mix`、动态视口单位、`structuredClone`、`toSorted`、`Object.groupBy`等新特性；排序提供↑↓按钮，全屏有页内降级。**实际Chrome95、现场HTTP浏览器与现场离线环境均未执行**，不宣称相应兼容验收通过。

GitNexus对新建demo函数的impact查询返回`Target not found / UNKNOWN`，不能据此声称调用图证明零影响。原型没有接入产品源码、路由、接口、SQL、Compose或镜像配置；提交前已执行`gitnexus detect-changes --scope staged`：扫描21个文件，返回“no indexed symbols overlap those hunks — not a clean tree”。这说明新增文件不在现有索引覆盖范围内，不代表没有变更或调用图验证通过；实际diff限定在F4原型和两个文档入口。

## 复现浏览器检查

查看HTML不需要运行本节命令。本节供有Chrome和Node.js 22+的开发环境复查，脚本仅使用Node内置模块，无需Python或安装npm包。

先用独立临时profile启动Chrome调试端口，再以实际受测文件的绝对路径运行：

```sh
google-chrome --headless --no-sandbox --disable-dev-shm-usage \
  --remote-debugging-address=127.0.0.1 --remote-debugging-port=9344 \
  --user-data-dir=/tmp/s108-f4-browser-check about:blank

# 在另一终端，进入demo目录；开发环境操作，现场查看无需执行。
DEMO_URL="file://$PWD/index.html" \
DEMO_EVIDENCE_DIR=/tmp/s108-f4-index-evidence node check-browser.cjs

DEMO_URL="file://$PWD/standalone.html" \
DEMO_EVIDENCE_DIR=/tmp/s108-f4-standalone-evidence node check-browser.cjs
```

脚本会重置自己的演示配置，测试后恢复初始状态；不要使用正在评审编辑的同一演示页面运行测试。

## 截图

- [总览](evidence/01-overview.png)：默认首页、目录及汇总指标。
- [部门](evidence/02-department.png)：同年部门分析和项目入口。
- [明细](evidence/03-detail.png)：项目档案、里程碑与任务。
- [编排](evidence/04-editor.png)：菜单别名、目录及首页设置。
- [窄屏](evidence/05-mobile.png)：基本阅读与折叠菜单布局。

## 四阶段结果

| 阶段 | 本次结果 |
|---|---|
| 源码／测试 | 原型生成／语法／资源／全文一致性检查通过；两个HTML入口各16项原型浏览器场景通过。未修改产品源码，未执行产品后端／集成测试 |
| 正式构建／交付包 | 未执行产品正式构建、交付包或容器镜像构建；仅生成可离线打开的HTML原型 |
| 容器部署 | 未执行；未触碰`/data/dts-stack`或生产容器 |
| 真实页面／业务验收 | 完成独立原型页面检查；真实DTS页面、QA与业务验收未执行。F4保持DRAFT，产品TC35–TC58保持NOT_RUN |
