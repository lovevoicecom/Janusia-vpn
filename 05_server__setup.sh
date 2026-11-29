#!/usr/bin/env bash
# Janusia VPN - server setup. Ubuntu 22.04/24.04 or Debian 12. Run as root.
#
# Needs: DOMAIN, SUPABASE_URL, SUPABASE_ANON_KEY, ALLOWED_ORIGIN
# (as environment variables, or it will ask you).
# If api.js is not next to this script, set RAW_BASE to the raw GitHub folder
# (https://raw.githubusercontent.com/USER/REPO/main/server) and it is downloaded.
set -euo pipefail

if [[ $EUID -ne 0 ]]; then echo "Run as root: sudo bash setup.sh"; exit 1; fi

HERE=""
if [[ -n "${BASH_SOURCE[0]:-}" && -f "${BASH_SOURCE[0]}" ]]; then HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; fi

ask() { # ask VAR "prompt"
  local var="$1" prompt="$2"
  if [[ -z "${!var:-}" ]]; then
    read -r -p "$prompt: " "$var" </dev/tty
  fi
  [[ -n "${!var:-}" ]] || { echo "$var is required"; exit 1; }
}
ask DOMAIN "Domain name pointing to this server (e.g. janusia.duckdns.org)"
ask SUPABASE_URL "Supabase Project URL"
ask SUPABASE_ANON_KEY "Supabase anon (public) key"
ask ALLOWED_ORIGIN "Website origin (e.g. https://username.github.io)"

WG_PORT=51820
SUBNET_PREFIX="10.66.66"

echo "==> Installing packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y wireguard wireguard-tools iptables curl ca-certificates gnupg apt-transport-https debian-keyring debian-archive-keyring iptables-persistent

NODE_MAJOR=0
if command -v node >/dev/null 2>&1; then NODE_MAJOR="$(node -p 'process.versions.node.split(".")[0]')"; fi
if (( NODE_MAJOR < 18 )); then
  echo "==> Installing Node.js 20"
  curl -fsSL https://deb.nodesource.com/setup_20.x | bash -
  apt-get install -y nodejs
fi

if ! command -v caddy >/dev/null 2>&1; then
  echo "==> Installing Caddy (free automatic HTTPS)"
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
  curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | tee /etc/apt/sources.list.d/caddy-stable.list >/dev/null
  apt-get update -y
  apt-get install -y caddy
fi

echo "==> Enabling IP forwarding"
cat > /etc/sysctl.d/99-janusia.conf <<'SYSCTL'
net.ipv4.ip_forward=1
SYSCTL
sysctl --system >/dev/null

echo "==> Configuring WireGuard"
systemctl stop wg-quick@wg0 2>/dev/null || true
umask 077
mkdir -p /etc/wireguard
[[ -f /etc/wireguard/server_private.key ]] || wg genkey > /etc/wireguard/server_private.key
SERVER_PRIV="$(cat /etc/wireguard/server_private.key)"
WAN_IF="$(ip route get 1.1.1.1 | awk '{for(i=1;i<=NF;i++) if($i=="dev"){print $(i+1); exit}}')"
[[ -n "$WAN_IF" ]] || { echo "Could not detect network interface"; exit 1; }

# Open web + VPN ports BEFORE wg0 is up, then save (so wg rules are not saved twice).
for rule in "-p tcp --dport 80" "-p tcp --dport 443" "-p udp --dport ${WG_PORT}"; do
  iptables -C INPUT $rule -j ACCEPT 2>/dev/null || iptables -I INPUT 1 $rule -j ACCEPT
done
netfilter-persistent save >/dev/null

cat > /etc/wireguard/wg0.conf <<WGCONF
[Interface]
Address = ${SUBNET_PREFIX}.1/24
ListenPort = ${WG_PORT}
PrivateKey = ${SERVER_PRIV}
PostUp = iptables -I FORWARD 1 -i wg0 -j ACCEPT; iptables -I FORWARD 1 -o wg0 -j ACCEPT; iptables -t nat -A POSTROUTING -s ${SUBNET_PREFIX}.0/24 -o ${WAN_IF} -j MASQUERADE; iptables -t mangle -A FORWARD -p tcp -m tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu
PostDown = iptables -D FORWARD -i wg0 -j ACCEPT; iptables -D FORWARD -o wg0 -j ACCEPT; iptables -t nat -D POSTROUTING -s ${SUBNET_PREFIX}.0/24 -o ${WAN_IF} -j MASQUERADE; iptables -t mangle -D FORWARD -p tcp -m tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu
WGCONF
chmod 600 /etc/wireguard/wg0.conf

echo "==> Installing API"
install -d -m 755 /opt/janusia
if [[ -n "$HERE" && -f "$HERE/api.js" ]]; then
  cp "$HERE/api.js" /opt/janusia/api.js
elif [[ -n "${RAW_BASE:-}" ]]; then
  curl -fsSL "${RAW_BASE}/api.js" -o /opt/janusia/api.js
else
  echo "api.js not found. Put it next to setup.sh or set RAW_BASE."; exit 1
fi

install -d -m 700 /etc/janusia
cat > /etc/janusia/api.env <<APIENV
SUPABASE_URL=${SUPABASE_URL}
SUPABASE_ANON_KEY=${SUPABASE_ANON_KEY}
WG_ENDPOINT=${DOMAIN}:${WG_PORT}
WG_SUBNET_PREFIX=${SUBNET_PREFIX}
ALLOWED_ORIGINS=${ALLOWED_ORIGIN}
APIENV
chmod 600 /etc/janusia/api.env

NODE_BIN="$(command -v node)"
cat > /etc/systemd/system/janusia-api.service <<UNIT
[Unit]
Description=Janusia VPN API
After=network-online.target wg-quick@wg0.service
Wants=network-online.target
Requires=wg-quick@wg0.service

[Service]
EnvironmentFile=/etc/janusia/api.env
ExecStart=${NODE_BIN} /opt/janusia/api.js
Restart=always
RestartSec=3
StateDirectory=janusia
NoNewPrivileges=true
ProtectHome=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
UNIT

echo "==> Configuring Caddy"
cat > /etc/caddy/Caddyfile <<CADDY
${DOMAIN} {
	encode gzip
	reverse_proxy 127.0.0.1:8787
}
CADDY

echo "==> Starting services"
systemctl daemon-reload
systemctl enable --now wg-quick@wg0
systemctl enable janusia-api
systemctl restart janusia-api
systemctl enable caddy
systemctl restart caddy

sleep 3
echo
if curl -fsS http://127.0.0.1:8787/health; then echo; echo "Local API check: OK"; else echo "Local API check FAILED. Run: journalctl -u janusia-api -n 50"; fi
echo
echo "Done. Next:"
echo " 1) Make sure ${DOMAIN} points to this server's public IP."
echo " 2) Open in the cloud firewall: TCP 80, TCP 443, UDP ${WG_PORT} (Oracle: VCN Security List)."
echo " 3) Test in a browser: https://${DOMAIN}/health  ->  {\"ok\":true,\"wireguard\":true}"
