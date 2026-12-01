#!/usr/bin/env bash
# Keycloak realm provisioning used by init.sh (S10DC-166).
#
# A clean install used to leave Keycloak with only the master realm: nothing imported
# services/dts-keycloak/realm-dts.json, the dts-system client secret was a masked export
# placeholder and the triad accounts (sysadmin/authadmin/auditadmin) did not exist, so
# dts-admin crash-looped on the missing issuer and dts-platform was never created.
#
# Contract:
#   * The realm is created from realm-dts.json only when it does not exist yet. An existing
#     realm (including one created by hand) is never re-imported or overwritten.
#   * The dts-system client secret is written from .env at creation time. On an existing
#     realm it is only repaired while it still holds an export placeholder; any other value
#     is left untouched and a mismatch with .env is reported as a warning.
#   * Triad accounts are added through partialImport with ifResourceExists=SKIP, so existing
#     users, their passwords, roles and attributes are never reset.
#   * kcadm.sh runs inside the dts-keycloak container over loopback HTTP. Docker 18.09 hosts
#     lack `docker exec -e`, so secrets travel on stdin (KC_CLI_PASSWORD / JSON bodies) and
#     never appear on a command line.
#
# Every function returns non-zero on failure and prints an [init.sh] message explaining why;
# the caller decides whether that aborts the install.

DTS_KC_KCADM="${DTS_KC_KCADM:-/opt/keycloak/bin/kcadm.sh}"
DTS_KC_CONFIG="${DTS_KC_CONFIG:-/tmp/dts-init-kcadm.config}"
DTS_KC_SERVER="${DTS_KC_SERVER:-http://127.0.0.1:8080}"
# Placeholder kept in realm-dts.json instead of a real secret; replaced from .env on import.
DTS_KC_SYSTEM_SECRET_PLACEHOLDER="__DTS_SYSTEM_CLIENT_SECRET__"
# Product initial password, identical to AdminUserService.DEFAULT_INITIAL_PASSWORD.
# Non-temporary on purpose: the admin console signs in with the password grant, which
# Keycloak rejects while an UPDATE_PASSWORD required action is pending.
DTS_KC_TRIAD_DEFAULT_PASSWORD="sa"
# Protocol security baseline (PG-061 / PG-062); overridable via .env when BMB17 control matrix is finalized.
DTS_KC_PASSWORD_POLICY="${DTS_KC_PASSWORD_POLICY:-length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername}"
DTS_KC_BRUTE_FORCE_PROTECTED="${DTS_KC_BRUTE_FORCE_PROTECTED:-true}"
DTS_KC_FAILURE_FACTOR="${DTS_KC_FAILURE_FACTOR:-5}"
DTS_KC_WAIT_INCREMENT_SECONDS="${DTS_KC_WAIT_INCREMENT_SECONDS:-900}"
DTS_KC_MAX_FAILURE_WAIT_SECONDS="${DTS_KC_MAX_FAILURE_WAIT_SECONDS:-1800}"

dts_kc_log() { echo "[init.sh] $*"; }
dts_kc_err() { echo "[init.sh] ERROR: $*" >&2; }
dts_kc_warn() { echo "[init.sh] WARNING: $*" >&2; }

# Print $1 as a JSON string literal (with quotes).
dts_kc_json_string() {
  local s="${1-}"
  s="${s//\\/\\\\}"
  s="${s//\"/\\\"}"
  s="${s//$'\n'/\\n}"
  s="${s//$'\r'/\\r}"
  s="${s//$'\t'/\\t}"
  printf '"%s"' "${s}"
}

# kcadm.sh inside the container; stdin is forwarded (used for -f - bodies).
dts_kc_kcadm() {
  local cid="$1"
  shift
  docker exec -i "${cid}" "${DTS_KC_KCADM}" "$@" --config "${DTS_KC_CONFIG}"
}

# Probe the realm discovery document without credentials: prints 200, 404 or an error marker.
dts_kc_realm_http_status() {
  local cid="$1" realm="$2" host="${3:-localhost}"
  docker exec -i "${cid}" bash -s -- "${realm}" "${host}" <<'PROBE' 2>/dev/null || printf 'error'
realm="$1"; host="$2"
exec 3<>/dev/tcp/127.0.0.1/8080 || exit 1
printf 'GET /realms/%s/.well-known/openid-configuration HTTP/1.1\r\nHost: %s\r\nConnection: close\r\n\r\n' "${realm}" "${host}" >&3
IFS=' ' read -r _ code _ <&3 || exit 1
printf '%s' "${code}"
PROBE
}

# Log kcadm in as the master-realm admin. Password goes through stdin, never argv.
dts_kc_login() {
  local cid="$1" user="$2" password="$3" attempts="${4:-${DTS_KC_LOGIN_ATTEMPTS:-10}}" i
  for ((i = 1; i <= attempts; i++)); do
    if printf 'export KC_CLI_PASSWORD=%q\nexec %q config credentials --config %q --server %q --realm master --user %q\n' \
        "${password}" "${DTS_KC_KCADM}" "${DTS_KC_CONFIG}" "${DTS_KC_SERVER}" "${user}" \
        | docker exec -i "${cid}" bash -s >/dev/null 2>&1; then
      return 0
    fi
    sleep 3
  done
  return 1
}

