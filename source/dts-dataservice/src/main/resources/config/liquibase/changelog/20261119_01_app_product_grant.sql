--liquibase formatted sql
--changeset dts:app_product_grant
create table ds_app_product_grant (
    app_id uuid not null references ds_external_app(id) on delete cascade,
    product_id uuid not null, product_code varchar(64) not null,
    granted_by varchar(128) not null, granted_at timestamptz not null, expires_at timestamptz,
    primary key (app_id, product_id)
);
create index idx_app_product_grant_product on ds_app_product_grant(product_id);
