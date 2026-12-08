# Lantern core

`app/src/main/jniLibs/arm64-v8a/liblantern.so` is not a prebuilt download: it is
[`getlantern/radiance`](https://github.com/getlantern/radiance) compiled as a single child
process for this app. Rebuild it with `./build.sh` (Go 1.27+, arm64).

## Contract with `LanternCore.kt`

The Kotlin side is unchanged and treats the binary like any other core:

| Flag | Meaning |
| --- | --- |
| `-socks 127.0.0.1:20840` | mixed SOCKS5/HTTP inbound (`RADIANCE_SOCKS_ADDRESS`) |
| `-http`, `-sysdns`, `-localdns` | accepted for the upstream flag set; the `novpn` box owns HTTP and DNS |
| `-configdir <dir>` | radiance data, logs and settings (`RADIANCE_DATA_PATH`, `RADIANCE_LOG_PATH`) |
| `-control` | stdin is held open; EOF stops the process |

Stdout carries `[lantern] listening`, `[lantern] proxy ok`, `[lantern] error …` and
`[lantern] exit N` — the prefixes `LanternCore` matches — plus radiance warnings.

`cmd/svpnlantern/main.go` drives the backend in-process (`NewLocalBackend` → `Start` →
`ConnectVPN`) rather than through `cmd/lantern`, which only builds for desktop and does not
expose a connect path on mobile. It seeds `device_id` because radiance's account API rejects
requests without one and will not generate one on Android.

## Why `netlink.patch`

`vpn/boxoptions.go` sets `route.auto_detect_interface` to `false`. Android's SELinux policy
denies `AF_NETLINK` to untrusted apps, and with the option enforced, sing-box turns that
denial into a fatal `create network monitor` error at box creation. With it off the interface
monitor is skipped. The cost is no automatic re-bind when the phone moves between Wi-Fi and
cellular; new sockets still follow the OS's routing.

## Verified

On Android (arm64, untrusted app uid): config and server list fetched, `[lantern] listening`
then `[lantern] proxy ok`, SOCKS5 handshake answered `05 00`, and closing stdin exits the
process within ~2s and releases the port.
