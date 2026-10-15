#!/usr/bin/env bash
set -euo pipefail

cd /opt/dbt

if [[ ! -f dbt_project.yml ]]; then
  echo "[dbt] Missing dbt_project.yml in /opt/dbt." >&2
  echo "[dbt] Mount your dbt project into services/dts-dbt." >&2
  exit 1
fi

# Sites are offline (S10DC-180): never run `dbt deps`, which downloads packages
# from hub.getdbt.com/git. Packages, if a project ever declares them, must be
# vendored into dbt_packages/ before delivery.
for packages_file in packages.yml dependencies.yml; do
  if [[ -f "${packages_file}" && ! -d dbt_packages ]]; then
    echo "[dbt] ${packages_file} declares packages but dbt_packages/ is not vendored; refusing to download them offline." >&2
    exit 1
  fi
done

dbt test --profiles-dir /root/.dbt

dbt docs generate --profiles-dir /root/.dbt
