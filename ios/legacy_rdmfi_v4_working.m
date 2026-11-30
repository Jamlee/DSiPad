// rdmfi.m v4 —— 在 RetroArch 进程内伪造一个 MFi(GameController) 手柄
//
// 对齐目标：RetroArch 1.22.2  input/drivers_joypad/mfi_joypad.m
//   - poll_internal 的 iOS<13 分支：只在 controller.extendedGamepad 上读
//     dpad.up/down/left/right.pressed、buttonA/B/X/Y.pressed、
//     leftShoulder/rightShoulder.pressed、leftTrigger/rightTrigger.pressed、
//     leftThumbstick/rightThumbstick.xAxis/yAxis.value
//   - @available(iOS 12.1) 分支还会读 leftThumbstickButton/rightThumbstickButton.pressed
//   - connect: 读 playerIndex / vendorName / microGamepad / extendedGamepad，
//     调 controller.playerIndex = idx，调 input_autoconfigure_connect
//   - register: iOS<13 只做 controller.controllerPausedHandler = ^{...}
//   - poll: 跳过 mfi_controller_is_siri_remote（microGamepad && !extendedGamepad && vendor=="Remote"）
//
// 因此 microGamepad / gamepad 必须返回 nil；extendedGamepad 返回完整对象。
// 与 v2(NSProxy) 的关键差别：真实 NSObject 子类，ivar 有真实存储。
//
// 模式（app 沙箱内 Documents/rdmfi_mode）：probe / fake / off
// 另外带回滚看门狗：fake 模式 15 秒内如果 RetroArch 一次都没读，自动退回 probe，避免反复硬重启。

#import <Foundation/Foundation.h>
#import <UIKit/UIKit.h>
#import <objc/runtime.h>
#import <dlfcn.h>
#import <signal.h>
#import <execinfo.h>
#import <sys/socket.h>
#import <netinet/in.h>
#import <arpa/inet.h>
#import <unistd.h>
#import <stdarg.h>
#import <time.h>
#import <fcntl.h>
#import <sys/stat.h>
#import <pthread.h>

#define UDP_PORT        9000
#define MAX_READS_STALL 15

/* ---------------- 日志 ---------------- */
static int gLogFD = -1;

static void rdlog_raw(const char *s, size_t n)
{
    if (gLogFD >= 0)
        write(gLogFD, s, n);
}

static void RDLog(const char *fmt, ...)
{
    char buf[900];
    va_list ap;
    int n;
    char line[1024];

    va_start(ap, fmt);
    n = vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    if (n <= 0)
        return;
    if (n > (int)sizeof(buf) - 1)
        n = (int)sizeof(buf) - 1;
    buf[n] = 0;
    n = snprintf(line, sizeof(line), "[%ld] %s\n", (long)(time(NULL) % 100000), buf);
    if (n > 0)
        rdlog_raw(line, (size_t)((n < (int)sizeof(line)) ? n : (int)sizeof(line) - 1));
}

static NSString *rd_docs_path(void)
{
    NSArray *dirs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES);
    if (dirs && dirs.count)
        return [dirs objectAtIndex:0];
    return nil;
}

static void rd_open_log(void)
{
    NSString *d = rd_docs_path();
    if (d) {
        NSString *p = [d stringByAppendingPathComponent:@"/rd_mfi.log"];
        gLogFD = open([p fileSystemRepresentation], O_WRONLY | O_CREAT | O_APPEND, 0644);
    }
    if (gLogFD < 0) {
        mkdir("/tmp/doubao", 0755);
        gLogFD = open("/tmp/doubao/rd_mfi.log", O_WRONLY | O_CREAT | O_APPEND, 0644);
    }
}

static NSString *rd_mode_path(void)
{
    NSString *d = rd_docs_path();
    if (!d)
        return @"/tmp/doubao/rdmfi_mode";
    return [d stringByAppendingPathComponent:@"rdmfi_mode"];
}

