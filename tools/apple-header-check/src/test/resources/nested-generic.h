NS_ASSUME_NONNULL_BEGIN

@interface PizcoPizco : PizcoBase
- (NSArray<NSArray<PizcoPizco *> *> *)rows;
- (NSDictionary<NSString *, NSArray<PizcoFoo *> *> *)groups;
@end

NS_ASSUME_NONNULL_END
