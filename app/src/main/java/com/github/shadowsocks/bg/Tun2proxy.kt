package com.github.shadowsocks.bg

/**
 * JNI entry points of libtun2proxy.so. The package and class name are the native symbol names
 * (Java_com_github_shadowsocks_bg_Tun2proxy_*): they cannot be renamed.
 */
object Tun2proxy {
    init { System.loadLibrary("tun2proxy") }

    /** Bridges [tunFd] to [proxyUrl]. Blocks until [stop] or an error; call from a background thread. */
    @JvmStatic
    external fun run(
        proxyUrl: String,
        tunFd: Int,
        closeFdOnDrop: Boolean,
        tunMtu: Char,
        verbosity: Int,
        dnsStrategy: Int,
    ): Int

    @JvmStatic
    external fun stop(): Int
}
