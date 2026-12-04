# Keep rules for the `benchmark` build type (P-20).
#
# The :perf instrumentation runs in this app's process and calls into it: AGP leaves every library
# the app carries out of the instrumentation APK, so the instrumentation's calls into Pizco, the
# example app, the Kotlin standard library, kotlinx.coroutines, kotlinx.serialization, Arrow and
# androidx.tracing all land on this APK's copies. Below are exactly the classes and members the
# instrumentation APK references across that boundary, each class named, each member named; a type
# the instrumentation extends or implements keeps all its members, because the app calls them on
# the instrumentation's objects. There is no package-wide rule.
#
# The kept classes and members are neither shrunk nor obfuscated, and R8 does not optimise them
# away. The effect reaches beyond them: a kept member is also not inlined where the app's own code
# calls it, and several kept members are Kotlin intrinsics every suspend function and call site in
# the app uses (`ResultKt.throwOnFailure`, `getCOROUTINE_SUSPENDED`, `Boxing`, `Intrinsics.areEqual`),
# so the app's core code is compiled differently too, not only the kept classes. A kept class also
# keeps the classes between it and the member it declares (Kotlin multi-file facade parts, R-498).
# A figure from this build is therefore a release-configuration figure with this boundary kept,
# never unrestricted R8 output.
#
# The member list below is generated, not written by hand:
#     python3 examples/android/perf/boundary.py rules \
#       examples/android/perf/build/outputs/apk/benchmark/perf-benchmark.apk \
#       examples/android/app/build/outputs/apk/benchmark/app-benchmark.apk \
#       examples/android/app/build/outputs/mapping/benchmark/mapping.txt
# and examples/android/build.sh fails, through `boundary.py check`, if any reference of the
# instrumentation APK does not resolve in the app APK.

-printseeds build/outputs/r8-benchmark/seeds.txt
-printconfiguration build/outputs/r8-benchmark/configuration.txt

