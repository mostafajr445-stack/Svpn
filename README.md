# Svpn
Clean rewrite of MultiCore: one VPN service, native cores driven through a local SOCKS5 port and tun2proxy.

Cores: Psiphon, Aether, Master DNS, Lantern. `lite` ships Psiphon + Aether, `full` adds the other two.
Build: GitHub Actions → APK artifact. Lantern is built from source, see [native/lantern](native/lantern/README.md).
