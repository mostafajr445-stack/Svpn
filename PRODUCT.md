# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Persian-speaking users in Iran, on mobile data or filtered home broadband, who open the app to reach blocked sites quickly and then leave it running for hours.

## Product Purpose

Svpn is a multi-core VPN for Android: one VPN service that runs any of several independent circumvention cores behind a single TUN device. Success is a tunnel that comes up in seconds, stays up unattended, and whose state is readable at a glance.

## Positioning

Four different circumvention mechanisms — Master DNS, Lantern, Psiphon and Aether (WARP) — behind one service and one TUN bridge, selectable per session, instead of four separate apps. Windscribe joins them with a WireGuard session from the user's own account, optionally carried through Aether's WARP when its own addresses are blackholed. A core only has to expose a local SOCKS5 port; tun2proxy does the rest.

## Operating Context

- The app is sideloaded as an APK, not installed from a store.
- Censors change behavior often; a core that fails must be switchable in two taps without reinstalling.
- The interface is Persian and right-to-left.
- The app runs for long periods in the background behind Android's VPN service notification.

## Capabilities and Constraints

- Five shipped cores: Master DNS, Lantern, Psiphon, Aether (WARP: MASQUE / WireGuard) and Windscribe (WireGuard from the user's own account, optionally carried by WARP). Four more appear as به‌زودی roadmap cards: WireGuard, V2Ray, OpenVPN, Proton.
- Architecture: one `NextVpnService` in a `:vpn` process dispatches on core id; every core implements `SocksCore` (a local SOCKS5 port) and `Tun2proxy` bridges the TUN to it.
- Connection contract: `awaitListening` means *proved it carries traffic*, not *the port is open* — the proof is a real exchange through the SOCKS port (`Proof` for Psiphon and Lantern) — and the TUN is built only after it. The phone keeps its ordinary connection until the tunnel can actually carry, so no app is ever stranded inside a dead tunnel.
- Windscribe speaks the account API directly (two-stage sign-in, ASCII captcha and 2FA, account quota, `Inventory` joined by datacenter, `WgConfigs/init`) and holds the WireGuard session in `libxray.so`, which exposes it as the core's SOCKS5 port. With «از راه کلادفلر» on, Xray's WireGuard peer endpoint is a loopback `dokodemo-door`; that door hands the datagrams to the bundled Aether WARP core's SOCKS5 UDP, so WireGuard stays end to end with Windscribe while WARP only carries it. The tunnel address follows the official derivation: SHA-256 of the public key masked into the API's `HashedCIDR`.
- The Windscribe page stores only the session hash, the per-account WireGuard private key and the registered PSK/CIDR; the password is kept in memory for the request and cleared. `allowBackup` is false, so those preferences never leave the device.
- Psiphon runs a ladder of rungs (CDN-fronted only → fronted-preferred → everything with Iran's tactics), each with its own timeout, because the carrier null-routes Psiphon's own server addresses.
- «آی‌پی تمیز»: an optional first rung that dials the fronted path at edge addresses found and proved on the user's own line (TLS with the provider's certificate required, then a data pre-check against Psiphon's own meek fronts) instead of whatever the operator's DNS answers for Psiphon's fronting names. The scan lives in `CleanIps`, writes one file the VPN process reads, and is driven from the Psiphon page; the addresses reach the official core through `DNSResolverPreresolvedIPAddressCIDRs` at probability 1.0 — official config, no fork.
- «آی‌پی تمیز» is configurable from the page — which CDN (Akamai, Fastly), which family (IPv6, IPv4), which candidate sources (the resolved fronting names, their neighbours, the providers' own ranges), how many addresses one run may dial (250 / 500 / 1000) — and every result is a tappable row: tapping **chooses** an address, chosen addresses are the only ones the rung is given, and «اتصال با N آدرس انتخاب‌شده» starts Psiphon on them. Addresses may also be pasted in by hand (exact IPs, no CIDR) and join the list untested.
- «سنجش واقعی» is the honest half of that list: `CleanProbe` starts a throwaway Psiphon in the app's own process — its own port, a fresh data folder, one address, and only its provider's shipped entries — and calls it a pass only when a tunnel comes up **and** a whole HTTPS request crosses it. The row keeps the tunnel's up-time, that request's time as the ping, and the exit country the trace reports; a tunnel the core dialled at some other address is a failure, not a result. The best of a scan get it automatically (off / 4 / 6), and the page can run it on the selection or on everything that passed TLS. Because the app sits outside its own TUN (`addDisallowedApplication`), these measurements leave on the phone's own line even while a tunnel is up.
- arm64-v8a only; minSdk 24, targetSdk 34, compileSdk 36.
- Two product flavours: `lite` (Psiphon + Aether + Windscribe, strips the masterdns/lantern libs) and `full` (all five).
- One fixed release signing key (`app/multicore-release.jks`) so every APK installs over the previous one.
- Built by GitHub Actions (`.github/workflows/build.yml`); the repo carries no Gradle wrapper.
- Lantern's core ships as `liblantern.so` (a `getlantern/radiance` `novpn` build) plus `libc++_shared.so`; the core is exec'd from `nativeLibraryDir`, so `LD_LIBRARY_PATH` is set for it and the lite build strips all three.

## Brand Commitments

- The app ships under the name **Svpn**: launcher label, notification title and About text. `strings.xml` `app_name` currently reads "MultiCore Next" and must change.
- All user-facing copy is Persian and right-to-left; preserve it.

## Evidence on Hand

- Source: `app/src/main/java/com/multicore/next/` (~2140 lines of Kotlin).
- Native: `libmasterdns.so`, `libaether.so`, `libtun2proxy.so` in `jniLibs/arm64-v8a/`; `app/libs/psiphontunnel-arm64.aar`.
- Native: `libmasterdns.so`, `libaether.so`, `libtun2proxy.so`, `liblantern.so`, `libc++_shared.so`, `libxray.so` in `jniLibs/arm64-v8a/`; `app/libs/psiphontunnel-arm64.aar`.
- No PRODUCT.md, DESIGN.md or screenshots existed before this run.

## Product Principles

1. One service, many cores: a core is a replaceable part behind a fixed interface, never a fork of the app.
2. Fail visibly, switch fast: a core that cannot start says so in Persian and the user moves to another in two taps.
3. Unattended is the normal state: the tunnel must survive hours without interaction.
4. Small where it counts: the lite build stays small by carrying only the cores it ships.
5. Never break an upgrade: the fixed signing key and the arm64-only target are load-bearing.

## Accessibility & Inclusion

- Right-to-left Persian must render correctly everywhere, including mixed Latin technical strings (ports, IPs, core names).
- Connection state must be readable at a glance, including outdoors.
