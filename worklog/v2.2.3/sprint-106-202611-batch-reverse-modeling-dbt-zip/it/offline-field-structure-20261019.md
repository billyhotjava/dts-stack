# Sprint 106 离线字段结构维护边界

环境：root@116.204.84.99:/opt/prod/s10/v2.2.3；分支 v2.2.3。RED：4d7683217。

旧实现只比较字段名，因此同名字段的类型、精度、可空性修改可直接写入。新增 requireSameFieldStructure，复用原字段名比较和 ModelFieldPhysicalTypeContract 的类型等价关系；对无法识别的既有自定义类型仅接受大小写/空白变化。字段顺序、显示名称、密级等治理数据不参与物理结构判定。

检查位于 ModelSpecResource.requireOfflineFieldNamesKept，覆盖 PUT 与 definition；仅 OFFLINE_DBT 生效，转为平台维护后不拦截。未改共享 ModelSpecApplicationService.update，导入、内部同步等合法结构更新不受影响。

影响：REST helper LOW、直接调用方两个；维护服务类 MEDIUM、12 个类型引用，本次仅新增静态检查方法。证据：远程 /tmp/s106-gitnexus-evidence/fields-*。

验证：旧实现新测试 3 项中 1 项按预期失败（未抛异常）；修复后 91 项通过，无失败或跳过，含新增 4 项、既有维护服务、ModelSpecResource、导入预览与应用。覆盖类型/精度/可空性、两个入口写入前拒绝、等价类型、字段重排、治理更新、未知自定义类型大小写和转为平台维护。

正式构建/交付包：NOT_RUN；容器部署：NOT_RUN；真实页面：NOT_RUN。T04 的数据域来源操作和 Chrome 95 仍待补齐。
