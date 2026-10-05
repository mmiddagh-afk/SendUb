# SendUb Proguard rules
-keep class com.sendub.app.** { *; }
-keepclassmembers class * {
    @androidx.compose.runtime.Composable *;
}
