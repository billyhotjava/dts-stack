--liquibase formatted sql
--changeset dts:20261203-02-model-pipeline-run
create table modeling_graph_orchestration_run (
    id uuid primary key,
    tenant_id varchar(128) not null,
    model_spec_id uuid not null,
    model_revision integer not null,
    model_checksum varchar(128) not null,
    actor_id varchar(128) not null,
    active_dept varchar(64),
    preview_limit integer not null check (preview_limit between 1 and 100),
    target_binding jsonb not null,
    plan_json jsonb not null,
    stages_json jsonb not null default '{}'::jsonb,
    status varchar(24) not null,
    failure_code varchar(96),
    failure_attempts integer not null default 0,
    version integer not null default 0,
    created_at timestamptz not null,
    next_step_at timestamptz not null,
    deadline_at timestamptz not null,
    constraint ck_modeling_graph_orch_run_status check (status in ('PENDING', 'WAITING', 'SUCCESS', 'FAILED'))
);

create index ix_modeling_graph_orch_run_due on modeling_graph_orchestration_run (next_step_at, id)
    where status in ('PENDING', 'WAITING');

--rollback drop table modeling_graph_orchestration_run;
