# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Keep BlipGO native bridge classes
-keep class app.blip.blipgo.** { *; }
-keep class app.blip.BlipJsInterface { *; }

# Keep OkHttp and Gson classes
-keep class okhttp3.** { *; }
-keep class com.google.gson.** { *; }
-keep class kotlinx.coroutines.** { *; }

# Keep Kotlin coroutines
-keep class kotlin.coroutines.** { *; }