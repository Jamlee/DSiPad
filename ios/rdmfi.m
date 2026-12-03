// rdmfi.m v5 —— RetroArch 进程内的虚拟 MFi 手柄（最多 4 个，对应 1P–4P）
//
// 对齐 RetroArch 1.22.2 input/drivers_joypad/mfi_joypad.m 的 iOS<13 分支：
//   - 只读 extendedGamepad（microGamepad / gamepad 必须 nil）
//   - dpad.{up,down,left,right}.pressed、buttonA/B/X/Y.pressed、
//     leftShoulder/rightShoulder.pressed、leftTrigger/rightTrigger.pressed + .value、
//     leftThumbstick/rightThumbstick.{xAxis,yAxis}.value
//   - @available(iOS 12.1) 会读 leftThumbstickButton/rightThumbstickButton.pressed
//   - iOS<13 register 只设 controllerPausedHandler（Start/Select 靠这个回调出脉冲）
//
// 输入来源：本机 UDP 9003（DsiPad 在 9000 收包后转发过来）
//   DS4P <port> <seq> <bits_hex> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY>
//   兼容旧格式 DS4 <seq> <bits> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY>（按 port 0）
// 端口按“首次收到包”动态创建，避免给 RetroArch 塞 4 个空手柄。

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

#define UDP_PORT   9003
#define N_PORTS    4
#define STALL_SEC  15

/* ---------------- 日志 ---------------- */
static int gLogFD = -1;

static void rdlog_raw(const char *s, size_t n) { if (gLogFD >= 0) write(gLogFD, s, n); }

static void RDLog(const char *fmt, ...)
{
    char buf[900], line[1024];
    va_list ap;
    int n;

    va_start(ap, fmt);
    n = vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    if (n <= 0) return;
    if (n > (int)sizeof(buf) - 1) n = (int)sizeof(buf) - 1;
    buf[n] = 0;
    n = snprintf(line, sizeof(line), "[%ld] %s\n", (long)(time(NULL) % 100000), buf);
    if (n > 0) rdlog_raw(line, (size_t)((n < (int)sizeof(line)) ? n : (int)sizeof(line) - 1));
}

static NSString *rd_docs_path(void)
{
    NSArray *dirs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES);
    return (dirs && dirs.count) ? [dirs objectAtIndex:0] : nil;
}

