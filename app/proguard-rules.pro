# Shizuku creates the user service by class name.
-keep class dev.raka.nfile.priv.ShellService { <init>(...); }

# JSch picks ciphers, KEX and MACs by class name from its config strings.
-keep class com.jcraft.jsch.** { *; }

# smbj's event bus (mbassador) finds handlers by annotation and builds its invokers by reflection.
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class * { @net.engio.mbassy.listener.Handler <methods>; }

# Apache Mina (FTP server) creates its I/O processors and filters by reflection.
-keep class org.apache.mina.** { <init>(...); }
-keep class org.apache.ftpserver.** { <init>(...); }
# Mina's proxy module (unused) references SASL, absent on Android.
-dontwarn javax.security.sasl.**
# FtpServer's optional Spring XML config.
-dontwarn org.springframework.**

# Optional features we never call: mbassador EL filters, smbj Kerberos/GSS.
-dontwarn javax.el.**
# JSch optional integrations: Windows Pageant (JNA), log4j, unix sockets.
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.ietf.jgss.**
# AWS SDK's async Netty client is excluded from packaging; its references remain in s3 runtime classes.
-dontwarn io.netty.**
# AWS SDK optional integrations: CRT (excluded), Apache HC5 brotli, JNDI/JMX/StAX/JDK-unsupported on Android.
-dontwarn software.amazon.awssdk.crt.**
-dontwarn com.aayushatharva.brotli4j.**
-dontwarn javax.naming.**
-dontwarn javax.xml.stream.**
-dontwarn jdk.net.**
-dontwarn org.apache.commons.compress.**
