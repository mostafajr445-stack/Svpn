# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Persian-speaking users in Iran, on mobile data or filtered home broadband, who open the app to reach blocked sites quickly and then leave it running for hours.

## Product Purpose

Svpn is a multi-core VPN for Android: one VPN service that runs any of several independent circumvention cores behind a single TUN device. Success is a tunnel that comes up in seconds, stays up unattended, and whose state is readable at a glance.

## Positioning

Four different circumvention mechanisms — Master DNS, Lantern, Psiphon and Aether (WARP) — behind one service and one TUN bridge, selectable per session, instead of four separate apps. A core only has to expose a local SOCKS5 port; tun2proxy does the rest.

## Operating Context

- The app is sideloaded as an APK, not installed from a store.
- Censors change behavior often; a core that fails must be switchable in two taps without reinstalling.
- The interface is Persian and right-to-left.
- The app runs for long periods in the background behind Android's VPN service notification.

## Capabilities and Constraints

- Four shipped cores: Master DNS, Lantern, Psiphon and Aether (WARP: MASQUE / WireGuard). Four more appear as به‌زودی roadmap cards: WireGuard, V2Ray, OpenVPN, Proton.
- Architecture: one `NextVpnService` in a `:vpn` process dispatches on core id; every core implements `SocksCore` (a local SOCKS5 port) and `Tun2proxy` bridges the TUN to it.
- Connection contract: `awaitListening` means *proved it carries traffic*, not *the port is open* — the proof is a real exchange through the SOCKS port (`Proof` for Psiphon and Lantern) — and the TUN is built only after it. The phone keeps its ordinary connection until the tunnel can actually carry, so no app is ever stranded inside a dead tunnel.
- Master DNS writes the user's resolver list verbatim to `client_resolvers.txt` and passes it with `-resolvers`; every form the client understands is accepted (`1.2.3.4`, `1.2.3.4:5353`, `192.168.0.0/24[:port]`, `[2001:db8::1]:53`), unreadable tokens are called out on the page, the start log names the exact list, and the client's `Loaded Resolvers: N` / `Accepted|Rejected ... via <ip>` lines drive the loaded count and the healthy/unhealthy counters. Resolver testing gets 90 s before the session is called a failure, and that failure names the last resolver and reason.
- Psiphon runs a ladder of rungs (CDN-fronted only → fronted-preferred → everything with Iran's tactics), each with its own timeout, because the carrier null-routes Psiphon's own server addresses. A mode chosen on the page replaces the ladder with a single rung of that mode, tactics off, so a downloaded protocol order cannot widen the choice behind the user's back.
- Psiphon protocol mode: «خودکار (پیشنهادی)» leaves the ladder alone; «CDN Fronting» limits the session to the three fronted protocols this build of the core actually knows (`LimitTunnelProtocols` = `FRONTED-MEEK-OSSH` / `FRONTED-MEEK-HTTP-OSSH` / `FRONTED-MEEK-QUIC-OSSH` — the `FRONTED-MEEK-CDN-*` names other clients send are **not** in this AAR); «اتصال مستقیم» limits it to the eight protocols that dial a Psiphon address themselves.
- Psiphon upstream proxy: off, the system's global proxy, or a manual host and port with an optional user, password and Windows-style domain. It reaches the core as `UpstreamProxyURL` and every outbound connection of the tunnel goes through it. The shipped entries are imported from the app's own assets, which the core counts as the *embedded* source — one of the two server-entry sources an upstream proxy is allowed for — so no testing-purpose exception has to be set. A setting that cannot make a proxy URL is refused in Persian, on the page and in the log, and the session runs without it.
- Psiphon CDN expert options, shown only when a fronted mode can use them: per-CDN **edge addresses** (Akamai and Fastly — the two `frontingProviderID`s the shipped list really carries) reach the core as `DNSResolverPreresolvedIPAddressCIDRs` keyed by that id at probability 1.0, so a fronted dial gets the addresses the user gave instead of whatever the operator's DNS answers for the fronting name; **fronting names** replace each entry's `meekFrontingAddressesRegex`, becoming both the dial address and the TLS SNI while `meekFrontingHost` keeps the Host header the CDN routes on. Parsing lives in `Fronting`; both are official config, no fork.
- Rewriting a shipped entry means dropping its `signature`: it is an Ed25519 signature over every field of the entry, so a signature that no longer matches makes the core throw the entry away instead of dialling it. An entry with no signature is read as it stands — and these come from the app's own assets, not from the network.
- arm64-v8a only; minSdk 24, targetSdk 34, compileSdk 36.
- One build: all four cores, no separate small build.
- One fixed release signing key (`app/multicore-release.jks`) so every APK installs over the previous one.
- Built by GitHub Actions (`.github/workflows/build.yml`); the repo carries no Gradle wrapper.
- Lantern's core ships as `liblantern.so` (a `getlantern/radiance` `novpn` build) plus `libc++_shared.so`; the core is exec'd from `nativeLibraryDir`, so `LD_LIBRARY_PATH` is set for it.

## Brand Commitments

- The app ships under the name **Svpn**: launcher label, notification title and About text. `strings.xml` `app_name` currently reads "MultiCore Next" and must change.
- All user-facing copy is Persian and right-to-left; preserve it.

## Evidence on Hand

- Source: `app/src/main/java/com/multicore/next/` (~3650 lines of Kotlin).
- Native: `libmasterdns.so`, `libaether.so`, `libtun2proxy.so` in `jniLibs/arm64-v8a/`; `app/libs/psiphontunnel-arm64.aar`.
- Native: `libmasterdns.so`, `libaether.so`, `libtun2proxy.so`, `liblantern.so`, `libc++_shared.so` in `jniLibs/arm64-v8a/`; `app/libs/psiphontunnel-arm64.aar`.
- No PRODUCT.md, DESIGN.md or screenshots existed before this run.

## Product Principles

1. One service, many cores: a core is a replaceable part behind a fixed interface, never a fork of the app.
2. Fail visibly, switch fast: a core that cannot start says so in Persian and the user moves to another in two taps.
3. Unattended is the normal state: the tunnel must survive hours without interaction.
4. Small where it counts: one APK, but only the cores the app actually ships.
5. Never break an upgrade: the fixed signing key and the arm64-only target are load-bearing.

## Accessibility & Inclusion

- Right-to-left Persian must render correctly everywhere, including mixed Latin technical strings (ports, IPs, core names).
- Connection state must be readable at a glance, including outdoors.
