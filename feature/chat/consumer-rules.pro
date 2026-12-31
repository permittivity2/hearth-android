# hearth-chat-core's UniFFI bindings reach the native library through JNA by reflection: keep both whole.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class com.silverliningsllc.hearth.chat.core.** { *; }
-dontwarn java.awt.**
