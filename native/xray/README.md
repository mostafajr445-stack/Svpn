# Xray-core binary

`app/src/main/jniLibs/arm64-v8a/libxray.so` is the official Android arm64 build of
[Xray-core](https://github.com/XTLS/Xray-core) v26.11.9 (`Xray-android-arm64-v8a.zip`),
renamed so it is packaged with the APK like the other cores and can be executed from
`nativeLibraryDir`.

It is used by the Windscribe core for one thing: holding a WireGuard session in userspace and
offering it as a local SOCKS5 port (and, when the "through Cloudflare" path is on, forwarding the
WireGuard datagrams to a loopback door that rides the bundled Aether WARP core).

Xray-core is licensed under MPL-2.0; the binary is redistributed unmodified. Source:
<https://github.com/XTLS/Xray-core/releases/tag/v26.11.9>.
