#!/usr/bin/env bash
# Sourced by the official dts-build entry. Non-platform image inputs are unaffected.
prepare_model_checker_distribution() {
  local name="$1" dockerfile="$2"
  if [[ "$name" != "dts-platform" || "$(basename "$dockerfile")" == "Dockerfile" ]]; then
    return 0
  fi
  local checker_args=(--rm --network none -v "$REPO_ROOT:$REPO_ROOT" -w "$REPO_ROOT")
  if [[ "$RELEASE_ARCH" == "arm64" && -z "$DOCKER_PLATFORM_SUPPORTED" ]]; then
    checker_args+=(--security-opt seccomp=unconfined --ulimit nproc=65535)
  fi
  docker run "${checker_args[@]}" --entrypoint /bin/sh "$MAVEN_IMAGE" \
    builds/dts-platform/build-model-checker.sh \
    "$REPO_ROOT/builds/dts-platform/dts-platform.jar" "$REPO_ROOT/builds/dts-platform/dts-dbt-check.zip"
}

build_image() {
  local name="$1"
  local tag="$2"
  local dockerfile="$3"
  local output_dir="$4"
  shift 4
  local args=("$@")

  # The default flow already produced a verified JAR. Avoid sending the entire
  # repository (including mutable runtime mounts) to BuildKit just to assemble
  # the normal dts-platform runtime image.
  if [[
    "$name" == "dts-platform" &&
    "${PREBUILD_JARS}" == "1" &&
    "$dockerfile" == "${REPO_ROOT}/builds/dts-platform/Dockerfile"
  ]]; then
    dockerfile="${REPO_ROOT}/builds/dts-platform/Dockerfile.prebuilt"
  fi

  build_image_ctx "$name" "$tag" "$dockerfile" "$REPO_ROOT" "$output_dir" "${args[@]}"
}