dts_kc_logout() {
  local cid="$1"
  docker exec -i "${cid}" rm -f "${DTS_KC_CONFIG}" >/dev/null 2>&1 || true
}

# Render realm-dts.json with the dts-system secret filled in.
dts_kc_render_realm() {
  local realm_file="$1" secret="$2" content escaped
  content="$(<"${realm_file}")" || return 1
  if [[ "${content}" != *"\"secret\": \"${DTS_KC_SYSTEM_SECRET_PLACEHOLDER}\""* ]]; then
    dts_kc_err "${realm_file} has no dts-system secret placeholder ${DTS_KC_SYSTEM_SECRET_PLACEHOLDER}."
    return 1
  fi
  escaped="$(dts_kc_json_string "${secret}")"
  # bash >= 5.2 expands & in a pattern replacement unless the replacement is quoted.
  content="${content//\"${DTS_KC_SYSTEM_SECRET_PLACEHOLDER}\"/"${escaped}"}"
  printf '%s\n' "${content}"
}

# JSON body for partialImport of the triad accounts (skip users that already exist).
dts_kc_triad_import_json() {
  local password="$1" pw
  pw="$(dts_kc_json_string "${password}")"
  cat <<JSON
{
  "ifResourceExists": "SKIP",
  "users": [
    {"username": "sysadmin", "enabled": true, "emailVerified": false,
     "attributes": {"fullName": ["系统管理员"], "person_security_level": ["1"]},
     "realmRoles": ["ROLE_SYS_ADMIN", "default-roles-s10"],
     "credentials": [{"type": "password", "value": ${pw}, "temporary": false}]},
    {"username": "authadmin", "enabled": true, "emailVerified": false,
     "attributes": {"fullName": ["授权管理员"], "person_security_level": ["1"]},
     "realmRoles": ["ROLE_AUTH_ADMIN", "default-roles-s10"],
     "credentials": [{"type": "password", "value": ${pw}, "temporary": false}]},
    {"username": "auditadmin", "enabled": true, "emailVerified": false,
     "attributes": {"fullName": ["安全审计员"], "person_security_level": ["1"]},
     "realmRoles": ["ROLE_SECURITY_AUDITOR", "default-roles-s10"],
     "credentials": [{"type": "password", "value": ${pw}, "temporary": false}]}
  ]
}
JSON
}

dts_kc_client_uuid() {
  local cid="$1" realm="$2" client_id="$3"
  dts_kc_kcadm "${cid}" get clients -r "${realm}" -q "clientId=${client_id}" --fields id --format csv --noquotes 2>/dev/null \
    | tr -d '\r' | grep -E '^[0-9a-f-]{36}$' | head -n 1
}

dts_kc_set_client_secret() {
  local cid="$1" realm="$2" uuid="$3" secret="$4"
  printf '{"secret": %s}\n' "$(dts_kc_json_string "${secret}")" \
    | dts_kc_kcadm "${cid}" update "clients/${uuid}" -r "${realm}" --merge -f - >/dev/null
}

# Idempotently enforce realm passwordPolicy and brute-force lockout protection (PG-061 / PG-062).
dts_kc_apply_security_policy() {
  local cid="$1" realm="$2"
  local policy="${DTS_KC_PASSWORD_POLICY}"
  local bf="${DTS_KC_BRUTE_FORCE_PROTECTED}"
  local factor="${DTS_KC_FAILURE_FACTOR}"
  local wait_inc="${DTS_KC_WAIT_INCREMENT_SECONDS}"
  local max_wait="${DTS_KC_MAX_FAILURE_WAIT_SECONDS}"
  printf '{"passwordPolicy":%s,"bruteForceProtected":%s,"permanentLockout":false,"failureFactor":%s,"waitIncrementSeconds":%s,"maxFailureWaitSeconds":%s}\n' \
    "$(dts_kc_json_string "${policy}")" "${bf}" "${factor}" "${wait_inc}" "${max_wait}" \
    | dts_kc_kcadm "${cid}" update "realms/${realm}" -f - >/dev/null
}

