# LSPosed loads ModuleMain by name and the hooks reflect into Pixel classes: keep all module code untouched.
-keep class io.github.colorosanims.** { *; }
# libxposed service binder plumbing (provider + AIDL).
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**
