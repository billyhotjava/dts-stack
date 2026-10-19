#!/usr/bin/env bash
# Offline helper: Bash, Docker/Compose and GNU system commands only.
set -euo pipefail
umask 077
export LC_ALL=C
OPS_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
usage() {
cat <<'HELP'
DTS offline helper, shell-tsv-v1 (Bash 4.4+, GNU coreutils/findutils, Docker/Compose)
 inventory --target DIR (--anchor CONTAINER | --project NAME) --output NEW_DIR
           [--compose-file FILE ...] [--runtime-image REF ...]
 backup-images --snapshot DIR --yes
 verify-images --backup DIR/images
 restore-images --backup DIR/images --stopped-project NEW_PROJECT --yes [--allow-other-daemon]
 assert-stopped --snapshot DIR
 copy-pg --snapshot DIR --destination NEW_DIR --target-image REF --receipt NEW_FILE
         [--verify-sha256] --yes
 copy-volume --snapshot DIR --source-volume OLD --destination-volume NEW
             --new-project NAME --volume-key KEY --receipt NEW_FILE --yes
 verify-runtime --snapshot DIR [--target DIR] [--project NAME]
                [--previous OLD_DIR --pg-receipt FILE] [--one-shot SERVICE ...] --output NEW_FILE
 screens --container PG_CONTAINER [--database dts_analytics] --output NEW_FILE
 compare-screens --before FILE --after FILE --output NEW_FILE
Outputs must be new. No Python/jq, package installation, service startup or data deletion.
Historical Python JSON snapshots are NOT compatible. Never source/eval a snapshot.
HELP
}
[[ ${1:-} != --help && ${1:-} != -h && $# -gt 0 ]] || { usage; exit 0; }
ACTION="$1"; shift
for arg in "$@"; do [[ $arg != --help && $arg != -h ]] || { usage; exit 0; }; done
(( BASH_VERSINFO[0] > 4 || ( BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4 ) )) || die '需要 Bash 4.4+'
declare -A P=()
FILES=() IMAGES=() ONESHOTS=()
YES=0 OTHER=0
while (( $# )); do
 case "$1" in
  --yes) YES=1; shift;;
  --verify-sha256) shift;; # All copies always verify SHA256.
  --allow-other-daemon) OTHER=1; shift;;
  --compose-file|--runtime-image|--one-shot)
   (( $# >= 2 )) && [[ -n $2 && $2 != --* ]] || die "参数缺值: $1"
   case "$1" in --compose-file) FILES+=("$2");; --runtime-image) IMAGES+=("$2");; --one-shot) ONESHOTS+=("$2");; esac
   shift 2;;
  --target|--anchor|--project|--output|--snapshot|--backup|--destination|--target-image|--receipt|--previous|--pg-receipt|--before|--after|--container|--database|--source-volume|--destination-volume|--new-project|--volume-key|--stopped-project)
   (( $# >= 2 )) && [[ -n $2 && $2 != --* ]] || die "参数缺值: $1"
   P["${1#--}"]=$2; shift 2;;
  *) die "未知参数: $1";;
 esac
done
need() { command -v "$1" >/dev/null 2>&1 || die "缺少命令: $1"; }
for cmd in awk sort sha256sum diff find stat cp readlink mktemp tar cut install xargs; do need "$cmd"; done
TMP="$(mktemp -d)"; trap 'rm -rf -- "$TMP"' EXIT
get() { [[ -n ${P[$1]:-} ]] || die "缺少参数 --$1"; printf '%s\n' "${P[$1]}"; }
plain() { [[ -n $1 && $1 != *$'\t'* && $1 != *$'\n'* && $1 != *$'\r'* && $1 != '<no value>' ]] || die '字段为空或含非法字符'; }
abs() { plain "$1"; [[ $1 == /* && $1 != / ]] || die "需要非根绝对路径: $1"; }
fresh() { abs "$1"; [[ ! -e $1 && ! -L $1 ]] || die "输出已存在，保留并核对: $1"; }
under() { [[ $1 == "$2" || $1 == "$2/"* ]]; }
meta() {
 local v
 v="$(awk -F '\t' -v k="$2" '$1==k{v=$2;n++}END{if(n!=1)exit 1;print v}' "$1")" || die "元数据缺失/重复: $2"
 plain "$v"; printf '%s\n' "$v"
}
iid() { docker image inspect "$1" --format '{{.Id}}'; }
mounts() { docker inspect "$1" --format '{{range .Mounts}}{{printf "%s\t%s\t%s\t%t\t%s\n" .Type .Source .Destination .RW .Name}}{{end}}'; }
stopped() { plain "$1"; [[ -z $(docker ps -q --filter "label=com.docker.compose.project=$1") ]] || die "项目仍在运行: $1"; }
snapshot() {
 SNAP="$(get snapshot)"; abs "$SNAP"
 [[ -f $SNAP/COMPLETE && $(cat "$SNAP/COMPLETE") == shell-tsv-v1 ]] || die '不是完整 Shell TSV 快照'
 (cd "$SNAP"; sha256sum --status -c SHA256SUMS) || die '快照校验失败'
}
daemon() { [[ $(docker info --format '{{.ID}}') == "$(meta "$SNAP/meta.tsv" daemon)" ]] || die 'Docker daemon 不匹配'; }
rows() {
 local cid service work
 docker ps -aq --filter "label=com.docker.compose.project=$1" > "$TMP/ids"
 while IFS= read -r cid; do
  [[ -n $cid ]] || continue
  service="$(docker inspect "$cid" --format '{{ index .Config.Labels "com.docker.compose.service" }}')"
  work="$(docker inspect "$cid" --format '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}')"
  plain "$service"; plain "$work"
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$cid" "$service" \
   "$(docker inspect "$cid" --format '{{.Image}}')" "$(docker inspect "$cid" --format '{{.Config.Image}}')" \
   "$(docker inspect "$cid" --format '{{.State.Status}}')" \
   "$(docker inspect "$cid" --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}')" \
   "$(docker inspect "$cid" --format '{{.State.ExitCode}}')" "$work"
 done < "$TMP/ids"
}
pgmap() {
 local cid=$1 pg type src dst rw name chosen='' mount='' rel
 pg="$(docker inspect "$cid" --format '{{range .Config.Env}}{{println .}}{{end}}' | awk '/^PGDATA=/{sub(/^PGDATA=/,"");print}')"
 abs "$pg"; [[ $pg != */../* && $pg != */./* ]] || die '非规范 PGDATA'
 mounts "$cid" > "$TMP/pgmounts"
 while IFS=$'\t' read -r type src dst rw name; do
  [[ -n $type ]] || continue
  if under "$pg" "$dst"; then
   [[ -z $chosen && $type == bind && $rw == true ]] || die 'PGDATA 必须唯一位于可写 bind'
   chosen=$src; mount=$dst
  fi
 done < "$TMP/pgmounts"
 [[ -n $chosen ]] || die '没有 PGDATA bind'
 while IFS=$'\t' read -r type src dst rw name; do
  [[ -n $type ]] || continue
  if [[ $dst != "$mount" ]] && under "$dst" "$pg"; then die "PGDATA 存在子挂载: $dst"; fi
 done < "$TMP/pgmounts"
 abs "$chosen"; rel="${pg#"$mount"}"; rel="${rel#/}"; rel="${rel:-.}"
 [[ -f $chosen/$rel/PG_VERSION && -f $chosen/$rel/global/pg_control ]] || die 'PG 数据不完整'
 printf 'source\t%s\nrelative_pgdata\t%s\nimage_id\t%s\nimage_ref\t%s\n' "$chosen" "$rel" \
  "$(docker inspect "$cid" --format '{{.Image}}')" "$(docker inspect "$cid" --format '{{.Config.Image}}')"
}
inventory() {
 local target project output file cid svc id ref state health code work pgcid
 target="$(get target)"; abs "$target"; target="$(readlink -e -- "$target")"
 project="${P[project]:-}"
 if [[ -n ${P[anchor]:-} ]]; then project="$(docker inspect "${P[anchor]}" --format '{{ index .Config.Labels "com.docker.compose.project" }}')"; fi
 plain "$project"; output="$(get output)"; fresh "$output"
 [[ -f $target/.env ]] || die '.env 不存在'
 (( ${#FILES[@]} )) || FILES=(docker-compose.legacy.yml)
 local args=()
 for file in "${FILES[@]}"; do [[ $file != /* && $file != *..* && -f $target/$file ]] || die "Compose 无效: $file"; args+=(-f "$file"); done
 install -d -m 700 "$output" "$output/private-config"
 cp -a -- "$target/.env" "$output/private-config/"
 for file in "${FILES[@]}"; do cp --parents -a -- "$target/$file" "$output/private-config/"; done
 if command -v docker-compose >/dev/null 2>&1; then
  (cd "$target"; docker-compose -p "$project" "${args[@]}" config) > "$output/private-config/compose.yml" 2>"$output/private-config/compose.stderr"
 else
  (cd "$target"; docker compose -p "$project" "${args[@]}" config) > "$output/private-config/compose.yml" 2>"$output/private-config/compose.stderr"
 fi
 awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0}
  s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)}
  s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' \
  "$output/private-config/compose.yml" | sort -u > "$output/services.tsv"
 [[ -s $output/services.tsv ]] || die '未解析到 Compose 镜像'
 rows "$project" > "$output/containers.tsv"; [[ -s $output/containers.tsv ]] || die '没有现有容器，不能推导正式版本清单'
 : > "$output/mounts.tsv"; : > "$TMP/pairs"
 while IFS=$'\t' read -r cid svc id ref state health code work; do
  [[ $(readlink -m -- "$work") == "$target" ]] || die "容器工作目录不匹配: $cid"
  plain "$id"; plain "$ref"; printf '%s\t%s\n' "$ref" "$id" >> "$TMP/pairs"
  mounts "$cid" | awk -v c="$cid" -v s="$svc" 'NF{print c "\t" s "\t" $0}' >> "$output/mounts.tsv"
 done < "$output/containers.tsv"
 while IFS=$'\t' read -r svc ref; do
  plain "$ref"
  if ! awk -F '\t' -v r="$ref" '$1==r{f=1}END{exit !f}' "$TMP/pairs"; then printf '%s\t%s\n' "$ref" "$(iid "$ref")" >> "$TMP/pairs"; fi
 done < "$output/services.tsv"
 for ref in "${IMAGES[@]}"; do plain "$ref"; printf '%s\t%s\n' "$ref" "$(iid "$ref")" >> "$TMP/pairs"; done
 sort -u "$TMP/pairs" > "$output/images.tsv"
 awk -F '\t' 'NF!=2||$2!~/^sha256:[a-f0-9]+$/{exit 1}seen[$1]++{exit 1}' "$output/images.tsv" || die '同一引用存在多个实际 ID/格式错误'
 while IFS=$'\t' read -r ref id; do [[ $(iid "$id") == "$id" ]] || die "镜像不存在: $id"; done < "$output/images.tsv"
 pgcid="$(awk -F '\t' '$2=="dts-pg"{print $1}' "$output/containers.tsv")"; plain "$pgcid"
 pgmap "$pgcid" > "$output/pg.tsv"
 printf 'daemon\t%s\nproject\t%s\nroot\t%s\n' "$(docker info --format '{{.ID}}')" "$project" "$target" > "$output/meta.tsv"
 (cd "$output"; sha256sum meta.tsv services.tsv containers.tsv mounts.tsv images.tsv pg.tsv > SHA256SUMS)
 printf 'shell-tsv-v1\n' > "$output/COMPLETE"
 printf 'PASS inventory: %s；仍须补查工作镜像/匿名卷；private-config 含密钥。\n' "$output"
}
assert_stopped() {
 snapshot; daemon; stopped "$(meta "$SNAP/meta.tsv" project)"
 local cid id ref type src dst rw name oldsrc
 docker ps -q > "$TMP/running"
 while IFS= read -r cid; do
  [[ -n $cid ]] || continue
  id="$(docker inspect "$cid" --format '{{.Image}}')"; ref="$(docker inspect "$cid" --format '{{.Config.Image}}')"
  if awk -F '\t' -v i="$id" -v r="$ref" '$1==r||$2==i{f=1}END{exit !f}' "$SNAP/images.tsv"; then die "旧镜像还有运行容器，核对工作任务: $cid"; fi
  mounts "$cid" > "$TMP/m"
  while IFS=$'\t' read -r type src dst rw name; do
   [[ -n $type ]] || continue
   while IFS= read -r oldsrc; do
    if under "$src" "$oldsrc" || under "$oldsrc" "$src"; then die "旧状态仍被运行容器挂载: $cid"; fi
   done < <(awk -F '\t' '$6=="true" && $4!="/var/run/docker.sock" && $4!="/run/docker.sock"{print $4}' "$SNAP/mounts.tsv")
  done < "$TMP/m"
 done < "$TMP/running"
}
backup_images() {
 snapshot; daemon; (( YES )) || die '需要 --yes'
 fresh "$SNAP/images"; install -d -m 700 "$SNAP/images"
 local ids=() id
 while IFS= read -r id; do [[ $(iid "$id") == "$id" ]] || die "镜像丢失: $id"; ids+=("$id"); done < <(cut -f2 "$SNAP/images.tsv" | sort -u)
 docker save -o "$SNAP/images/images.tar.partial" "${ids[@]}"
 mv -- "$SNAP/images/images.tar.partial" "$SNAP/images/images.tar"
 (cd "$SNAP/images"; sha256sum images.tar > SHA256SUMS)
 printf 'PASS 按实际 ID 归档；未生成额外标签，未修改正式标签。\n'
}
verify_images() {
 local backup
 backup="$(get backup)"; abs "$backup"; P[snapshot]="$(dirname -- "$backup")"; snapshot
 [[ $backup == "$SNAP/images" ]] || die '需要快照下的 images 目录'
 (cd "$backup"; sha256sum --status -c SHA256SUMS; tar -tf images.tar > "$TMP/tar-list")
 [[ -s $TMP/tar-list ]] || die '归档为空'
 printf 'PASS SHA256/tar；尚需在授权隔离节点真实 load 验证。\n'
}
restore_images() {
 (( YES )) || die '需要 --yes'; local project ref id
 project="$(get stopped-project)"; verify_images
 if (( OTHER )); then
  [[ -z $(docker ps -q) ]] || die '隔离恢复节点必须没有运行容器'
 else assert_stopped; fi
 stopped "$project"; stopped "$(meta "$SNAP/meta.tsv" project)"
 docker load -i "${P[backup]}/images.tar" > "$TMP/load.log"
 while IFS=$'\t' read -r ref id; do
  [[ $(iid "$id") == "$id" ]] || die "加载后 ID 不符: $id"
  [[ $ref != *@* && $ref != sha256:* && $ref == *:* ]] || die "此引用需人工恢复方案: $ref"
 done < "$SNAP/images.tsv"
 while IFS=$'\t' read -r ref id; do docker tag "$id" "$ref"; done < "$SNAP/images.tsv"
 while IFS=$'\t' read -r ref id; do [[ $(iid "$ref") == "$id" ]] || die "恢复后引用不符: $ref"; done < "$SNAP/images.tsv"
 printf 'PASS 已恢复原引用；尚未启动服务。\n'
}
idle_path() {
 local path=$1 cid type src dst rw name
 docker ps -q > "$TMP/pathids"
 while IFS= read -r cid; do
  [[ -n $cid ]] || continue
  mounts "$cid" > "$TMP/pathmounts"
  while IFS=$'\t' read -r type src dst rw name; do
   [[ -n $type ]] || continue
   src="$(readlink -m -- "$src")"
   if under "$path" "$src" || under "$src" "$path"; then die "运行容器占用数据路径: $cid $path"; fi
  done < "$TMP/pathmounts"
 done < "$TMP/pathids"
}
manifest() {
 local root=$1 dest=$2
 [[ -z $(find "$root" -type l -print -quit) ]] || die "符号链接/外置 WAL/表空间需单独方案: $root"
 [[ -z $(find "$root" ! -type d ! -type f -print -quit) ]] || die "存在特殊文件: $root"
 (cd "$root"; find . -type f -print0 | sort -z | xargs -0 -r sha256sum) > "$dest.sha"
 (cd "$root"; find . -printf '%y\t%P\t%m\t%U\t%G\n' | sort) > "$dest.meta"
}
copy_tree() {
 local src=$1 dst=$2 f
 idle_path "$src"; idle_path "$dst"; manifest "$src" "$TMP/before"
 cp -a -- "$src/." "$dst/"
 idle_path "$src"; idle_path "$dst"; manifest "$src" "$TMP/after"; manifest "$dst" "$TMP/copied"
 diff -q "$TMP/before.sha" "$TMP/after.sha"; diff -q "$TMP/before.meta" "$TMP/after.meta"
 diff -q "$TMP/before.sha" "$TMP/copied.sha"; diff -q "$TMP/before.meta" "$TMP/copied.meta"
 while IFS= read -r -d '' f; do [[ $(stat -c '%d:%i' -- "$src/$f") != "$(stat -c '%d:%i' -- "$dst/$f")" ]] || die "共享 inode: $f"; done < <(cd "$src"; find . -type f -print0)
}
copy_pg() {
 (( YES )) || die '需要 --yes'; assert_stopped
 local dst receipt src rel expected parent stage
 dst="$(get destination)"; receipt="$(get receipt)"; fresh "$dst"; fresh "$receipt"
 src="$(meta "$SNAP/pg.tsv" source)"; rel="$(meta "$SNAP/pg.tsv" relative_pgdata)"; expected="$(meta "$SNAP/pg.tsv" image_id)"
 [[ $(iid "$(get target-image)") == "$expected" ]] || die 'PG 镜像 ID 不一致'
 [[ -f $src/$rel/PG_VERSION && -f $src/$rel/global/pg_control && ! -e $src/$rel/postmaster.pid ]] || die 'PG 不完整或有 postmaster.pid；不能删除 pid 绕过'
 src="$(readlink -e -- "$src")"; dst="$(readlink -m -- "$dst")"
 if under "$dst" "$src" || under "$src" "$dst"; then die '源/目标路径重叠'; fi
 parent="$(dirname -- "$dst")"; [[ -d $parent ]] || die '目标父目录须由正式交付准备好'
 stage="$(mktemp -d "$parent/.dts-pg-copy.XXXXXX")"; printf '复制失败时保留临时副本: %s\n' "$stage"
 copy_tree "$src" "$stage"; assert_stopped
 [[ ! -e $src/$rel/postmaster.pid && ! -e $dst && ! -L $dst ]] || die '源/目标在复制期间变化'
 mv -T -- "$stage" "$dst"
 (set -o noclobber; printf 'source\t%s\ndestination\t%s\nrelative_pgdata\t%s\nimage_id\t%s\nverification\tsha256+metadata+independent-inodes\n' "$src" "$dst" "$rel" "$expected" > "$receipt")
 printf 'PASS PG 独立副本: %s；未启动数据库。\n' "$dst"
}
copy_volume() {
 (( YES )) || die '需要 --yes'; assert_stopped
 local old new project key receipt src dst
 old="$(get source-volume)"; new="$(get destination-volume)"; project="$(get new-project)"; key="$(get volume-key)"
 receipt="$(get receipt)"; fresh "$receipt"
 [[ $project != "$(meta "$SNAP/meta.tsv" project)" && $new == "${project}_${key}" ]] || die '新卷/项目名不符合独立副本规则'
 awk -F '\t' -v v="$old" '$3=="volume"&&$7==v{f=1}END{exit !f}' "$SNAP/mounts.tsv" || die '源卷不在快照中'
 [[ $(docker volume inspect "$old" --format '{{.Driver}}') == local &&
    $(docker volume inspect "$old" --format '{{json .Options}}') == null ]] || die '仅支持 local 且 Options=null 的默认卷'
 if docker volume inspect "$new" >/dev/null 2>&1; then die '目标卷已存在；不覆盖、不删除'; fi
 src="$(docker volume inspect "$old" --format '{{.Mountpoint}}')"; abs "$src"; [[ -d $src ]] || die '源卷目录不存在'
 idle_path "$src"
 docker volume create --driver local --label "com.docker.compose.project=$project" --label "com.docker.compose.volume=$key" "$new" >/dev/null
 dst="$(docker volume inspect "$new" --format '{{.Mountpoint}}')"; abs "$dst"
 [[ -d $dst && -z $(find "$dst" -mindepth 1 -print -quit) ]] || die '目标卷非空'
 copy_tree "$src" "$dst"; assert_stopped
 (set -o noclobber; printf 'source_volume\t%s\ndestination_volume\t%s\nsource\t%s\ndestination\t%s\nverification\tsha256+metadata+independent-inodes\n' "$old" "$new" "$src" "$dst" > "$receipt")
 printf 'PASS 卷副本: %s；原卷保留。\n' "$new"
}
verify_runtime() {
 snapshot; daemon
 local output target project cid svc id ref state health code work wanted one value type src dst rw name oldroot oldsrc previous saved
 output="$(get output)"; fresh "$output"
 target="${P[target]:-$(meta "$SNAP/meta.tsv" root)}"; project="${P[project]:-$(meta "$SNAP/meta.tsv" project)}"
 [[ $target == "$(meta "$SNAP/meta.tsv" root)" && $project == "$(meta "$SNAP/meta.tsv" project)" ]] || die '项目/目录与快照不符'
 rows "$project" > "$TMP/current"; [[ -s $TMP/current ]] || die '无容器'
 while IFS=$'\t' read -r svc ref; do awk -F '\t' -v s="$svc" '$2==s{n++}END{exit n!=1}' "$TMP/current" || die "服务缺失/重复: $svc"; done < "$SNAP/services.tsv"
 previous="${P[previous]:-}"
 if [[ -n $previous ]]; then
  [[ -n ${P[pg-receipt]:-} ]] || die '必须提供 PG 副本回执'
  saved=$SNAP; P[snapshot]=$previous; snapshot; P[snapshot]=$saved; SNAP=$saved
  oldroot="$(meta "$previous/meta.tsv" root)"
 fi
 while IFS=$'\t' read -r cid svc id ref state health code work; do
  [[ $(readlink -m -- "$work") == "$target" ]] || die "工作目录错误: $svc"
  wanted="$(awk -F '\t' -v r="$ref" '$1==r{print $2}' "$SNAP/images.tsv")"
  [[ -n $wanted && $id == "$wanted" ]] || die "实际镜像 ID 不符: $svc"
  one=0; for value in "${ONESHOTS[@]}"; do [[ $value != "$svc" ]] || one=1; done
  if (( one )); then [[ $state == exited && $code == 0 ]] || die "一次性服务未成功结束: $svc $state exit=$code";
  else [[ $state == running && ( $health == none || $health == healthy ) ]] || die "状态失败: $svc $state $health exit=$code"; fi
  if [[ -n $previous ]]; then
   mounts "$cid" > "$TMP/checkmounts"
   while IFS=$'\t' read -r type src dst rw name; do
    [[ -n $type ]] || continue
    if under "$src" "$oldroot"; then die "新版挂载旧目录: $svc $src"; fi
    while IFS= read -r oldsrc; do
     if under "$src" "$oldsrc" || under "$oldsrc" "$src"; then die "共享旧可写状态: $svc $src"; fi
    done < <(awk -F '\t' '$6=="true" && $4!="/var/run/docker.sock" && $4!="/run/docker.sock"{print $4}' "$previous/mounts.tsv" | sort -u)
   done < "$TMP/checkmounts"
  fi
 done < "$TMP/current"
 cid="$(awk -F '\t' '$2=="dts-pg"{print $1}' "$TMP/current")"; pgmap "$cid" > "$TMP/currentpg"; diff -q "$SNAP/pg.tsv" "$TMP/currentpg"
 if [[ -n ${P[pg-receipt]:-} ]]; then
  for value in relative_pgdata image_id; do [[ $(meta "${P[pg-receipt]}" "$value") == "$(meta "$TMP/currentpg" "$value")" ]] || die 'PG 回执与实际不符'; done
  [[ $(meta "${P[pg-receipt]}" destination) == "$(meta "$TMP/currentpg" source)" ]] || die 'PG 目标挂载错误'
 fi
 (set -o noclobber; printf 'CONTAINERS\tPASS\nAPI\tNOT_RUN\nBROWSER\tNOT_RUN\n' > "$output")
 printf 'PASS 容器；正式包一致性、真实接口、页面仍须单独验收。\n'
}
validate_screens() {
 awk -F '\t' '
  $0=="DTS_SCREEN_TSV_V1"{header++;next}
  $1=="COUNT"&&$2~/^(SCREEN|VERSION|ACCESS)$/&&$3~/^[0-9]+$/&&NF==3{if(countSeen[$2]++)bad=1;expected[$2]=$3;counts++;next}
  $1~/^(SCREEN|VERSION|ACCESS)$/&&$2!=""&&$3~/^[a-f0-9]+$/&&length($3)==32&&NF==3{if(seen[$1 SUBSEP $2]++)bad=1;actual[$1]++;next}
  {bad=1}
  END{if(header!=1||counts!=3)bad=1;for(k in expected)if(expected[k]!=(actual[k]+0))bad=1;exit bad}
 ' "$1" || die "大屏清单不完整/格式错误: $1"
}
screens() {
 local output
 output="$(get output)"; fresh "$output"
 docker exec -i "$(get container)" sh -c 'exec psql -X -q -A -t -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' readonly "${P[database]:-dts_analytics}" < "$OPS_DIR/screen-inventory-tsv.sql" > "$TMP/screens"
 validate_screens "$TMP/screens"
 (set -o noclobber; sort "$TMP/screens" > "$output")
 printf 'PASS 只读大屏清单: %s\n' "$output"
}
compare_screens() {
 local before after output
 before="$(get before)"; after="$(get after)"; output="$(get output)"; fresh "$output"
 validate_screens "$before"; validate_screens "$after"
 sort "$before" > "$TMP/before"; sort "$after" > "$TMP/after"
 if diff -u "$TMP/before" "$TMP/after" > "$output"; then
  printf 'SCREENS\tPASS\nAPI\tNOT_RUN\nBROWSER\tNOT_RUN\n' >> "$output"
  printf 'PASS 定义/发布版本/授权一致；数据查询和页面仍需验收。\n'
 else printf '大屏新增/缺失/变更，须复核: %s\n' "$output" >&2; exit 3; fi
}
if [[ $ACTION != compare-screens ]]; then need docker; fi
case "$ACTION" in
 inventory) inventory;; backup-images) backup_images;; verify-images) verify_images;;
 restore-images) restore_images;; assert-stopped) assert_stopped;; copy-pg) copy_pg;;
 copy-volume) copy_volume;; verify-runtime) verify_runtime;; screens) screens;;
 compare-screens) compare_screens;; *) die "未知命令: $ACTION";;
esac