static NSString *rd_read_mode(void)
{
    NSString *s = [NSString stringWithContentsOfFile:rd_mode_path()
                                             encoding:NSUTF8StringEncoding
                                                error:NULL];
    if (!s)
        return @"probe";
    s = [s stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (!s.length)
        return @"probe";
    return s;
}

static void rd_write_mode(NSString *m)
{
    [m writeToFile:rd_mode_path() atomically:YES encoding:NSUTF8StringEncoding error:NULL];
}

/* ---------------- 共享输入状态（安卓 udp 帧） ----------------
 * 帧格式：DS4 <seq> <bits_hex> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY>
 */
static volatile uint32_t gBits;
static volatile int      gHatX, gHatY;
static volatile float    gLX, gLY, gRX, gRY, gL2, gR2;
static volatile int      gPktCount;
static volatile int      gHavePacket;
static volatile int      gReadCount;      /* RetroArch 每读一次元素 +1 */
static volatile int      gForceLS;        /* 合成 SELECT 用：让 leftShoulder 临时“按下” */
static volatile int      gUseFake;        /* 1 = 把手柄塞进 +controllers */
static volatile int      gStartPrev, gSelPrev;

#define B(i) ((gBits >> (i)) & 1u)

/* ---------------- 元素对象 ---------------- */

@interface RDButton : NSObject
{
@public
    int _bit;
}
- (instancetype)initWithBit:(int)b;
@end

@implementation RDButton
- (instancetype)initWithBit:(int)b
{
    if ((self = [super init]))
        _bit = b;
    return self;
}
- (BOOL)isPressed
{
    gReadCount++;
    if (_bit == 4 && gForceLS)
        return YES;
    return B(_bit) ? YES : NO;
}
- (float)value
{
    if (_bit == 6)
        return gL2;
    if (_bit == 7)
        return gR2;
    return [self isPressed] ? 1.0f : 0.0f;
}
- (BOOL)isAnalog { return (_bit == 6 || _bit == 7) ? YES : NO; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"button"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDButton bit=%d>", _bit]; }
@end

@interface RDAxis : NSObject
{
@public
    int _axis; /* 0=LX 1=LY 2=RX 3=RY */
}
- (instancetype)initWithAxis:(int)a;
@end

@implementation RDAxis
- (instancetype)initWithAxis:(int)a
{
    if ((self = [super init]))
        _axis = a;
    return self;
}
- (float)value
{
    gReadCount++;
    switch (_axis) {
        case 0: return gLX;
        case 1: return gLY;
        case 2: return gRX;
        default: return gRY;
    }
}
- (BOOL)isAnalog { return YES; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"axis"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDAxis %d>", _axis]; }
@end

/* 方向键 / 摇杆：xAxis+yAxis+四个方向按钮 */
@interface RDStick : NSObject
{
@public
    int _kind; /* 0=dpad 1=left 2=right */
    RDAxis *_xa, *_ya;
    id _up, _down, _left, _right;
}
- (instancetype)initWithKind:(int)k;
@end

/* 方向按钮：直接按 hat/摇杆阈值判定 */
@interface RDDirButton : NSObject
{
@public
    int _kind; /* 0=dpad 1=left 2=right */
    int _dir;  /* 0=up 1=down 2=left 3=right */
}
- (instancetype)initKind:(int)k dir:(int)d;
@end

static BOOL rd_dir_pressed(int kind, int dir)
{
    float dead = 0.30f;
    gReadCount++;
    if (kind == 0) {
        if (dir == 0) return gHatY < 0;
        if (dir == 1) return gHatY > 0;
        if (dir == 2) return gHatX < 0;
        return gHatX > 0;
    }
    float x = (kind == 1) ? gLX : gRX;
    float y = (kind == 1) ? gLY : gRY;
    if (dir == 0) return y < -dead;
    if (dir == 1) return y > dead;
    if (dir == 2) return x < -dead;
    return x > dead;
}

@implementation RDDirButton
- (instancetype)initKind:(int)k dir:(int)d
{
    if ((self = [super init])) { _kind = k; _dir = d; }
    return self;
}
- (BOOL)isPressed { return rd_dir_pressed(_kind, _dir) ? YES : NO; }
- (float)value { return [self isPressed] ? 1.0f : 0.0f; }
- (BOOL)isAnalog { return NO; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"dir"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDDir %d/%d>", _kind, _dir]; }
@end

@implementation RDStick
- (instancetype)initWithKind:(int)k
{
    if ((self = [super init])) {
        _kind = k;
        _xa = [[RDAxis alloc] initWithAxis:(k == 1 ? 0 : 2)];
        _ya = [[RDAxis alloc] initWithAxis:(k == 1 ? 1 : 3)];
        _up = [[RDDirButton alloc] initKind:k dir:0];
        _down = [[RDDirButton alloc] initKind:k dir:1];
        _left = [[RDDirButton alloc] initKind:k dir:2];
        _right = [[RDDirButton alloc] initKind:k dir:3];
    }
    return self;
}
- (id)xAxis { return _xa; }
- (id)yAxis { return _ya; }
- (id)up { return _up; }
- (id)down { return _down; }
- (id)left { return _left; }
- (id)right { return _right; }
- (id)collection { return nil; }
- (BOOL)isAnalog { return YES; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"stick"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDStick %d>", _kind]; }
@end

/* ---------------- extendedGamepad ---------------- */
@interface RDGamepad : NSObject
{
@public
    RDStick *_dpad, *_ls, *_rs;
    RDButton *_a, *_b, *_x, *_y, *_l1, *_r1, *_l2, *_r2, *_l3, *_r3, *_menu, *_opts, *_home;
    id _ctrl;
}
@end

@implementation RDGamepad
- (instancetype)init
{
    if ((self = [super init])) {
        _dpad = [[RDStick alloc] initWithKind:0];
        _ls   = [[RDStick alloc] initWithKind:1];
        _rs   = [[RDStick alloc] initWithKind:2];
        _a    = [[RDButton alloc] initWithBit:0]; /* ✕ */
        _b    = [[RDButton alloc] initWithBit:1]; /* ○ */
        _x    = [[RDButton alloc] initWithBit:2]; /* △ */
        _y    = [[RDButton alloc] initWithBit:3]; /* □ */
        _l1   = [[RDButton alloc] initWithBit:4];
        _r1   = [[RDButton alloc] initWithBit:5];
        _l2   = [[RDButton alloc] initWithBit:6];
        _r2   = [[RDButton alloc] initWithBit:7];
        _l3   = [[RDButton alloc] initWithBit:8];
        _r3   = [[RDButton alloc] initWithBit:9];
        _menu = [[RDButton alloc] initWithBit:10];
        _opts = [[RDButton alloc] initWithBit:11];
        _home = [[RDButton alloc] initWithBit:99];
    }
    return self;
}
- (id)controller { return _ctrl; }
- (id)dpad { return _dpad; }
- (id)buttonA { return _a; }
- (id)buttonB { return _b; }
- (id)buttonX { return _x; }
- (id)buttonY { return _y; }
- (id)leftShoulder { return _l1; }
- (id)rightShoulder { return _r1; }
- (id)leftTrigger { return _l2; }
- (id)rightTrigger { return _r2; }
- (id)leftThumbstick { return _ls; }
- (id)rightThumbstick { return _rs; }
- (id)leftThumbstickButton { return _l3; }
- (id)rightThumbstickButton { return _r3; }
- (id)buttonMenu { return _menu; }
- (id)buttonOptions { return _opts; }
- (id)buttonHome { return _home; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (id)saveSnapshot { return nil; }
- (NSString *)description { return @"<RDGamepad>"; }
@end

/* ---------------- GCController 假冒对象 ---------------- */

static id gFakeController;
static void (^gPausedHandler)(id);

@interface RDController : NSObject
{
@public
    NSInteger _idx;
    RDGamepad *_gp;
}
@end

@implementation RDController
- (instancetype)init
{
    if ((self = [super init])) {
        _idx = 0;
        _gp  = [[RDGamepad alloc] init];
        _gp->_ctrl = self;
    }
    return self;
}
- (NSInteger)playerIndex { gReadCount++; return _idx; }
- (void)setPlayerIndex:(NSInteger)i { _idx = i; RDLog("[v4] setPlayerIndex %ld", (long)i); }
- (NSString *)vendorName { return @"Wireless Controller"; }
- (NSString *)productCategory { return @"MFi"; }
- (BOOL)isAttachedToDevice { return NO; }
- (BOOL)attachedToDevice { return NO; }
- (id)extendedGamepad { gReadCount++; return _gp; }
- (id)microGamepad { gReadCount++; return nil; }  /* 必须 nil，否则被判成 Siri Remote */
- (id)gamepad { gReadCount++; return nil; }
- (id)controllerPausedHandler { return gPausedHandler; }
- (void)setControllerPausedHandler:(id)h
{
    gPausedHandler = h;
    RDLog("[v4] setControllerPausedHandler %s", h ? "ok" : "nil");
}
- (id)haptics { return nil; }
- (id)battery { return nil; }
- (id)light { return nil; }
- (id)motion { return nil; }
- (id)physicalInputProfile { return nil; }
- (NSString *)description { return @"<RDController fake DS4>"; }
@end

/* ---------------- +[GCController controllers] 钩子 ---------------- */
typedef NSArray *(*RDControllersIMP)(id, SEL);
static RDControllersIMP gOrigControllers;
static int gHookInstalled;

static NSArray *rd_controllers_imp(id self, SEL _cmd)
{
    NSArray *real = gOrigControllers ? gOrigControllers(self, _cmd) : nil;
    if (!gUseFake || !gFakeController)
        return real;
    if (!real)
        return @[ gFakeController ];
    if ([real containsObject:gFakeController])
        return real;
    return [real arrayByAddingObject:gFakeController];
}

static void rd_install_hook(void)
{
    Class cls = NSClassFromString(@"GCController");
    if (!cls)
        return;
    Method m = class_getClassMethod(cls, @selector(controllers));
    if (!m)
        return;
    gOrigControllers = (RDControllersIMP)method_getImplementation(m);
    method_setImplementation(m, (IMP)rd_controllers_imp);
    gHookInstalled = 1;
    RDLog("[v4] hook +[GCController controllers] ok");
}

static void rd_post_connect(void)
{
    if (!gFakeController)
        return;
    RDLog("[v4] post GCControllerDidConnectNotification");
    [[NSNotificationCenter defaultCenter] postNotificationName:@"GCControllerDidConnectNotification"
                                                        object:gFakeController];
}

/* ---------------- UDP 接收 ---------------- */
static void rd_udp_thread(void)
{
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) { RDLog("[v4] socket fail"); return; }

    int one = 1, rcv = 1 << 20;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof(rcv));

    struct sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_ANY);
    a.sin_port = htons(UDP_PORT);
    if (bind(fd, (struct sockaddr *)&a, sizeof(a)) < 0) {
        RDLog("[v4] bind %d fail", UDP_PORT);
        close(fd);
        return;
    }
    RDLog("[v4] UDP listening %d", UDP_PORT);

    char buf[256];
    for (;;) {
        ssize_t n = recv(fd, buf, sizeof(buf) - 1, 0);
        if (n <= 0)
            continue;
        buf[n] = 0;

        int seq = 0, hx = 0, hy = 0;
        unsigned bits = 0;
        float lx = 0, ly = 0, rx = 0, ry = 0, l2 = 0, r2 = 0;
        if (sscanf(buf, "DS4 %d %x %f %f %f %f %f %f %d %d",
                   &seq, &bits, &lx, &ly, &rx, &ry, &l2, &r2, &hx, &hy) < 10)
            continue;

        gBits = bits; gHatX = hx; gHatY = hy;
        /* DS4 的 ABS_Y 与 RetroArch 的 yAxis 方向相反：上推给的是 -1，这里翻一次 */
        gLX = lx; gLY = -ly; gRX = rx; gRY = -ry; gL2 = l2; gR2 = r2;
        gHavePacket = 1;
        int cnt = ++gPktCount;

        /* START：iOS12 只能经 controllerPausedHandler 产生 100ms 脉冲 */
        int st = (bits >> 10) & 1;
        if (st && !gStartPrev && gPausedHandler) {
            dispatch_async(dispatch_get_main_queue(), ^{ if (gPausedHandler) gPausedHandler(gFakeController); });
        }
        gStartPrev = st;

        /* SELECT：伪装 LS+Menu 组合，让 handler 走 SELECT 分支 */
        int se = (bits >> 11) & 1;
        if (se && !gSelPrev && gPausedHandler) {
            dispatch_async(dispatch_get_main_queue(), ^{
                gForceLS = 1;
                if (gPausedHandler) gPausedHandler(gFakeController);
                dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.15 * NSEC_PER_SEC)),
                               dispatch_get_main_queue(), ^{ gForceLS = 0; });
            });
        }
        gSelPrev = se;

        if (cnt % 200 == 1)
            RDLog("[v4] pkt #%d bits=%x hat=%d/%d l=%f,%f r=%f,%f", cnt, bits, hx, hy, lx, ly, rx, ry);
    }
}

