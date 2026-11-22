# DTS dbt workspace

This workspace is auto-initialized by dts-platform.

## Platform and business macros

`macros/dts_platform/` holds every platform macro: the materializations
(`dts_data_run`, `dts_schema_only`, `dts_structure_*`), the empty-ref override
and the public helpers (`parse_date_safe`, `parse_numeric_safe`,
`nullif_placeholder`, `ensure_date_helpers`, `dts_unique_combination`,
`get_custom_schema`, `truncate_relation`). It is the only copy: dts-platform does
not carry these files in its JAR and never writes them. The release package ships
the directory whole and upgrades replace it as a whole
(`bin/lib/dts-runtime-files.sh`); the files releases before this layout left
directly under `macros/` are backed up and removed by the upgrade.

`dts_platform_contract.sql` states the interface version. Before preparing a
build dts-platform checks that the directory holds exactly its file list, that
the version matches its own, and that no old flat copy remains; otherwise the
build stops with `MATERIALIZATION_PLATFORM_MACROS_STALE`. Raise the version only
when platform code and the macros change their interface together. On startup,
deployed tasks whose frozen bundles still carry other platform macros are
regenerated with the current directory; only the platform macro files change.

Everything else under `macros/` belongs to the business. Business macros may not
be placed in `macros/dts_platform/`, define platform materializations, or define
a macro name a platform file already defines. Older packages that carry their own
copy of a public helper at its old flat path (for example
`macros/nullif_placeholder.sql`) are accepted: the copy is left out of the build
and the platform version runs. Business projects keep their own macros, such as
`dbt_model/macros/`, and model imports carry their macros in immutable model
implementation versions. The root project loads `macros/` recursively; it does not
add `dbt_model/macros/` to its macro paths.

## dbt packages

Sites are offline and never run `dbt deps`. The packages listed in
`packages.yml` are vendored in `dbt_packages/` and pinned file by file in
`dbt_packages.sha256`; the release package ships all three, and dts-platform
copies into each build only the files the lock lists after their digests match.

To add or upgrade a package, change the pin in
`builds/dts-dbt/vendor-dbt-packages.sh`, run it on a connected development
machine, update `PlatformDbtPackages.PROVIDED` in dts-platform to match, review
the diff and commit. Do not edit the vendored files by hand.
