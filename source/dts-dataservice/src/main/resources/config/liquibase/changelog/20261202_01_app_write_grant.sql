--liquibase formatted sql
--changeset dts:app_write_grant
alter table ds_app_api_grant add column if not exists allow_write boolean not null default false;