static void rd_open_log(void)
{
    NSString *d = rd_docs_path();
    if (d) {
        NSString *p = [d stringByAppendingPathComponent:@"/rd_mfi.log"];
        /* 超过 2MB 就留一份 .1 重新开始：watchdog 每 5 秒一行，长期挂机会把磁盘吃满 */
        NSFileManager *fm = [NSFileManager defaultManager];
        NSDictionary *at = [fm attributesOfItemAtPath:p error:NULL];
        if (at && [at fileSize] > 2 * 1024 * 1024) {
            NSString *bak = [p stringByAppendingString:@".1"];
            [fm removeItemAtPath:bak error:NULL];
            [fm moveItemAtPath:p toPath:bak error:NULL];
        }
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
    if (!d) return @"/tmp/doubao/rdmfi_mode";
    return [d stringByAppendingPathComponent:@"rdmfi_mode"];
}

static NSString *rd_read_mode(void)
{
    NSString *s = [NSString stringWithContentsOfFile:rd_mode_path()
                                             encoding:NSUTF8StringEncoding
                                                error:NULL];
    if (!s) return @"probe";
    s = [s stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    return s.length ? s : @"probe";
}

static void rd_write_mode(NSString *m)
{
    [m writeToFile:rd_mode_path() atomically:YES encoding:NSUTF8StringEncoding error:NULL];
}

/* ---------------- 每个端口的状态 ---------------- */
typedef struct {
    volatile uint32_t bits;
    volatile int   hatX, hatY;
    volatile float lx, ly, rx, ry, l2, r2;
    volatile int   have;
    volatile int   reads;
    volatile int   pkts;
    volatile time_t lastPkt;   /* 最后一次收到包的时间：用来收掉没人用的端口 */
} RDPort;

static RDPort gPorts[N_PORTS];
static volatile double gRtt[N_PORTS];   /* dsipadd 按端口推来的平滑 RTT(ms)，0 = 未知 */
static volatile int gUseFake;
static volatile int gForceLS[N_PORTS];
static volatile int gStartPrev[N_PORTS], gSelPrev[N_PORTS];

#define BP(p, i) ((gPorts[p].bits >> (i)) & 1u)

/* ---------------- 元素对象 ---------------- */
@interface RDBtn : NSObject
{ @public int _port; int _bit; }
- (instancetype)initPort:(int)p bit:(int)b;
@end

@implementation RDBtn
- (instancetype)initPort:(int)p bit:(int)b
{
    if ((self = [super init])) { _port = p; _bit = b; }
    return self;
}
- (BOOL)isPressed
{
    gPorts[_port].reads++;
    if (_bit == 4 && gForceLS[_port]) return YES;
    return BP(_port, _bit) ? YES : NO;
}
- (float)value
{
    if (_bit == 6) return gPorts[_port].l2;
    if (_bit == 7) return gPorts[_port].r2;
    return [self isPressed] ? 1.0f : 0.0f;
}
- (BOOL)isAnalog { return (_bit == 6 || _bit == 7) ? YES : NO; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"button"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDBtn p%d bit=%d>", _port, _bit]; }
@end

@interface RDAxis : NSObject
{ @public int _port; int _axis; }
- (instancetype)initPort:(int)p axis:(int)a;
@end

@implementation RDAxis
- (instancetype)initPort:(int)p axis:(int)a
{
    if ((self = [super init])) { _port = p; _axis = a; }
    return self;
}
- (float)value
{
    RDPort *s = &gPorts[_port];
    s->reads++;
    /* 存储里一律保留协议原方向（推上 = 负），只在交给 RetroArch 的这一步翻 Y。
       GCController 的 yAxis 向上为正，和 evdev 的 ABS_Y 相反。 */
    switch (_axis) {
        case 0: return s->lx;
        case 1: return -s->ly;
        case 2: return s->rx;
        default: return -s->ry;
    }
}
- (BOOL)isAnalog { return YES; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"axis"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDAxis p%d a%d>", _port, _axis]; }
@end

static BOOL rd_dir_pressed(int p, int kind, int dir)
{
    float dead = 0.30f;
    RDPort *s = &gPorts[p];
    s->reads++;
    if (kind == 0) {
        if (dir == 0) return s->hatY < 0;
        if (dir == 1) return s->hatY > 0;
        if (dir == 2) return s->hatX < 0;
        return s->hatX > 0;
    }
    float x = (kind == 1) ? s->lx : s->rx;
    float y = (kind == 1) ? s->ly : s->ry;
    if (dir == 0) return y < -dead;
    if (dir == 1) return y > dead;
    if (dir == 2) return x < -dead;
    return x > dead;
}

@interface RDDir : NSObject
{ @public int _port; int _kind; int _dir; }
- (instancetype)initPort:(int)p kind:(int)k dir:(int)d;
@end

@implementation RDDir
- (instancetype)initPort:(int)p kind:(int)k dir:(int)d
{
    if ((self = [super init])) { _port = p; _kind = k; _dir = d; }
    return self;
}
- (BOOL)isPressed { return rd_dir_pressed(_port, _kind, _dir) ? YES : NO; }
- (float)value { return [self isPressed] ? 1.0f : 0.0f; }
- (BOOL)isAnalog { return NO; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return nil; }
- (void)setValueChangedHandler:(id)h { (void)h; }
- (NSString *)localizedName { return @"dir"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDDir p%d>", _port]; }
@end

@interface RDStick : NSObject
{ @public int _port; int _kind; RDAxis *_xa, *_ya; id _up, _down, _left, _right; }
- (instancetype)initPort:(int)p kind:(int)k;
@end

@implementation RDStick
- (instancetype)initPort:(int)p kind:(int)k
{
    if ((self = [super init])) {
        _port = p; _kind = k;
        _xa = [[RDAxis alloc] initPort:p axis:(k == 1 ? 0 : 2)];
        _ya = [[RDAxis alloc] initPort:p axis:(k == 1 ? 1 : 3)];
        _up    = [[RDDir alloc] initPort:p kind:k dir:0];
        _down  = [[RDDir alloc] initPort:p kind:k dir:1];
        _left  = [[RDDir alloc] initPort:p kind:k dir:2];
        _right = [[RDDir alloc] initPort:p kind:k dir:3];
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
- (NSString *)description { return [NSString stringWithFormat:@"<RDStick p%d>", _port]; }
@end

@interface RDGamepad : NSObject
{
@public
    int _port;
    RDStick *_dpad, *_ls, *_rs;
    RDBtn *_a, *_b, *_x, *_y, *_l1, *_r1, *_l2, *_r2, *_l3, *_r3, *_menu, *_opts, *_home;
    id _ctrl;
}
- (instancetype)initPort:(int)p;
@end

@implementation RDGamepad
- (instancetype)initPort:(int)p
{
    if ((self = [super init])) {
        _port = p;
        _dpad = [[RDStick alloc] initPort:p kind:0];
        _ls   = [[RDStick alloc] initPort:p kind:1];
        _rs   = [[RDStick alloc] initPort:p kind:2];
        _a    = [[RDBtn alloc] initPort:p bit:0];   /* ✕ */
        _b    = [[RDBtn alloc] initPort:p bit:1];   /* ○ */
        _x    = [[RDBtn alloc] initPort:p bit:2];   /* △ */
        _y    = [[RDBtn alloc] initPort:p bit:3];   /* □ */
        _l1   = [[RDBtn alloc] initPort:p bit:4];
        _r1   = [[RDBtn alloc] initPort:p bit:5];
        _l2   = [[RDBtn alloc] initPort:p bit:6];
        _r2   = [[RDBtn alloc] initPort:p bit:7];
        _l3   = [[RDBtn alloc] initPort:p bit:8];
        _r3   = [[RDBtn alloc] initPort:p bit:9];
        _menu = [[RDBtn alloc] initPort:p bit:10];
        _opts = [[RDBtn alloc] initPort:p bit:11];
        _home = [[RDBtn alloc] initPort:p bit:99];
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
- (NSString *)description { return [NSString stringWithFormat:@"<RDGamepad p%d>", _port]; }
@end

/* ---------------- 假 GCController ---------------- */
static id gCtls[N_PORTS];
static void (^gPaused[N_PORTS])(id);

@interface RDController : NSObject
{ @public int _port; RDGamepad *_gp; }
@end

@implementation RDController
- (instancetype)initPort:(int)p
{
    if ((self = [super init])) {
        _port = p;
        _gp = [[RDGamepad alloc] initPort:p];
        _gp->_ctrl = self;
    }
    return self;
}
- (NSInteger)playerIndex { gPorts[_port].reads++; return _port; }
- (void)setPlayerIndex:(NSInteger)i { (void)i; }   /* 固定绑定 port，不接受重排 */
- (NSString *)vendorName { return @"Wireless Controller"; }
- (NSString *)productCategory { return @"MFi"; }
- (BOOL)isAttachedToDevice { return NO; }
- (BOOL)attachedToDevice { return NO; }
- (id)extendedGamepad { gPorts[_port].reads++; return _gp; }
- (id)microGamepad { gPorts[_port].reads++; return nil; }
- (id)gamepad { gPorts[_port].reads++; return nil; }
- (id)controllerPausedHandler { return gPaused[_port]; }
- (void)setControllerPausedHandler:(id)h
{
    gPaused[_port] = h;
    RDLog("[v5] p%d pausedHandler %s", _port, h ? "ok" : "nil");
}
- (id)haptics { return nil; }
- (id)battery { return nil; }
- (id)light { return nil; }
- (id)motion { return nil; }
- (id)physicalInputProfile { return nil; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDController p%d>", _port]; }
@end

/* ---------------- +[GCController controllers] ---------------- */
typedef NSArray *(*CtrlIMP)(id, SEL);
static CtrlIMP gOrigControllers;

static volatile int gQueries;

static NSArray *rd_controllers_imp(id self, SEL _cmd)
{
    gQueries++;
    NSArray *real = gOrigControllers ? gOrigControllers(self, _cmd) : nil;
    if (!gUseFake) return real;

    NSMutableArray *out = real ? [NSMutableArray arrayWithArray:real] : [NSMutableArray array];
    for (int p = 0; p < N_PORTS; p++) {
        id c = gCtls[p];
        if (c && ![out containsObject:c]) [out addObject:c];
    }
    return out;
}

static void rd_install_hook(void)
{
    Class cls = NSClassFromString(@"GCController");
    Method m = cls ? class_getClassMethod(cls, @selector(controllers)) : NULL;
    if (!m) return;
    gOrigControllers = (CtrlIMP)method_getImplementation(m);
    method_setImplementation(m, (IMP)rd_controllers_imp);
    RDLog("[v5] hook +[GCController controllers] ok");
}

static void rd_post_connect(int p)
{
    if (!gCtls[p]) return;
    RDLog("[v5] p%d post GCControllerDidConnectNotification", p);
    [[NSNotificationCenter defaultCenter] postNotificationName:@"GCControllerDidConnectNotification"
                                                        object:gCtls[p]];
}

/** 收掉一个端口的假手柄：先从列表里摘掉，再广播断开，RetroArch 才会删卡 */
static void rd_post_disconnect(int p)
{
    id c = gCtls[p];
    if (!c) return;
    gCtls[p] = nil;
    RDLog("[v5] 收掉 P%d 假手柄（端口空闲）", p + 1);
    dispatch_async(dispatch_get_main_queue(), ^{
        [[NSNotificationCenter defaultCenter] postNotificationName:@"GCControllerDidDisconnectNotification"
                                                            object:c];
    });
}

/* ---------------- UDP ---------------- */
static void rd_fire_pause(int p)
{
    void (^h)(id) = gPaused[p];
    if (!h) return;
    dispatch_async(dispatch_get_main_queue(), ^{ if (h) h(gCtls[p]); });
}

/* ---------------- 延时悬浮条 ---------------- */
/* 装在 RetroArch 进程里，所以能直接盖一个高 level 的 UIWindow 在游戏画面上。
   内容形如：
       P1  9.8ms
       P2 11.2ms
   数据来自 dsipadd 的 "RTT <port> <ms>"，那是按端口各发探针量出来的。
   窗口只在自己的矩形内吃触摸，其余位置返回 nil 穿透给 RetroArch。 */
@interface RDHudWindow : UIWindow
- (void)handlePan:(UIPanGestureRecognizer *)g;
@end

@implementation RDHudWindow
- (UIView *)hitTest:(CGPoint)point withEvent:(UIEvent *)event
{
    UIView *hit = [super hitTest:point withEvent:event];
    if (hit == self) return nil;
    if (hit == self.rootViewController.view) return nil;
    return hit;
}

/* 拖动：整块跟着手指走，夹在屏幕内。刷新只改尺寸，不改 origin，所以位置能留住 */
- (void)handlePan:(UIPanGestureRecognizer *)g
{
    CGPoint d = [g translationInView:nil];
    [g setTranslation:CGPointZero inView:nil];

    CGRect f = self.frame;
    f.origin.x += d.x;
    f.origin.y += d.y;
    CGRect scr = [UIScreen mainScreen].bounds;
    CGFloat maxX = scr.size.width - f.size.width;
    CGFloat maxY = scr.size.height - f.size.height;
    /* 横竖屏切换后 maxX/maxY 可能小于 0 */
    if (maxX < 0) maxX = 0;
    if (maxY < 0) maxY = 0;
    if (f.origin.x < 0) f.origin.x = 0;
    if (f.origin.y < 0) f.origin.y = 0;
    if (f.origin.x > maxX) f.origin.x = maxX;
    if (f.origin.y > maxY) f.origin.y = maxY;
    self.frame = f;
}
@end

static RDHudWindow *gHudWin;
static UIView     *gHudBox;
static UILabel    *gHudLabel;

static void rd_hud_refresh(void)
{
    if (!gHudWin || !gHudLabel) return;

    NSMutableString *s = [NSMutableString string];
    int n = 0;
    double worst = 0;
    for (int p = 0; p < N_PORTS; p++) {
        if (!gPorts[p].have) continue;
        double v = gRtt[p];
        if (v <= 0) [s appendFormat:@"P%d   --\n", p + 1];
        else        [s appendFormat:@"P%d  %4.1fms\n", p + 1, v];
        if (v > worst) worst = v;
        n++;
    }
    if (n == 0) {
        gHudWin.hidden = YES;          /* 一个手柄都没有就别占着屏幕 */
        return;
    }
    gHudWin.hidden = NO;
    if ([s hasSuffix:@"\n"]) [s deleteCharactersInRange:NSMakeRange(s.length - 1, 1)];

    /* 绿 <20 / 黄 20~40 / 红 >40，全条同色，一眼看出链路状态 */
    UIColor *c;
    if (worst > 40)      c = [UIColor colorWithRed:1.00 green:0.36 blue:0.30 alpha:1];
    else if (worst > 20) c = [UIColor colorWithRed:1.00 green:0.82 blue:0.30 alpha:1];
    else                 c = [UIColor colorWithRed:0.35 green:1.00 blue:0.55 alpha:1];

    gHudLabel.text = s;
    gHudLabel.textColor = c;
    CGFloat h = 8 + 20 * n;
    /* 只改尺寸、保持 origin：拖动后的位置不能被每 0.3 秒的刷新拉回左上角 */
    CGRect f = gHudWin.frame;
    f.size = CGSizeMake(126, h);
    gHudWin.frame = f;
    gHudBox.frame = CGRectMake(0, 0, 126, h);
    gHudLabel.frame = CGRectMake(10, 4, 106, h - 8);
}

static void rd_hud_tick(void)
{
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.3 * NSEC_PER_SEC)),
                   dispatch_get_main_queue(), ^{
        rd_hud_refresh();
        rd_hud_tick();
    });
}

static void rd_hud_start(void)
{
    dispatch_async(dispatch_get_main_queue(), ^{
        if (gHudWin) return;
        RDHudWindow *w = [[RDHudWindow alloc] initWithFrame:CGRectMake(14, 14, 126, 28)];
        w.windowLevel = UIWindowLevelStatusBar + 10;
        w.backgroundColor = [UIColor clearColor];
        w.userInteractionEnabled = YES;   /* 只用来拖，命中范围由 hitTest 收窄 */
        w.hidden = YES;

        UIViewController *vc = [[UIViewController alloc] init];
        vc.view.backgroundColor = [UIColor clearColor];

        UIView *box = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 126, 28)];
        box.backgroundColor = [UIColor colorWithWhite:0.0 alpha:0.45];
        box.layer.cornerRadius = 9;
        box.layer.masksToBounds = YES;
        box.userInteractionEnabled = YES;
        [box addGestureRecognizer:[[UIPanGestureRecognizer alloc]
                                  initWithTarget:(id)w action:@selector(handlePan:)]];

        UILabel *l = [[UILabel alloc] initWithFrame:CGRectMake(10, 4, 106, 20)];
        l.numberOfLines = 0;
        l.font = [UIFont fontWithName:@"Menlo" size:13];
        if (!l.font) l.font = [UIFont systemFontOfSize:13];
        l.textColor = [UIColor colorWithRed:0.35 green:1.00 blue:0.55 alpha:1];
        l.userInteractionEnabled = NO;
        [box addSubview:l];

        [vc.view addSubview:box];
        w.rootViewController = vc;
        /* 不 makeKeyAndVisible：那会把 RetroArch 的 key window 抢走，
           可能影响它的键盘/手柄可视化；只把 hidden 打开、level 抬高就够显示 */
        w.hidden = YES;                   /* 等真有手柄再显示 */

        gHudWin = w;
        gHudBox = box;
        gHudLabel = l;
        RDLog("[v5] 延时悬浮条已创建（可拖动）");
        rd_hud_tick();
    });
}

static void rd_udp_thread(void)
{
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) { RDLog("[v5] socket fail"); return; }

    int one = 1, rcv = 1 << 20;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof(rcv));

    struct sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    /* 只收本机回环：dsipadd 和 RetroArch 都在同一台 iPad 上，
       绑 INADDR_ANY 会让局域网里的扫描包也进这条热路径 */
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons(UDP_PORT);
    if (bind(fd, (struct sockaddr *)&a, sizeof(a)) < 0) {
        RDLog("[v5] bind %d fail", UDP_PORT);
        close(fd);
        return;
    }
    RDLog("[v5] UDP listening %d", UDP_PORT);

    char buf[256];
    for (;;) {
        ssize_t n = recv(fd, buf, sizeof(buf) - 1, 0);
        if (n <= 0) continue;
        buf[n] = 0;

        int p = 0, seq = 0, hx = 0, hy = 0;
        unsigned bits = 0;
        float lx = 0, ly = 0, rx = 0, ry = 0, l2 = 0, r2 = 0;

        /* dsipadd 按端口推进来的 RTT，只给悬浮条用，不进手柄通路 */
        if (buf[0] == 'R' && buf[1] == 'T' && buf[2] == 'T') {
            int rp = -1;
            double rv = 0;
            if (sscanf(buf, "RTT %d %lf", &rp, &rv) == 2 && rp >= 0 && rp < N_PORTS)
                gRtt[rp] = rv;
            continue;
        }

        if (buf[0] == 'D' && buf[3] == 'P') {
            if (sscanf(buf, "DS4P %d %d %x %f %f %f %f %f %f %d %d",
                       &p, &seq, &bits, &lx, &ly, &rx, &ry, &l2, &r2, &hx, &hy) < 11)
                continue;
        } else {
            if (sscanf(buf, "DS4 %d %x %f %f %f %f %f %f %d %d",
                       &seq, &bits, &lx, &ly, &rx, &ry, &l2, &r2, &hx, &hy) < 10)
                continue;
        }
        if (p < 0 || p >= N_PORTS) continue;

        RDPort *s = &gPorts[p];
        s->bits = bits; s->hatX = hx; s->hatY = hy;
        /* 用户口径「前就是前」：安卓侧已把 ABS_X/ABS_Y 归一化成 -1..1，
           这里原样交给 RetroArch，不再翻 Y（翻了街机里推上会变成下）。 */
        s->lx = lx; s->ly = ly; s->rx = rx; s->ry = ry;
        s->l2 = l2; s->r2 = r2;
        s->have = 1;
        s->lastPkt = time(NULL);
        int cnt = ++s->pkts;

        /* 首次收到该端口的包 → 创建手柄并通知 RetroArch */
        if (gUseFake && !gCtls[p]) {
            gCtls[p] = [[RDController alloc] initPort:p];
            RDLog("[v5] 创建 P%d 假手柄", p + 1);
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(1.0 * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{ rd_post_connect(p); });
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3.0 * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{ rd_post_connect(p); });
        }

        /* iOS12：Start / Select 只能通过 controllerPausedHandler 出脉冲 */
        int st = (bits >> 10) & 1;
        if (st && !gStartPrev[p]) rd_fire_pause(p);
        gStartPrev[p] = st;

        int se = (bits >> 11) & 1;
        if (se && !gSelPrev[p] && gPaused[p]) {
            dispatch_async(dispatch_get_main_queue(), ^{
                gForceLS[p] = 1;
                rd_fire_pause(p);
                dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.15 * NSEC_PER_SEC)),
                               dispatch_get_main_queue(), ^{ gForceLS[p] = 0; });
            });
        }
        gSelPrev[p] = se;

        if (cnt % 200 == 1)
            RDLog("[v5] P%d pkt #%d bits=%x hat=%d/%d l=%f,%f r=%f,%f",
                  p + 1, cnt, bits, hx, hy, lx, ly, rx, ry);
    }
}

