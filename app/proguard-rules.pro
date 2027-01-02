# Safe ProGuard / R8 rules for Eprint (ML Kit + PDFBox + Compose)
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.**
-dontwarn com.tom_roush.**
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class kotlin.Metadata { *; }

# Keep PDFBox resources & reflection classes
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class org.bouncycastle.** { *; }

# Keep ML Kit & GMS entry points
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }

# Keep ZXing QR/Barcode generator classes
-keep class com.google.zxing.** { *; }

# Keep our own data/enum types safe
-keep class com.docusnap.studio.core.** { *; }