-keep class androidx.tracing.Trace {
    void beginSection(java.lang.String);
    void endSection();
    void forceEnableAppTracing();
}
-keep class arrow.core.Either$Left {
    <init>(java.lang.Object);
    java.lang.Object getValue();
}
-keep class arrow.core.Either$Right {
    <init>(java.lang.Object);
    java.lang.Object getValue();
}
-keep class arrow.core.NonFatalOrThrowKt {
    java.lang.Throwable nonFatalOrThrow(java.lang.Throwable);
}
-keep class arrow.core.raise.DefaultRaise {
    <init>(boolean);
    boolean complete();
}
-keep class arrow.core.raise.Raise {
    java.lang.Void raise(java.lang.Object);
}
-keep class arrow.core.raise.RaiseKt {
    java.lang.Object raisedOrRethrow(java.util.concurrent.CancellationException,arrow.core.raise.DefaultRaise);
}
-keep class arrow.core.raise.context.RaiseContextualKt {
    java.lang.Void raise(arrow.core.raise.Raise,java.lang.Object);
}
-keep class es.wiyarmir.pizco.ActionId {
    boolean equals-impl0(java.lang.String,java.lang.String);
    int hashCode-impl(java.lang.String);
    java.lang.String constructor-impl(java.lang.String);
    java.lang.String toString-impl(java.lang.String);
}
-keep class es.wiyarmir.pizco.ActionRequest {
    <init>(java.lang.String,java.lang.String,kotlinx.serialization.json.JsonObject,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.Message$User {
    <init>(java.lang.String);
}
-keep class es.wiyarmir.pizco.RunId {
    boolean equals-impl0(java.lang.String,java.lang.String);
    int hashCode-impl(java.lang.String);
    java.lang.String toString-impl(java.lang.String);
}
-keep class es.wiyarmir.pizco.SessionId {
    java.lang.String constructor-impl(java.lang.String);
}
-keep class es.wiyarmir.pizco.budget.Budgets {
    <init>(int,int,int,long,int,int,java.lang.Integer,long,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.budget.EpochClock { *; }
-keep class es.wiyarmir.pizco.example.domain.ShoppingList {
    es.wiyarmir.pizco.example.domain.ShoppingList$Companion Companion;
}
-keep class es.wiyarmir.pizco.example.domain.ShoppingList$Companion {
    java.lang.Object open(java.io.File,kotlinx.coroutines.CoroutineDispatcher,kotlin.coroutines.Continuation);
}
-keep class es.wiyarmir.pizco.example.domain.ToolHooks {
    es.wiyarmir.pizco.example.domain.ToolHooks$Companion Companion;
}
-keep class es.wiyarmir.pizco.example.domain.ToolHooks$Companion {
    es.wiyarmir.pizco.example.domain.ToolHooks getNONE();
}
-keep class es.wiyarmir.pizco.example.session.SessionOwnerKt {
    es.wiyarmir.pizco.tool.ToolRegistry shoppingTools(es.wiyarmir.pizco.example.domain.ShoppingList,es.wiyarmir.pizco.example.domain.ToolHooks);
}
-keep class es.wiyarmir.pizco.example.store.FileSessionStore {
    <init>(java.io.File,kotlinx.coroutines.CoroutineDispatcher,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.model.FinishReason {
    es.wiyarmir.pizco.model.FinishReason ASK_USER;
    es.wiyarmir.pizco.model.FinishReason LENGTH;
    es.wiyarmir.pizco.model.FinishReason STOP;
    es.wiyarmir.pizco.model.FinishReason TOOL_CALLS;
}
-keep class es.wiyarmir.pizco.model.GenerationLimits {
    <init>(java.lang.Integer,kotlin.time.Duration,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.model.ModelAdapter { *; }
-keep class es.wiyarmir.pizco.model.ModelCapabilities {
    <init>(boolean,boolean,es.wiyarmir.pizco.model.ImageInput,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.model.ModelEvent
-keep class es.wiyarmir.pizco.model.ModelEvent$Complete {
    <init>(es.wiyarmir.pizco.model.ModelResponse);
    es.wiyarmir.pizco.model.ModelResponse getResponse();
}
-keep class es.wiyarmir.pizco.model.ModelEvent$Failed {
    <init>(es.wiyarmir.pizco.model.ModelFailure);
    es.wiyarmir.pizco.model.ModelFailure getFailure();
}
-keep class es.wiyarmir.pizco.model.ModelEvent$TextDelta {
    <init>(java.lang.String);
}
-keep class es.wiyarmir.pizco.model.ModelFailure {
    <init>(java.lang.String,java.lang.String,boolean,java.lang.Throwable,int,kotlin.jvm.internal.DefaultConstructorMarker);
    int hashCode();
    java.lang.String getCode();
}
-keep class es.wiyarmir.pizco.model.ModelIdentity {
    <init>(java.lang.String);
}
-keep class es.wiyarmir.pizco.model.ModelRequest {
    <init>(java.lang.String,java.util.List,java.util.List,es.wiyarmir.pizco.model.GenerationLimits,java.lang.String,java.util.Map,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.model.ModelResponse {
    <init>(java.lang.String,java.util.List,es.wiyarmir.pizco.model.FinishReason,es.wiyarmir.pizco.model.Usage,int,kotlin.jvm.internal.DefaultConstructorMarker);
    es.wiyarmir.pizco.model.FinishReason getFinishReason();
    int hashCode();
}
-keep class es.wiyarmir.pizco.model.llama.LlamaAdapter {
    es.wiyarmir.pizco.model.llama.LlamaDiagnostics getDiagnostics();
    kotlinx.coroutines.flow.Flow generate(es.wiyarmir.pizco.model.ModelRequest);
}
-keep class es.wiyarmir.pizco.model.llama.LlamaConfig {
    <init>(java.lang.String,int,int,int,int,es.wiyarmir.pizco.model.llama.LlamaSampling,java.lang.String,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.model.llama.LlamaDiagnostics {
    es.wiyarmir.pizco.model.llama.LlamaDiagnostics$GenerationStats getLastGeneration();
}
-keep class es.wiyarmir.pizco.model.llama.LlamaDiagnostics$GenerationStats {
    boolean getCancelled();
    int getPromptTokens();
    int getTokensGenerated();
    java.lang.Long getDecodeNanos();
    java.lang.Long getFirstTokenNanos();
}
-keep class es.wiyarmir.pizco.model.llama.LlamaEngine {
    es.wiyarmir.pizco.model.llama.LlamaAdapter adapter$default(es.wiyarmir.pizco.model.llama.LlamaEngine,boolean,es.wiyarmir.pizco.model.llama.LlamaSampling,int,java.lang.Object);
    es.wiyarmir.pizco.model.llama.LlamaEngine$Companion Companion;
    java.lang.Object close(kotlin.coroutines.Continuation);
}
-keep class es.wiyarmir.pizco.model.llama.LlamaEngine$Companion {
    java.lang.Object load(es.wiyarmir.pizco.model.llama.LlamaConfig,kotlin.coroutines.Continuation);
}
-keep class es.wiyarmir.pizco.runtime.EventSink { *; }
-keep class es.wiyarmir.pizco.runtime.RunEvent
-keep class es.wiyarmir.pizco.runtime.RunResult
-keep class es.wiyarmir.pizco.runtime.RunResult$Completed
-keep class es.wiyarmir.pizco.runtime.Session {
    <init>(java.lang.String,es.wiyarmir.pizco.runtime.SessionConfig,kotlin.jvm.internal.DefaultConstructorMarker);
    java.lang.Object send$default(es.wiyarmir.pizco.runtime.Session,java.lang.String,es.wiyarmir.pizco.runtime.EventSink,kotlin.coroutines.Continuation,int,java.lang.Object);
}
-keep class es.wiyarmir.pizco.runtime.SessionConfig {
    <init>(es.wiyarmir.pizco.model.ModelAdapter,es.wiyarmir.pizco.tool.ToolRegistry,java.lang.String,es.wiyarmir.pizco.policy.ExecutionPolicy,es.wiyarmir.pizco.session.SessionStore,es.wiyarmir.pizco.session.ContextSelector,es.wiyarmir.pizco.budget.Budgets,boolean,es.wiyarmir.pizco.IdGenerator,kotlin.time.TimeSource,es.wiyarmir.pizco.budget.EpochClock,int,es.wiyarmir.pizco.ImageSource,es.wiyarmir.pizco.ImageLimits,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.schema.Schema$Int {
    <init>(java.lang.String,java.lang.Long,java.lang.Long,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.schema.Schema$Obj {
    <init>(java.util.Map,java.util.Set,java.lang.String,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.schema.Schema$Str {
    <init>(java.lang.String,java.util.List,java.lang.Integer,java.lang.Integer,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.session.InMemorySessionStore {
    <init>();
}
-keep class es.wiyarmir.pizco.session.SessionState
-keep class es.wiyarmir.pizco.session.SessionStore { *; }
-keep class es.wiyarmir.pizco.session.StoreFailure
-keep class es.wiyarmir.pizco.session.StoreFailure$Io {
    <init>(java.lang.String,java.lang.Throwable,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.session.Versioned
-keep class es.wiyarmir.pizco.tool.Tool { *; }
-keep class es.wiyarmir.pizco.tool.ToolContext {
    java.lang.String getActionId-eMYRUW4();
    java.lang.String getRunId-Jyxx9D4();
}
-keep class es.wiyarmir.pizco.tool.ToolFailure$Failure {
    <init>(java.lang.String,java.lang.String,es.wiyarmir.pizco.RetryHint,int,kotlin.jvm.internal.DefaultConstructorMarker);
}
-keep class es.wiyarmir.pizco.tool.ToolKind {
    es.wiyarmir.pizco.tool.ToolKind READ;
    es.wiyarmir.pizco.tool.ToolKind WRITE;
}
-keep class es.wiyarmir.pizco.tool.ToolRegistry {
    es.wiyarmir.pizco.tool.ToolRegistry$Companion Companion;
    java.util.List specs(java.util.Set);
    java.util.Set getNames();
}
-keep class es.wiyarmir.pizco.tool.ToolRegistry$Builder {
    es.wiyarmir.pizco.tool.ToolRegistry$Builder add(es.wiyarmir.pizco.tool.Tool);
}
-keep class es.wiyarmir.pizco.tool.ToolRegistry$Companion {
    es.wiyarmir.pizco.tool.ToolRegistry build(kotlin.jvm.functions.Function1);
}
-keep class es.wiyarmir.pizco.tool.ValidationResult
-keep class es.wiyarmir.pizco.tool.ValidationResult$Valid {
    es.wiyarmir.pizco.tool.ValidationResult$Valid INSTANCE;
}
-keep class kotlin.KotlinNothingValueException {
    <init>();
}
-keep class kotlin.Lazy {
    java.lang.Object getValue();
}
-keep class kotlin.LazyKt
-keep class kotlin.LazyKt__LazyJVMKt {
    kotlin.Lazy lazy(kotlin.LazyThreadSafetyMode,kotlin.jvm.functions.Function0);
    kotlin.Lazy lazy(kotlin.jvm.functions.Function0);
}
-keep class kotlin.LazyThreadSafetyMode {
    kotlin.LazyThreadSafetyMode PUBLICATION;
}
-keep class kotlin.NoWhenBranchMatchedException {
    <init>();
}
-keep class kotlin.Pair {
    java.lang.Object getFirst();
    java.lang.Object getSecond();
}
-keep class kotlin.ResultKt {
    void throwOnFailure(java.lang.Object);
}
-keep class kotlin.TuplesKt {
    kotlin.Pair to(java.lang.Object,java.lang.Object);
}
-keep class kotlin.Unit {
    kotlin.Unit INSTANCE;
}
-keep class kotlin.collections.ArraysKt
-keep class kotlin.collections.ArraysKt___ArraysKt {
    java.lang.Object firstOrNull(java.lang.Object[]);
    java.lang.String joinToString$default(byte[],java.lang.CharSequence,java.lang.CharSequence,java.lang.CharSequence,int,java.lang.CharSequence,kotlin.jvm.functions.Function1,int,java.lang.Object);
    java.util.List toList(java.lang.Object[]);
}
-keep class kotlin.collections.CollectionsKt
-keep class kotlin.collections.CollectionsKt__CollectionsJVMKt {
    java.util.List listOf(java.lang.Object);
}
-keep class kotlin.collections.CollectionsKt__CollectionsKt {
    java.util.List emptyList();
    void throwCountOverflow();
}
-keep class kotlin.collections.CollectionsKt__IterablesKt
-keep class kotlin.collections.CollectionsKt__IteratorsJVMKt
-keep class kotlin.collections.CollectionsKt__IteratorsKt
-keep class kotlin.collections.CollectionsKt__MutableCollectionsJVMKt
-keep class kotlin.collections.CollectionsKt__MutableCollectionsKt
-keep class kotlin.collections.CollectionsKt__ReversedViewsKt
-keep class kotlin.collections.CollectionsKt___CollectionsJvmKt
-keep class kotlin.collections.CollectionsKt___CollectionsKt {
    java.lang.Comparable minOrNull(java.lang.Iterable);
    java.util.List plus(java.util.Collection,java.lang.Object);
}
-keep class kotlin.collections.MapsKt
-keep class kotlin.collections.MapsKt__MapsJVMKt {
    java.util.Map mapOf(kotlin.Pair);
}
-keep class kotlin.collections.MapsKt__MapsKt {
    java.util.Map emptyMap();
    java.util.Map mapOf(kotlin.Pair[]);
    java.util.Map mutableMapOf(kotlin.Pair[]);
}
-keep class kotlin.coroutines.Continuation
-keep class kotlin.coroutines.intrinsics.IntrinsicsKt
-keep class kotlin.coroutines.intrinsics.IntrinsicsKt__IntrinsicsKt {
    java.lang.Object getCOROUTINE_SUSPENDED();
}
-keep class kotlin.coroutines.jvm.internal.Boxing {
    java.lang.Double boxDouble(double);
    java.lang.Integer boxInt(int);
    java.lang.Long boxLong(long);
}
-keep class kotlin.coroutines.jvm.internal.ContinuationImpl { *; }
-keep class kotlin.coroutines.jvm.internal.SpillingKt {
    java.lang.Object nullOutSpilledVariable(java.lang.Object);
}
-keep class kotlin.coroutines.jvm.internal.SuspendLambda { *; }
-keep class kotlin.enums.EnumEntriesKt {
    kotlin.enums.EnumEntries enumEntries(java.lang.Enum[]);
}
-keep class kotlin.io.ByteStreamsKt {
    byte[] readBytes(java.io.InputStream);
}
-keep class kotlin.io.CloseableKt {
    void closeFinally(java.io.Closeable,java.lang.Throwable);
}
-keep class kotlin.io.FilesKt
-keep class kotlin.io.FilesKt__FileReadWriteKt {
    java.util.List readLines$default(java.io.File,java.nio.charset.Charset,int,java.lang.Object);
    void writeText$default(java.io.File,java.lang.String,java.nio.charset.Charset,int,java.lang.Object);
}
-keep class kotlin.io.FilesKt__FileTreeWalkKt
-keep class kotlin.io.FilesKt__UtilsKt {
    boolean deleteRecursively(java.io.File);
}
-keep class kotlin.jvm.functions.Function0 { *; }
-keep class kotlin.jvm.functions.Function1 { *; }
-keep class kotlin.jvm.functions.Function2 { *; }
-keep class kotlin.jvm.functions.Function4 { *; }
-keep class kotlin.jvm.internal.Intrinsics {
    boolean areEqual(java.lang.Object,java.lang.Object);
    void reifiedOperationMarker(int,java.lang.String);
}
-keep class kotlin.jvm.internal.Lambda { *; }
-keep class kotlin.jvm.internal.Ref$LongRef {
    <init>();
    long element;
}
-keep class kotlin.jvm.internal.Ref$ObjectRef {
    <init>();
    java.lang.Object element;
}
-keep class kotlin.text.StringsKt
-keep class kotlin.text.StringsKt__StringNumberConversionsKt {
    java.lang.Integer toIntOrNull(java.lang.String);
    java.lang.Long toLongOrNull(java.lang.String);
}
-keep class kotlin.text.StringsKt__StringsJVMKt {
    boolean endsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    boolean startsWith$default(java.lang.String,java.lang.String,boolean,int,java.lang.Object);
    java.lang.String decodeToString(byte[]);
}
-keep class kotlin.text.StringsKt__StringsKt {
    boolean isBlank(java.lang.CharSequence);
    java.lang.CharSequence trim(java.lang.CharSequence);
    java.lang.String removePrefix(java.lang.String,java.lang.CharSequence);
    java.lang.String removeSuffix(java.lang.String,java.lang.CharSequence);
}
-keep class kotlin.time.Duration {
    boolean equals-impl0(long,long);
    int hashCode-impl(long);
    java.lang.String toString-impl(long);
    kotlin.time.Duration$Companion Companion;
    long getInWholeMilliseconds-impl(long);
}
-keep class kotlin.time.Duration$Companion {
    long getZERO-UwyO8pc();
}
-keep class kotlinx.coroutines.BuildersKt {
    java.lang.Object runBlockingK$default(kotlin.coroutines.CoroutineContext,kotlin.jvm.functions.Function2,int,java.lang.Object);
    kotlinx.coroutines.Job launch$default(kotlinx.coroutines.CoroutineScope,kotlin.coroutines.CoroutineContext,kotlinx.coroutines.CoroutineStart,kotlin.jvm.functions.Function2,int,java.lang.Object);
}
-keep class kotlinx.coroutines.CompletableDeferred {
    boolean complete(java.lang.Object);
    java.lang.Object await(kotlin.coroutines.Continuation);
}
-keep class kotlinx.coroutines.CompletableDeferredKt {
    kotlinx.coroutines.CompletableDeferred CompletableDeferred$default(kotlinx.coroutines.Job,int,java.lang.Object);
}
-keep class kotlinx.coroutines.CoroutineScope
-keep class kotlinx.coroutines.CoroutineScopeKt {
    boolean isActive(kotlinx.coroutines.CoroutineScope);
}
-keep class kotlinx.coroutines.DelayKt {
    java.lang.Object awaitCancellation(kotlin.coroutines.Continuation);
    java.lang.Object delay(long,kotlin.coroutines.Continuation);
    java.lang.Object delay-VtjQ1oo(long,kotlin.coroutines.Continuation);
}
-keep class kotlinx.coroutines.Dispatchers {
    kotlinx.coroutines.CoroutineDispatcher getDefault();
    kotlinx.coroutines.CoroutineDispatcher getIO();
}
-keep class kotlinx.coroutines.Job {
    java.lang.Object join(kotlin.coroutines.Continuation);
    void cancel$default(kotlinx.coroutines.Job,java.util.concurrent.CancellationException,int,java.lang.Object);
}
-keep class kotlinx.coroutines.flow.Flow {
    java.lang.Object collect(kotlinx.coroutines.flow.FlowCollector,kotlin.coroutines.Continuation);
}
-keep class kotlinx.coroutines.flow.FlowCollector { *; }
-keep class kotlinx.coroutines.flow.FlowKt {
    java.lang.Object toList$default(kotlinx.coroutines.flow.Flow,java.util.List,kotlin.coroutines.Continuation,int,java.lang.Object);
    kotlinx.coroutines.flow.Flow flow(kotlin.jvm.functions.Function2);
}
-keep class kotlinx.coroutines.sync.Mutex {
    java.lang.Object lock(java.lang.Object,kotlin.coroutines.Continuation);
    void unlock(java.lang.Object);
}
-keep class kotlinx.coroutines.sync.MutexKt {
    kotlinx.coroutines.sync.Mutex Mutex$default(boolean,int,java.lang.Object);
}
-keep class kotlinx.serialization.DeserializationStrategy
-keep class kotlinx.serialization.KSerializer
-keep class kotlinx.serialization.SerializationStrategy
-keep class kotlinx.serialization.UnknownFieldException {
    <init>(int);
}
-keep class kotlinx.serialization.encoding.CompositeDecoder {
    boolean decodeBooleanElement(kotlinx.serialization.descriptors.SerialDescriptor,int);
    boolean decodeSequentially();
    int decodeElementIndex(kotlinx.serialization.descriptors.SerialDescriptor);
    int decodeIntElement(kotlinx.serialization.descriptors.SerialDescriptor,int);
    java.lang.Object decodeSerializableElement(kotlinx.serialization.descriptors.SerialDescriptor,int,kotlinx.serialization.DeserializationStrategy,java.lang.Object);
    java.lang.String decodeStringElement(kotlinx.serialization.descriptors.SerialDescriptor,int);
    void endStructure(kotlinx.serialization.descriptors.SerialDescriptor);
}
-keep class kotlinx.serialization.encoding.CompositeEncoder {
    boolean shouldEncodeElementDefault(kotlinx.serialization.descriptors.SerialDescriptor,int);
    void encodeBooleanElement(kotlinx.serialization.descriptors.SerialDescriptor,int,boolean);
    void encodeIntElement(kotlinx.serialization.descriptors.SerialDescriptor,int,int);
    void encodeSerializableElement(kotlinx.serialization.descriptors.SerialDescriptor,int,kotlinx.serialization.SerializationStrategy,java.lang.Object);
    void encodeStringElement(kotlinx.serialization.descriptors.SerialDescriptor,int,java.lang.String);
    void endStructure(kotlinx.serialization.descriptors.SerialDescriptor);
}
-keep class kotlinx.serialization.encoding.Decoder {
    kotlinx.serialization.encoding.CompositeDecoder beginStructure(kotlinx.serialization.descriptors.SerialDescriptor);
}
-keep class kotlinx.serialization.encoding.Encoder {
    kotlinx.serialization.encoding.CompositeEncoder beginStructure(kotlinx.serialization.descriptors.SerialDescriptor);
}
-keep class kotlinx.serialization.internal.BooleanSerializer {
    kotlinx.serialization.internal.BooleanSerializer INSTANCE;
}
-keep class kotlinx.serialization.internal.DoubleSerializer {
    kotlinx.serialization.internal.DoubleSerializer INSTANCE;
}
-keep class kotlinx.serialization.internal.GeneratedSerializer { *; }
-keep class kotlinx.serialization.internal.IntSerializer {
    kotlinx.serialization.internal.IntSerializer INSTANCE;
}
-keep class kotlinx.serialization.internal.LinkedHashMapSerializer {
    <init>(kotlinx.serialization.KSerializer,kotlinx.serialization.KSerializer);
}
-keep class kotlinx.serialization.internal.PluginExceptionsKt {
    void throwMissingFieldException(int,int,kotlinx.serialization.descriptors.SerialDescriptor);
}
-keep class kotlinx.serialization.internal.PluginGeneratedSerialDescriptor {
    <init>(java.lang.String,kotlinx.serialization.internal.GeneratedSerializer,int);
    void addElement(java.lang.String,boolean);
}
-keep class kotlinx.serialization.internal.StringSerializer {
    kotlinx.serialization.internal.StringSerializer INSTANCE;
}
-keep class kotlinx.serialization.json.Json {
    java.lang.String encodeToString(kotlinx.serialization.SerializationStrategy,java.lang.Object);
}
-keep class kotlinx.serialization.json.JsonBuilder {
    void setEncodeDefaults(boolean);
}
-keep class kotlinx.serialization.json.JsonElementBuildersKt {
    kotlinx.serialization.json.JsonElement put(kotlinx.serialization.json.JsonObjectBuilder,java.lang.String,java.lang.Number);
    kotlinx.serialization.json.JsonElement put(kotlinx.serialization.json.JsonObjectBuilder,java.lang.String,java.lang.String);
}
-keep class kotlinx.serialization.json.JsonKt {
    kotlinx.serialization.json.Json Json$default(kotlinx.serialization.json.Json,kotlin.jvm.functions.Function1,int,java.lang.Object);
}
-keep class kotlinx.serialization.json.JsonObject {
    <init>(java.util.Map);
    kotlinx.serialization.json.JsonObject$Companion Companion;
}
-keep class kotlinx.serialization.json.JsonObject$Companion {
    kotlinx.serialization.KSerializer serializer();
}
-keep class kotlinx.serialization.json.JsonObjectBuilder {
    <init>();
    kotlinx.serialization.json.JsonObject build();
}
