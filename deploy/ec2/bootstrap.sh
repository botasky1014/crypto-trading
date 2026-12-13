#!/usr/bin/env bash
# Prepares a fresh EC2 instance for the spare k3d environment (design.md 10.6, P9-T13; docs/operations/ec2.md):
# installs Docker, k3d, kubectl and Helm (plus git, jq, curl, openssl, shasum and a JDK to start Gradle for the load
# tests), raises the inotify limits, clones the repository and fills in .env.local. Safe to run again: what is
# already there is kept (a tool of another version is replaced by the pinned one).
#
#   bash bootstrap.sh [--dir <path>] [--branch <name>]
#
#   --dir     where the repository goes (default ~/crypto-trading); an existing clone is updated (fast-forward)
#   --branch  branch to check out (default main)
#
# Run as the login user (ubuntu / ec2-user) with sudo rights, not as root. Supported: Ubuntu 24.04 or later and
# Amazon Linux 2023, on arm64 (Graviton) or x86_64. Afterwards log in again (docker group), then:
#   deploy/k3d/create-cluster.sh && deploy/k3d/bootstrap-argocd.sh --env ec2
set -euo pipefail

REPO_URL=https://github.com/botasky1014/crypto-trading.git
# Pinned tool versions, the ones of the local machine (docs/verification/compatibility.md P9-T02):
# k3d https://github.com/k3d-io/k3d/releases (5.9.0 is the latest, checked 2026-12-13);
# Helm https://github.com/helm/helm/releases (4.3.3 is the latest, checked 2026-12-13);
# kubectl https://dl.k8s.io/release/stable-1.37.txt (v1.37.4 on 2026-12-13; same minor as k3s in deploy/k3d/cluster.yaml).
K3D_VERSION=v5.9.0
HELM_VERSION=v4.3.3
KUBECTL_VERSION=v1.37.4
BIN_DIR=/usr/local/bin

die() { echo "error: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

dir="$HOME/crypto-trading"
branch=main
while [ $# -gt 0 ]; do
  case "$1" in
    --dir) [ $# -ge 2 ] || die "--dir needs a value"; dir="$2"; shift ;;
    --branch) [ $# -ge 2 ] || die "--branch needs a value"; branch="$2"; shift ;;
    -h|--help) sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done

# Root works too (containers, tests of this script), but then nobody joins the docker group.
if [ "$(id -u)" -eq 0 ]; then
  SUDO=()
else
  command -v sudo >/dev/null || die "sudo is not installed"
  SUDO=(sudo)
fi

[ -r /etc/os-release ] || die "/etc/os-release not found"
# shellcheck disable=SC1091
. /etc/os-release
case "${ID:-}" in
  ubuntu) pkg=apt ;;
  amzn) [ "${VERSION_ID:-}" = 2023 ] || die "Amazon Linux $VERSION_ID is not supported (Amazon Linux 2023 is)"; pkg=dnf ;;
  *) die "unsupported distribution ${PRETTY_NAME:-unknown} (Ubuntu 24.04+ or Amazon Linux 2023)" ;;
esac
case "$(uname -m)" in
  aarch64|arm64) arch=arm64 ;;
  x86_64|amd64) arch=amd64 ;;
  *) die "unsupported CPU architecture $(uname -m)" ;;
esac
echo "${PRETTY_NAME:-$ID} on $arch"

step "Packages"
# shasum (deploy/k3d scripts): perl on Ubuntu, perl-Digest-SHA on Amazon Linux. A JDK only starts the Gradle wrapper
# (load tests in perf/); the daemon downloads Temurin 25 itself (gradle/gradle-daemon-jvm.properties).
if [ "$pkg" = apt ]; then
  export DEBIAN_FRONTEND=noninteractive
  "${SUDO[@]}" apt-get update -q
  "${SUDO[@]}" apt-get install -y -q docker.io git jq curl tar procps ca-certificates openssl perl openjdk-21-jdk-headless
else
  "${SUDO[@]}" dnf install -y -q docker git jq tar procps-ng openssl perl-Digest-SHA java-21-amazon-corretto-headless
  # curl-minimal of the AMI is enough; installing the full curl would conflict with it.
  command -v curl >/dev/null || "${SUDO[@]}" dnf install -y -q curl-minimal
fi

step "Docker"
if [ -d /run/systemd/system ]; then
  "${SUDO[@]}" systemctl enable --now docker
else
  echo "warning: no systemd; start the Docker daemon yourself" >&2
fi
if [ "$(id -u)" -ne 0 ] && ! id -nG "$USER" | tr ' ' '\n' | grep -qx docker; then
  "${SUDO[@]}" usermod -aG docker "$USER"
  relogin=true
