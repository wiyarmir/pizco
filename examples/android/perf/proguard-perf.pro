# Keep rules for the :perf instrumentation APK itself (not the app under test: those are in
# app/proguard-benchmark.pro). The runner finds the test classes and their @Test methods by name.
-keep class es.wiyarmir.pizco.example.perf.RuntimeOverheadPerf { *; }
-keep class es.wiyarmir.pizco.example.perf.EmbeddedPerf { *; }

# Compile-time annotations androidx.test references and does not ship.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.MustBeClosed
