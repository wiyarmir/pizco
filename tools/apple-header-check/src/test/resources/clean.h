#import <Foundation/NSArray.h>
#import <Foundation/NSDictionary.h>
#import <Foundation/NSError.h>
#import <Foundation/NSObject.h>
#import <Foundation/NSSet.h>
#import <Foundation/NSString.h>
#import <Foundation/NSValue.h>

@class PizcoActionToDecide, PizcoAdapterOutcome, PizcoAdapters, PizcoBudgetUsage, PizcoBudgets, PizcoConfirmationDecision, PizcoConfirmationDecisionKind, PizcoCreateError, PizcoCreateErrorKind, PizcoCreateOutcome, PizcoEvent, PizcoEventKind, PizcoKotlinArray<T>, PizcoKotlinEnum<E>, PizcoKotlinEnumCompanion, PizcoKotlinException, PizcoKotlinIllegalStateException, PizcoKotlinRuntimeException, PizcoKotlinThrowable, PizcoModelAdapterHandle, PizcoOpenHandle, PizcoOpenOutcome, PizcoOpenOutcomeKind, PizcoPendingConfirmation, PizcoPizco, PizcoPolicyOutcomeKind, PizcoReconcileHandle, PizcoReconcileOutcome, PizcoReconcileOutcomeKind, PizcoRecoveryRequest, PizcoRecoveryResolution, PizcoRecoveryResolutionKind, PizcoRegistrationError, PizcoRegistrationOutcome, PizcoRetryHint, PizcoRunFailure, PizcoRunHandle, PizcoRunOutcome, PizcoRunOutcomeKind, PizcoRunSummaryRecord, PizcoSessionConfig, PizcoSessionHandle, PizcoSessionSnapshot, PizcoStoreError, PizcoStoreErrorKind, PizcoSubscription, PizcoToolBinding, PizcoToolContext, PizcoToolDefinition, PizcoToolKind, PizcoToolRegistryHandle, PizcoToolRegistryHandleCompanion, PizcoToolResultKind, PizcoUnresolvedAction, PizcoValidationOutcome;

@protocol PizcoCasCompletion, PizcoDecisionCompletion, PizcoEmitAck, PizcoEventSink, PizcoHostCancelToken, PizcoKotlinComparable, PizcoKotlinIterator, PizcoLoadCompletion, PizcoModelAdapterHandler, PizcoModelEmitter, PizcoPolicyHandler, PizcoSessionStoreHandler, PizcoSnapshotObserver, PizcoToolCompletion, PizcoToolHandler;

NS_ASSUME_NONNULL_BEGIN
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wunknown-warning-option"
#pragma clang diagnostic ignored "-Wincompatible-property-type"
#pragma clang diagnostic ignored "-Wnullability"

#pragma push_macro("_Nullable_result")
#if !__has_feature(nullability_nullable_result)
#undef _Nullable_result
#define _Nullable_result _Nullable
#endif

__attribute__((swift_name("KotlinBase")))
@interface PizcoBase : NSObject
- (instancetype)init __attribute__((unavailable));
+ (instancetype)new __attribute__((unavailable));
+ (void)initialize __attribute__((objc_requires_super));
@end

@interface PizcoBase (PizcoBaseCopying) <NSCopying>
@end

__attribute__((swift_name("KotlinMutableSet")))
@interface PizcoMutableSet<ObjectType> : NSMutableSet<ObjectType>
@end

__attribute__((swift_name("KotlinMutableDictionary")))
@interface PizcoMutableDictionary<KeyType, ObjectType> : NSMutableDictionary<KeyType, ObjectType>
@end

@interface NSError (NSErrorPizcoKotlinException)
@property (readonly) id _Nullable kotlinException;
@end

__attribute__((swift_name("KotlinNumber")))
@interface PizcoNumber : NSNumber
- (instancetype)initWithChar:(char)value __attribute__((unavailable));
- (instancetype)initWithUnsignedChar:(unsigned char)value __attribute__((unavailable));
- (instancetype)initWithShort:(short)value __attribute__((unavailable));
- (instancetype)initWithUnsignedShort:(unsigned short)value __attribute__((unavailable));
- (instancetype)initWithInt:(int)value __attribute__((unavailable));
- (instancetype)initWithUnsignedInt:(unsigned int)value __attribute__((unavailable));
- (instancetype)initWithLong:(long)value __attribute__((unavailable));
- (instancetype)initWithUnsignedLong:(unsigned long)value __attribute__((unavailable));
- (instancetype)initWithLongLong:(long long)value __attribute__((unavailable));
- (instancetype)initWithUnsignedLongLong:(unsigned long long)value __attribute__((unavailable));
- (instancetype)initWithFloat:(float)value __attribute__((unavailable));
- (instancetype)initWithDouble:(double)value __attribute__((unavailable));
- (instancetype)initWithBool:(BOOL)value __attribute__((unavailable));
- (instancetype)initWithInteger:(NSInteger)value __attribute__((unavailable));
- (instancetype)initWithUnsignedInteger:(NSUInteger)value __attribute__((unavailable));
+ (instancetype)numberWithChar:(char)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedChar:(unsigned char)value __attribute__((unavailable));
+ (instancetype)numberWithShort:(short)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedShort:(unsigned short)value __attribute__((unavailable));
+ (instancetype)numberWithInt:(int)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedInt:(unsigned int)value __attribute__((unavailable));
+ (instancetype)numberWithLong:(long)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedLong:(unsigned long)value __attribute__((unavailable));
+ (instancetype)numberWithLongLong:(long long)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedLongLong:(unsigned long long)value __attribute__((unavailable));
+ (instancetype)numberWithFloat:(float)value __attribute__((unavailable));
+ (instancetype)numberWithDouble:(double)value __attribute__((unavailable));
+ (instancetype)numberWithBool:(BOOL)value __attribute__((unavailable));
+ (instancetype)numberWithInteger:(NSInteger)value __attribute__((unavailable));
+ (instancetype)numberWithUnsignedInteger:(NSUInteger)value __attribute__((unavailable));
@end

__attribute__((swift_name("KotlinByte")))
@interface PizcoByte : PizcoNumber
- (instancetype)initWithChar:(char)value;
+ (instancetype)numberWithChar:(char)value;
@end

__attribute__((swift_name("KotlinUByte")))
@interface PizcoUByte : PizcoNumber
- (instancetype)initWithUnsignedChar:(unsigned char)value;
+ (instancetype)numberWithUnsignedChar:(unsigned char)value;
@end

__attribute__((swift_name("KotlinShort")))
@interface PizcoShort : PizcoNumber
- (instancetype)initWithShort:(short)value;
+ (instancetype)numberWithShort:(short)value;
@end

__attribute__((swift_name("KotlinUShort")))
@interface PizcoUShort : PizcoNumber
- (instancetype)initWithUnsignedShort:(unsigned short)value;
+ (instancetype)numberWithUnsignedShort:(unsigned short)value;
@end

__attribute__((swift_name("KotlinInt")))
@interface PizcoInt : PizcoNumber
- (instancetype)initWithInt:(int)value;
+ (instancetype)numberWithInt:(int)value;
@end

__attribute__((swift_name("KotlinUInt")))
@interface PizcoUInt : PizcoNumber
- (instancetype)initWithUnsignedInt:(unsigned int)value;
+ (instancetype)numberWithUnsignedInt:(unsigned int)value;
@end

__attribute__((swift_name("KotlinLong")))
@interface PizcoLong : PizcoNumber
- (instancetype)initWithLongLong:(long long)value;
+ (instancetype)numberWithLongLong:(long long)value;
@end

__attribute__((swift_name("KotlinULong")))
@interface PizcoULong : PizcoNumber
- (instancetype)initWithUnsignedLongLong:(unsigned long long)value;
+ (instancetype)numberWithUnsignedLongLong:(unsigned long long)value;
@end

__attribute__((swift_name("KotlinFloat")))
@interface PizcoFloat : PizcoNumber
- (instancetype)initWithFloat:(float)value;
+ (instancetype)numberWithFloat:(float)value;
@end

__attribute__((swift_name("KotlinDouble")))
@interface PizcoDouble : PizcoNumber
- (instancetype)initWithDouble:(double)value;
+ (instancetype)numberWithDouble:(double)value;
@end

__attribute__((swift_name("KotlinBoolean")))
@interface PizcoBoolean : PizcoNumber
- (instancetype)initWithBool:(BOOL)value;
+ (instancetype)numberWithBool:(BOOL)value;
@end


/**
 * The action a [PolicyHandler] is asked about (spec §2.6).
 *
 * [argumentsJson] is the canonical (key-sorted, whitespace-free) rendering of the arguments core
 * already validated against the tool's schema. [kind] and [operationKey] come from the registry,
 * not from core's `ValidatedAction`, which carries neither.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ActionToDecide")))
@interface PizcoActionToDecide : PizcoBase
- (instancetype)initWithToolName:(NSString *)toolName toolVersion:(int32_t)toolVersion kind:(PizcoToolKind *)kind argumentsJson:(NSString *)argumentsJson operationKey:(NSString * _Nullable)operationKey __attribute__((swift_name("init(toolName:toolVersion:kind:argumentsJson:operationKey:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *argumentsJson __attribute__((swift_name("argumentsJson")));
@property (readonly) PizcoToolKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString * _Nullable operationKey __attribute__((swift_name("operationKey")));
@property (readonly) NSString *toolName __attribute__((swift_name("toolName")));
@property (readonly) int32_t toolVersion __attribute__((swift_name("toolVersion")));
@end


/**
 * Exactly one of [handle] and [error] is present. [error] is a human-readable reason the adapter
 * could not be built; a rejected call built nothing, so there is nothing to close.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("AdapterOutcome")))
@interface PizcoAdapterOutcome : PizcoBase
- (instancetype)initWithHandle:(PizcoModelAdapterHandle * _Nullable)handle error:(NSString * _Nullable)error __attribute__((swift_name("init(handle:error:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString * _Nullable error __attribute__((swift_name("error")));
@property (readonly) PizcoModelAdapterHandle * _Nullable handle __attribute__((swift_name("handle")));
@end


/** Constructors for the adapters the facade offers. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("Adapters")))
@interface PizcoAdapters : PizcoBase
+ (instancetype)alloc __attribute__((unavailable));

/** Constructors for the adapters the facade offers. */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
+ (instancetype)adapters __attribute__((swift_name("init()")));
@property (class, readonly, getter=shared) PizcoAdapters *shared __attribute__((swift_name("shared")));