else
  relogin=false
fi

step "Kernel settings"
# Every Pod of the cluster (k3d runs them all on this kernel) watches files: kubelet, containerd, Alloy, the JVMs'
# config watchers. The distribution default of 128 inotify instances per user is too few for the design replicas,
# and the failure shows up as "too many open files" in random Pods (the same advice as kind's known issues).
"${SUDO[@]}" mkdir -p /etc/sysctl.d
"${SUDO[@]}" tee /etc/sysctl.d/90-crypto-trading-k3d.conf >/dev/null <<'EOF'
# deploy/ec2/bootstrap.sh (P9-T13): many Pods on one node.
fs.inotify.max_user_instances = 512
fs.inotify.max_user_watches = 524288
EOF
"${SUDO[@]}" sysctl -q --system >/dev/null || "${SUDO[@]}" sysctl -q -p /etc/sysctl.d/90-crypto-trading-k3d.conf \
  || echo "warning: could not apply the sysctl settings now; they apply after a reboot" >&2

# Each tool below is downloaded only when it is missing or reports another version.
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Checks $1 against the SHA-256 checksum $2.
verify() {
  echo "$2  $1" | sha256sum -c --quiet - || die "checksum mismatch for $(basename "$1")"
}

install_bin() {
  "${SUDO[@]}" install -m 0755 "$1" "$BIN_DIR/$2"
  echo "$2 installed in $BIN_DIR"
}

step "k3d $K3D_VERSION"
if command -v k3d >/dev/null && k3d version 2>/dev/null | grep -q "k3d version $K3D_VERSION\$"; then
  echo "k3d $K3D_VERSION already installed"
else
  base="https://github.com/k3d-io/k3d/releases/download/$K3D_VERSION"
  curl -fsSL -o "$work/k3d" "$base/k3d-linux-$arch"
  sum="$(curl -fsSL "$base/checksums.txt" | awk -v f="_dist/k3d-linux-$arch" '$2 == f {print $1}')"
  [ -n "$sum" ] || die "no checksum for k3d-linux-$arch in the release"
  verify "$work/k3d" "$sum"
  install_bin "$work/k3d" k3d
fi

step "kubectl $KUBECTL_VERSION"
if command -v kubectl >/dev/null && kubectl version --client 2>/dev/null | grep -q "Client Version: $KUBECTL_VERSION\$"; then
  echo "kubectl $KUBECTL_VERSION already installed"
else
  base="https://dl.k8s.io/release/$KUBECTL_VERSION/bin/linux/$arch"
  curl -fsSL -o "$work/kubectl" "$base/kubectl"
  verify "$work/kubectl" "$(curl -fsSL "$base/kubectl.sha256")"
  install_bin "$work/kubectl" kubectl
fi

step "Helm $HELM_VERSION"
if command -v helm >/dev/null && helm version --short 2>/dev/null | grep -q "^$HELM_VERSION+"; then
  echo "Helm $HELM_VERSION already installed"
else
  archive="helm-$HELM_VERSION-linux-$arch.tar.gz"
  curl -fsSL -o "$work/$archive" "https://get.helm.sh/$archive"
  verify "$work/$archive" "$(curl -fsSL "https://get.helm.sh/$archive.sha256sum" | awk '{print $1}')"
  tar -xzf "$work/$archive" -C "$work"
  install_bin "$work/linux-$arch/helm" helm
fi

step "Repository"
if [ -d "$dir/.git" ]; then
  git -C "$dir" fetch -q origin "$branch"
  git -C "$dir" checkout -q "$branch"
  git -C "$dir" merge -q --ff-only "origin/$branch"
  echo "$dir updated to $(git -C "$dir" rev-parse --short HEAD)"
else
  [ ! -e "$dir" ] || die "$dir exists but is not a git clone"
  git clone -q --branch "$branch" "$REPO_URL" "$dir"
  echo "cloned into $dir ($(git -C "$dir" rev-parse --short HEAD))"
fi

step ".env.local"
# Secrets of this environment only, generated like on the local machine (scripts/dev.sh); never copied from there.
"$dir/scripts/dev.sh" env

echo
echo "Done. Versions: $(k3d version | head -1), kubectl $KUBECTL_VERSION, $(helm version --short)."
if $relogin; then
  echo "Log out and in again (you were added to the docker group), then:"
else
  echo "Next:"
fi
echo "  cd $dir"
echo "  deploy/k3d/create-cluster.sh"
echo "  deploy/k3d/bootstrap-argocd.sh --env ec2"
echo "and on your own machine: scripts/ec2-tunnel.sh <EC2 address> (docs/operations/ec2.md)."
