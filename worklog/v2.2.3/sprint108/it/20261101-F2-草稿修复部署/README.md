# 专利草稿修复：正式镜像构建与部署

用户已明确授权重建和部署。本轮仅更新 116.204.84.99 上 /data/dts-stack 的 dts-platform、dts-platform-webapp；没有制作整套升级包、重跑init、清库或手动执行业务模型的导入/构建。

## 正式构建

源码：远程 /opt/prod/s10/v2.2.3，v2.2.3 分支，干净工作区提交 **e598f10b62c4b2b2cb7d7cffe28b4692cbdbe268**，构建前与origin一致。

正式入口：

```sh
DTS_BUILD_TIMESTAMP=20261101221406 builds/dts-build.sh \
  --image dts-platform dts-platform-webapp --legacy
```

镜像名称和完整标签取该提交的 imgversion.conf；未覆盖版本文件或手工重打标签。正式构建预检 **28项通过、0失败**。后端重新clean package；前端重新运行含tsc的legacy构建，依赖安装层命中缓存。此前[代码修复验证](../20261101-F2-草稿与重导修复/README.md)的275项后端、35项前端、8项专利测试不冒充本轮重新执行的单测。

| 服务 | 正式标签 | 镜像ID | 部署结果 |
|---|---|---|---|
| dts-platform | dts-platform:1.0.0 | sha256:8e0c2cb8f5d0a47471a4f475c2ebc00e07600ccae439487a30f27a5f5a229c0e | running / healthy，重启0次 |
| dts-platform-webapp | dts-platform-webapp:1.0.0 | sha256:b9d51d8a3a54093d36937c9b47e87c798e75aed05c1734bfc9e3e7f93f30d130 | running，重启0次；HTTPS检查200 |

两张镜像均为linux/arm64，org.opencontainers.image.revision均为上述源码SHA。[正式构建清单](build-manifest.conf)、[镜像及归档校验](image-release.json)已核对。直接读取docker save归档的manifest/config，确认包内标签、配置摘要、源码标记与实际镜像ID相符，并计算完整tar的SHA256。

镜像归档位于远程 /opt/prod/s10/v2.2.3/builds/legacy-dist/：

- dts-platform_1.0.0-20261101221406.tar，894639104字节，SHA256 8e70bd56f07567d9b8cef3ef0869b24490019559d22329d2fa247ecb2e1f2bde。
- dts-platform-webapp_1.0.0-20261101221406.tar，98597888字节，SHA256 1d86f1991835132365195b44ecb3d8ddac5e6a10b3c8eb0262458631038de7b0。

完整构建日志保留在 builds/offline/patent-deploy-20261101/formal-build.log。镜像内自检在network-none临时容器执行：后端离线校验工具ZIP校验和正确；前端nginx、envsubst、首页及新增导入内容组件存在。没有通过临时容器启动第二套业务服务。

## 发布与运行核验

在部署目录使用既有docker-compose.legacy.yml，显式项目名dts-stack，分别执行up -d --no-deps --no-build --force-recreate；后端实际健康接口通过后才更新前端。没有复制覆盖部署文件，也没有容器内替换代码。

[发布后核验](postdeploy.json)确认：

- 实际容器引用本次镜像ID，源码标记、正式标签一致。
- 原有挂载全部保留；.env、imgversion.conf和Compose内容及inode不变。
- 其余18个容器ID/启动时间未变；没有全栈down/up或运行环境迁移。
- 后端 /management/health 返回HTTP200、status=UP，而非仅检查端口存活。
- https://bi.test.yuzhicloud.com/ 返回HTTP200；线上首页SHA256与新镜像内文件一致（d3d6b99dd4982c872b7e838794ad086ffd805ca815d5a4fd26b567326a11bbbb）。

本轮相对原运行后端没有新增Liquibase/DB迁移文件。未手工修改业务数据或ODS表；服务正常启动的后台同步与元数据写入仍按既有行为运行。

## 真实页面验收

用外部Google Chrome156、真实xiezm账号登录，接口未模拟。**4场景通过**，详见[live-browser-evidence.json](live-browser-evidence.json)：

1. 真实账号登录成功。
2. 选择规划部，目录同时显示现有专利模型和“维度定义（共享）”，归属区别明确。
3. 贴源表SOURCE筛选调用真实目录接口返回200，不再报原来的400。
4. 打开现有专利批次79564d20-c0ea-45dd-acbe-ec88995b6202，点击“查看导入内容”，能查看保留定义和4个字段；实际请求了新镜像的ReverseImportModelContent组件。

该历史批次没有执行结果记录，GET该批次/apply返回404是“尚无应用结果”的既有接口约定；页面正确展示保留预览，不视为新的导入失败。JSON单独记录这一预期响应及浏览器控制台404；只有该精确路径和GET404被接受。切换页面取消一个未完成的汇总读取（net::ERR_ABORTED）也保留在记录中，没有实际接口500或页面脚本错误。

历史预览保留原有诊断，不会在升级时重写。测试新逻辑须用最新[r3包](../../../s10/datagovernance/06-delivery/packages/patent/patent-dbt-model-20261101-r3-integrated.zip)重新生成预览；现有专利模型在规划部公共层，重复导入应在所属部门进行。此轮只读验收未重新应用ZIP、创建模型或执行业务构建。真实r3导入/构建、Chrome95、现场HTTP和完整离线业务流程仍待单独验收。

截图：[目录](live-planning-catalog.png)、[贴源表筛选](live-source-filter.png)、[历史导入字段内容](live-retained-import-content.png)。

## 回退依据与边界

旧镜像及其原正式归档保留，见[rollback-references.json](rollback-references.json)。未额外制作数据库备份，未执行回退演练；发布安全的完整回退演练项仍为GAP，不能声称整个G3已通过。

如需回退，先校验记录中的旧归档与镜像ID，docker load旧正式归档恢复其原标签，再在同一部署目录只重建对应服务；不使用配置外标签或覆盖业务数据。此处仅记录依据，没有实际回退新环境。

本次完成本缺陷的正式构建、两容器部署和上述真实页面只读验证。完整F2、ODS22/DM24、跨来源迁移与重建等任务状态不据此改为完成。