/**
 * An adapter implemented by the host (spec §2.7): a bring-your-own-inference production
 * capability, and what makes a deterministic Swift test double possible without a second
 * framework.
 *
 * [structuredActions] and [streaming] are core's capability flags. [reservedToolNames] are the
 * names the handler uses for itself, if any. The handle owns nothing, so `close()` is a no-op.
 */
- (PizcoModelAdapterHandle *)hostHandler:(id<PizcoModelAdapterHandler>)handler identity:(NSString *)identity structuredActions:(BOOL)structuredActions streaming:(BOOL)streaming reservedToolNames:(NSArray<NSString *> *)reservedToolNames __attribute__((swift_name("host(handler:identity:structuredActions:streaming:reservedToolNames:)")));

/**
 * An OpenAI-compatible chat-completions adapter over Ktor's Darwin engine.
 *
 * The handle owns the HTTP client it creates, and [ModelAdapterHandle.close] closes it. [apiKey]
 * reaches only the request's `Authorization` header: it is never part of [identity], a log line
 * or a `toString`.
 *
 * [baseUrl] and [model] must not be blank. They are validated **before** anything is built, so a
 * blank one is an [AdapterOutcome] with an error and no client, never a Kotlin exception crossing
 * into Swift (which, from a function that is not `@Throws`, terminates the process).
 */
- (PizcoAdapterOutcome *)httpBaseUrl:(NSString *)baseUrl model:(NSString *)model apiKey:(NSString * _Nullable)apiKey temperature:(PizcoDouble * _Nullable)temperature seed:(PizcoInt * _Nullable)seed __attribute__((swift_name("http(baseUrl:model:apiKey:temperature:seed:)")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("BudgetUsage")))
@interface PizcoBudgetUsage : PizcoBase
- (instancetype)initWithTurns:(int32_t)turns toolCalls:(int32_t)toolCalls repairs:(int32_t)repairs elapsedMillis:(int64_t)elapsedMillis __attribute__((swift_name("init(turns:toolCalls:repairs:elapsedMillis:)"))) __attribute__((objc_designated_initializer));
@property (readonly) int64_t elapsedMillis __attribute__((swift_name("elapsedMillis")));
@property (readonly) int32_t repairs __attribute__((swift_name("repairs")));
@property (readonly) int32_t toolCalls __attribute__((swift_name("toolCalls")));
@property (readonly) int32_t turns __attribute__((swift_name("turns")));
@end


/**
 * Core's `Budgets` with the `Duration` fields flattened to milliseconds. Core's `maxOutputTokens`
 * and `cleanupDeadline` are not on the boundary; [toCore] leaves them at their core defaults.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("Budgets")))
@interface PizcoBudgets : PizcoBase
- (instancetype)initWithMaxTurns:(int32_t)maxTurns maxToolCalls:(int32_t)maxToolCalls maxRepairs:(int32_t)maxRepairs wallDeadlineMillis:(int64_t)wallDeadlineMillis maxArgumentBytes:(int32_t)maxArgumentBytes maxToolResultBytes:(int32_t)maxToolResultBytes __attribute__((swift_name("init(maxTurns:maxToolCalls:maxRepairs:wallDeadlineMillis:maxArgumentBytes:maxToolResultBytes:)"))) __attribute__((objc_designated_initializer));
@property (readonly) int32_t maxArgumentBytes __attribute__((swift_name("maxArgumentBytes")));
@property (readonly) int32_t maxRepairs __attribute__((swift_name("maxRepairs")));
@property (readonly) int32_t maxToolCalls __attribute__((swift_name("maxToolCalls")));
@property (readonly) int32_t maxToolResultBytes __attribute__((swift_name("maxToolResultBytes")));
@property (readonly) int32_t maxTurns __attribute__((swift_name("maxTurns")));
@property (readonly) int64_t wallDeadlineMillis __attribute__((swift_name("wallDeadlineMillis")));
@end


/**
 * How a host finishes one [SessionStoreHandler.startCompareAndSet].
 *
 * [stored] must carry the revision the store now holds, which is always the expected revision plus
 * one (`1` on create). Anything else is a store that reordered revisions and is reported as
 * [StoreErrorKind.REVISION_MISMATCH], not silently accepted.
 *
 * [conflict] carries the state the store actually holds when it knows it; both arguments are null
 * when it does not (a create-if-absent that found something it could not read back, say). A
 * `currentStateJson` the facade cannot decode — malformed, or written by another format version —
 * is treated the same way: the failure stays a conflict, with no current state attached, because a
 * conflict the caller cannot see the state of is still a conflict and never an I/O failure.
 */
__attribute__((swift_name("CasCompletion")))
@protocol PizcoCasCompletion
@required
- (void)cancelled __attribute__((swift_name("cancelled()")));
- (void)conflictCurrentRevision:(PizcoLong * _Nullable)currentRevision currentStateJson:(NSString * _Nullable)currentStateJson __attribute__((swift_name("conflict(currentRevision:currentStateJson:)")));
- (void)incompatibleFormatFound:(int32_t)found expected:(int32_t)expected __attribute__((swift_name("incompatibleFormat(found:expected:)")));
- (void)ioMessage:(NSString *)message __attribute__((swift_name("io(message:)")));
- (void)storedNewRevision:(int64_t)newRevision __attribute__((swift_name("stored(newRevision:)")));
@end


