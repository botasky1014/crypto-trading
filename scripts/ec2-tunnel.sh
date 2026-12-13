#!/usr/bin/env bash
# SSH port forwarding to the spare EC2 environment (design.md 10.6, P9-T13; docs/operations/ec2.md). Run it on your
# own machine; it stays in the foreground until Ctrl-C (or the connection drops).
#
#   scripts/ec2-tunnel.sh [--user <name>] [--identity <key file>] [--no-nacos] <EC2 address>
#
#   8443  the k3d ingress on EC2 (127.0.0.1:8443 there, deploy/k3d/cluster.yaml): front end, API, WebSocket,
#         Keycloak /auth, Argo CD /argocd, Grafana /grafana; the same https://localhost:8443 as the local cluster
#   8849  the Nacos console (Nacos 3 serves it apart from the 8848 API): a kubectl port-forward on EC2, restarted
#         when it ends (Nacos Pod restarted); --no-nacos leaves it out
#
#   --user      login user (default: $EC2_USER, else ubuntu; Amazon Linux uses ec2-user)
#   --identity  private key of the EC2 key pair (default: $EC2_IDENTITY, else ssh's own configuration)
#   The address can also come from $EC2_HOST, or be a Host alias of ~/.ssh/config.
#
# The instance exposes nothing but SSH; nothing here opens a port to the network: the local ends listen on
# 127.0.0.1 only. Stop the local k3d cluster first (k3d cluster stop crypto-trading): it holds port 8443 as well.
set -euo pipefail

CONTEXT=k3d-crypto-trading
PORTS=(8443 8849)

die() { echo "error: $*" >&2; exit 1; }

user="${EC2_USER:-ubuntu}"
identity="${EC2_IDENTITY:-}"
host="${EC2_HOST:-}"
nacos=true
while [ $# -gt 0 ]; do
  case "$1" in
    --user) [ $# -ge 2 ] || die "--user needs a value"; user="$2"; shift ;;
    --identity) [ $# -ge 2 ] || die "--identity needs a value"; identity="$2"; shift ;;
    --no-nacos) nacos=false ;;
    -h|--help) sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "unknown option: $1" ;;
    *) host="$1" ;;
  esac
  shift
done
[ -n "$host" ] || die "no EC2 address (argument or EC2_HOST); see --help"
command -v ssh >/dev/null || die "ssh is not installed"
[ -z "$identity" ] || [ -r "$identity" ] || die "cannot read the key file $identity"

$nacos || PORTS=(8443)
# Something already listening here (often the local k3d cluster on 8443) would make ssh fail to forward.
for port in "${PORTS[@]}"; do
  if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    die "port $port is in use on this machine (the local k3d cluster? k3d cluster stop crypto-trading)"
  fi
done

args=(-o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -o ServerAliveCountMax=3)
[ -z "$identity" ] || args+=(-i "$identity")
# The remote ends are 127.0.0.1, not localhost: k3d and kubectl listen on IPv4 only.
for port in "${PORTS[@]}"; do
  args+=(-L "127.0.0.1:$port:127.0.0.1:$port")
done

echo "Forwarding to $user@$host: https://localhost:8443$($nacos && echo ', Nacos console http://localhost:8849')"
echo "Ctrl-C ends the tunnel."
if $nacos; then
  # A terminal (-tt) so that Ctrl-C and a dropped connection also end the remote loop and its port-forward; a login
  # shell for the PATH of the profile (kubectl).
  loop="while true; do kubectl --context $CONTEXT -n ct-infra port-forward --address 127.0.0.1 svc/nacos 8849:8849 >/dev/null || true; sleep 2; done"
  exec ssh -tt "${args[@]}" "$user@$host" "bash -lc '$loop'"
else
  exec ssh -N "${args[@]}" "$user@$host"
fi
