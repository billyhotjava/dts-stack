#!/usr/bin/env bash
# Sourced by upgrade-all.sh. Inspect official Docker-save archives without loading their tags.
# No host Python/jq, containers, downloads or temporary image tags.
release_inventory() {
 local package=$1 images=$2 out=$3 key ref file manifest config json id arch os revision n
 [[ -f $package/extra/release-manifest.json && -f $package/extra/files-checksums.txt ]] || die 'package lacks formal release metadata'
 (cd "$package" && sha256sum --quiet -c extra/files-checksums.txt) || die 'deployment package fails its checksums'
 RELEASE_SHA=$(sed -nE 's/^[[:space:]]*"sourceCommit"[[:space:]]*:[[:space:]]*"([0-9a-f]{40})",?[[:space:]]*$/\1/p' "$package/extra/release-manifest.json")
 [[ $RELEASE_SHA =~ ^[0-9a-f]{40}$ ]] || die 'formal package has no unique sourceCommit'
 grep -Eq '"architecture"[[:space:]]*:[[:space:]]*"arm64"' "$package/extra/release-manifest.json" || die 'formal package is not arm64'
 [[ -f $images/SHA256SUMS ]] || die 'images/SHA256SUMS is required'
 (cd "$images" && sha256sum --quiet -c SHA256SUMS) || die 'image archives fail their checksums'
 install -d -m 700 "$out"
 : > "$out/expected.tsv"; : > "$out/archive-index.tsv"; : > "$out/catalog.tsv"
 while IFS= read -r key; do
  ref=$(awk -F= -v k="$key" '$1==k{v=substr($0,length(k)+2);n++}END{if(n!=1)exit 1;print v}' "$package/dts-stack/imgversion.conf") || die "missing or duplicate official image key $key"
  [[ $ref =~ ^[A-Za-z0-9][A-Za-z0-9._:/-]+$ && $ref == *:* ]] || die "invalid official image reference for $key"
  printf '%s\t%s\n' "$key" "$ref" >> "$out/expected.tsv"
 done < <({ grep -oE '\$\{IMAGE_[A-Z0-9_]+' "$package/dts-stack/docker-compose.legacy.yml" | cut -c3-; if grep -q '^IMAGE_ADDAX=' "$package/dts-stack/imgversion.conf"; then echo IMAGE_ADDAX; fi; } | sort -u)
 [[ -s $out/expected.tsv ]] || die 'package Compose has no image keys'
 while IFS= read -r file; do
  [[ $file =~ ^[A-Za-z0-9][A-Za-z0-9._-]*\.tar$ && -f $images/$file && ! -L $images/$file ]] || die "unsafe image archive name: $file"
  grep -Fqx -- "$file" <(awk '$2~/\.tar$/{sub(/^\*/,"",$2);sub(/^\.\//,"",$2);print $2}' "$images/SHA256SUMS") || die "archive is not covered by SHA256SUMS: $file"
  manifest=$(tar -xOf "$images/$file" manifest.json) || die "cannot read Docker manifest: $file"
  config=$(grep -oE '"Config"[[:space:]]*:[[:space:]]*"[^"]+"' <<< "$manifest" | cut -d'"' -f4) || die "missing Docker config: $file"
  [[ $config =~ ^[0-9a-f]{64}\.json$ ]] || die "use one formally exported image per tar: $file"
  ref=$(grep -oE '"RepoTags"[[:space:]]*:[[:space:]]*\[[^]]*\]' <<< "$manifest" | sed -E 's/^[^[]*\[//;s/\]$//' | tr -d '"[:space:]') || die "missing image tag: $file"
  [[ $ref =~ ^[A-Za-z0-9][A-Za-z0-9._:/-]+$ ]] || die "use one official tag per archive: $file"
  key=$(awk -F '\t' -v ref="$ref" '$2==ref{print $1}' "$out/expected.tsv")
  [[ -n $key && $key != *$'\n'* ]] || die "archive tag is not a unique selected image in imgversion.conf: $ref"
  ! grep -Fq $'\t'"$ref"$'\t' "$out/archive-index.tsv" || die "duplicate archive for $ref"
  tar -xOf "$images/$file" "$config" > "$out/image-config.json" || die "cannot read image config: $file"
  id=sha256:${config%.json}
  [[ sha256:$(sha256sum "$out/image-config.json" | cut -d' ' -f1) == "$id" ]] || die "image config digest differs: $file"
  json=$(cat "$out/image-config.json")
  arch=$(grep -oE '"architecture"[[:space:]]*:[[:space:]]*"[^"]+"' <<< "$json" | cut -d'"' -f4)
  os=$(grep -oE '"os"[[:space:]]*:[[:space:]]*"[^"]+"' <<< "$json" | cut -d'"' -f4)
  [[ $arch == arm64 && $os == linux ]] || die "image archive is not linux/arm64: $ref"
  revision=$(grep -oE '"org.opencontainers.image.revision"[[:space:]]*:[[:space:]]*"[0-9a-f]{40}"' <<< "$json" | cut -d'"' -f4 || true)
  case $key in IMAGE_DTS_*|IMAGE_DBT|IMAGE_AIRFLOW|IMAGE_ADDAX)
   [[ $revision == "$RELEASE_SHA" ]] || die "DTS archive source revision differs from package: $ref" ;;
  esac
  printf '%s\t%s\t%s\t%s\t%s\n' "$key" "$ref" "$id" "${revision:--}" "$file" >> "$out/archive-index.tsv"
 done < <(find "$images" -maxdepth 1 -type f -name '*.tar' -printf '%f\n' | sort)
 while IFS=$'\t' read -r key ref; do
  if grep -Fq $'\t'"$ref"$'\t' "$out/archive-index.tsv"; then
   awk -F '\t' -v ref="$ref" '$2==ref' "$out/archive-index.tsv" >> "$out/catalog.tsv"
  else
   id=$(docker image inspect "$ref" --format '{{.Id}}' 2>/dev/null) || die "missing offline image archive or preloaded image: $ref"
   [[ $(docker image inspect "$ref" --format '{{.Architecture}}') == arm64 && $(docker image inspect "$ref" --format '{{.Os}}') == linux ]] || die "preloaded image is not linux/arm64: $ref"
   revision=$(docker image inspect "$ref" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')
   case $key in IMAGE_DTS_*|IMAGE_DBT|IMAGE_AIRFLOW|IMAGE_ADDAX)
    [[ $revision == "$RELEASE_SHA" ]] || die "preloaded DTS image has a different source revision: $ref" ;;
   esac
   [[ $id =~ ^sha256:[0-9a-f]{64}$ ]] || die "invalid preloaded image ID: $ref"
   printf '%s\t%s\t%s\t%s\t-\n' "$key" "$ref" "$id" "${revision:--}" >> "$out/catalog.tsv"
  fi
 done < "$out/expected.tsv"
 rm -f "$out/image-config.json"
 printf '%s\n' "$RELEASE_SHA" > "$out/SOURCE_COMMIT"
}

release_verify_loaded() {
 local catalog=$1 key ref id revision archive actual
 while IFS=$'\t' read -r key ref id revision archive; do
  actual=$(docker image inspect "$ref" --format '{{.Id}}') || die "loaded image missing: $ref"
  [[ $actual == "$id" && $(docker image inspect "$ref" --format '{{.Architecture}}') == arm64 && $(docker image inspect "$ref" --format '{{.Os}}') == linux ]] || die "loaded image ID/architecture differs from verified archive: $ref"
  case $key in IMAGE_DTS_*|IMAGE_DBT|IMAGE_AIRFLOW|IMAGE_ADDAX)
   [[ $(docker image inspect "$ref" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}') == "$revision" ]] || die "loaded image revision differs: $ref" ;;
  esac
 done < "$catalog"
}
