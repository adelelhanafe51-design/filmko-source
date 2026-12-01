# R8 on. Keep every app class intact (no reflection surprises); libraries get shrunk/optimized.
-keep class com.filmko.app.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn kotlin.**
