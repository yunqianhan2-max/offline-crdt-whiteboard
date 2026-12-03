#!/usr/bin/env bash
# Run the packaged script on the existing Compose deployment.
set -Eeuo pipefail
umask 077
bundle=$(cd "$(dirname "$0")" && pwd)
cd "$bundle"
sha256sum -c SHA256SUMS
cd /opt/whiteboard
exec 9>/run/whiteboard-install.lock
flock -n 9 || { echo "另一个更新正在进行"; exit 1; }
compose=(docker compose --profile https)
container=$("${compose[@]}" ps -q sync-server)
test -n "$container"
image=$(docker inspect -f '{{.Config.Image}}' "$container")
old=$(docker inspect -f '{{.Image}}' "$container")
backup=$(mktemp -d /opt/whiteboard/backup-collab-XXXXXXXX)
tag="whiteboard-backup:$(basename "$backup" | tr '[:upper:]' '[:lower:]')"
docker tag "$old" "$tag"
cp deploy/nginx.conf "$backup/nginx.conf"
"${compose[@]}" exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump --single-transaction --quick --no-tablespaces -uroot "$MYSQL_DATABASE"' | gzip > "$backup/database.sql.gz"
gzip -t "$backup/database.sql.gz"
echo "数据库备份与原配置已保存到 $backup"
new="whiteboard-update:$(date +%s)"
docker build --network=none --build-arg "BASE=$tag" -t "$new" -f "$bundle/Dockerfile.runtime" "$bundle"
rollback() {
    trap - ERR
    echo "新版未通过检查，正在恢复原服务镜像和代理配置" >&2
    docker tag "$old" "$image"
    cat "$backup/nginx.conf" > deploy/nginx.conf
    "${compose[@]}" up -d --no-deps --no-build --force-recreate sync-server
    "${compose[@]}" exec -T proxy nginx -s reload
    exit 1
}
trap rollback ERR
docker tag "$new" "$image"
cat "$bundle/nginx.conf" > deploy/nginx.conf
"${compose[@]}" exec -T proxy nginx -t
"${compose[@]}" up -d --no-deps --no-build --force-recreate --wait --wait-timeout 180 sync-server
"${compose[@]}" exec -T proxy nginx -s reload
curl -fsS http://127.0.0.1:8080/healthz
curl -fsS http://127.0.0.1:8080/api/rooms/0/visits?after=0
trap - ERR
echo "升级完成。原镜像 $tag；备份 $backup"
