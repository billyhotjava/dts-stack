--liquibase formatted sql
--changeset dts:product_sharing_audit
insert into audit_action_catalog
(source_system,action_code,module_key,module_name,operation_code,operation_name,operation_kind,resource_type,allow_empty_targets,enabled,version,updated_at)
values ('platform','PRODUCT_SHARING_DECISION','catalog.data-product','数据产品','PRODUCT_SHARING_DECISION','数据产品共享审批入口','UPDATE','catalog.data-product',false,true,'sprint110-f8',current_timestamp),
('dataservice','PRODUCT_SHARING_GRANT','services.external-apps','外部应用','PRODUCT_SHARING_GRANT','数据产品授权','GRANT','services.external-apps',false,true,'sprint110-f8',current_timestamp);
