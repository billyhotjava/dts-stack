# Migrate the two shipped environment mappings and the stock public router path.
# Keep the original YAML (including the site's domain, middleware and unrelated services).
function fail(message) { print message > "/dev/stderr"; invalid=1 }
function finish_env() {
    if (!in_env) return
    if (!has_token) {
        if (list_env) emit("      - " token "=" binding)
        else emit("      " token ": " binding)
        changes++
    }
    in_env=0
}
function emit(line) { if (!plan) print line }
BEGIN {
    token="DTS_DATASERVICE_TO_PLATFORM_TOKEN"
    binding="${" token ":-}"
    router="traefik.http.routers.dts-dataservice-openapi.rule"
}
{
    if ($0 !~ /^[[:space:]]*(#.*)?$/ && $0 !~ /^      /) finish_env()
    if ($0 ~ /^[^[:space:]#]/ || $0 ~ /^  [^[:space:]#]/) service=""
    if ($0 ~ /^  dts-(dataservice|platform):[[:space:]]*(#.*)?$/) {
        service=$1
        sub(/:$/, "", service)
        found[service]++
    }
    if (service && $0 ~ /^    environment:[[:space:]]*(#.*)?$/) {
        in_env=1; has_token=0; list_env=0; envs[service]++
    } else if (in_env && $0 ~ /^      [^ #]/) {
        if ($0 ~ /^      - /) list_env=1
        if ($0 ~ "^      (- [\"\047]?)?" token "[:=]") {
            has_token++
            if (has_token > 1) fail(service " 中服务凭据配置重复")
            value=$0
            sub("^      (- [\"\047]?)?" token "[:=][[:space:]]*", "", value)
            sub(/[[:space:]]+#.*$/, "", value)
            gsub(/^["\047]|["\047[:space:]]+$/, "", value)
            if (value!=binding && value!="${" token "}")
                fail(service " 的服务凭据使用自定义配置，请核对两端绑定")
        }
    }
    if (service=="dts-dataservice" && $0 ~ /^      / && $0 !~ /^[[:space:]]*#/ && (index($0, router "=") || index($0, router ":"))) {
        rules++
        if (index($0, "PathPrefix(`/openapi/mdm`)")) {
            # Widen only the original host-scoped F2 rule. An operator-defined rule must retain its semantics.
            if ($0 !~ /[=:][[:space:]]*Host\(`[^`]+`\)[[:space:]]*&&[[:space:]]*PathPrefix\(`\/openapi\/mdm`\)["\047]?[[:space:]]*(#.*)?$/)
                fail("数据服务使用自定义路由，请核对开放接口前缀")
            else { sub(/PathPrefix\(`\/openapi\/mdm`\)/, "PathPrefix(`/openapi`)"); changes++ }
        } else if (!index($0, "PathPrefix(`/openapi`)")) fail("数据服务使用自定义路由，请核对开放接口前缀")
    }
    emit($0)
}
END {
    finish_env()
    if (found["dts-platform"]!=1 || found["dts-dataservice"]!=1 || envs["dts-platform"]!=1 || envs["dts-dataservice"]!=1 || rules!=1)
        fail("未找到唯一的平台、数据服务环境段和外部接口路由")
    if (invalid) exit 1
    if (plan) print "- 产品共享 Compose 待更新项：" changes+0
}
