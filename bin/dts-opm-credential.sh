#!/usr/bin/env bash
# DTS YonBIP/NCC OPM 离线凭据计算包装脚本（无外部依赖、密钥仅经 stdin 读取，不落命令行参数）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

OPM_JAR="${DTS_OPM_CREDENTIAL_JAR:-${ROOT_DIR}/tools/yonbip-opm/OpmCredential.jar}"
OPM_JAVA="${DTS_OPM_CREDENTIAL_JAVA:-${ROOT_DIR}/tools/yonbip-opm/OpmCredential.java}"

usage() {
  cat <<'EOF'
用法：
  bin/dts-opm-credential.sh --biz-center <账套编码> --client-id <应用编码> --public-key-file <公钥文件> [--body <请求体>]

说明：
  1. 应用密钥（appSecret / clientSecret）禁止通过命令行参数传入，避免进程列表或 shell 历史泄露。
  2. 交互式终端运行将提示无回显输入；非交互管道可通过标准输入（stdin）传入，例如：
       printf '%s\n' "$APP_SECRET" | bin/dts-opm-credential.sh --biz-center BC01 --client-id APP01 --public-key-file ./opm-pub.txt
  3. 优先使用交付包预编译的 tools/yonbip-opm/OpmCredential.jar（仅需 JRE 21）；
     仓库开发环境自动回退至 tools/yonbip-opm/OpmCredential.java（需 JDK 21）。
EOF
}

for arg in "$@"; do
  case "${arg}" in
    -h|--help)
      usage
      exit 0
      ;;
    --app-secret|--app-secret=*|--client-secret|--client-secret=*|--secret|--secret=*|-s)
      echo "错误：禁止通过命令行参数传入应用密钥，请按无回显提示输入或通过标准输入（stdin）传入。" >&2
      exit 2
      ;;
  esac
done

resolve_java() {
  if [[ -n "${JAVA_BIN:-}" ]]; then
    printf '%s\n' "${JAVA_BIN}"
    return 0
  fi
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    printf '%s\n' "${JAVA_HOME}/bin/java"
    return 0
  fi
  if command -v java >/dev/null 2>&1; then
    command -v java
    return 0
  fi
  return 1
}

JAVA_CMD="$(resolve_java || true)"
if [[ -z "${JAVA_CMD}" || ! -x "${JAVA_CMD}" ]]; then
  echo "错误：未找到可用的 Java 21 运行环境，请安装 JDK/JRE 21 或设置 JAVA_HOME。" >&2
  exit 1
fi

JAVA_VERSION_LINE="$("${JAVA_CMD}" -version 2>&1 | head -n 1 || true)"
JAVA_MAJOR="$(printf '%s\n' "${JAVA_VERSION_LINE}" | sed -nE 's/.*version "([0-9]+)(\.[0-9]+)?.*/\1/p')"
if [[ -n "${JAVA_MAJOR}" && "${JAVA_MAJOR}" -lt 21 ]]; then
  echo "错误：需要 Java 21 及以上版本，当前检测到：${JAVA_VERSION_LINE}。请设置 JAVA_HOME 指向 JDK/JRE 21。" >&2
  exit 1
fi

if [[ -f "${OPM_JAR}" ]]; then
  exec "${JAVA_CMD}" -jar "${OPM_JAR}" "$@"
elif [[ -f "${OPM_JAVA}" ]]; then
  exec "${JAVA_CMD}" "${OPM_JAVA}" "$@"
else
  echo "错误：未找到 OPM 凭据工具（已检查 ${OPM_JAR} 与 ${OPM_JAVA}）。" >&2
  exit 1
fi
