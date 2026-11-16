# DTS dbt workspace

This workspace is auto-initialized by dts-platform.

## Platform and business macros

`macros/` contains the default runtime macros. Release and upgrade ownership is
defined by `dts_public_dbt_macro` in `bin/lib/dts-runtime-files.sh`; files outside
that allowlist remain business-owned even when they are placed in `macros/`.
Business projects keep their own macros, such as `dbt_model/macros/`, and model
imports carry their macros in immutable model implementation versions. The root
project loads `macros/`; it does not add `dbt_model/macros/` to its macro paths.

`macros/dts_data_run.sql` is the sole source of the platform data materialization.
Maven copies it unfiltered to `dbt-runtime/dts_data_run.sql` inside the platform
JAR. Candidate execution bundles use the same `macros/dts_data_run.sql` path and
pin the exact content and SHA-256, so the runtime sees one definition. Business
macros cannot replace this file or redefine its materialization/helper. A frozen
runtime copy with different content must be redeployed explicitly rather than
silently replaced. Do not keep a second source under Java `src/main/resources`,
and do not write generated SQL or execution results into JAR resources.

## dbt packages

Sites are offline and never run `dbt deps`. The packages listed in
`packages.yml` are vendored in `dbt_packages/` and pinned file by file in
`dbt_packages.sha256`; the release package ships all three, and dts-platform
copies into each build only the files the lock lists after their digests match.

To add or upgrade a package, change the pin in
`builds/dts-dbt/vendor-dbt-packages.sh`, run it on a connected development
machine, update `PlatformDbtPackages.PROVIDED` in dts-platform to match, review
the diff and commit. Do not edit the vendored files by hand.
