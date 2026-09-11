NS_ASSUME_NONNULL_BEGIN

@interface PizcoPizco : PizcoBase
- (NSDictionary<NSString *, PizcoFoo *> *)table;
- (NSSet<PizcoPizco *> *)seen;
@end

NS_ASSUME_NONNULL_END