/* ---------------- 看门狗 ---------------- */
static void rd_watchdog(void)
{
    time_t t0 = time(NULL);
    for (;;) {
        sleep(5);
        if (!gUseFake) continue;
        RDLog("[v5] watchdog: %.0fs，读取计数 %d/%d/%d/%d，controllers 查询 %d",
              (double)(time(NULL) - t0),
              gPorts[0].reads, gPorts[1].reads, gPorts[2].reads, gPorts[3].reads, gQueries);
        int any = 0;
        for (int p = 0; p < N_PORTS; p++) {
            if (gPorts[p].have) any = 1;
        }

        /* 端口没人用了：把假手柄收掉并通知断开，免得 RetroArch
           里一直挂着空端口（P1 留着不删，它是常驻的那只） */
        for (int p = 1; p < N_PORTS; p++) {
            if (!gCtls[p]) continue;
            if (gPorts[p].have && time(NULL) - gPorts[p].lastPkt > 8) {
                gPorts[p].have = 0;
                rd_post_disconnect(p);
            }
        }

        if (!any) continue;

        int stall = 1, tot = 0;
        for (int p = 0; p < N_PORTS; p++) {
            if (!gPorts[p].have) continue;
            tot += gPorts[p].reads;
            if (gPorts[p].reads > 0) stall = 0;
        }
        if (stall && (time(NULL) - t0) > STALL_SEC) {
            RDLog("[v5] 注意：%ds 无读取，但保留 fake（回滚会让手柄消失）", STALL_SEC);
        }
    }
}

