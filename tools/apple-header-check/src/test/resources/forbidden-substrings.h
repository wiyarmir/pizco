NS_ASSUME_NONNULL_BEGIN

@interface PizcoPizco : PizcoBase
@property (readonly) PizcoArrow_coreEither *either;
- (PizcoKotlinUnit *)perform;
- (void)fail:(PizcoKotlinThrowable *)error;
@property (readonly) PizcoKotlinBase *root;
@end

NS_ASSUME_NONNULL_END
