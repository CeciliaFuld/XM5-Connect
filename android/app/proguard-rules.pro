# ProGuard / R8 rules for XM5 Connect

# Domain models & Sony V2 protocol classes
-keep class com.xm5.connect.model.** { *; }
-keep class com.xm5.connect.protocol.** { *; }

# Room database, entities, and DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.xm5.connect.data.** { *; }
-dontwarn androidx.room.paging.**

# LAN WebSocket server (org.java-websocket) & optional SLF4J binder
-keep class org.java_websocket.** { *; }
-dontwarn org.java_websocket.**
-dontwarn org.slf4j.**

# Android Services & Receivers registered in AndroidManifest
-keep class com.xm5.connect.voice.Xm5NotificationListenerService { *; }
-keep class com.xm5.connect.capsule.DynamicCapsuleService { *; }
-keep class com.xm5.connect.capsule.CapsuleAccessibilityService { *; }
-keep class com.xm5.connect.capsule.CapsuleActionReceiver { *; }

# TTS callbacks & Android 16 Live Updates / Promoted Ongoing APIs (direct or reflection)
-keep class android.speech.tts.TextToSpeech$OnInitListener { *; }
-keep class android.speech.tts.UtteranceProgressListener { *; }
-keep class * implements android.speech.tts.TextToSpeech$OnInitListener { *; }
-keep class * extends android.speech.tts.UtteranceProgressListener { *; }
-keep class com.xm5.connect.voice.** { *; }
-keep class com.xm5.connect.capsule.** { *; }
-dontwarn android.app.Notification$Builder
-dontwarn android.app.Notification$ProgressStyle
-dontwarn android.app.Notification$ProgressStyle$Segment
-dontwarn android.app.Notification$ProgressStyle$Point
-dontwarn android.app.NotificationManager
