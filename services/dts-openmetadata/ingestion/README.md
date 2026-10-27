DBT quality ingestion

This ingestion job pushes dbt test results into the metadata service so the platform can display quality status.

Prerequisites
- Put your dbt project under services/dts-dbt (dbt_project.yml, models, etc.).
- Canonical model materialization obtains a one-run profile from the platform's
  tmpfs lease and does not use the shared profiles directory.
- For manual local dbt/OpenMetadata commands only, copy
  `services/dts-dbt/profiles/profiles.example.yml` to the ignored
  `services/dts-dbt/profiles/profiles.yml` and inject the documented
  `DTS_DBT_DEV_*` environment variables. Never package or commit that local
  file.

Select dbt results
- Use a completed DTS model build and its recorded project bundle checksum.
- DTS runs dbt in services/dts-dbt/.dts-scoped-runs/candidate-<checksum>;
  the results are under that project's target directory.
- Select a specific run/project. The ingestion job does not pick the newest
  directory or rerun all models. Test failures remain valid quality evidence.
- Keep manifest.json and run_results.json from the same dbt invocation;
  missing or different metadata.invocation_id values fail before ingestion.
- catalog.json is optional. If needed, generate it from the same project
  revision and warehouse with dbt docs generate in a separate output directory
  so it cannot overwrite the canonical build's manifest and run results.
- Sites are offline: packages must be vendored before delivery; do not run
  dbt deps or install runtime dependencies at the deployment site.

Ingest results after deploying the verified release
- Keep the existing Compose project, deployment directory and configuration.
- Inject a valid bot JWT through DTS_PLATFORM_OPENMETADATA_AUTH_TOKEN in the
  site's deployment configuration; the release package contains no token.
- For legacy Compose, select the recorded project explicitly:

      cd /data/dts-stack
      docker-compose -f docker-compose.legacy.yml run --rm --no-deps \
        -e DBT_ARTIFACT_DIR=/opt/dbt/.dts-scoped-runs/candidate-<checksum>/target \
        dts-openmetadata-ingestion

  Replace <checksum> with the approved build's value. For Compose v2, use
  docker compose and the site's existing Compose file/flags instead.
- Individual DBT_MANIFEST_PATH, DBT_RUN_RESULTS_PATH and DBT_CATALOG_PATH
  overrides take precedence over DBT_ARTIFACT_DIR.
  Preflight and the connector use the same resolved paths.
- Without an override, the historical default remains /opt/dbt/target.
- A missing manifest or run results still logs status=skipped and exits 0.
  Confirm the connector actually processed the selected models/tests and verify
  their updated records in OpenMetadata; exit code 0 alone is not acceptance.
- Temporary connector configuration is owner-readable only and removed after
  success or failure. Missing catalog is rendered as null.

Postgres metadata ingest (optional, manual)
- docker compose run --rm --entrypoint /bin/sh dts-openmetadata-ingestion -c /opt/openmetadata/ingestion/run-postgres-ingestion.sh

Postgres metadata ingest scope
- PostgreSQL ingestion is only allowed for warehouse/analytics-owned databases.
- Do not ingest platform business/internal databases such as dts_platform, dts_admin, dts_common, dts_analytics, keycloak, OpenMetadata, Airflow, or Ranger databases.
- Set DTS_OPENMETADATA_INGEST_DATABASE to the warehouse database to scan. The default generated value is biadmin.
- DTS_OPENMETADATA_FORBIDDEN_DATABASES is a comma-separated deny list. If DTS_OPENMETADATA_INGEST_DATABASE matches it, the script exits with code 2 before authentication or ingestion starts.
- dbt artifacts are checked with the same deny list. If manifest.json or catalog.json references a forbidden database, dbt ingestion exits with code 2 before sending metadata to OpenMetadata.

If OpenMetadata auth is enabled, set DTS_PLATFORM_OPENMETADATA_AUTH_TOKEN in .env first.
If the deployment is explicitly no-auth, set DTS_OPENMETADATA_ALLOW_NO_AUTH=true in .env or OPENMETADATA_ALLOW_NO_AUTH=true for a one-off run. OpenMetadata ingestion 1.11.x still expects `authProvider: openmetadata`, so no-auth mode writes an empty JWT and only works when the OpenMetadata server accepts unauthenticated requests. A missing token without no-auth now fails fast instead of silently skipping ingestion.

Artifacts expected under the selected task directory (or the default services/dts-dbt/target):
- manifest.json
- run_results.json
- catalog.json
