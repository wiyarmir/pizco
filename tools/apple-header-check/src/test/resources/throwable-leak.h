#import <Foundation/Foundation.h>

@class PizcoKotlinThrowable, PizcoShapes;

__attribute__((swift_name("Shapes")))
@interface PizcoShapes : PizcoBase
- (instancetype)initWithCause:(PizcoKotlinThrowable * _Nullable)cause __attribute__((swift_name("init(cause:)"))) __attribute__((objc_designated_initializer));
- (PizcoKotlinThrowable * _Nullable)lastFailure __attribute__((swift_name("lastFailure()")));
@property (readonly) PizcoKotlinThrowable * _Nullable cause __attribute__((swift_name("cause")));
@end
