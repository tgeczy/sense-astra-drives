# The client only loads the NTLM digest and SMB signing MACs by their JCA names.
# Bouncy Castle provider mappings and their JCA entry points are loaded reflectively.
-keep class org.bouncycastle.jcajce.provider.digest.MD4 { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES { *; }
-keep class org.bouncycastle.jcajce.provider.digest.MD4$* { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES$Mappings { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES$AESCMAC { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES$AESGMAC { *; }
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { public <init>(); }
-keep class dev.emassey0135.braillesense.braille.Louis { native <methods>; }
-keep class com.extra.han.astradrives.Open* { *; }
-keep class com.extra.han.astradrives.MainActivity { *; }
-keep class com.extra.han.astradrives.ShareService { *; }
# Keep the reflective SMB and braille entry points used on the device.
-keep class com.extra.han.astradrives.SmbShare { *; }
-keep class com.extra.han.astradrives.SharePath { *; }
-keep class com.extra.han.astradrives.Lan** { *; }
-keep class com.extra.han.astradrives.Found { *; }
-keep class com.extra.han.astradrives.Place* { *; }
-keep class com.extra.han.astradrives.Login { *; }
-keep class dev.emassey0135.braillesense.input.Key** { *; }
-keep class dev.emassey0135.braillesense.ui.** { *; }
-keep class org.codelibs.jcifs.smb.impl.SmbRandomAccessFile { *; }
# Optional JVM-only JCIFS transports are not part of the Android client.
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn javax.security.auth.login.**
-dontwarn jakarta.servlet.**
-dontwarn jakarta.annotation.**
-dontwarn java.beans.**
-dontwarn javax.naming.**
-dontwarn org.osgi.**
