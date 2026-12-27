# Android stores the enabled accessibility service by class name.
-keep class io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService { *; }

# Tink refers to annotations that are not on the runtime classpath.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
