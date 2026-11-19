# Sourced by the offline-disc entry point.
disc_backup_images() {
  local dir="$BACKUP_DIR/rollback" pg mount version_file key value ids cid tag id service pgdata
  local -A declared=() saved=()
  mkdir -p "$dir"
  : > "$dir/containers.tsv"
  for version_file in "$TARGET_DIR/imgversion.conf" "$TARGET_DIR/.env"; do
    while IFS='=' read -r key value; do
      case "$key" in IMAGE_DTS_*|IMAGE_AIRFLOW|IMAGE_ADDAX|IMAGE_DBT) [[ -z "$value" ]] || declared["${value%$'\r'}"]=1 ;; esac
    done < "$version_file"
  done
  pg=$(run_compose "$TARGET_DIR" -f "$COMPOSE_FILE" ps -q dts-pg)
  [[ -n "$pg" ]] || die "Cannot identify site PostgreSQL container"
  mount=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Source}}{{end}}{{end}}' "$pg")
  [[ "$(readlink -f "$mount")" == "$(readlink -f "$TARGET_DIR/services/dts-pg/data")" ]] || die "Unexpected PG data mount: $mount"
  [[ -d "$mount/pgdata/pg_tblspc" ]] || die "Missing PostgreSQL data directory"
  pgdata="$mount/pgdata"
  [[ ! -L "$pgdata" && -f "$pgdata/PG_VERSION" && ! -L "$pgdata/pg_wal" && -z "$(find "$pgdata/pg_tblspc" -type l -print -quit)" ]] || die "PG layout requires a separate backup"
  ids=$(run_compose "$TARGET_DIR" -f "$COMPOSE_FILE" ps -q)
  for cid in $ids; do
    [[ "$(docker inspect -f '{{.State.Running}}' "$cid")" == true ]] || continue
    tag=$(docker inspect -f '{{.Config.Image}}' "$cid")
    [[ -n "${declared[$tag]+x}" ]] || continue
    id=$(docker inspect -f '{{.Image}}' "$cid")
    service=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}}' "$cid")
    [[ "$id" =~ ^sha256:[0-9a-f]{64}$ ]] || die "Unexpected image identity for $service"
    if [[ -n "${saved[$tag]+x}" && "${saved[$tag]}" != "$id" ]]; then die "Inconsistent running IDs for $tag"; fi
    saved["$tag"]="$id"
    printf '%s\t%s\t%s\t%s\n' "$service" "$cid" "$tag" "$id" >> "$dir/containers.tsv"
    [[ -f "$dir/${id#sha256:}.tar" ]] || docker save -o "$dir/${id#sha256:}.tar" "$id"
  done
  [[ -s "$dir/containers.tsv" ]] || die "No running DTS application images identified"
  (cd "$dir" && sha256sum -- containers.tsv *.tar > SHA256SUMS && sha256sum -c SHA256SUMS >/dev/null)
  backup_file "$TARGET_DIR/$COMPOSE_FILE"
  backup_file "$TARGET_DIR/.env"
  backup_file "$TARGET_DIR/imgversion.conf"
}

disc_restore_images() {
  local service cid tag id dir="$BACKUP_DIR/rollback"
  while IFS=$'\t' read -r service cid tag id; do
    docker load -i "$dir/${id#sha256:}.tar" >/dev/null
    docker tag "$id" "$tag"
    [[ "$(docker image inspect -f '{{.Id}}' "$tag")" == "$id" ]] || die "Image restore failed: $service"
  done < "$dir/containers.tsv"
}
