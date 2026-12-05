# Shizuku: newProcess is reached by reflection (ShizukuShell.exec)
-keep class rikka.shizuku.Shizuku { *; }
-keep class rikka.shizuku.ShizukuRemoteProcess { *; }
-keep class moe.shizuku.server.** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.**
-dontwarn moe.shizuku.**
