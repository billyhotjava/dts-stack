# xycyl finance dbt package v1

## Scope

This delivery package contains the dbt model chain for xycyl finance yearly/monthly statistics:

- ODS source declarations for `a_month_accounting` and `a_collection_record`
- STG cleanup models
- DWD finance fact models
- DWS monthly finance summary
- ADS query surfaces:
  - `xycyl_ads_finance_month_settlement`
  - `xycyl_ads_finance_collection`

The package follows the warehouse boundary: application MySQL tables are only ODS ingestion sources. dbt models read from dts-stack warehouse ODS tables and produce DWS/ADS.

## Build Selector

Use this selector when triggering dbt from the UI:

```text
+xycyl_ads_finance_month_settlement +xycyl_ads_finance_collection
```

The leading `+` includes upstream STG/DWD/DWS dependencies.

## Required ODS Tables

Before clicking build, these ODS tables must exist in `public`:

- `public.ods_ptr_mysql_a_month_accounting`
- `public.ods_ptr_mysql_a_collection_record`

See [ods-table-info.md](ods-table-info.md) for source table mapping, field meanings, and model usage.

## Artifacts

- `xycyl-finance-dbt-models-v1.zip`: deployable dbt package for the finance model chain.
- `ods-table-info.md`: ODS table contract and business field notes.

## Verification

Validated locally with:

```bash
bash tests/test_xycyl_finance_dbt_model_contract.sh
docker exec dts-dbt sh -lc 'dbt parse --profiles-dir /opt/dbt/profiles --project-dir /opt/dbt'
docker exec dts-dbt sh -lc 'dbt compile --profiles-dir /opt/dbt/profiles --project-dir /opt/dbt --select +xycyl_ads_finance_month_settlement +xycyl_ads_finance_collection'
```

Note: `dbt_project.yml` still emits an existing `log-path` deprecation warning; it is not introduced by this finance package.
