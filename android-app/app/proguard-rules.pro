# Keep Room & Gson models intact if R8 is ever enabled
-keep class com.hallmaster.app.data.** { *; }
-keep class com.hallmaster.app.network.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
