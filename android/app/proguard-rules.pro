-keep class org.cashudevkit.** { *; }
# BDK (on-chain rail): UniFFI/JNA bindings are reached reflectively.
-keep class org.bitcoindevkit.** { *; }
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keep class kotlin.coroutines.** { *; }
-dontwarn org.cashudevkit.**
-dontwarn org.bitcoindevkit.**
-dontwarn com.sun.jna.**
-dontwarn java.awt.**