static void rd_spawn(void (*fn)(void))
{
    pthread_t th;
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    pthread_create(&th, &at, (void *(*)(void *))fn, NULL);
}

/* ---------------- 兜底 ---------------- */
static void rd_exception_handler(NSException *e)
{
    RDLog("[v5] 未捕获异常: %s / %s", [[e name] UTF8String], [[e reason] UTF8String]);
    void *cs[32];
    int n = backtrace(cs, 32);
    backtrace_symbols_fd(cs, n, gLogFD);
}

static void rd_signal_handler(int sig)
{
    char m[96];
    int n = snprintf(m, sizeof(m), "[%ld] [v5] signal %d\n", (long)(time(NULL) % 100000), sig);
    rdlog_raw(m, (size_t)n);
    void *cs[32];
    int k = backtrace(cs, 32);
    backtrace_symbols_fd(cs, k, gLogFD);
    _exit(1);
}

/* ---------------- 入口 ---------------- */
__attribute__((constructor))
static void rdmfi_init(void)
{
    rd_open_log();
    RDLog("[v5] ===== rdmfi v5 load (4 ports) =====");

    NSSetUncaughtExceptionHandler(&rd_exception_handler);
    signal(SIGSEGV, rd_signal_handler);
    signal(SIGBUS,  rd_signal_handler);
    signal(SIGABRT, rd_signal_handler);

    dlopen("/System/Library/Frameworks/GameController.framework/GameController", RTLD_NOW);

    NSString *mode = rd_read_mode();
    RDLog("[v5] 模式 = %s", [mode UTF8String]);
    if ([mode isEqualToString:@"off"]) return;

    rd_install_hook();
    rd_spawn(rd_udp_thread);

    if ([mode isEqualToString:@"fake"]) {
        gUseFake = 1;
        /* 关键：RetroArch 的 mfi 驱动在初始化时缓存控制器列表，
           等首包才创建就太晚了，所以启动先把 P1/P2 建出来并反复补通知 */
        /* 只预建 P1：多建的端口 RetroArch 会当成「多了个手柄」，
           真的插第二只时再按首包新建（见收包处） */
        for (int p = 0; p < 1; p++) {
            if (!gCtls[p]) {
                gCtls[p] = [[RDController alloc] initPort:p];
                RDLog("[v5] 启动预建 P%d 假手柄", p + 1);
            }
        }
        for (double d = 1.0; d <= 9.0; d += 1.5) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(d * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{
                rd_post_connect(0);
            });
        }
        RDLog("[v5] fake 已启用（预建 P1，其余端口按首包新建）");
        rd_spawn(rd_watchdog);
        rd_hud_start();
    } else {
        RDLog("[v5] probe：只挂钩与收包");
    }
}
