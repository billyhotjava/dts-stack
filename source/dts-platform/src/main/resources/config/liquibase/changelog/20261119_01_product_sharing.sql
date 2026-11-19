--liquibase formatted sql
--changeset dts:product_sharing
alter table catalog_data_product_member add column shared_fields text[], add column api_code varchar(64), add column sort_column varchar(128);
alter table svc_api add column record_version bigint not null default 0, add column product_id uuid, add column product_code varchar(64),
    add column member_asset_key varchar(512), add column member_asset_type varchar(64), add column sort_column varchar(128);
create unique index uk_svc_api_product_member on svc_api(product_id, member_asset_type, member_asset_key) where product_id is not null;
create unique index uk_svc_api_code_ci on svc_api(lower(code));
