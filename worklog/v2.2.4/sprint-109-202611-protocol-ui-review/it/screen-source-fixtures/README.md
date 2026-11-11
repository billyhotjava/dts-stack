# 大屏源码定义的静态副本

这些脚本读取现有纯定义并写出带SHA-256来源记录的浏览器脚本，不包含产品API客户端。全部操作在远程v2.2.4开发目录执行；本机镜像只用于浏览器验证。

脚本需要远程现有Node22或支持`node:module.stripTypeScriptTypes`的更高版本。`extract-templates.mjs`需使用`node --experimental-strip-types`运行，其余直接用`node`。每个脚本均传入仓库根目录和输出路径两个参数，输出暂存检查通过后才写入本Sprint的demo/assets。

| 脚本 | 输出名称 | 内容 |
| --- | --- | --- |
| [extract-catalog.mjs](extract-catalog.mjs) | screen-catalog.js | 组件预设、配置schema、条件字段及标准分组 |
| [extract-templates.mjs](extract-templates.mjs) | screen-templates-data.js | 30份现有内置模板与分类 |
| [extract-validation.mjs](extract-validation.mjs) | screen-spec.js | 本地配置验证、问题中心和联动环路规则 |
| [extract-gantt.mjs](extract-gantt.mjs) | screen-gantt.js | 甘特模式、逻辑字段、明细字段定义 |
| [extract-merge.mjs](extract-merge.mjs) | screen-merge.js | 两方/三方合并、差异和业务字段名称 |

模板生成日期固定为2026-11-11，倒计时预设固定为2026-11-12；这保证静态样例可复验，不代表现场时间或数据。创建草稿时移除原始SQL绑定。合并结果中的实际密级依源码交由后台计算，静态稿只能保留人工下限并提示未验证。

[来源与脚本检查](../screens-source-verify.mjs)检查全部Demo脚本语法、来源哈希、30份模板规范化、固定数据的预期密级缺口及源码合并规则；不执行产品构建或真实接口。运行时明确传入远程仓库根目录，`--write-report`可更新[检查结果](../screens-source-verification.json)。

JSZip3.10.1来自产品已经锁定的依赖；[下载来源、npm归档SHA512与离线文件SHA256](../screens-source-assets.json)记录在案。[许可证](../../features/F1-协议差距界面补齐与评审/demo/assets/vendor/JSZip-LICENSE.markdown)随离线副本保留。重新生成上述纯定义不需要联网；浏览器验证禁止后台和外部请求。

Node的类型剥离模式用空格占据被移除类型的位置。Sprint的.gitattributes仅对screen-spec.js、screen-gantt.js、screen-merge.js关闭行尾空白提示，以保留生成原字节；其他空白检查不放宽。这三份文件仍须重新生成并逐字节核对，不能手工修改后只保留来源哈希。
