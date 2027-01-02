# Keep app models (enums & data classes serialized to JSON/prefs)
-keep class com.droidbeaver.app.model.** { *; }

# Keep JDBC drivers & SSH library
-keep class org.postgresql.** { *; }
-keep class org.mariadb.jdbc.** { *; }
-keep class net.sourceforge.jtds.** { *; }
-keep class com.jcraft.jsch.** { *; }
-keep class com.jcraft.jsch.bc.** { *; }
-keep class com.jcraft.jsch.jce.** { *; }
-keep class com.jcraft.jsch.jcraft.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.crypto.** { *; }
-dontwarn org.bouncycastle.jsse.**

# Suppress R8 missing-class warnings for optional desktop/server/JNDI/Kerberos/logging classes referenced by JDBC & JSch
-dontwarn javax.naming.**
-dontwarn javax.security.**
-dontwarn javax.transaction.**
-dontwarn javax.management.**
-dontwarn javax.xml.bind.**
-dontwarn java.lang.management.**
-dontwarn java.sql.SQLType
-dontwarn org.ietf.jgss.**
-dontwarn waffle.**
-dontwarn com.sun.jna.**
-dontwarn org.slf4j.**
-dontwarn org.osgi.**
-dontwarn com.ongres.**
-dontwarn com.github.waffle.**
-dontwarn com.amazonaws.**
-dontwarn software.amazon.**
-dontwarn com.google.cloud.**
-dontwarn com.azure.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn com.jcraft.jzlib.**
-dontwarn jcifs.**
-dontwarn org.checkerframework.**
-dontwarn java.awt.**
-dontwarn javax.sql.XAConnection
-dontwarn javax.sql.XADataSource
-dontwarn javax.xml.stream.**
-dontwarn javax.xml.transform.stax.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
