NS_ASSUME_NONNULL_BEGIN

@interface PizcoPizco : PizcoBase
- (NSDictionary<NSString *, PizcoFoo *> *)table;
- (NSSet<PizcoPizco *> *)seen;
- (PizcoKotlinArray<PizcoRunOutcome *> *)outcomes __attribute__((swift_name("outcomes()")));
@end

NS_ASSUME_NONNULL_END