/* ---------------- 看门狗：fake 无读取则自动回滚 ---------------- */
static void rd_watchdog(void)
{
    time_t t0 = time(NULL);
    int reported = 0;
    for (;;) {
        sleep(2);
        if (!gUseFake)
            continue;
        if (!reported && gHavePacket) {
            RDLog("[v4] watchdog: fake 已启用，前 %.0fs 读取次数=%d",
                  (double)(time(NULL) - t0), (int)gReadCount);
            reported = 1;
        }
        if (gReadCount == 0 && (time(NULL) - t0) > MAX_READS_STALL && gHavePacket) {
            RDLog("[v4] watchdog: %ds 内 RetroArch 未读取手柄，回滚到 probe", MAX_READS_STALL);
            gUseFake = 0;
            gFakeController = nil;
            rd_write_mode(@"probe");
            return;
        }
    }
}

static void rd_spawn(void (*fn)(void))
{
    pthread_t th;
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    pthread_create(&th, &at, (void (*)(void *))fn, NULL);
}

/* ---------------- 异常兜底 ---------------- */
static void rd_exception_handler(NSException *e)
{
    RDLog("[v4] 未捕获异常: %s / %s", [[e name] UTF8String], [[e reason] UTF8String]);
    void *callstack[32];
    int frames = backtrace(callstack, 32);
    backtrace_symbols_fd(callstack, frames, gLogFD);
}

