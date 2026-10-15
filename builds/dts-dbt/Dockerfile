ARG DBT_RUNTIME_BASE_IMAGE=python:3.11-slim@sha256:db3ff2e1800a8581e2c48a27c3995339d47bdf046da21c7627accd3d51053a93
FROM ${DBT_RUNTIME_BASE_IMAGE}
ARG DBT_RUNTIME_BASE_IMAGE

ARG TARGETPLATFORM
ARG TARGETARCH
ARG DBT_RUNTIME_PLATFORM=linux/amd64
ARG DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST=sha256:00af38ae2ed311628970782e8a2d7f014d8909dbc63cb97bc0a158187f4db045
ARG DBT_RUNTIME_LOCK_SHA256=01d7c02b6bf4fefdfc188cbf9ef8aed4fb243c227c060103f195c4ca45af5f02
ARG DBT_RUNTIME_CANDIDATE_PROFILE_ID=H83-RT01-LINUX-AMD64-DBT11022-PG1100-LOCK-01d7c02b6bf4fefdfc188cbf9ef8aed4fb243c227c060103f195c4ca45af5f02
ARG APT_MIRROR=http://deb.debian.org/debian
ARG APT_SECURITY_MIRROR=http://deb.debian.org/debian-security
ARG INSTALL_APT_DEPS=0
ARG INSTALL_BUILD_DEPS=0
ARG INSTALL_GIT=0
ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ARG PIP_INDEX_URL=https://pypi.org/simple
ARG PIP_DEFAULT_TIMEOUT=60

ENV PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_PROGRESS_BAR=off \
    PIP_NO_INPUT=1 \
    DBT_CORE_VERSION=1.10.22 \
    DBT_POSTGRES_VERSION=1.10.0 \
    DBT_RUNTIME_CERTIFICATION_STATUS=NOT_CERTIFIED \
    DBT_RUNTIME_PLATFORM=${DBT_RUNTIME_PLATFORM} \
    DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST=${DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST} \
    DBT_RUNTIME_LOCK_SHA256=${DBT_RUNTIME_LOCK_SHA256} \
    DBT_RUNTIME_CANDIDATE_PROFILE_ID=${DBT_RUNTIME_CANDIDATE_PROFILE_ID}

LABEL com.yuzhi.dts.dbt.runtime.candidate-profile-id="${DBT_RUNTIME_CANDIDATE_PROFILE_ID}" \
      com.yuzhi.dts.dbt.runtime.certification-status="NOT_CERTIFIED" \
      com.yuzhi.dts.dbt.runtime.platform="${DBT_RUNTIME_PLATFORM}" \
      com.yuzhi.dts.dbt.runtime.base-platform-manifest-digest="${DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST}" \
      com.yuzhi.dts.dbt.runtime.requirements-lock-sha256="${DBT_RUNTIME_LOCK_SHA256}" \
      com.yuzhi.dts.dbt.runtime.core-version="1.10.22" \
      com.yuzhi.dts.dbt.runtime.postgres-adapter-version="1.10.0"

