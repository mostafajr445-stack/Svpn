# Svpn
Clean rewrite of MultiCore: one VPN service, native cores driven through a local SOCKS5 port and tun2proxy.

Cores: Psiphon, Aether, Master DNS, Lantern, Windscribe. `lite` ships Psiphon + Aether + Windscribe, `full` adds Master DNS + Lantern.
Build: GitHub Actions → APK artifact. Lantern is built from source, see [native/lantern](native/lantern/README.md); the bundled Xray core is described in [native/xray](native/xray/README.md).