static void rd_signal_handler(int sig)
{
    char msg[96];
    int n = snprintf(msg, sizeof(msg), "[%ld] [v4] signal %d\n", (long)(time(NULL) % 100000), sig);
    rdlog_raw(msg, (size_t)n);
    void *callstack[32];
    int frames = backtrace(callstack, 32);
    backtrace_symbols_fd(callstack, frames, gLogFD);
    _exit(1);
}

/* ---------------- 入口 ---------------- */
__attribute__((constructor))
static void rdmfi_init(void)
{
    rd_open_log();
    RDLog("[v4] ===== rdmfi v4 load (RetroArch 1.22.2 / iOS12 branch) =====");

    NSSetUncaughtExceptionHandler(&rd_exception_handler);
    signal(SIGSEGV, rd_signal_handler);
    signal(SIGBUS,  rd_signal_handler);
    signal(SIGABRT, rd_signal_handler);

    /* GameController 必须已加载，RetroArch 动态链接了它 */
    dlopen("/System/Library/Frameworks/GameController.framework/GameController", RTLD_NOW);

    NSString *mode = rd_read_mode();
    RDLog("[v4] 模式 = %s", [mode UTF8String]);

    if ([mode isEqualToString:@"off"])
        return;

    rd_install_hook();
    rd_spawn(rd_udp_thread);

    if ([mode isEqualToString:@"fake"]) {
        gFakeController = [[RDController alloc] init];
        gUseFake = 1;
        RDLog("[v4] 已创建假手柄 vender=Wireless Controller playerIndex=0");
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(2.0 * NSEC_PER_SEC)),
                       dispatch_get_main_queue(), ^{ rd_post_connect(); });
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(5.0 * NSEC_PER_SEC)),
                       dispatch_get_main_queue(), ^{ rd_post_connect(); });
        rd_spawn(rd_watchdog);
    } else {
        RDLog("[v4] probe：只挂钩与收包，不塞手柄");
    }
}
