# A20: release builds are minified (R8). The core/ code uses no reflection; these rules protect what Android creates by name.
# Fragments are re-created by class name after a rotation or process death.
-keep public class * extends androidx.fragment.app.Fragment { public <init>(); }
-keep class com.ksm.central.v2.KsmApp { *; }
# Stack traces in the Debug log stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
# Firebase and AndroidX ship their own consumer rules.
