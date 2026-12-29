# Readable crash reports matter more than hiding names in a personal app.
-dontobfuscate

# The speech engine's native code reads these by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn java.awt.**

# Optional or desktop-only parts of the Claude SDK's libraries.
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn java.lang.reflect.AnnotatedType
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn javax.**
-dontwarn org.slf4j.**
-dontwarn com.google.errorprone.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.auto.value.**

# Kotlin reflection reads these answers, and finds a nested class only through the outer one. The SDK's own rules let R8
# break that link, which crashed the app on the first answer that used a web search.
-keep class com.anthropic.models.beta.messages.* { *; }
-keep class com.anthropic.models.beta.* { *; }
-keep class com.anthropic.models.models.* { *; }
-keep class com.anthropic.core.* { *; }
-keep class com.anthropic.errors.* { *; }