/**
 * [reason] is used by [ConfirmationDecisionKind.REJECT] only; null falls back to core's default.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ConfirmationDecision")))
@interface PizcoConfirmationDecision : PizcoBase
- (instancetype)initWithKind:(PizcoConfirmationDecisionKind *)kind actionKey:(NSString *)actionKey reason:(NSString * _Nullable)reason __attribute__((swift_name("init(kind:actionKey:reason:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *actionKey __attribute__((swift_name("actionKey")));
@property (readonly) PizcoConfirmationDecisionKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString * _Nullable reason __attribute__((swift_name("reason")));
@end

__attribute__((swift_name("KotlinComparable")))
@protocol PizcoKotlinComparable
@required
- (int32_t)compareToOther:(id _Nullable)other __attribute__((swift_name("compareTo(other:)")));
@end

__attribute__((swift_name("KotlinEnum")))
@interface PizcoKotlinEnum<E> : PizcoBase <PizcoKotlinComparable>
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer));
@property (class, readonly, getter=companion) PizcoKotlinEnumCompanion *companion __attribute__((swift_name("companion")));
- (int32_t)compareToOther:(E)other __attribute__((swift_name("compareTo(other:)")));
- (BOOL)isEqual:(id _Nullable)other __attribute__((swift_name("isEqual(_:)")));
- (NSUInteger)hash __attribute__((swift_name("hash()")));
- (NSString *)description __attribute__((swift_name("description()")));
@property (readonly) NSString *name __attribute__((swift_name("name")));
@property (readonly) int32_t ordinal __attribute__((swift_name("ordinal")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ConfirmationDecisionKind")))
@interface PizcoConfirmationDecisionKind : PizcoKotlinEnum<PizcoConfirmationDecisionKind *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoConfirmationDecisionKind *approve __attribute__((swift_name("approve")));
@property (class, readonly) PizcoConfirmationDecisionKind *reject __attribute__((swift_name("reject")));
+ (PizcoKotlinArray<PizcoConfirmationDecisionKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoConfirmationDecisionKind *> *entries __attribute__((swift_name("entries")));
@end


/** [toolName] is set only by [CreateErrorKind.RESERVED_TOOL_NAME] and names the offending tool. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("CreateError")))
@interface PizcoCreateError : PizcoBase
- (instancetype)initWithKind:(PizcoCreateErrorKind *)kind message:(NSString *)message toolName:(NSString * _Nullable)toolName __attribute__((swift_name("init(kind:message:toolName:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoCreateErrorKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString *message __attribute__((swift_name("message")));
@property (readonly) NSString * _Nullable toolName __attribute__((swift_name("toolName")));
@end


/** Why a session could not be created. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("CreateErrorKind")))
@interface PizcoCreateErrorKind : PizcoKotlinEnum<PizcoCreateErrorKind *>
+ (instancetype)alloc __attribute__((unavailable));

/** Why a session could not be created. */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoCreateErrorKind *reservedToolName __attribute__((swift_name("reservedToolName")));
@property (class, readonly) PizcoCreateErrorKind *invalidConfig __attribute__((swift_name("invalidConfig")));
+ (PizcoKotlinArray<PizcoCreateErrorKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoCreateErrorKind *> *entries __attribute__((swift_name("entries")));
@end


/** Exactly one of [handle] and [error] is present. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("CreateOutcome")))
@interface PizcoCreateOutcome : PizcoBase
- (instancetype)initWithHandle:(PizcoSessionHandle * _Nullable)handle error:(PizcoCreateError * _Nullable)error __attribute__((swift_name("init(handle:error:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoCreateError * _Nullable error __attribute__((swift_name("error")));
@property (readonly) PizcoSessionHandle * _Nullable handle __attribute__((swift_name("handle")));
@end


/**
 * How a host finishes one [PolicyHandler.startDecide]. Exactly one method decides the call; every
 * later invocation is counted as a late completion and otherwise ignored.
 *
 * [requireConfirmation]'s `ttlMillis` is how long the prompt stays answerable; `null` is no expiry.
 * [cancelled] means the host abandoned the decision: the run sees a genuine cancellation.
 */
__attribute__((swift_name("DecisionCompletion")))
@protocol PizcoDecisionCompletion
@required
- (void)allow __attribute__((swift_name("allow()")));
- (void)cancelled __attribute__((swift_name("cancelled()")));
- (void)denyReason:(NSString *)reason __attribute__((swift_name("deny(reason:)")));
- (void)requireConfirmationPrompt:(NSString *)prompt ttlMillis:(PizcoLong * _Nullable)ttlMillis __attribute__((swift_name("requireConfirmation(prompt:ttlMillis:)")));
@end


/**
 * How the facade answers one emission. Exactly one of the two methods is called for every emission,
 * possibly on another thread and possibly long after the emission returned.
 *
 * A producer **must await its acknowledgement before emitting again**: that is the whole of the
 * backpressure protocol. Emitting while an emission is still unacknowledged is refused immediately
 * with [rejected] `"overrun"` and the event is dropped.
 *
 * [rejected] reasons, all of them meaning the event was **not** delivered:
 * - `"overrun"` — another emission was still unacknowledged.
 * - `"after_terminal"` — a terminal event had already been delivered.
 * - `"cancelled"` — the run cancelled this generation.
 * - `"closed"` — the generation is over.
 */
__attribute__((swift_name("EmitAck")))
@protocol PizcoEmitAck
@required
- (void)accepted __attribute__((swift_name("accepted()")));
- (void)rejectedReason:(NSString *)reason __attribute__((swift_name("rejected(reason:)")));
@end


/**
 * One event of one run. Every field but [kind] is optional: each kind fills exactly the fields it
 * has, listed with [EventKind].
 *
 * [runId] is null only on a synthesised [EventKind.RUN_FINISHED] whose outcome carries no run id
 * either — a run cancelled or refused before core assigned one (spec §2.2). Every event core
 * emitted has one.
 *
 * [reason] carries the kind's one free-text field: the allowed tool names (comma separated) for
 * [EventKind.TURN_STARTED], the repair reason, the rejection's `code: message`, the confirmation
 * prompt, and which action a duplicate was folded into.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("Event")))
@interface PizcoEvent : PizcoBase
- (instancetype)initWithKind:(PizcoEventKind *)kind runId:(NSString * _Nullable)runId text:(NSString * _Nullable)text toolName:(NSString * _Nullable)toolName actionId:(NSString * _Nullable)actionId actionKey:(NSString * _Nullable)actionKey argumentsJson:(NSString * _Nullable)argumentsJson reason:(NSString * _Nullable)reason resultJson:(NSString * _Nullable)resultJson outcome:(PizcoRunOutcome * _Nullable)outcome __attribute__((swift_name("init(kind:runId:text:toolName:actionId:actionKey:argumentsJson:reason:resultJson:outcome:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString * _Nullable actionId __attribute__((swift_name("actionId")));
@property (readonly) NSString * _Nullable actionKey __attribute__((swift_name("actionKey")));
@property (readonly) NSString * _Nullable argumentsJson __attribute__((swift_name("argumentsJson")));
@property (readonly) PizcoEventKind *kind __attribute__((swift_name("kind")));
@property (readonly) PizcoRunOutcome * _Nullable outcome __attribute__((swift_name("outcome")));
@property (readonly) NSString * _Nullable reason __attribute__((swift_name("reason")));
@property (readonly) NSString * _Nullable resultJson __attribute__((swift_name("resultJson")));
@property (readonly) NSString * _Nullable runId __attribute__((swift_name("runId")));
@property (readonly) NSString * _Nullable text __attribute__((swift_name("text")));
@property (readonly) NSString * _Nullable toolName __attribute__((swift_name("toolName")));
@end


/**
 * What a run tells its consumer while it is running (spec §2.3).
 *
 * [EventKind.RUN_FINISHED] is never emitted by core: it is **synthesised** by [RunHandle.nextEvent]
 * once the run's terminal outcome is known, and it is the only kind that carries an
 * [Event.outcome]. Everything else is one core `RunEvent`.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("EventKind")))
@interface PizcoEventKind : PizcoKotlinEnum<PizcoEventKind *>
+ (instancetype)alloc __attribute__((unavailable));

/**
 * What a run tells its consumer while it is running (spec §2.3).
 *
 * [EventKind.RUN_FINISHED] is never emitted by core: it is **synthesised** by [RunHandle.nextEvent]
 * once the run's terminal outcome is known, and it is the only kind that carries an
 * [Event.outcome]. Everything else is one core `RunEvent`.
 */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoEventKind *runStarted __attribute__((swift_name("runStarted")));
@property (class, readonly) PizcoEventKind *turnStarted __attribute__((swift_name("turnStarted")));
@property (class, readonly) PizcoEventKind *textDelta __attribute__((swift_name("textDelta")));
@property (class, readonly) PizcoEventKind *assistantMessage __attribute__((swift_name("assistantMessage")));
@property (class, readonly) PizcoEventKind *repairRequested __attribute__((swift_name("repairRequested")));
@property (class, readonly) PizcoEventKind *actionRejected __attribute__((swift_name("actionRejected")));
@property (class, readonly) PizcoEventKind *actionValidated __attribute__((swift_name("actionValidated")));
@property (class, readonly) PizcoEventKind *confirmationRequired __attribute__((swift_name("confirmationRequired")));
@property (class, readonly) PizcoEventKind *actionStarted __attribute__((swift_name("actionStarted")));
@property (class, readonly) PizcoEventKind *actionDeduplicated __attribute__((swift_name("actionDeduplicated")));
@property (class, readonly) PizcoEventKind *actionCompleted __attribute__((swift_name("actionCompleted")));
@property (class, readonly) PizcoEventKind *runFinished __attribute__((swift_name("runFinished")));
+ (PizcoKotlinArray<PizcoEventKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoEventKind *> *entries __attribute__((swift_name("entries")));
@end


/**
 * The push form of event delivery (spec §2.3). A run started with a sink is a **push** run: one
 * drain coroutine calls [onEvent] with one event at a time and waits for it to return, so a slow
 * callback applies backpressure to the run exactly as a slow puller does.
 *
 * A run is either push (a sink was given) or pull ([RunHandle.nextEvent]), never both: on a push
 * run `nextEvent()` returns only the synthesised [EventKind.RUN_FINISHED].
 *
 * [onEvent] never receives [EventKind.RUN_FINISHED]; the terminal outcome comes from
 * [RunHandle.await]. A sink that throws is detached after the first throw — the run continues and
 * `RunOutcome.hostCallbackFailure` names the exception.
 */
__attribute__((swift_name("EventSink")))
@protocol PizcoEventSink
@required
- (void)onEventEvent:(PizcoEvent *)event __attribute__((swift_name("onEvent(event:)")));
@end


/**
 * The host's handle on a call that is still running (spec §2.4). Every host interface method that
 * may take time is start / completion / cancel token, never a bare `suspend` method Swift cannot
 * cancel: [cancel] is what the Kotlin side calls when its coroutine is cancelled.
 *
 * [cancel] is invoked at most once per call and may arrive on any thread. It is advisory: a host
 * that ignores it is bounded by core's own deadline, and a completion arriving after the
 * cancellation is counted (see [LateCompletionCounter]) and otherwise ignored.
 */
__attribute__((swift_name("HostCancelToken")))
@protocol PizcoHostCancelToken
@required
- (void)cancel __attribute__((swift_name("cancel()")));
@end


/**
 * How a host finishes one [SessionStoreHandler.startLoad]. Exactly one method decides the call;
 * every later invocation is counted as a late completion and otherwise ignored.
 *
 * The four failure shapes are deliberately distinct: a missing session, an unreadable medium and a
 * state written by a newer format version are three different things to a host, and none is folded
 * into another.
 */
__attribute__((swift_name("LoadCompletion")))
@protocol PizcoLoadCompletion
@required

/** The host abandoned the call: the caller sees a genuine cancellation. */
- (void)cancelled __attribute__((swift_name("cancelled()")));

/** [stateJson] is exactly the text a previous [CasCompletion]-completed store call was given. */
- (void)foundRevision:(int64_t)revision stateJson:(NSString *)stateJson __attribute__((swift_name("found(revision:stateJson:)")));
- (void)incompatibleFormatFound:(int32_t)found expected:(int32_t)expected __attribute__((swift_name("incompatibleFormat(found:expected:)")));
- (void)ioMessage:(NSString *)message __attribute__((swift_name("io(message:)")));
- (void)missing __attribute__((swift_name("missing()")));
@end


/**
 * Model adapters (spec §2.7).
 *
 * A [ModelAdapterHandle] is caller-owned: it is created before the sessions that use it and
 * [ModelAdapterHandle.close]d after the last of them is done. Nothing here exposes a `pizco-core`
 * or Ktor type on the Swift boundary.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ModelAdapterHandle")))
@interface PizcoModelAdapterHandle : PizcoBase

/** Releases whatever the adapter owns (an HTTP client, say). Idempotent. */
- (void)close __attribute__((swift_name("close()")));

/** The adapter's stable identity. Never contains a credential. */
@property (readonly) NSString *identity __attribute__((swift_name("identity")));

/**
 * Tool names this adapter uses for itself. A registry that declares one of them collides with the
 * adapter, which is checked when the session is opened (spec §2.4) — not by the registry, which
 * knows nothing about the adapter it will be paired with.
 */
@property (readonly) NSArray<NSString *> *reservedToolNames __attribute__((swift_name("reservedToolNames")));
@end


/**
 * A model adapter authored by the host (spec §2.7). [startGenerate] is start / emitter / cancel
 * token, never a `suspend` method Swift cannot cancel; the returned token is cancelled when the run
 * cancels the generation.
 *
 * [requestJson] is a versioned `HostModelRequest`: instructions, the message history, the tool
 * specs with their JSON schemas, the generation limits and the repair hint.
 */
__attribute__((swift_name("ModelAdapterHandler")))
@protocol PizcoModelAdapterHandler
@required
- (id<PizcoHostCancelToken> _Nullable)startGenerateRequestJson:(NSString *)requestJson emitter:(id<PizcoModelEmitter>)emitter __attribute__((swift_name("startGenerate(requestJson:emitter:)")));
@end


/** What a [ModelAdapterHandler] emits during one generation. */
__attribute__((swift_name("ModelEmitter")))
@protocol PizcoModelEmitter
@required

/**
 * The host abandoned this generation. It is reported as a **model failure** (`model_cancelled`),
 * not as a cancellation of a run its owner never cancelled; `retryable = true` is recorded for
 * adapters that inspect it, and the run's owner sees `model_error` with the message.
 */
- (void)cancelledAck:(id<PizcoEmitAck>)ack __attribute__((swift_name("cancelled(ack:)")));

/**
 * The terminal success. [responseJson] is a `ModelResponse` in the facade's canonical encoding;
 * one the facade cannot decode still ends the generation, as a `host_response_malformed` model
 * failure whose code is part of the message the run's owner sees, not a separate field.
 */
- (void)completeResponseJson:(NSString *)responseJson ack:(id<PizcoEmitAck>)ack __attribute__((swift_name("complete(responseJson:ack:)")));

/**
 * The terminal failure.
 *
 * Core folds every model failure into one run failure: the run's owner sees `model_error` with
 * [message]. [code] and [retryable] are recorded on the model event for adapters and diagnostics
 * that read them, and neither reaches the run's failure code. Put anything the caller must see in
 * [message].
 */
- (void)failCode:(NSString *)code message:(NSString *)message retryable:(BOOL)retryable ack:(id<PizcoEmitAck>)ack __attribute__((swift_name("fail(code:message:retryable:ack:)")));
- (void)textDeltaText:(NSString *)text ack:(id<PizcoEmitAck>)ack __attribute__((swift_name("textDelta(text:ack:)")));
@end


/** The handle of one [SessionHandle.open]. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("OpenHandle")))
@interface PizcoOpenHandle : PizcoBase

/**
 * @note This method converts instances of CancellationException to errors.
 * Other uncaught Kotlin exceptions are fatal.
*/
- (void)awaitWithCompletionHandler:(void (^)(PizcoOpenOutcome * _Nullable, NSError * _Nullable))completionHandler __attribute__((swift_name("await(completionHandler:)")));

/** Idempotent; an operation that already completed keeps its outcome. */
- (void)cancel __attribute__((swift_name("cancel()")));
@end


/**
 * [lateCompletions] counts the host completions this operation's store calls made after the call
 * had already been decided (R-86); it is per operation, not cumulative.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("OpenOutcome")))
@interface PizcoOpenOutcome : PizcoBase
- (instancetype)initWithKind:(PizcoOpenOutcomeKind *)kind snapshot:(PizcoSessionSnapshot * _Nullable)snapshot error:(PizcoStoreError * _Nullable)error lateCompletions:(int32_t)lateCompletions __attribute__((swift_name("init(kind:snapshot:error:lateCompletions:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoStoreError * _Nullable error __attribute__((swift_name("error")));
@property (readonly) PizcoOpenOutcomeKind *kind __attribute__((swift_name("kind")));
@property (readonly) int32_t lateCompletions __attribute__((swift_name("lateCompletions")));
@property (readonly) PizcoSessionSnapshot * _Nullable snapshot __attribute__((swift_name("snapshot")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("OpenOutcomeKind")))
@interface PizcoOpenOutcomeKind : PizcoKotlinEnum<PizcoOpenOutcomeKind *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoOpenOutcomeKind *opened __attribute__((swift_name("opened")));
@property (class, readonly) PizcoOpenOutcomeKind *storeConflict __attribute__((swift_name("storeConflict")));
@property (class, readonly) PizcoOpenOutcomeKind *storeIncompatibleFormat __attribute__((swift_name("storeIncompatibleFormat")));
@property (class, readonly) PizcoOpenOutcomeKind *storeIo __attribute__((swift_name("storeIo")));
@property (class, readonly) PizcoOpenOutcomeKind *storeError __attribute__((swift_name("storeError")));
@property (class, readonly) PizcoOpenOutcomeKind *cancelled __attribute__((swift_name("cancelled")));
@property (class, readonly) PizcoOpenOutcomeKind *closed __attribute__((swift_name("closed")));
+ (PizcoKotlinArray<PizcoOpenOutcomeKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoOpenOutcomeKind *> *entries __attribute__((swift_name("entries")));
@end


/** A write awaiting the host's approval. [argumentsJson] is a canonical JSON object. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("PendingConfirmation")))
@interface PizcoPendingConfirmation : PizcoBase
- (instancetype)initWithActionId:(NSString *)actionId actionKey:(NSString *)actionKey toolName:(NSString *)toolName toolVersion:(int32_t)toolVersion argumentsJson:(NSString *)argumentsJson prompt:(NSString *)prompt createdAtEpochMillis:(int64_t)createdAtEpochMillis expiresAtEpochMillis:(PizcoLong * _Nullable)expiresAtEpochMillis __attribute__((swift_name("init(actionId:actionKey:toolName:toolVersion:argumentsJson:prompt:createdAtEpochMillis:expiresAtEpochMillis:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *actionId __attribute__((swift_name("actionId")));
@property (readonly) NSString *actionKey __attribute__((swift_name("actionKey")));
@property (readonly) NSString *argumentsJson __attribute__((swift_name("argumentsJson")));
@property (readonly) int64_t createdAtEpochMillis __attribute__((swift_name("createdAtEpochMillis")));
@property (readonly) PizcoLong * _Nullable expiresAtEpochMillis __attribute__((swift_name("expiresAtEpochMillis")));
@property (readonly) NSString *prompt __attribute__((swift_name("prompt")));
@property (readonly) NSString *toolName __attribute__((swift_name("toolName")));
@property (readonly) int32_t toolVersion __attribute__((swift_name("toolVersion")));
@end


/** Entry point of the Apple facade. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("Pizco")))
@interface PizcoPizco : PizcoBase
+ (instancetype)alloc __attribute__((unavailable));

/** Entry point of the Apple facade. */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
+ (instancetype)pizco __attribute__((swift_name("init()")));
@property (class, readonly, getter=shared) PizcoPizco *shared __attribute__((swift_name("shared")));

/**
 * Creates a session over the given adapter, tools and - when the host brings its own - policy and
 * store. A null [policy] is allow-all; a null [store] is core's in-memory store, which keeps
 * nothing across a recreation.
 *
 * [id] null generates a random one. Everything core would `require` is validated here first, so
 * no Kotlin exception can cross into Swift: the reserved-name collision and every invalid config
 * value come back as a [CreateError].
 *
 * The returned handle owns its coroutine scope and must be closed with [SessionHandle.close].
 * [adapter], [tools], [policy] and [store] stay the caller's: the session never closes them. A
 * registry or adapter handed to a session reports its late completions on that session's runs
 * (R-86), so pairing one with two live sessions makes the counts follow the later session.
 */
- (PizcoCreateOutcome *)createSessionId:(NSString * _Nullable)id config:(PizcoSessionConfig *)config adapter:(PizcoModelAdapterHandle *)adapter tools:(PizcoToolRegistryHandle *)tools policy:(id<PizcoPolicyHandler> _Nullable)policy store:(id<PizcoSessionStoreHandler> _Nullable)store __attribute__((swift_name("createSession(id:config:adapter:tools:policy:store:)")));
@property (readonly) NSString *version __attribute__((swift_name("version")));
@end


/**
 * An execution policy authored in Swift (spec §2.6).
 *
 * [allowedTools] is synchronous — it is a filter over names the host already knows — while
 * [startDecide] is start / completion / cancel token, because a decision may need a human.
 */
__attribute__((swift_name("PolicyHandler")))
@protocol PizcoPolicyHandler
@required

/**
 * Called at the start of every turn with the registry's names. The result is intersected with
 * [registered]: a name the host returns that is not registered is dropped, so a policy can only
 * ever narrow what the model is offered.
 */
- (NSArray<NSString *> *)allowedToolsSessionId:(NSString *)sessionId runId:(NSString *)runId turn:(int32_t)turn registered:(NSArray<NSString *> *)registered __attribute__((swift_name("allowedTools(sessionId:runId:turn:registered:)")));

/** Called immediately before execution and again when a confirmation is resumed. */
- (id<PizcoHostCancelToken> _Nullable)startDecideAction:(PizcoActionToDecide *)action sessionId:(NSString *)sessionId runId:(NSString *)runId turn:(int32_t)turn completion:(id<PizcoDecisionCompletion>)completion __attribute__((swift_name("startDecide(action:sessionId:runId:turn:completion:)")));
@end


/** The shape of a decision, for hosts that model it before reporting it. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("PolicyOutcomeKind")))
@interface PizcoPolicyOutcomeKind : PizcoKotlinEnum<PizcoPolicyOutcomeKind *>
+ (instancetype)alloc __attribute__((unavailable));

/** The shape of a decision, for hosts that model it before reporting it. */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoPolicyOutcomeKind *allow __attribute__((swift_name("allow")));
@property (class, readonly) PizcoPolicyOutcomeKind *deny __attribute__((swift_name("deny")));
@property (class, readonly) PizcoPolicyOutcomeKind *requireConfirmation __attribute__((swift_name("requireConfirmation")));
+ (PizcoKotlinArray<PizcoPolicyOutcomeKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoPolicyOutcomeKind *> *entries __attribute__((swift_name("entries")));
@end


/** The handle of one [SessionHandle.startReconcile]. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ReconcileHandle")))
@interface PizcoReconcileHandle : PizcoBase

/**
 * @note This method converts instances of CancellationException to errors.
 * Other uncaught Kotlin exceptions are fatal.
*/
- (void)awaitWithCompletionHandler:(void (^)(PizcoReconcileOutcome * _Nullable, NSError * _Nullable))completionHandler __attribute__((swift_name("await(completionHandler:)")));

/** Idempotent; an operation that already completed keeps its outcome. */
- (void)cancel __attribute__((swift_name("cancel()")));
@end


/**
 * [message] explains a kind that is not a store failure - today
 * [ReconcileOutcomeKind.NOT_UNRESOLVED], whose core counterpart says which barrier was refused and
 * why. [lateCompletions] is this operation's late host completions (R-86).
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ReconcileOutcome")))
@interface PizcoReconcileOutcome : PizcoBase
- (instancetype)initWithKind:(PizcoReconcileOutcomeKind *)kind snapshot:(PizcoSessionSnapshot * _Nullable)snapshot error:(PizcoStoreError * _Nullable)error message:(NSString * _Nullable)message lateCompletions:(int32_t)lateCompletions __attribute__((swift_name("init(kind:snapshot:error:message:lateCompletions:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoStoreError * _Nullable error __attribute__((swift_name("error")));
@property (readonly) PizcoReconcileOutcomeKind *kind __attribute__((swift_name("kind")));
@property (readonly) int32_t lateCompletions __attribute__((swift_name("lateCompletions")));
@property (readonly) NSString * _Nullable message __attribute__((swift_name("message")));
@property (readonly) PizcoSessionSnapshot * _Nullable snapshot __attribute__((swift_name("snapshot")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ReconcileOutcomeKind")))
@interface PizcoReconcileOutcomeKind : PizcoKotlinEnum<PizcoReconcileOutcomeKind *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoReconcileOutcomeKind *reconciled __attribute__((swift_name("reconciled")));
@property (class, readonly) PizcoReconcileOutcomeKind *notFound __attribute__((swift_name("notFound")));
@property (class, readonly) PizcoReconcileOutcomeKind *notUnresolved __attribute__((swift_name("notUnresolved")));
@property (class, readonly) PizcoReconcileOutcomeKind *busy __attribute__((swift_name("busy")));
@property (class, readonly) PizcoReconcileOutcomeKind *storeConflict __attribute__((swift_name("storeConflict")));
@property (class, readonly) PizcoReconcileOutcomeKind *storeIncompatibleFormat __attribute__((swift_name("storeIncompatibleFormat")));
@property (class, readonly) PizcoReconcileOutcomeKind *storeIo __attribute__((swift_name("storeIo")));
@property (class, readonly) PizcoReconcileOutcomeKind *storeError __attribute__((swift_name("storeError")));
@property (class, readonly) PizcoReconcileOutcomeKind *invalidArgument __attribute__((swift_name("invalidArgument")));
@property (class, readonly) PizcoReconcileOutcomeKind *cancelled __attribute__((swift_name("cancelled")));
@property (class, readonly) PizcoReconcileOutcomeKind *closed __attribute__((swift_name("closed")));
+ (PizcoKotlinArray<PizcoReconcileOutcomeKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoReconcileOutcomeKind *> *entries __attribute__((swift_name("entries")));
@end


/**
 * Everything `recover`/`reconcile` need after a session was recreated: the durable identifiers of
 * the write whose outcome is unknown. [argumentsJson] is a canonical JSON object.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RecoveryRequest")))
@interface PizcoRecoveryRequest : PizcoBase
- (instancetype)initWithActionId:(NSString *)actionId actionKey:(NSString *)actionKey toolName:(NSString *)toolName toolVersion:(int32_t)toolVersion argumentsJson:(NSString *)argumentsJson idempotencyKey:(NSString *)idempotencyKey __attribute__((swift_name("init(actionId:actionKey:toolName:toolVersion:argumentsJson:idempotencyKey:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *actionId __attribute__((swift_name("actionId")));
@property (readonly) NSString *actionKey __attribute__((swift_name("actionKey")));
@property (readonly) NSString *argumentsJson __attribute__((swift_name("argumentsJson")));
@property (readonly) NSString *idempotencyKey __attribute__((swift_name("idempotencyKey")));
@property (readonly) NSString *toolName __attribute__((swift_name("toolName")));
@property (readonly) int32_t toolVersion __attribute__((swift_name("toolVersion")));
@end


/**
 * [outputJson] is required by [RecoveryResolutionKind.SUCCEEDED], [message] by
 * [RecoveryResolutionKind.DID_NOT_HAPPEN]; [RecoveryResolutionKind.ABORT] needs neither and is
 * rejected by `reconcile` (spec §2.2: `INVALID_ARGUMENT`), validated by the caller.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RecoveryResolution")))
@interface PizcoRecoveryResolution : PizcoBase
- (instancetype)initWithKind:(PizcoRecoveryResolutionKind *)kind outputJson:(NSString * _Nullable)outputJson message:(NSString * _Nullable)message __attribute__((swift_name("init(kind:outputJson:message:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoRecoveryResolutionKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString * _Nullable message __attribute__((swift_name("message")));
@property (readonly) NSString * _Nullable outputJson __attribute__((swift_name("outputJson")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RecoveryResolutionKind")))
@interface PizcoRecoveryResolutionKind : PizcoKotlinEnum<PizcoRecoveryResolutionKind *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoRecoveryResolutionKind *succeeded __attribute__((swift_name("succeeded")));
@property (class, readonly) PizcoRecoveryResolutionKind *didNotHappen __attribute__((swift_name("didNotHappen")));
@property (class, readonly) PizcoRecoveryResolutionKind *abort __attribute__((swift_name("abort")));
+ (PizcoKotlinArray<PizcoRecoveryResolutionKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoRecoveryResolutionKind *> *entries __attribute__((swift_name("entries")));
@end


/** [path] is a JSON pointer into the offending `inputSchemaJson`, or null for a naming error. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RegistrationError")))
@interface PizcoRegistrationError : PizcoBase
- (instancetype)initWithName:(NSString *)name path:(NSString * _Nullable)path message:(NSString *)message __attribute__((swift_name("init(name:path:message:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *message __attribute__((swift_name("message")));
@property (readonly) NSString *name __attribute__((swift_name("name")));
@property (readonly) NSString * _Nullable path __attribute__((swift_name("path")));
@end


/** Exactly one of [registry] and a non-empty [errors] is present. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RegistrationOutcome")))
@interface PizcoRegistrationOutcome : PizcoBase
- (instancetype)initWithRegistry:(PizcoToolRegistryHandle * _Nullable)registry errors:(NSArray<PizcoRegistrationError *> *)errors __attribute__((swift_name("init(registry:errors:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSArray<PizcoRegistrationError *> *errors __attribute__((swift_name("errors")));
@property (readonly) PizcoToolRegistryHandle * _Nullable registry __attribute__((swift_name("registry")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RetryHint")))
@interface PizcoRetryHint : PizcoKotlinEnum<PizcoRetryHint *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoRetryHint *never __attribute__((swift_name("never")));
@property (class, readonly) PizcoRetryHint *adjustArguments __attribute__((swift_name("adjustArguments")));
@property (class, readonly) PizcoRetryHint *later __attribute__((swift_name("later")));
+ (PizcoKotlinArray<PizcoRetryHint *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoRetryHint *> *entries __attribute__((swift_name("entries")));
@end


/** [code] is one of core's `FailureCodes` values, unchanged. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RunFailure")))
@interface PizcoRunFailure : PizcoBase
- (instancetype)initWithCode:(NSString *)code message:(NSString *)message __attribute__((swift_name("init(code:message:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *code __attribute__((swift_name("code")));
@property (readonly) NSString *message __attribute__((swift_name("message")));
@end


/**
 * The handle of one run (`startRun`, `startResume`, `startRecover`), and its event stream.
 *
 * The terminal outcome lives apart from the events: [await] returns it however many events were
 * consumed, and a full event buffer never delays completion or cancellation (spec §2.3).
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RunHandle")))
@interface PizcoRunHandle : PizcoBase

/** The terminal outcome. Returns whatever the run reached, including `CANCELLED`/`CLOSED`.
 *
 * @note This method converts instances of CancellationException to errors.
 * Other uncaught Kotlin exceptions are fatal.
*/
- (void)awaitWithCompletionHandler:(void (^)(PizcoRunOutcome * _Nullable, NSError * _Nullable))completionHandler __attribute__((swift_name("await(completionHandler:)")));

/** Cancels the run. Idempotent; a run that already completed keeps its outcome. */
- (void)cancel __attribute__((swift_name("cancel()")));

/**
 * The next event, or null when there are none left.
 *
 * Buffered events first, in core order; then, once the channel is closed and the outcome is
 * known, one synthesised [EventKind.RUN_FINISHED] carrying it; then null forever. On a push run
 * (one started with an [EventSink]) only the `RUN_FINISHED` is returned: the events went to the
 * sink.
 *
 * @note This method converts instances of CancellationException to errors.
 * Other uncaught Kotlin exceptions are fatal.
*/
- (void)nextEventWithCompletionHandler:(void (^)(PizcoEvent * _Nullable_result, NSError * _Nullable))completionHandler __attribute__((swift_name("nextEvent(completionHandler:)")));

/**
 * Stops event delivery and drops whatever is buffered, **without** cancelling the run: leaving
 * the stream is not cancelling (spec §2.3). [await] still returns the outcome, and [nextEvent]
 * still yields the synthesised `RUN_FINISHED` once it is known.
 */
- (void)releaseEvents __attribute__((swift_name("releaseEvents()")));

/**
 * Core's id for this run, known as soon as core emits its first event; null until then, and null
 * for good on a run core never started (spec §2.2).
 */
@property (readonly) NSString * _Nullable runId __attribute__((swift_name("runId")));
@end


/**
 * The terminal outcome of a run. Exactly the fields listed for [kind] are non-null; everything else
 * is null.
 *
 * [runId] is null exactly when core never assigned one (`CANCELLED` before start, `CLOSED`); no id
 * is fabricated.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RunOutcome")))
@interface PizcoRunOutcome : PizcoBase
- (instancetype)initWithKind:(PizcoRunOutcomeKind *)kind runId:(NSString * _Nullable)runId text:(NSString * _Nullable)text question:(NSString * _Nullable)question pendingConfirmation:(PizcoPendingConfirmation * _Nullable)pendingConfirmation exhaustedLimit:(NSString * _Nullable)exhaustedLimit failure:(PizcoRunFailure * _Nullable)failure recovery:(PizcoRecoveryRequest * _Nullable)recovery usage:(PizcoBudgetUsage * _Nullable)usage hostCallbackFailure:(NSString * _Nullable)hostCallbackFailure sinkDetached:(NSString * _Nullable)sinkDetached lateCompletions:(int32_t)lateCompletions __attribute__((swift_name("init(kind:runId:text:question:pendingConfirmation:exhaustedLimit:failure:recovery:usage:hostCallbackFailure:sinkDetached:lateCompletions:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString * _Nullable exhaustedLimit __attribute__((swift_name("exhaustedLimit")));
@property (readonly) PizcoRunFailure * _Nullable failure __attribute__((swift_name("failure")));
@property (readonly) NSString * _Nullable hostCallbackFailure __attribute__((swift_name("hostCallbackFailure")));
@property (readonly) PizcoRunOutcomeKind *kind __attribute__((swift_name("kind")));
@property (readonly) int32_t lateCompletions __attribute__((swift_name("lateCompletions")));
@property (readonly) PizcoPendingConfirmation * _Nullable pendingConfirmation __attribute__((swift_name("pendingConfirmation")));
@property (readonly) NSString * _Nullable question __attribute__((swift_name("question")));
@property (readonly) PizcoRecoveryRequest * _Nullable recovery __attribute__((swift_name("recovery")));
@property (readonly) NSString * _Nullable runId __attribute__((swift_name("runId")));
@property (readonly) NSString * _Nullable sinkDetached __attribute__((swift_name("sinkDetached")));
@property (readonly) NSString * _Nullable text __attribute__((swift_name("text")));
@property (readonly) PizcoBudgetUsage * _Nullable usage __attribute__((swift_name("usage")));
@end


/**
 * Export-safe outcome models (spec §2.2).
 *
 * Every class here is final, has no generic parameters, no value classes, no default arguments and
 * no `pizco-core` type in any signature. Ids are `String`, JSON payloads are `String` in the
 * canonical `PizcoJson` encoding, kinds are Kotlin `enum class` (imported by Swift as classes with
 * static instances, so a Swift `switch` needs a `default`; see spec §3).
 *
 * Facade names deliberately shadow their core counterparts: this is the Swift-facing vocabulary.
 * Inside the module the core types are reached through aliases (see `Mapping.kt`).
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RunOutcomeKind")))
@interface PizcoRunOutcomeKind : PizcoKotlinEnum<PizcoRunOutcomeKind *>
+ (instancetype)alloc __attribute__((unavailable));

/**
 * Export-safe outcome models (spec §2.2).
 *
 * Every class here is final, has no generic parameters, no value classes, no default arguments and
 * no `pizco-core` type in any signature. Ids are `String`, JSON payloads are `String` in the
 * canonical `PizcoJson` encoding, kinds are Kotlin `enum class` (imported by Swift as classes with
 * static instances, so a Swift `switch` needs a `default`; see spec §3).
 *
 * Facade names deliberately shadow their core counterparts: this is the Swift-facing vocabulary.
 * Inside the module the core types are reached through aliases (see `Mapping.kt`).
 */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoRunOutcomeKind *completed __attribute__((swift_name("completed")));
@property (class, readonly) PizcoRunOutcomeKind *awaitingInput __attribute__((swift_name("awaitingInput")));
@property (class, readonly) PizcoRunOutcomeKind *awaitingConfirmation __attribute__((swift_name("awaitingConfirmation")));
@property (class, readonly) PizcoRunOutcomeKind *exhausted __attribute__((swift_name("exhausted")));
@property (class, readonly) PizcoRunOutcomeKind *failed __attribute__((swift_name("failed")));
@property (class, readonly) PizcoRunOutcomeKind *recoveryRequired __attribute__((swift_name("recoveryRequired")));
@property (class, readonly) PizcoRunOutcomeKind *busy __attribute__((swift_name("busy")));
@property (class, readonly) PizcoRunOutcomeKind *cancelled __attribute__((swift_name("cancelled")));
@property (class, readonly) PizcoRunOutcomeKind *closed __attribute__((swift_name("closed")));
+ (PizcoKotlinArray<PizcoRunOutcomeKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoRunOutcomeKind *> *entries __attribute__((swift_name("entries")));
@end


/** The outcome of the most recently archived run. [outcome] is core's `RunOutcome` enum name. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("RunSummaryRecord")))
@interface PizcoRunSummaryRecord : PizcoBase
- (instancetype)initWithRunId:(NSString *)runId outcome:(NSString *)outcome failureCode:(NSString * _Nullable)failureCode message:(NSString * _Nullable)message usage:(PizcoBudgetUsage *)usage finishedAtEpochMillis:(int64_t)finishedAtEpochMillis __attribute__((swift_name("init(runId:outcome:failureCode:message:usage:finishedAtEpochMillis:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString * _Nullable failureCode __attribute__((swift_name("failureCode")));
@property (readonly) int64_t finishedAtEpochMillis __attribute__((swift_name("finishedAtEpochMillis")));
@property (readonly) NSString * _Nullable message __attribute__((swift_name("message")));
@property (readonly) NSString *outcome __attribute__((swift_name("outcome")));
@property (readonly) NSString *runId __attribute__((swift_name("runId")));
@property (readonly) PizcoBudgetUsage *usage __attribute__((swift_name("usage")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("SessionConfig")))
@interface PizcoSessionConfig : PizcoBase
- (instancetype)initWithInstructions:(NSString *)instructions budgets:(PizcoBudgets *)budgets deduplicateWrites:(BOOL)deduplicateWrites maxTranscriptMessages:(int32_t)maxTranscriptMessages __attribute__((swift_name("init(instructions:budgets:deduplicateWrites:maxTranscriptMessages:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoBudgets *budgets __attribute__((swift_name("budgets")));
@property (readonly) BOOL deduplicateWrites __attribute__((swift_name("deduplicateWrites")));
@property (readonly) NSString *instructions __attribute__((swift_name("instructions")));
@property (readonly) int32_t maxTranscriptMessages __attribute__((swift_name("maxTranscriptMessages")));
@end


/**
 * A Swift-owned session (spec §2.1). Create it with `Pizco.createSession`; close it with [close].
 *
 * Admission is `OPEN → CLOSING → CLOSED` behind one coroutine [Mutex]. `open` and every `start*`
 * are non-suspending: they launch the operation's coroutine into the session scope, and *that*
 * coroutine takes the guard, decides admission, releases it and only then calls core. The guard is
 * never held across a core call, a host call or a join, so nothing a host does can stall admission.
 *
 * The session owns its scope (`SupervisorJob` + a dispatcher) and every operation and subscription
 * is a child of it. Adapters and stores are caller-owned: a session never closes them.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("SessionHandle")))
@interface PizcoSessionHandle : PizcoBase

/**
 * Closes the session in three steps (spec §2.1): the guard is taken to switch to `CLOSING`,
 * released for the cancelling and joining, and taken again to switch to `CLOSED`. So a `start*`
 * racing this either won admission before step 1 and is cancelled and joined in step 2, or loses
 * it and reports `CLOSED`; nothing waits on the guard while a host call runs.
 *
 * The scope itself is **not** cancelled, deliberately: a `start*` issued after this returns still
 * launches its coroutine, still takes the guard, and still reports `CLOSED` — which is an outcome
 * the host can read, where a dead scope would silently launch nothing and leave `await()`
 * hanging.
 *
 * Adapters and stores are the caller's and are never closed here.
 *
 * @note This method converts instances of CancellationException to errors.
 * Other uncaught Kotlin exceptions are fatal.
*/
- (void)closeWithCompletionHandler:(void (^)(NSError * _Nullable))completionHandler __attribute__((swift_name("close(completionHandler:)")));

/**
 * The authoritative state as it stands, without subscribing. Non-suspending and guard-free: a
 * host callback may call it from inside an event delivery, including while `close()` runs.
 */
- (PizcoSessionSnapshot * _Nullable)currentSnapshot __attribute__((swift_name("currentSnapshot()")));

/**
 * Observes the authoritative state: the current value, then every change, conflated. An observer
 * that throws is detached after the first throw and still receives
 * [SnapshotObserver.onCompleted].
 */
- (PizcoSubscription *)observeSnapshotsObserver:(id<PizcoSnapshotObserver>)observer __attribute__((swift_name("observeSnapshots(observer:)")));

/** Loads or creates the durable state and normalises an interrupted run; starts no execution. */
- (PizcoOpenHandle *)open __attribute__((swift_name("open()")));

/**
 * Resolves a write barrier left by a run that already finished. [RecoveryResolutionKind.ABORT] is
 * not a resolution here and is refused as [ReconcileOutcomeKind.INVALID_ARGUMENT] without calling
 * core, which would otherwise `require`.
 */
- (PizcoReconcileHandle *)startReconcileActionKey:(NSString *)actionKey resolution:(PizcoRecoveryResolution *)resolution __attribute__((swift_name("startReconcile(actionKey:resolution:)")));
- (PizcoRunHandle *)startRecoverActionKey:(NSString *)actionKey resolution:(PizcoRecoveryResolution *)resolution sink:(id<PizcoEventSink> _Nullable)sink __attribute__((swift_name("startRecover(actionKey:resolution:sink:)")));
- (PizcoRunHandle *)startResumeDecision:(PizcoConfirmationDecision *)decision sink:(id<PizcoEventSink> _Nullable)sink __attribute__((swift_name("startResume(decision:sink:)")));
- (PizcoRunHandle *)startRunText:(NSString *)text sink:(id<PizcoEventSink> _Nullable)sink __attribute__((swift_name("startRun(text:sink:)")));
@property (readonly) NSString *id __attribute__((swift_name("id")));
@end


/**
 * The authoritative session state a host can read without subscribing to events.
 *
 * [stateJson] is the whole core `SessionState` in the canonical `PizcoJson` encoding — the escape
 * hatch for anything the flattened fields do not carry, and the value a Swift store round-trips.
 *
 * [unresolvedActions] lists the active run's records before the historical ones; see
 * [UnresolvedAction].
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("SessionSnapshot")))
@interface PizcoSessionSnapshot : PizcoBase
- (instancetype)initWithSessionId:(NSString *)sessionId revision:(int64_t)revision modelId:(NSString *)modelId transcriptSize:(int32_t)transcriptSize cumulativeUsage:(PizcoBudgetUsage *)cumulativeUsage pendingConfirmation:(PizcoPendingConfirmation * _Nullable)pendingConfirmation unresolvedActions:(NSArray<PizcoUnresolvedAction *> *)unresolvedActions lastRun:(PizcoRunSummaryRecord * _Nullable)lastRun droppedMessages:(int32_t)droppedMessages stateJson:(NSString *)stateJson __attribute__((swift_name("init(sessionId:revision:modelId:transcriptSize:cumulativeUsage:pendingConfirmation:unresolvedActions:lastRun:droppedMessages:stateJson:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoBudgetUsage *cumulativeUsage __attribute__((swift_name("cumulativeUsage")));
@property (readonly) int32_t droppedMessages __attribute__((swift_name("droppedMessages")));
@property (readonly) PizcoRunSummaryRecord * _Nullable lastRun __attribute__((swift_name("lastRun")));
@property (readonly) NSString *modelId __attribute__((swift_name("modelId")));
@property (readonly) PizcoPendingConfirmation * _Nullable pendingConfirmation __attribute__((swift_name("pendingConfirmation")));
@property (readonly) int64_t revision __attribute__((swift_name("revision")));
@property (readonly) NSString *sessionId __attribute__((swift_name("sessionId")));
@property (readonly) NSString *stateJson __attribute__((swift_name("stateJson")));
@property (readonly) int32_t transcriptSize __attribute__((swift_name("transcriptSize")));
@property (readonly) NSArray<PizcoUnresolvedAction *> *unresolvedActions __attribute__((swift_name("unresolvedActions")));
@end


/**
 * A session store authored in Swift (spec §2.5). The facade owns encode and decode: the handler is
 * given opaque text and hands the same text back.
 *
 * **Atomicity is the handler's obligation.** Compare and write are one atomic step against the
 * medium — a per-session lock held across both, plus temp-file-and-rename or the medium's own
 * conditional write. An actor is not enough on its own, because the method suspends between the
 * compare and the write and another call can interleave there. Two concurrent calls for one session
 * must yield exactly one [CasCompletion.stored] and one [CasCompletion.conflict].
 */
__attribute__((swift_name("SessionStoreHandler")))
@protocol PizcoSessionStoreHandler
@required

/** [expectedRevision] `null` is create-if-absent: an existing session is a conflict. */
- (id<PizcoHostCancelToken> _Nullable)startCompareAndSetSessionId:(NSString *)sessionId expectedRevision:(PizcoLong * _Nullable)expectedRevision stateJson:(NSString *)stateJson completion:(id<PizcoCasCompletion>)completion __attribute__((swift_name("startCompareAndSet(sessionId:expectedRevision:stateJson:completion:)")));
- (id<PizcoHostCancelToken> _Nullable)startLoadSessionId:(NSString *)sessionId completion:(id<PizcoLoadCompletion>)completion __attribute__((swift_name("startLoad(sessionId:completion:)")));
@end


/**
 * A host's view of the authoritative session state (spec §2.3). [onSnapshot] receives the current
 * value on subscription and then every change, conflated: a slow observer sees the latest state,
 * never a backlog. The initial value is null until the session has been opened or run once.
 *
 * [onCompleted] is called exactly once, when the subscription ends — by [Subscription.cancel], by
 * `SessionHandle.close()`, or because [onSnapshot] threw (a throwing observer is detached).
 */
__attribute__((swift_name("SnapshotObserver")))
@protocol PizcoSnapshotObserver
@required
- (void)onCompleted __attribute__((swift_name("onCompleted()")));
- (void)onSnapshotSnapshot:(PizcoSessionSnapshot * _Nullable)snapshot __attribute__((swift_name("onSnapshot(snapshot:)")));
@end


/** [currentRevision] is set only when the store knew the revision it conflicted with. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("StoreError")))
@interface PizcoStoreError : PizcoBase
- (instancetype)initWithKind:(PizcoStoreErrorKind *)kind message:(NSString *)message currentRevision:(PizcoLong * _Nullable)currentRevision __attribute__((swift_name("init(kind:message:currentRevision:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoLong * _Nullable currentRevision __attribute__((swift_name("currentRevision")));
@property (readonly) PizcoStoreErrorKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString *message __attribute__((swift_name("message")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("StoreErrorKind")))
@interface PizcoStoreErrorKind : PizcoKotlinEnum<PizcoStoreErrorKind *>
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoStoreErrorKind *conflict __attribute__((swift_name("conflict")));
@property (class, readonly) PizcoStoreErrorKind *incompatibleFormat __attribute__((swift_name("incompatibleFormat")));
@property (class, readonly) PizcoStoreErrorKind *io __attribute__((swift_name("io")));
@property (class, readonly) PizcoStoreErrorKind *revisionMismatch __attribute__((swift_name("revisionMismatch")));
+ (PizcoKotlinArray<PizcoStoreErrorKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoStoreErrorKind *> *entries __attribute__((swift_name("entries")));
@end


/** A snapshot subscription, owned by the caller. [cancel] is idempotent. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("Subscription")))
@interface PizcoSubscription : PizcoBase
- (void)cancel __attribute__((swift_name("cancel()")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolBinding")))
@interface PizcoToolBinding : PizcoBase
- (instancetype)initWithDefinition:(PizcoToolDefinition *)definition handler:(id<PizcoToolHandler>)handler __attribute__((swift_name("init(definition:handler:)"))) __attribute__((objc_designated_initializer));
@property (readonly) PizcoToolDefinition *definition __attribute__((swift_name("definition")));
@property (readonly) id<PizcoToolHandler> handler __attribute__((swift_name("handler")));
@end


/**
 * How a host finishes one tool call. Exactly one method decides the call; every later invocation is
 * counted as a late completion and otherwise ignored, so a Swift write that commits after the run
 * was cancelled cannot change what core recorded.
 *
 * [cancelled] means the host itself abandoned the call: the run sees a genuine cancellation, which
 * for a WRITE tool leaves the unresolved-write barrier core would leave for any other cancellation.
 */
__attribute__((swift_name("ToolCompletion")))
@protocol PizcoToolCompletion
@required
- (void)cancelled __attribute__((swift_name("cancelled()")));
- (void)failCode:(NSString *)code message:(NSString *)message retry:(PizcoRetryHint *)retry __attribute__((swift_name("fail(code:message:retry:)")));
- (void)succeedOutputJson:(NSString *)outputJson __attribute__((swift_name("succeed(outputJson:)")));
- (void)uncertainMessage:(NSString *)message __attribute__((swift_name("uncertain(message:)")));
@end


/**
 * Core's [CoreToolContext], flattened for export: ids are their `String` values and the remaining
 * wall budget is whole milliseconds. [idempotencyKey] is core's, unchanged — `"name@version:key"`,
 * stable across retries and across later model turns requesting the same logical action.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolContext")))
@interface PizcoToolContext : PizcoBase
- (instancetype)initWithSessionId:(NSString *)sessionId runId:(NSString *)runId actionId:(NSString *)actionId idempotencyKey:(NSString *)idempotencyKey remainingTurns:(int32_t)remainingTurns remainingToolCalls:(int32_t)remainingToolCalls remainingWallMillis:(int64_t)remainingWallMillis __attribute__((swift_name("init(sessionId:runId:actionId:idempotencyKey:remainingTurns:remainingToolCalls:remainingWallMillis:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *actionId __attribute__((swift_name("actionId")));
@property (readonly) NSString *idempotencyKey __attribute__((swift_name("idempotencyKey")));
@property (readonly) int32_t remainingToolCalls __attribute__((swift_name("remainingToolCalls")));
@property (readonly) int32_t remainingTurns __attribute__((swift_name("remainingTurns")));
@property (readonly) int64_t remainingWallMillis __attribute__((swift_name("remainingWallMillis")));
@property (readonly) NSString *runId __attribute__((swift_name("runId")));
@property (readonly) NSString *sessionId __attribute__((swift_name("sessionId")));
@end


/**
 * [inputSchemaJson] is the JSON Schema the model is shown and core validates arguments against. It
 * must be in the subset core's own `Schema.toJsonSchema()` emits; anything else is a
 * [RegistrationError] at registration, never a surprise at run time.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolDefinition")))
@interface PizcoToolDefinition : PizcoBase
- (instancetype)initWithName:(NSString *)name version:(int32_t)version description:(NSString *)description kind:(PizcoToolKind *)kind inputSchemaJson:(NSString *)inputSchemaJson __attribute__((swift_name("init(name:version:description:kind:inputSchemaJson:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *description_ __attribute__((swift_name("description_")));
@property (readonly) NSString *inputSchemaJson __attribute__((swift_name("inputSchemaJson")));
@property (readonly) PizcoToolKind *kind __attribute__((swift_name("kind")));
@property (readonly) NSString *name __attribute__((swift_name("name")));
@property (readonly) int32_t version __attribute__((swift_name("version")));
@end

__attribute__((swift_name("ToolHandler")))
@protocol PizcoToolHandler
@required

/**
 * The application-level operation these arguments identify, for idempotency; `null` falls back to
 * the canonical arguments JSON, exactly as in core.
 */
- (NSString * _Nullable)operationKeyInputJson:(NSString *)inputJson __attribute__((swift_name("operationKey(inputJson:)")));

/**
 * Starts the call and returns immediately. The returned token, if any, is invoked when the run is
 * cancelled — including when the cancellation happened before this method returned.
 */
- (id<PizcoHostCancelToken> _Nullable)startInputJson:(NSString *)inputJson context:(PizcoToolContext *)context completion:(id<PizcoToolCompletion>)completion __attribute__((swift_name("start(inputJson:context:completion:)")));

/** Synchronous business validation of the canonical arguments JSON. */
- (PizcoValidationOutcome *)validateInputJson:(NSString *)inputJson __attribute__((swift_name("validate(inputJson:)")));
@end


/**
 * Tools authored in Swift (spec §2.4).
 *
 * Every exported class here is final, has no generic parameters, no default arguments and no
 * `pizco-core` type in any signature; core names are reached through `Core…` aliases. Work that may
 * take time is expressed as start / completion / cancel token ([ToolHandler.start],
 * [ToolCompletion], [HostCancelToken]) rather than a `suspend` method Swift cannot cancel.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolKind")))
@interface PizcoToolKind : PizcoKotlinEnum<PizcoToolKind *>
+ (instancetype)alloc __attribute__((unavailable));

/**
 * Tools authored in Swift (spec §2.4).
 *
 * Every exported class here is final, has no generic parameters, no default arguments and no
 * `pizco-core` type in any signature; core names are reached through `Core…` aliases. Work that may
 * take time is expressed as start / completion / cancel token ([ToolHandler.start],
 * [ToolCompletion], [HostCancelToken]) rather than a `suspend` method Swift cannot cancel.
 */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoToolKind *read __attribute__((swift_name("read")));
@property (class, readonly) PizcoToolKind *write __attribute__((swift_name("write")));
+ (PizcoKotlinArray<PizcoToolKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoToolKind *> *entries __attribute__((swift_name("entries")));
@end


/**
 * An opaque, already-validated tool registry. Reserved names are deliberately not checked here:
 * they belong to the model adapter, so a registry built once can be reused with another adapter.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolRegistryHandle")))
@interface PizcoToolRegistryHandle : PizcoBase
@property (class, readonly, getter=companion) PizcoToolRegistryHandleCompanion *companion __attribute__((swift_name("companion")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolRegistryHandle.Companion")))
@interface PizcoToolRegistryHandleCompanion : PizcoBase
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
+ (instancetype)companion __attribute__((swift_name("init()")));
@property (class, readonly, getter=shared) PizcoToolRegistryHandleCompanion *shared __attribute__((swift_name("shared")));
- (PizcoRegistrationOutcome *)buildBindings:(NSArray<PizcoToolBinding *> *)bindings __attribute__((swift_name("build(bindings:)")));
@end


/** The shape of a finished tool call, for hosts that model the outcome before reporting it. */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ToolResultKind")))
@interface PizcoToolResultKind : PizcoKotlinEnum<PizcoToolResultKind *>
+ (instancetype)alloc __attribute__((unavailable));

/** The shape of a finished tool call, for hosts that model the outcome before reporting it. */
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (instancetype)initWithName:(NSString *)name ordinal:(int32_t)ordinal __attribute__((swift_name("init(name:ordinal:)"))) __attribute__((objc_designated_initializer)) __attribute__((unavailable));
@property (class, readonly) PizcoToolResultKind *success __attribute__((swift_name("success")));
@property (class, readonly) PizcoToolResultKind *failure __attribute__((swift_name("failure")));
@property (class, readonly) PizcoToolResultKind *uncertain __attribute__((swift_name("uncertain")));
+ (PizcoKotlinArray<PizcoToolResultKind *> *)values __attribute__((swift_name("values()")));
@property (class, readonly) NSArray<PizcoToolResultKind *> *entries __attribute__((swift_name("entries")));
@end


/**
 * A write barrier the runtime could not resolve: the action was `Started` or `Uncertain` when its
 * run ended. [status] is core's durable status name (`started`, `uncertain`).
 *
 * The list holds both the records of an unarchived active run - a `RECOVERY_REQUIRED` run stays
 * active, so its `Uncertain` record lives in `activeRun.actions` - and the historical ones in
 * `completedActions`. [reconcileAddressable] is true only for the latter: `Session.reconcile`
 * searches `completedActions` alone, so a record of the active run must be resolved with
 * `startRecover`, not `startReconcile`.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("UnresolvedAction")))
@interface PizcoUnresolvedAction : PizcoBase
- (instancetype)initWithActionId:(NSString *)actionId actionKey:(NSString *)actionKey toolName:(NSString *)toolName toolVersion:(int32_t)toolVersion argumentsJson:(NSString *)argumentsJson idempotencyKey:(NSString *)idempotencyKey status:(NSString *)status reconcileAddressable:(BOOL)reconcileAddressable __attribute__((swift_name("init(actionId:actionKey:toolName:toolVersion:argumentsJson:idempotencyKey:status:reconcileAddressable:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString *actionId __attribute__((swift_name("actionId")));
@property (readonly) NSString *actionKey __attribute__((swift_name("actionKey")));
@property (readonly) NSString *argumentsJson __attribute__((swift_name("argumentsJson")));
@property (readonly) NSString *idempotencyKey __attribute__((swift_name("idempotencyKey")));
@property (readonly) BOOL reconcileAddressable __attribute__((swift_name("reconcileAddressable")));
@property (readonly) NSString *status __attribute__((swift_name("status")));
@property (readonly) NSString *toolName __attribute__((swift_name("toolName")));
@property (readonly) int32_t toolVersion __attribute__((swift_name("toolVersion")));
@end


/**
 * Business validation, after core has already checked the arguments against the declared schema.
 * [message] is shown to the model when [valid] is false and is ignored otherwise.
 */
__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("ValidationOutcome")))
@interface PizcoValidationOutcome : PizcoBase
- (instancetype)initWithValid:(BOOL)valid message:(NSString * _Nullable)message __attribute__((swift_name("init(valid:message:)"))) __attribute__((objc_designated_initializer));
@property (readonly) NSString * _Nullable message __attribute__((swift_name("message")));
@property (readonly) BOOL valid __attribute__((swift_name("valid")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("KotlinEnumCompanion")))
@interface PizcoKotlinEnumCompanion : PizcoBase
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
+ (instancetype)companion __attribute__((swift_name("init()")));
@property (class, readonly, getter=shared) PizcoKotlinEnumCompanion *shared __attribute__((swift_name("shared")));
@end

__attribute__((objc_subclassing_restricted))
__attribute__((swift_name("KotlinArray")))
@interface PizcoKotlinArray<T> : PizcoBase
+ (instancetype)arrayWithSize:(int32_t)size init:(T _Nullable (^)(PizcoInt *))init __attribute__((swift_name("init(size:init:)")));
+ (instancetype)alloc __attribute__((unavailable));
+ (instancetype)allocWithZone:(struct _NSZone *)zone __attribute__((unavailable));
- (T _Nullable)getIndex:(int32_t)index __attribute__((swift_name("get(index:)")));
- (id<PizcoKotlinIterator>)iterator __attribute__((swift_name("iterator()")));
- (void)setIndex:(int32_t)index value:(T _Nullable)value __attribute__((swift_name("set(index:value:)")));
@property (readonly) int32_t size __attribute__((swift_name("size")));
@end

__attribute__((swift_name("KotlinThrowable")))
@interface PizcoKotlinThrowable : PizcoBase
- (instancetype)init __attribute__((swift_name("init()"))) __attribute__((objc_designated_initializer));
+ (instancetype)new __attribute__((availability(swift, unavailable, message="use object initializers instead")));
- (instancetype)initWithMessage:(NSString * _Nullable)message __attribute__((swift_name("init(message:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithMessage:(NSString * _Nullable)message cause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(message:cause:)"))) __attribute__((objc_designated_initializer));

/**
 * @note annotations
 *   kotlin.experimental.ExperimentalNativeApi
*/
- (PizcoKotlinArray<NSString *> *)getStackTrace __attribute__((swift_name("getStackTrace()")));
- (void)printStackTrace __attribute__((swift_name("printStackTrace()")));
- (NSString *)description __attribute__((swift_name("description()")));
@property (readonly) PizcoKotlinThrowable * _Nullable cause __attribute__((swift_name("cause")));
@property (readonly) NSString * _Nullable message __attribute__((swift_name("message")));
- (NSError *)asError __attribute__((swift_name("asError()")));
@end

__attribute__((swift_name("KotlinException")))
@interface PizcoKotlinException : PizcoKotlinThrowable
- (instancetype)init __attribute__((swift_name("init()"))) __attribute__((objc_designated_initializer));
+ (instancetype)new __attribute__((availability(swift, unavailable, message="use object initializers instead")));
- (instancetype)initWithMessage:(NSString * _Nullable)message __attribute__((swift_name("init(message:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithMessage:(NSString * _Nullable)message cause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(message:cause:)"))) __attribute__((objc_designated_initializer));
@end

__attribute__((swift_name("KotlinRuntimeException")))
@interface PizcoKotlinRuntimeException : PizcoKotlinException
- (instancetype)init __attribute__((swift_name("init()"))) __attribute__((objc_designated_initializer));
+ (instancetype)new __attribute__((availability(swift, unavailable, message="use object initializers instead")));
- (instancetype)initWithMessage:(NSString * _Nullable)message __attribute__((swift_name("init(message:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithMessage:(NSString * _Nullable)message cause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(message:cause:)"))) __attribute__((objc_designated_initializer));
@end

__attribute__((swift_name("KotlinIllegalStateException")))
@interface PizcoKotlinIllegalStateException : PizcoKotlinRuntimeException
- (instancetype)init __attribute__((swift_name("init()"))) __attribute__((objc_designated_initializer));
+ (instancetype)new __attribute__((availability(swift, unavailable, message="use object initializers instead")));
- (instancetype)initWithMessage:(NSString * _Nullable)message __attribute__((swift_name("init(message:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithMessage:(NSString * _Nullable)message cause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(message:cause:)"))) __attribute__((objc_designated_initializer));
@end


/**
 * @note annotations
 *   kotlin.SinceKotlin(version="1.4")
*/
__attribute__((swift_name("KotlinCancellationException")))
@interface PizcoKotlinCancellationException : PizcoKotlinIllegalStateException
- (instancetype)init __attribute__((swift_name("init()"))) __attribute__((objc_designated_initializer));
+ (instancetype)new __attribute__((availability(swift, unavailable, message="use object initializers instead")));
- (instancetype)initWithMessage:(NSString * _Nullable)message __attribute__((swift_name("init(message:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (instancetype)initWithMessage:(NSString * _Nullable)message cause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(message:cause:)"))) __attribute__((objc_designated_initializer));
@end

__attribute__((swift_name("KotlinIterator")))
@protocol PizcoKotlinIterator
@required
- (BOOL)hasNext __attribute__((swift_name("hasNext()")));
- (id _Nullable)next __attribute__((swift_name("next()")));
@end

__attribute__((swift_name("Shapes")))
@interface PizcoShapes : PizcoBase
- (NSArray<NSString *> *)names __attribute__((swift_name("names()")));
- (NSArray<PizcoPizco *> *)entries __attribute__((swift_name("entries()")));
- (void)observe:(id<PizcoPizco>)observer __attribute__((swift_name("observe(observer:)")));
@end

#pragma pop_macro("_Nullable_result")
#pragma clang diagnostic pop
NS_ASSUME_NONNULL_END
