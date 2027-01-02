# App-specific keep rules go here. Default Android optimized rules are applied in Gradle.
# Keep reflection- or JNI-accessed APIs here after release instrumentation tests.

# Keep the no-arg constructors used reflectively by WorkManager/Room.
# Release R8 full mode can otherwise remove WorkDatabase_Impl.<init>(),
# causing androidx.startup.InitializationProvider to crash before Application.onCreate.
# Keep constructors, not entire packages, so release shrinking stays enabled.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}

# WorkManager also instantiates custom/default InputMergers by class name.
# Preserve constructors required during task deserialization/recovery.
-keep class * extends androidx.work.InputMerger {
    <init>();
}

# The speech library reads these classes and their fields by name from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Shizuku loads this class and invokes its no-argument constructor in the shell process.
-keep class com.vrec.app.shizuku.ShizukuShellService { public <init>(); *; }

# JNI resolves the native recording verifier by this exact name in minified APKs.
-keep class com.vrec.app.recording.NativeOggVerifier {
    native <methods>;
}

# Exact primitive JNI batch used by the on-device extractive summary ranker.
-keep class com.vrec.app.transcript.NativeInsightRanker {
    native <methods>;
}

# Exact local backup metadata structural preflight JNI binding.
-keep class com.vrec.app.backup.NativeBackupMetadata {
    native <methods>;
}

# Exact primitive JNI recording-library index binding, no strings or paths.
-keep class com.vrec.app.ui.NativeRecordingLibraryIndex {
    native <methods>;
}


# Exact primitive-only recording inventory and advisory retention JNI names.
-keep class com.vrec.app.recording.NativeRecordingInventory {
    native <methods>;
}

# Direct-buffer PCM processing uses exact JNI method names in release builds.
-keep class com.vrec.app.transcript.NativePcmProcessing {
    native <methods>;
}
