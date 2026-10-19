# DTS dbt workspace

This workspace is auto-initialized by dts-platform.

## dbt packages

Sites are offline and never run `dbt deps`. The packages listed in
`packages.yml` are vendored in `dbt_packages/` and pinned file by file in
`dbt_packages.sha256`; the release package ships all three, and dts-platform
copies into each build only the files the lock lists after their digests match.

To add or upgrade a package, change the pin in
`builds/dts-dbt/vendor-dbt-packages.sh`, run it on a connected development
machine, update `PlatformDbtPackages.PROVIDED` in dts-platform to match, review
the diff and commit. Do not edit the vendored files by hand.
