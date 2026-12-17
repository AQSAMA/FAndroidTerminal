# Names crossing the user service / app_process boundaries are part of the ABI.
-keep class io.github.aqsama.fandroidterminal.sessions.RemoteTerminal { *; }
-keep class io.github.aqsama.fandroidterminal.sessions.RootChroot { *; }
-keep class io.github.aqsama.fandroidterminal.sessions.IRemoteTerminal$Stub { *; }

# Terminal renderer uses name-based JNI. The runtime module supplies its own rules.
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# Saved preferences and workspace exports use stable enum identifiers.
-keepclassmembers,allowoptimization enum io.github.aqsama.fandroidterminal.AppTheme { *; }
-keepclassmembers,allowoptimization enum io.github.aqsama.fandroidterminal.AccentSource { *; }
-keepclassmembers,allowoptimization enum io.github.aqsama.fandroidterminal.BellMode { *; }
-keepclassmembers,allowoptimization enum io.github.aqsama.fandroidterminal.runtime.ExecutionMode { *; }
