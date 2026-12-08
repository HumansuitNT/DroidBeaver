# Keep JDBC drivers
-keep class org.postgresql.** { *; }
-keep class com.mysql.jdbc.** { *; }
-dontwarn javax.naming.**
-dontwarn javax.security.**
-dontwarn java.lang.management.**
-dontwarn org.ietf.jgss.**
