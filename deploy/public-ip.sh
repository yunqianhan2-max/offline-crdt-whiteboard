#!/usr/bin/env bash
# Set up the project in /opt/whiteboard on its dedicated Ubuntu 24.04 server.
set -Eeuo pipefail
umask 077
cd /opt/whiteboard
public_ip="${1:?Pass the public IPv4 address assigned to this machine}"
python3 -c 'from ipaddress import IPv4Address; import sys; assert IPv4Address(sys.argv[1]).is_global' "$public_ip"
exec 9>/run/whiteboard-install.lock
flock -n 9 || { echo 'A whiteboard installation is already running.'; exit 1; }
export DEBIAN_FRONTEND=noninteractive
stage() { printf '\n[%s] %s\n' "$(date -Is)" "$*"; }
trap 'printf "Installation failed at line %s; see the deployment log.\n" "$LINENO" >&2' ERR

stage "Install Ubuntu runtime packages"
apt-get -o DPkg::Lock::Timeout=240 -o Acquire::Retries=2 update -qq
apt-get -o DPkg::Lock::Timeout=240 -o Acquire::Retries=2 install -y -qq ca-certificates curl openssl python3-venv docker.io docker-compose-v2
systemctl enable --now docker
docker compose version

stage "Configure this project's private database"
if [ ! -f .env ]; then
    env_tmp=$(mktemp .env.XXXXXX)
    {
        printf 'WHITEBOARD_DB_PASSWORD=%s\n' "$(openssl rand -hex 24)"
        printf 'WHITEBOARD_MYSQL_ROOT_PASSWORD=%s\n' "$(openssl rand -hex 32)"
        printf '%s\n' 'WHITEBOARD_TLS_PUBLISH_ADDRESS=0.0.0.0' 'WHITEBOARD_HTTPS_PORT=443' 'WHITEBOARD_IMAGE_TAG=public-20261130'
    } > "$env_tmp"
    mv "$env_tmp" .env
fi
cat > compose.override.yaml <<'YAML'
services:
  mysql:
    restart: unless-stopped
  sync-server:
    restart: unless-stopped
  proxy:
    restart: unless-stopped
YAML
docker compose --profile https config --quiet
install -d -m 700 deploy/tls
stage "Install the project certificate client"
if [ ! -x /opt/whiteboard-certbot/bin/certbot ]; then
    python3 -m venv /opt/whiteboard-certbot
fi
/opt/whiteboard-certbot/bin/pip install --disable-pip-version-check 'certbot>=5.4,<7'
certbot=/opt/whiteboard-certbot/bin/certbot
"$certbot" --version
cat > deploy/update-public-tls <<'HOOK'
#!/bin/sh
set -eu
[ "${RENEWED_LINEAGE:-}" = /etc/letsencrypt/live/whiteboard-public ] || exit 0
cd /opt/whiteboard
install -m 600 "$RENEWED_LINEAGE/fullchain.pem" deploy/tls/.server.crt.next
install -m 600 "$RENEWED_LINEAGE/privkey.pem" deploy/tls/.server.key.next
mv -f deploy/tls/.server.crt.next deploy/tls/server.crt
mv -f deploy/tls/.server.key.next deploy/tls/server.key
if [ -n "$(docker compose --profile https ps --status running -q proxy)" ]; then
    docker compose --profile https exec -T proxy nginx -t
    docker compose --profile https exec -T proxy nginx -s reload
fi
HOOK
chmod 700 deploy/update-public-tls
stage "Validate IP ownership and request the short-lived certificate"
cert_args=(certonly --standalone --preferred-challenges http --preferred-profile shortlived --ip-address "$public_ip" --cert-name whiteboard-public --non-interactive --agree-tos --register-unsafely-without-email)
if [ ! -s /etc/letsencrypt/live/whiteboard-public/fullchain.pem ]; then
    "$certbot" "${cert_args[@]}" --dry-run
fi
"$certbot" "${cert_args[@]}" --keep-until-expiring
RENEWED_LINEAGE=/etc/letsencrypt/live/whiteboard-public /opt/whiteboard/deploy/update-public-tls
openssl x509 -in deploy/tls/server.crt -noout -dates -ext subjectAltName

stage "Enable automatic certificate renewal"
cat > /etc/systemd/system/whiteboard-cert-renew.service <<'UNIT'
[Unit]
Description=Renew the public whiteboard IP certificate
Wants=network-online.target
After=network-online.target docker.service
[Service]
Type=oneshot
ExecStart=/opt/whiteboard-certbot/bin/certbot renew --cert-name whiteboard-public --quiet --deploy-hook /opt/whiteboard/deploy/update-public-tls
UNIT
cat > /etc/systemd/system/whiteboard-cert-renew.timer <<'UNIT'
[Unit]
Description=Check the whiteboard certificate twice daily
[Timer]
OnCalendar=*-*-* 03,15:00:00
RandomizedDelaySec=30m
Persistent=true
[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now whiteboard-cert-renew.timer

stage "Build and start the whiteboard and database"
docker compose --profile https up -d --build --wait --wait-timeout 300
docker compose --profile https exec -T proxy nginx -t
curl --fail --silent --show-error "http://127.0.0.1:8080/healthz"
printf '\n'
curl --fail --silent --show-error --connect-to "$public_ip:443:127.0.0.1:443" "https://$public_ip/healthz"
printf '\n'
docker compose --profile https ps
systemctl list-timers --all whiteboard-cert-renew.timer --no-pager
stage "Local and trusted TLS health checks passed"
