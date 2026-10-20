#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load
[[ $# == 1 && $1 =~ ^[a-zA-Z0-9][a-zA-Z0-9_-]*$ ]] || v2_die '用法：90-diagnose-service.sh dts-pg（或 dts-admin/dts-platform 等实际 service）'
V2_SERVICE=$1
V2_OUT="$(mktemp -d "$DTS_WORK_ROOT/private/diagnose-$V2_SERVICE.XXXXXX")"
docker ps -aq --filter "label=com.docker.compose.project=$DTS_PROJECT" --filter "label=com.docker.compose.service=$V2_SERVICE" > "$V2_OUT/ids"
[[ -s $V2_OUT/ids ]] || v2_die '服务没有容器，检查正式 Compose create 和镜像是否存在；不要重新 init'
while read -r V2_CID; do
 docker inspect "$V2_CID" > "$V2_OUT/$V2_CID.inspect.json"
 docker logs --timestamps --tail 250 "$V2_CID" > "$V2_OUT/$V2_CID.log" 2>&1 || true
 docker inspect "$V2_CID" --format '{{.Name}} state={{.State.Status}} exit={{.State.ExitCode}} container_config_user={{.Config.User}} image={{.Image}} configured={{.Config.Image}}' >> "$V2_OUT/summary.txt"
 V2_ID="$(docker inspect "$V2_CID" --format '{{.Image}}')"
 docker image inspect "$V2_ID" --format 'architecture={{.Architecture}} os={{.Os}} image_default_user={{.Config.User}}' >> "$V2_OUT/summary.txt"
 docker inspect "$V2_CID" --format '{{range .Mounts}}{{printf "%s\t%s\t%s\t%t\n" .Type .Source .Destination .RW}}{{end}}' > "$V2_OUT/$V2_CID.mounts.tsv"
 while IFS=$'\t' read -r V2_TYPE V2_SOURCE V2_DEST V2_RW; do
  [[ $V2_TYPE != bind || ! -e $V2_SOURCE ]] || stat -c '%n %u:%g %a' "$V2_SOURCE" >> "$V2_OUT/summary.txt"
 done < "$V2_OUT/$V2_CID.mounts.tsv"
done < "$V2_OUT/ids"
cat "$V2_OUT/summary.txt"
printf '完整 inspect/日志含凭据，受限保存：%s；不要贴入 Git。参照 README 故障表处理。\n' "$V2_OUT"