# Usage: dts_keycloak_provision_realm CID REALM_FILE REALM KC_ADMIN KC_ADMIN_PWD CLIENT_ID CLIENT_SECRET [SSO_HOST]
dts_keycloak_provision_realm() {
  local cid="$1" realm_file="$2" realm="$3" kc_admin="$4" kc_admin_pwd="$5"
  local client_id="$6" client_secret="$7" sso_host="${8:-localhost}"
  local status created=false uuid current result triad_password

  if [[ -z "${client_secret}" || "${client_secret}" == "${DTS_KC_SYSTEM_SECRET_PLACEHOLDER}" || "${client_secret}" == "**********" ]]; then
    dts_kc_err "OAUTH2_ADMIN_CLIENT_SECRET is empty or a placeholder; refusing to provision realm ${realm}."
    return 1
  fi

  status="$(dts_kc_realm_http_status "${cid}" "${realm}" "${sso_host}")"
  case "${status}" in
    200) ;;
    404)
      [[ -f "${realm_file}" ]] || { dts_kc_err "realm file ${realm_file} not found."; return 1; }
      ;;
    *)
      dts_kc_err "cannot probe Keycloak realm ${realm} (HTTP status '${status}')."
      return 1
      ;;
  esac

  if ! dts_kc_login "${cid}" "${kc_admin}" "${kc_admin_pwd}"; then
    if [[ "${status}" == "200" ]]; then
      # Existing deployment whose master admin password no longer matches .env: never block a re-run.
      dts_kc_warn "realm ${realm} exists but kcadm cannot log in as '${kc_admin}' (KC_ADMIN_PWD changed?); skipping triad/client checks."
      return 0
    fi
    dts_kc_err "Keycloak admin login failed for '${kc_admin}' (KC_ADMIN/KC_ADMIN_PWD in .env); realm ${realm} cannot be created."
    return 1
  fi

  if [[ "${status}" == "404" ]]; then
    dts_kc_log "Creating Keycloak realm ${realm} from ${realm_file} ..."
    if ! dts_kc_render_realm "${realm_file}" "${client_secret}" \
        | dts_kc_kcadm "${cid}" create realms -f - >/dev/null; then
      dts_kc_err "failed to create realm ${realm} from ${realm_file}; see: docker logs dts-keycloak"
      dts_kc_logout "${cid}"
      return 1
    fi
    created=true
  else
    dts_kc_log "Keycloak realm ${realm} already exists; not re-importing."
  fi

  uuid="$(dts_kc_client_uuid "${cid}" "${realm}" "${client_id}")"
  if [[ -z "${uuid}" ]]; then
    dts_kc_err "client '${client_id}' not found in realm ${realm}; dts-admin/dts-platform cannot authenticate."
    dts_kc_logout "${cid}"
    return 1
  fi
  current="$(dts_kc_kcadm "${cid}" get "clients/${uuid}/client-secret" -r "${realm}" --fields value --format csv --noquotes 2>/dev/null | tr -d '\r' | head -n 1)"
  if [[ "${current}" == "${DTS_KC_SYSTEM_SECRET_PLACEHOLDER}" || "${current}" == "**********" || -z "${current}" ]]; then
    dts_kc_log "Setting ${client_id} client secret from .env (OAUTH2_ADMIN_CLIENT_SECRET)."
    if ! dts_kc_set_client_secret "${cid}" "${realm}" "${uuid}" "${client_secret}"; then
      dts_kc_err "failed to set the ${client_id} client secret."
      dts_kc_logout "${cid}"
      return 1
    fi
  elif [[ "${current}" != "${client_secret}" ]]; then
    dts_kc_warn "${client_id} client secret in Keycloak differs from OAUTH2_ADMIN_CLIENT_SECRET in .env; left unchanged. dts-admin/dts-platform will fail to log in until they match."
  fi

  triad_password="${DTS_TRIAD_INITIAL_PASSWORD:-${DTS_KC_TRIAD_DEFAULT_PASSWORD}}"
  if ! result="$(dts_kc_triad_import_json "${triad_password}" \
      | dts_kc_kcadm "${cid}" create partialImport -r "${realm}" -f - -o 2>&1)"; then
    dts_kc_err "failed to ensure triad accounts (sysadmin/authadmin/auditadmin) in realm ${realm}: ${result}"
    dts_kc_logout "${cid}"
    return 1
  fi
  local added skipped
  added="$(printf '%s' "${result}" | tr -d ' \r\n' | grep -o '"added":[0-9]*' | head -n 1 | cut -d: -f2)"
  skipped="$(printf '%s' "${result}" | tr -d ' \r\n' | grep -o '"skipped":[0-9]*' | head -n 1 | cut -d: -f2)"
  dts_kc_log "Triad accounts ensured in realm ${realm} (added=${added:-?}, kept existing=${skipped:-?})."
  if [[ "${added:-0}" != "0" ]]; then
    dts_kc_log "New triad accounts use the product initial password (non-temporary); change it after first login."
  fi
  if dts_kc_apply_security_policy "${cid}" "${realm}"; then
    dts_kc_log "Realm ${realm} security policy enforced (bruteForceProtected=${DTS_KC_BRUTE_FORCE_PROTECTED}, failureFactor=${DTS_KC_FAILURE_FACTOR})."
  else
    dts_kc_warn "failed to enforce security policy on realm ${realm}; check Keycloak logs."
  fi
  if [[ "${created}" == "true" ]]; then
    dts_kc_log "Realm ${realm} provisioned."
  fi
  dts_kc_logout "${cid}"
  return 0
}
