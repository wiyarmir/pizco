// One Gradle task type, in Java so this build adds no Kotlin compilation of its own.
//
// It lives here rather than in pizco-model-llama/build.gradle.kts because a task class declared in
// a build script holds a reference to that script, which the configuration cache cannot serialise
// (R-160).
plugins { java }
