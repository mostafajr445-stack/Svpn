# Native code finds these by name: never rename or drop them.
-keep class com.github.shadowsocks.bg.Tun2proxy { *; }
-keep class ca.psiphon.** { *; }
-keep class go.** { *; }
-keep class psi.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn org.slf4j.**
