#!/bin/sh
# Formal packaging helper: derive the offline checker from the already verified platform JAR.
set -eu
if [ "$#" -ne 2 ]; then
    echo "usage: build-model-checker.sh PLATFORM.jar OUTPUT.zip" >&2
    exit 2
fi
platform_jar=$1
output_zip=$2
test -f "$platform_jar"
output_parent=$(dirname "$output_zip")
mkdir -p "$output_parent"
output_parent=$(cd "$output_parent" && pwd)
output_zip="$output_parent/$(basename "$output_zip")"
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT HUP INT TERM
jar_tool=jar
if [ -n "${JAVA_HOME:-}" ]; then jar_tool="$JAVA_HOME/bin/jar"; fi
"$jar_tool" tf "$platform_jar" > "$stage/entries"
if ! grep -q '^BOOT-INF/classes/com/yuzhi/dts/platform/service/modeling/imports/check/ModelPackageOfflineCheck.class$' "$stage/entries"; then
    echo "Platform JAR does not contain the offline checker; rebuild from the current committed source." >&2
    exit 1
fi
mkdir "$stage/bundle"
cp "$platform_jar" "$stage/bundle/dts-dbt-check.jar"
cat > "$stage/manifest.mf" <<'MANIFEST'
Manifest-Version: 1.0
Main-Class: org.springframework.boot.loader.launch.PropertiesLauncher
Start-Class: com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck

MANIFEST
"$jar_tool" ufm "$stage/bundle/dts-dbt-check.jar" "$stage/manifest.mf"
cat > "$stage/bundle/dts-dbt-check" <<'LAUNCHER'
#!/bin/sh
set -eu
tool_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec java -Xmx"${DTS_MODEL_CHECK_HEAP:-2g}" -XX:+UseSerialGC \
    -Dslf4j.internal.verbosity=ERROR -Dlogback.configurationFile=modeling/offline-check-logback.xml \
    -jar "$tool_dir/dts-dbt-check.jar" "$@"
LAUNCHER
cat > "$stage/bundle/dts-dbt-check.cmd" <<'WINDOWS'
@echo off
if "%DTS_MODEL_CHECK_HEAP%"=="" set "DTS_MODEL_CHECK_HEAP=2g"
java -Xmx%DTS_MODEL_CHECK_HEAP% -XX:+UseSerialGC -Dslf4j.internal.verbosity=ERROR -Dlogback.configurationFile=modeling/offline-check-logback.xml -jar "%~dp0dts-dbt-check.jar" %*
exit /b %ERRORLEVEL%
WINDOWS
cat > "$stage/bundle/README.txt" <<'README'
DTS 离线模型校验工具
需要已安装的 Java 21。运行时不联网、不连接数据库，不需要 Maven、Docker 或平台服务。
Linux/macOS: sh dts-dbt-check --format json --kit /path/to/kit-manifest.json /path/to/project
Windows: dts-dbt-check.cmd --format json --kit C:\kit\kit-manifest.json C:\project
也可执行 java -Xmx2g -jar dts-dbt-check.jar [参数]。
--format text|json|xlsx；XLSX 用标准输出重定向为报告文件，诊断日志写标准错误。
--pack /outside/project.zip /path/to/project 在校验通过后打包，输出必须在工程目录外。
退出码：0 无错误；1 有校验错误；2 参数或输入错误。
仅检查可离线判定的规则；来源确认、权限和身份冲突以平台导入预览为准。
distribution.json 记录平台原始 JAR 与工具 JAR 的 SHA256；SHA256SUMS 可校验工具内容。
README
platform_sha=$(sha256sum "$platform_jar" | cut -d ' ' -f 1)
checker_sha=$(sha256sum "$stage/bundle/dts-dbt-check.jar" | cut -d ' ' -f 1)
printf '{"schemaVersion":1,"platformJarSha256":"%s","checkerJarSha256":"%s"}\n' "$platform_sha" "$checker_sha" > "$stage/bundle/distribution.json"
(
    cd "$stage/bundle"
    sha256sum dts-dbt-check.jar dts-dbt-check dts-dbt-check.cmd README.txt distribution.json > SHA256SUMS
)
chmod 0755 "$stage/bundle/dts-dbt-check"
"$jar_tool" cMf "$stage/output.zip" -C "$stage/bundle" .
mv "$stage/output.zip" "$output_zip"
(cd "$output_parent" && sha256sum "$(basename "$output_zip")") > "$output_zip.sha256"
