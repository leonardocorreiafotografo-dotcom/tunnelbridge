#!/usr/bin/env bash
# TunnelBridge — monta um servidor WireGuard (código aberto) num VPS Ubuntu/Debian, sozinho.
# Uso (como root):  bash setup-wireguard.sh [porta-UDP] [nome-do-cliente]
#   porta padrão: 51820 · nome padrão: base
# Na primeira vez instala e configura tudo. Nas seguintes só adiciona outro cliente.
# No fim mostra o QR da configuração: no app, Base > VPN da Base > "Ler QR da configuração".
set -euo pipefail

PORT="${1:-51820}"
NAME="${2:-base}"
WG_IF="wg0"
WG_DIR="/etc/wireguard"
SUBNET="10.66.66"
OUT_DIR="/root/tunnelbridge-vpn"

[ "$(id -u)" -eq 0 ] || { echo "Rode como root (sudo bash $0)"; exit 1; }
[[ "$NAME" =~ ^[A-Za-z0-9_-]{1,20}$ ]] || { echo "Nome inválido: use só letras, números, - e _ (até 20)."; exit 1; }
[[ "$PORT" =~ ^[0-9]{2,5}$ ]] && [ "$PORT" -le 65535 ] || { echo "Porta inválida."; exit 1; }

export DEBIAN_FRONTEND=noninteractive
if ! command -v wg >/dev/null || ! command -v qrencode >/dev/null; then
  echo ">> Instalando WireGuard e qrencode…"
  apt-get update -qq
  apt-get install -y -qq wireguard qrencode iptables curl >/dev/null
fi

umask 077
mkdir -p "$WG_DIR" "$OUT_DIR"

# Interface de saída e IP público
EXT_IF="$(ip -4 route get 1.1.1.1 | awk '{for(i=1;i<=NF;i++) if($i=="dev"){print $(i+1); exit}}')"
PUB_IP="${PUB_IP_OVERRIDE:-$(curl -4 -fsS --max-time 8 https://ifconfig.me || curl -4 -fsS --max-time 8 https://api.ipify.org || true)}"
[ -n "$PUB_IP" ] || { echo "Não consegui descobrir o IP público; rode: PUB_IP_OVERRIDE=1.2.3.4 bash $0"; exit 1; }

if [ ! -f "$WG_DIR/$WG_IF.conf" ]; then
  echo ">> Criando o servidor ($EXT_IF, porta $PORT/udp)…"
  wg genkey | tee "$WG_DIR/server.key" | wg pubkey > "$WG_DIR/server.pub"
  cat > "$WG_DIR/$WG_IF.conf" <<CONF
[Interface]
Address = $SUBNET.1/24
ListenPort = $PORT
PrivateKey = $(cat "$WG_DIR/server.key")
PostUp = iptables -A FORWARD -i %i -j ACCEPT; iptables -A FORWARD -o %i -j ACCEPT; iptables -t nat -A POSTROUTING -s $SUBNET.0/24 -o $EXT_IF -j MASQUERADE
PostDown = iptables -D FORWARD -i %i -j ACCEPT; iptables -D FORWARD -o %i -j ACCEPT; iptables -t nat -D POSTROUTING -s $SUBNET.0/24 -o $EXT_IF -j MASQUERADE
CONF
  echo 'net.ipv4.ip_forward=1' > /etc/sysctl.d/99-tunnelbridge.conf
  sysctl -q -p /etc/sysctl.d/99-tunnelbridge.conf
  if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
    ufw allow "$PORT/udp" >/dev/null
    ufw route allow in on "$WG_IF" out on "$EXT_IF" >/dev/null || true
  fi
  systemctl enable --now "wg-quick@$WG_IF" >/dev/null
else
  PORT="$(awk -F' *= *' '/^ListenPort/{print $2}' "$WG_DIR/$WG_IF.conf")"
  echo ">> Servidor já existe (porta $PORT/udp); adicionando cliente \"$NAME\"."
fi

[ ! -f "$OUT_DIR/$NAME.conf" ] || { echo "Já existe um cliente chamado $NAME ($OUT_DIR/$NAME.conf). Escolha outro nome."; exit 1; }

# Próximo IP livre
N=2
while grep -q "$SUBNET.$N/32" "$WG_DIR/$WG_IF.conf"; do N=$((N+1)); done
[ "$N" -le 250 ] || { echo "Limite de clientes atingido."; exit 1; }

CPRIV="$(wg genkey)"
CPUB="$(printf '%s' "$CPRIV" | wg pubkey)"
PSK="$(wg genpsk)"

cat >> "$WG_DIR/$WG_IF.conf" <<CONF

# cliente: $NAME
[Peer]
PublicKey = $CPUB
PresharedKey = $PSK
AllowedIPs = $SUBNET.$N/32
CONF

cat > "$OUT_DIR/$NAME.conf" <<CONF
[Interface]
PrivateKey = $CPRIV
Address = $SUBNET.$N/32
DNS = 1.1.1.1, 9.9.9.9
MTU = 1280

[Peer]
PublicKey = $(cat "$WG_DIR/server.pub")
PresharedKey = $PSK
Endpoint = $PUB_IP:$PORT
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25
CONF
chmod 600 "$OUT_DIR/$NAME.conf"

# Aplica o novo cliente sem derrubar os outros
wg syncconf "$WG_IF" <(wg-quick strip "$WG_IF")

echo
echo "== Pronto =="
echo "Servidor: $PUB_IP:$PORT/udp  (libere esta porta UDP no firewall do provedor, se houver)"
echo "Configuração do cliente: $OUT_DIR/$NAME.conf"
echo
echo "QR para o app (Base > VPN da Base > Ler QR da configuração):"
qrencode -t ansiutf8 < "$OUT_DIR/$NAME.conf"
echo
echo "Teste: com a VPN ligada na Base, o IP de saída deve ser $PUB_IP."
