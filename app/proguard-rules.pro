# Shizuku: newProcess is reached by reflection (ShizukuShell.exec)
-keep class rikka.shizuku.Shizuku { *; }
-keep class rikka.shizuku.ShizukuRemoteProcess { *; }
-keep class moe.shizuku.server.** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.**
-dontwarn moe.shizuku.**
# WinTool runs as the shell user through app_process (AppWindows): main() is its entry point
-keep class online.ghostnode.tvlauncher.WinTool { public static void main(java.lang.String[]); }