# 常见依赖（编译部分 adapter 可能需要 gcc 等）
# 部分环境下 docker-clean 的 Post-Invoke 会报错，先移除以避免 build 失败
RUN if [ "${INSTALL_APT_DEPS}" = "1" ] || [ "${INSTALL_APT_DEPS}" = "true" ]; then \
      rm -f /etc/apt/apt.conf.d/docker-clean; \
      printf '%s\n' \
        'Acquire::Retries "5";' \
        'Acquire::http::Timeout "30";' \
        'Acquire::https::Timeout "30";' \
        'Acquire::ForceIPv4 "true";' \
        > /etc/apt/apt.conf.d/99retries; \
      if [ -f /etc/apt/sources.list ]; then \
        sed -i "s|http://deb.debian.org/debian|${APT_MIRROR}|g" /etc/apt/sources.list; \
        sed -i "s|http://deb.debian.org/debian-security|${APT_SECURITY_MIRROR}|g" /etc/apt/sources.list; \
        sed -i "s|http://security.debian.org/debian-security|${APT_SECURITY_MIRROR}|g" /etc/apt/sources.list; \
      fi; \
      http_proxy="${HTTP_PROXY:-}" https_proxy="${HTTPS_PROXY:-}" no_proxy="${NO_PROXY:-}" \
        apt-get update; \
      if [ "${INSTALL_BUILD_DEPS}" = "1" ] || [ "${INSTALL_BUILD_DEPS}" = "true" ]; then \
        if [ "${INSTALL_GIT}" = "1" ] || [ "${INSTALL_GIT}" = "true" ]; then \
          http_proxy="${HTTP_PROXY:-}" https_proxy="${HTTPS_PROXY:-}" no_proxy="${NO_PROXY:-}" \
            apt-get install -y --no-install-recommends git ca-certificates build-essential; \
        else \
          http_proxy="${HTTP_PROXY:-}" https_proxy="${HTTPS_PROXY:-}" no_proxy="${NO_PROXY:-}" \
            apt-get install -y --no-install-recommends ca-certificates build-essential; \
        fi; \
      else \
        if [ "${INSTALL_GIT}" = "1" ] || [ "${INSTALL_GIT}" = "true" ]; then \
          http_proxy="${HTTP_PROXY:-}" https_proxy="${HTTPS_PROXY:-}" no_proxy="${NO_PROXY:-}" \
            apt-get install -y --no-install-recommends git ca-certificates; \
        else \
          http_proxy="${HTTP_PROXY:-}" https_proxy="${HTTPS_PROXY:-}" no_proxy="${NO_PROXY:-}" \
            apt-get install -y --no-install-recommends ca-certificates; \
        fi; \
      fi; \
      rm -rf /var/lib/apt/lists/*; \
    fi

COPY requirements.lock /opt/dts-runtime/requirements.lock
COPY verify-runtime.sh /usr/local/bin/verify-dbt-runtime
COPY entrypoint.sh /usr/local/bin/dts-dbt-entrypoint

RUN set -eu; \
    case "${DBT_RUNTIME_BASE_IMAGE}" in \
      *@sha256:db3ff2e1800a8581e2c48a27c3995339d47bdf046da21c7627accd3d51053a93) ;; \
      *) echo 'dbt base image must use the pinned index digest' >&2; exit 1 ;; \
    esac; \
    actual_lock_sha256="$(sha256sum /opt/dts-runtime/requirements.lock | awk '{print $1}')"; \
    case "${TARGETARCH}" in \
      amd64) machine=x86_64; candidate_arch=AMD64; expected_base=sha256:00af38ae2ed311628970782e8a2d7f014d8909dbc63cb97bc0a158187f4db045 ;; \
      arm64) machine=aarch64; candidate_arch=ARM64; expected_base=sha256:4fcdc7a15c936b4ffb35dac253215a8e679ea4d25d5e0ffa025fca0d6a702448 ;; \
      *) echo 'unsupported dbt runtime architecture' >&2; exit 1 ;; \
    esac; \
    expected_candidate_profile_id="H83-RT01-LINUX-${candidate_arch}-DBT11022-PG1100-LOCK-${DBT_RUNTIME_LOCK_SHA256}"; \
    [ "${actual_lock_sha256}" = "${DBT_RUNTIME_LOCK_SHA256}" ]; \
    [ "${DBT_RUNTIME_CANDIDATE_PROFILE_ID}" = "${expected_candidate_profile_id}" ]; \
    [ "${TARGETPLATFORM}" = "${DBT_RUNTIME_PLATFORM}" ]; \
    [ "${TARGETPLATFORM}" = "linux/${TARGETARCH}" ]; \
    [ "$(uname -m)" = "${machine}" ]; \
    [ "${DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST}" = "${expected_base}" ]; \
    python -m pip install --no-cache-dir --progress-bar off --index-url "${PIP_INDEX_URL}" --timeout "${PIP_DEFAULT_TIMEOUT}" \
      --require-hashes \
      --requirement /opt/dts-runtime/requirements.lock; \
    printf '%s\n' \
      "IMAGE_CERTIFICATION_STATUS=NOT_CERTIFIED" \
      "IMAGE_RUNTIME_PLATFORM=${DBT_RUNTIME_PLATFORM}" \
      "IMAGE_RUNTIME_ARCH=${TARGETARCH}" \
      "IMAGE_BASE_INDEX_DIGEST=sha256:db3ff2e1800a8581e2c48a27c3995339d47bdf046da21c7627accd3d51053a93" \
      "IMAGE_BASE_PLATFORM_MANIFEST_DIGEST=${DBT_RUNTIME_BASE_PLATFORM_MANIFEST_DIGEST}" \
      "IMAGE_REQUIREMENTS_LOCK_SHA256=${DBT_RUNTIME_LOCK_SHA256}" \
      "IMAGE_CANDIDATE_PROFILE_ID=${DBT_RUNTIME_CANDIDATE_PROFILE_ID}" \
      "IMAGE_DBT_CORE_VERSION=1.10.22" \
      "IMAGE_DBT_POSTGRES_VERSION=1.10.0" \
      > /opt/dts-runtime/runtime-metadata; \
    chmod 0444 /opt/dts-runtime/runtime-metadata /opt/dts-runtime/requirements.lock; \
    chmod 0555 /usr/local/bin/verify-dbt-runtime /usr/local/bin/dts-dbt-entrypoint; \
    /usr/local/bin/verify-dbt-runtime --verify-install

WORKDIR /workspace
ENTRYPOINT ["/usr/local/bin/dts-dbt-entrypoint"]

# S10DC-180: sites are offline. dbt must not try to send anonymous usage events.
# Declared last so the hash-locked dependency layers above stay cached.
ENV DBT_SEND_ANONYMOUS_USAGE_STATS=false \
    DO_NOT_TRACK=1
