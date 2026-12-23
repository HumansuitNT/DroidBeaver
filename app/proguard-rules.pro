# Keep JDBC drivers & SSH library
-keep class org.postgresql.** { *; }
-keep class org.mariadb.jdbc.** { *; }
-keep class net.sourceforge.jtds.** { *; }
-keep class com.jcraft.jsch.** { *; }
-dontwarn javax.naming.**
-dontwarn javax.security.**
-dontwarn java.lang.management.**
-dontwarn org.ietf.jgss.**
-dontwarn waffle.**
-dontwarn com.sun.jna.**
-dontwarn org.slf4j.**

