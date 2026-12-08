#!/usr/bin/env bash
# Rebuilds app/src/main/jniLibs/arm64-v8a/liblantern.so from getlantern/radiance.
set -euo pipefail

# Radiance commit the wrapper and the netlink patch were written against.
COMMIT=28bf3908999f76f5e8cfd8fd302c81e8c5677c37
# Upstream's TAGS plus `novpn`: no TUN inbound, a SOCKS/HTTP mixed inbound instead.
TAGS=novpn,with_gvisor,with_quic,with_dhcp,with_wireguard,with_utls,with_acme

HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
WORK="$HERE/.work"
OUT="$REPO/app/src/main/jniLibs/arm64-v8a/liblantern.so"

# proxy.golang.org is unreachable from some networks, so fetch modules from their origins.
export GOPROXY=direct GOSUMDB=off GOFLAGS=-mod=mod

rm -rf "$WORK"
mkdir -p "$WORK/radiance"
git -C "$WORK/radiance" init -q
git -C "$WORK/radiance" remote add origin https://github.com/getlantern/radiance.git
git -C "$WORK/radiance" fetch -q --depth 1 origin "$COMMIT"
git -C "$WORK/radiance" checkout -q --detach FETCH_HEAD
git -C "$WORK/radiance" apply "$HERE/netlink.patch"

mkdir -p "$WORK/radiance/cmd/svpnlantern"
cp "$HERE/main.go" "$WORK/radiance/cmd/svpnlantern/main.go"

cd "$WORK/radiance"
go build -tags "$TAGS" -ldflags="-s -w -checklinkname=0" -o "$OUT" ./cmd/svpnlantern
chmod 644 "$OUT"
ls -la "$OUT"
