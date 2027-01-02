// rdmfi.m v5 — a fake MFi controller injected into RetroArch and PPSSPP
// (up to 4 ports, P1–P4).
//
// Two consumers read this fake controller in different ways, so every element
// keeps both paths:
//   - RetroArch polls .pressed / .value on each element.
//   - PPSSPP registers valueChangedHandler blocks on each element and never
//     polls; those blocks are stored and fired on the main thread when the
//     element's state changes.
//
// Matches the extendedGamepad profile (microGamepad / gamepad stay nil):
//   - dpad.{up,down,left,right}.pressed, buttonA/B/X/Y.pressed,
//     leftShoulder/rightShoulder.pressed, leftTrigger/rightTrigger.value,
//     leftThumbstick/rightThumbstick.{xAxis,yAxis}.value
//   - leftThumbstickButton/rightThumbstickButton.pressed (iOS 12.1+)
//   - Pre-iOS 13 Start/Select also pulse through controllerPausedHandler
//
// Input comes from a loopback UDP port chosen for the host app: RetroArch 9003, PPSSPP 9004,
// forwarded here by dsipadd from port 9000.
//   DS4P <port> <seq> <bits_hex> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY>
//   Legacy DS4 <seq> <bits> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY> (port 0).
// A controller is created on the first packet for its port, so no empty pads
// are injected.
//
// Each injected process owns its own loopback port, so a stuck background app holding
// its fd cannot block the other app's input. The app still releases its fd on resignActive
// and rebinds on becomeActive for a clean later relaunch.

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

#include "proto.h"
#include "rdlogic.h"   /* pure decisions, shared with the host-compiled cases in test/LogicTest.m */
#define N_PORTS    RD_MAX_PORTS
#define STALL_SEC  RD_STALL_SEC

/* Each injected app owns its own loopback port. RetroArch keeps 9003; PPSSPP takes 9004, so a
   stuck background app holding its fd cannot block the other app's only input port. */
static int gUdpPort = PORT_RDMFI;
static volatile int gIsPsp = 0;

static int rd_port_for_bundle(NSString *bid)
{
    return RDPortForBundle(bid);
}

/* ---------------- logging ---------------- */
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
        /* Past 2 MB keep one .1 and start over: the watchdog writes a line every 5 s, so a long
           session would otherwise fill the disk. */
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
    if (!s) return @"fake";
    s = [s stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    return s.length ? s : @"fake";
}

static void rd_write_mode(NSString *m)
{
    [m writeToFile:rd_mode_path() atomically:YES encoding:NSUTF8StringEncoding error:NULL];
}

/* ---------------- per-port state ---------------- */
typedef struct {
    volatile uint32_t bits;
    volatile int   hatX, hatY;
    volatile float lx, ly, rx, ry, l2, r2;
    volatile int   have;
    volatile int   reads;
    volatile int   pkts;
    volatile int   seq;        /* seq of the newest packet applied: the reorder detector's baseline */
    volatile int   stale;      /* packets that arrived older than the newest one: counted, not dropped */
    volatile int   missed;     /* packets the seq numbers say never arrived: counted, not retried */
    volatile int   hi;         /* highest seq ever seen here, kept apart from the applied baseline */
    volatile time_t lastPkt;   /* last packet: drives recycling of an unused port */
} RDPort;

static RDPort gPorts[N_PORTS];
static volatile double gRtt[N_PORTS];   /* smoothed RTT per port, pushed by dsipadd; 0 = unknown */
static volatile int gUseFake;
static volatile int gForceLS[N_PORTS];
static volatile int gStartPrev[N_PORTS], gSelPrev[N_PORTS];

/* One main-queue pass per burst of changes, and no passes at all while the app is not frontmost.
   A stick move used to queue a block per element (six of them), so a main thread busy loading a
   ROM turned them into a burst of RetroArch callbacks — which reads as the game freezing. */
static volatile int gActive = 1;
static volatile int gFirePending[N_PORTS];
static void rd_schedule_fire(int p);

/* ---------------- macros: whole table at once, replayed on this clock ---------------- */
/* The phone sends one MTRIG packet carrying the whole frame table; when each frame becomes
   active is decided by this clock inside RetroArch, so Wi-Fi jitter and Bluetooth batching drop
   out of the timing entirely.
   The frame table, its parser and the replay clock live in rdlogic.h so the same
   arithmetic gets host-compiled cases; only the wall clock stays here. */
#define MFrm  RDMacroFrame
#define MSched RDMacroSched
static MSched gMs[N_PORTS];

static double rd_now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1000000.0;
}

/* The frame that ought to be active now; NULL when nothing plays or the table is done. */
static MFrm *rd_cur(int p)
{
    return RDMacroCurrent(&gMs[p], rd_now_ms());
}

static unsigned rd_bits(int p)
{
    return RDEffectiveBits(gPorts[p].bits, rd_cur(p));
}

#define BP(p, i) ((rd_bits(p) >> (i)) & 1u)

/* ---------------- element objects ---------------- */
/* A profile-level handler (GCExtendedGamepad.valueChangedHandler) is told which element moved, so
   every element reports to the gamepad that owns it. PPSSPP sets only that one handler and never
   polls, which is why an element that fires nothing is a dead control there. */
@protocol RDOwner <NSObject>
- (void)rd_touch:(id)element;
@end

@interface RDBtn : NSObject
{ @public int _port; int _bit; id _h; BOOL _prev; float _prevVal; BOOL _dirty; __weak id<RDOwner> _owner; }
- (instancetype)initPort:(int)p bit:(int)b;
- (void)rd_setOwner:(id<RDOwner>)o;
- (void)rd_refresh;
- (void)rd_emit;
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
- (id)valueChangedHandler { return _h; }
- (void)setValueChangedHandler:(id)h { _h = h; }
- (void)rd_setOwner:(id<RDOwner>)o { _owner = o; }
- (void)rd_refresh
{
    BOOL pressed = [self isPressed];
    float val = [self value];
    if (pressed == _prev && val == _prevVal) return;
    _prev = pressed; _prevVal = val;
    _dirty = YES;
    if (_h) rd_schedule_fire(_port);
}
/* Called on the main queue, once per burst. Reads the state now rather than the copy taken on the
   receive thread, so a burst of changes delivers the latest value once instead of every step. */
- (void)rd_emit
{
    if (!_dirty) return;
    _dirty = NO;
    id h = _h;
    if (h) ((void (^)(id, float, BOOL))h)(self, [self value], [self isPressed]);
    [_owner rd_touch:self];
}
- (NSString *)localizedName { return @"button"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDBtn p%d bit=%d>", _port, _bit]; }
@end

@interface RDAxis : NSObject
{ @public int _port; int _axis; id _h; float _prevVal; BOOL _dirty; __weak id<RDOwner> _owner; }
- (instancetype)initPort:(int)p axis:(int)a;
- (void)rd_setOwner:(id<RDOwner>)o;
- (void)rd_refresh;
- (void)rd_emit;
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
    /* Storage keeps the protocol's own direction (push up = negative); Y is flipped only here, on
       the way into RetroArch. GCController's yAxis is positive up, evdev's ABS_Y is the opposite. */
    return RDAxisForGamepad(_axis, s->lx, s->ly, s->rx, s->ry);
}
- (BOOL)isAnalog { return YES; }
- (id)collection { return nil; }
- (id)valueChangedHandler { return _h; }
- (void)setValueChangedHandler:(id)h { _h = h; }
- (void)rd_setOwner:(id<RDOwner>)o { _owner = o; }
- (void)rd_refresh
{
    float v = [self value];
    if (v == _prevVal) return;
    _prevVal = v;
    _dirty = YES;
    if (_h) rd_schedule_fire(_port);
}
- (void)rd_emit
{
    if (!_dirty) return;
    _dirty = NO;
    id h = _h;
    if (h) ((void (^)(id, float))h)(self, [self value]);
    [_owner rd_touch:self];
}
- (NSString *)localizedName { return @"axis"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDAxis p%d a%d>", _port, _axis]; }
@end

static BOOL rd_dir_pressed(int p, int kind, int dir)
{
    RDPort *s = &gPorts[p];
    s->reads++;
    if (kind == 0) {
        MFrm *f = rd_cur(p);
        int hx = f ? f->hx : s->hatX;
        int hy = f ? f->hy : s->hatY;
        if (RDHatPressed(dir, hx, hy)) return YES;
        /* PPSSPP binds a PSP's single direction input to the dpad and the right stick has no PSP
           equivalent, so the stick drives the same directions: the hat and the right stick both
           move, instead of the hat being dropped. RetroArch stays hat-only. */
        return gIsPsp ? RDStickPressed(dir, s->rx, s->ry) : NO;
    }
    float x = (kind == 1) ? s->lx : s->rx;
    float y = (kind == 1) ? s->ly : s->ry;
    return RDStickPressed(dir, x, y);
}

@interface RDDir : NSObject
{ @public int _port; int _kind; int _dir; id _h; BOOL _prev; float _prevVal; BOOL _dirty; __weak id<RDOwner> _owner; }
- (instancetype)initPort:(int)p kind:(int)k dir:(int)d;
- (void)rd_setOwner:(id<RDOwner>)o;
- (void)rd_refresh;
- (void)rd_emit;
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
- (id)valueChangedHandler { return _h; }
- (void)setValueChangedHandler:(id)h { _h = h; }
- (void)rd_setOwner:(id<RDOwner>)o { _owner = o; }
- (void)rd_refresh
{
    BOOL pressed = [self isPressed];
    float val = [self value];
    if (pressed == _prev && val == _prevVal) return;
    _prev = pressed; _prevVal = val;
    _dirty = YES;
    if (_h) rd_schedule_fire(_port);
}
- (void)rd_emit
{
    if (!_dirty) return;
    _dirty = NO;
    id h = _h;
    if (h) ((void (^)(id, float, BOOL))h)(self, [self value], [self isPressed]);
    [_owner rd_touch:self];
}
- (NSString *)localizedName { return @"dir"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDDir p%d>", _port]; }
@end

@interface RDStick : NSObject
{ @public int _port; int _kind; RDAxis *_xa, *_ya; id _up, _down, _left, _right;
  id _h; float _prevX, _prevY; BOOL _dirty; __weak id<RDOwner> _owner; }
- (instancetype)initPort:(int)p kind:(int)k;
- (void)rd_setOwner:(id<RDOwner>)o;
- (void)rd_refresh;
- (void)rd_emit;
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
- (id)valueChangedHandler { return _h; }
- (void)setValueChangedHandler:(id)h { _h = h; }
- (void)rd_setOwner:(id<RDOwner>)o
{
    _owner = o;
    [_xa rd_setOwner:o]; [_ya rd_setOwner:o];
    [_up rd_setOwner:o]; [_down rd_setOwner:o]; [_left rd_setOwner:o]; [_right rd_setOwner:o];
}
- (void)rd_refresh
{
    [_xa rd_refresh]; [_ya rd_refresh];
    [_up rd_refresh]; [_down rd_refresh]; [_left rd_refresh]; [_right rd_refresh];

    /* The direction pad's own handler carries both axes at once — that is the shape PPSSPP reads a
       dpad in. Without it the four direction buttons tick over and nothing is delivered. */
    float x = [_xa value];
    float y = [_ya value];
    if (x == _prevX && y == _prevY) return;
    _prevX = x; _prevY = y;
    _dirty = YES;
    if (_h) rd_schedule_fire(_port);
}
- (void)rd_emit
{
    [_xa rd_emit]; [_ya rd_emit];
    [_up rd_emit]; [_down rd_emit]; [_left rd_emit]; [_right rd_emit];
    if (!_dirty) return;
    _dirty = NO;
    id h = _h;
    if (h) ((void (^)(id, float, float))h)(self, [_xa value], [_ya value]);
    [_owner rd_touch:self];
}
- (NSString *)localizedName { return @"stick"; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDStick p%d>", _port]; }
@end

@interface RDGamepad : NSObject <RDOwner>
{
@public
    int _port;
    RDStick *_dpad, *_ls, *_rs;
    RDBtn *_a, *_b, *_x, *_y, *_l1, *_r1, *_l2, *_r2, *_l3, *_r3, *_menu, *_opts, *_home;
    id _ctrl;
    id _h;
    id _lastTouch;
}
- (instancetype)initPort:(int)p;
- (void)rd_refresh;
- (void)rd_emit;
@end

@implementation RDGamepad
- (instancetype)initPort:(int)p
{
    if ((self = [super init])) {
        _port = p;
        _dpad = [[RDStick alloc] initPort:p kind:0];
        _ls   = [[RDStick alloc] initPort:p kind:1];
        _rs   = [[RDStick alloc] initPort:p kind:2];
        /* These two used to be wired the other way round, and RetroArch showed triangle and X
           swapped. On a DS4, square is X and triangle is Y; A/B stay as they were so the mapping
           that already works does not move. */
        _a    = [[RDBtn alloc] initPort:p bit:0];   /* cross */
        _b    = [[RDBtn alloc] initPort:p bit:1];   /* circle */
        _x    = [[RDBtn alloc] initPort:p bit:3];   /* square -> X */
        _y    = [[RDBtn alloc] initPort:p bit:2];   /* triangle -> Y */
        _l1   = [[RDBtn alloc] initPort:p bit:4];
        _r1   = [[RDBtn alloc] initPort:p bit:5];
        _l2   = [[RDBtn alloc] initPort:p bit:6];
        _r2   = [[RDBtn alloc] initPort:p bit:7];
        _l3   = [[RDBtn alloc] initPort:p bit:8];
        _r3   = [[RDBtn alloc] initPort:p bit:9];
        _menu = [[RDBtn alloc] initPort:p bit:10];
        _opts = [[RDBtn alloc] initPort:p bit:11];
        _home = [[RDBtn alloc] initPort:p bit:99];

        /* Every element reports changes here; PPSSPP installs one handler on the profile and
           dispatches on the element it is handed. */
        [_dpad rd_setOwner:self]; [_ls rd_setOwner:self]; [_rs rd_setOwner:self];
        RDBtn *all[] = { _a, _b, _x, _y, _l1, _r1, _l2, _r2, _l3, _r3, _menu, _opts, _home };
        for (size_t i = 0; i < sizeof(all) / sizeof(all[0]); i++) [all[i] rd_setOwner:self];
    }
    return self;
}
- (id)controller { return _ctrl; }
- (id)dpad { return _dpad; }
- (id)buttonA { return _a; }
- (id)buttonB { return _b; }
- (id)buttonX { return _x; }
- (id)buttonY { return _y; }
/* leftShoulder stays exposed: the Select pulse reuses it — gForceLS briefly reports
   this bit as pressed and pairs it with controllerPausedHandler; hiding it would
   drop Select too. rightShoulder and the two triggers are exposed for PPSSPP
   (PSP L/R); their bits come from Android bit4–7. */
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
- (void)rd_refresh
{
    [_dpad rd_refresh]; [_ls rd_refresh]; [_rs rd_refresh];
    RDBtn *btns[] = { _a, _b, _x, _y, _l1, _r1, _l2, _r2, _l3, _r3, _menu, _opts, _home };
    for (size_t i = 0; i < sizeof(btns) / sizeof(btns[0]); i++) [btns[i] rd_refresh];
}
- (id)valueChangedHandler { return _h; }
- (void)setValueChangedHandler:(id)h { _h = h; }
/* PPSSPP dispatches on the element it is handed; one profile pass per burst reports the last one
   that moved, and the handler reads every other element from the profile anyway. Called from
   rd_emit, which already runs inside the pass, so it must not schedule another one. */
- (void)rd_touch:(id)element
{
    if (!_h) return;
    _lastTouch = element;
}
- (void)rd_emit
{
    [_dpad rd_emit]; [_ls rd_emit]; [_rs rd_emit];
    RDBtn *btns[] = { _a, _b, _x, _y, _l1, _r1, _l2, _r2, _l3, _r3, _menu, _opts, _home };
    for (size_t i = 0; i < sizeof(btns) / sizeof(btns[0]); i++) [btns[i] rd_emit];
    id e = _lastTouch;
    _lastTouch = nil;
    id h = _h;
    if (e && h) ((void (^)(id, id))h)(self, e);
}
- (id)saveSnapshot { return nil; }
- (NSString *)description { return [NSString stringWithFormat:@"<RDGamepad p%d>", _port]; }
@end

/* ---------------- fake GCController ---------------- */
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
- (void)setPlayerIndex:(NSInteger)i { (void)i; }   /* bound to the port, never reordered */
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

/* ---------------- main-queue coalescing ---------------- */
/* The body of the block runs on the main queue; everything that calls rd_schedule_fire runs on the
   receive thread. */
static void rd_fire_pending(int p)
{
    /* Cleared first: a change that lands while the pass runs schedules the next pass instead of
       being dropped. */
    gFirePending[p] = 0;
    if (!gActive) return;
    id c = gCtls[p];
    if (!c) return;
    [((RDController *)c)->_gp rd_emit];
}

static void rd_schedule_fire(int p)
{
    if (!gActive) return;
    if (__sync_lock_test_and_set(&gFirePending[p], 1)) return;
    dispatch_async(dispatch_get_main_queue(), ^{ rd_fire_pending(p); });
}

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

/* Announcing the same object twice is what makes RetroArch rebuild its input device list twice, and
   a rebuild on a busy main thread is what a player sees as the game freezing. Two attempts are
   enough: the second only fires when the app never asked for the list since the first, which is the
   one sign that it missed us. */
static int gAnnounceTries[N_PORTS];
static int gQueriesAtAnnounce[N_PORTS];

static void rd_announce(int p)
{
    if (!gCtls[p]) return;
    if (!RDAnnounceShouldRetry(gAnnounceTries[p], gQueries, gQueriesAtAnnounce[p])) return;
    gAnnounceTries[p]++;
    gQueriesAtAnnounce[p] = gQueries;
    RDLog("[v5] p%d announce #%d GCControllerDidConnectNotification", p + 1, gAnnounceTries[p]);
    [[NSNotificationCenter defaultCenter] postNotificationName:@"GCControllerDidConnectNotification"
                                                        object:gCtls[p]];
}

/** Take a port's fake controller away: drop it from the list first, then announce the
    disconnect, which is what makes RetroArch remove the entry. */
static void rd_post_disconnect(int p)
{
    id c = gCtls[p];
    if (!c) return;
    gCtls[p] = nil;
    gAnnounceTries[p] = 0;   /* a rebuilt pad is a new object and has to be announced again */
    RDLog("[v5] dropped the fake pad on P%d (port idle)", p + 1);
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

/* Re-run every element's stored handler after a state update. Called from the UDP thread; the
   elements only mark themselves dirty and one main-queue pass delivers the whole burst. */
static void rd_refresh_controller(int p)
{
    if (!gCtls[p]) return;
    RDController *ctl = (RDController *)gCtls[p];
    RDGamepad *gp = ctl->_gp;
    if (gp) [gp rd_refresh];
}

/* ---------------- latency pill ---------------- */
/* Installed inside the RetroArch process, so it can put a high-level UIWindow over the game.
   Content looks like:
       P1   9.8ms
       P2  11.2ms
   The numbers come from dsipadd's "RTT <port> <ms>", measured per port.
   The window covers the host's bounds so its coordinate space turns with the game; hitTest returns
   nil everywhere outside the pill, so those touches go through to the game. */
@class RDHudWindow;

static RDHudWindow *gHudWin;
static UIView     *gHudBox;
static UILabel    *gHudLabel;

/* The host app's own window: ours is never key, so it is the first window that is not ours. Its
   bounds already follow the orientation — [UIScreen mainScreen].bounds does not, which is how the
   pill kept a portrait position while PPSSPP went landscape. */
static CGRect rd_host_bounds(void)
{
    for (UIWindow *w in [UIApplication sharedApplication].windows)
        if (w != gHudWin) return w.bounds;
    return [UIScreen mainScreen].bounds;
}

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

/* Dragging: the pill follows the finger, clamped to the window. The window itself covers the
   host's bounds, so the clamp is right in either orientation; a refresh only changes the size and
   never the origin, so the position survives. */
- (void)handlePan:(UIPanGestureRecognizer *)g
{
    CGPoint d = [g translationInView:nil];
    [g setTranslation:CGPointZero inView:nil];
    if (!gHudBox) return;

    CGRect f = gHudBox.frame;
    f.origin.x = RDClampPillOrigin(f.origin.x + d.x, f.size.width, self.bounds.size.width);
    f.origin.y = RDClampPillOrigin(f.origin.y + d.y, f.size.height, self.bounds.size.height);
    gHudBox.frame = f;
}
@end

/* One number only: there is one link, and a per-port list both takes space and contradicts itself.
   The pill shows the smallest RTT among live pads — a measurement artefact caused by port order
   should not be shown to the user. */
static void rd_hud_refresh(void)
{
    if (!gHudWin || !gHudLabel) return;

    BOOL have[N_PORTS];
    double rtt[N_PORTS];
    for (int p = 0; p < N_PORTS; p++) { have[p] = gPorts[p].have != 0; rtt[p] = gRtt[p]; }
    double best = 0;
    RDHudState st = RDHudPick(have, rtt, &best);
    if (st == RDHudHidden) {
        gHudWin.hidden = YES;          /* no pad, no pill */
        return;
    }
    gHudWin.hidden = NO;

    /* light green <10 / yellow <=16 / red >16. This is pad-link latency, not a broadband test:
       16.7 ms is one frame at 60 Hz, and past that line the controls start to feel sticky. The
       band decision lives in rdlogic.h. */
    UIColor *c;
    if (st == RDHudUnknown)     c = [UIColor colorWithRed:0.72 green:0.72 blue:0.78 alpha:1];
    else if (st == RDHudRed)    c = [UIColor colorWithRed:1.00 green:0.36 blue:0.30 alpha:1];
    else if (st == RDHudYellow) c = [UIColor colorWithRed:1.00 green:0.82 blue:0.30 alpha:1];
    else                        c = [UIColor colorWithRed:0.55 green:1.00 blue:0.68 alpha:1];

    NSString *s = (best > 0) ? [NSString stringWithFormat:@"%.0f ms", best]
                             : @"--";
    gHudLabel.text = s;
    gHudLabel.textColor = c;

    CGFloat h = 28;
    /* The window covers the host's bounds so its coordinate space follows a rotation; the pill
       keeps its own origin, clamped back inside when the screen changes shape. Size only, origin
       otherwise kept: the 0.3 s refresh must not drag a moved pill back to the corner.
       The content is one "8 ms", so the box narrows to the text instead of keeping the width the
       old multi-line layout needed. */
    CGRect host = rd_host_bounds();
    if (!CGRectEqualToRect(gHudWin.frame, host)) gHudWin.frame = host;

    CGFloat tw = [s sizeWithAttributes:@{NSFontAttributeName: gHudLabel.font}].width;
    CGFloat wd = ceil(tw) + 20;
    if (wd < 56) wd = 56;
    if (wd > 126) wd = 126;
    CGRect f = gHudBox.frame;
    f.size = CGSizeMake(wd, h);
    f.origin.x = RDClampPillOrigin(f.origin.x, wd, host.size.width);
    f.origin.y = RDClampPillOrigin(f.origin.y, h, host.size.height);
    gHudBox.frame = f;
    gHudLabel.frame = CGRectMake(9, 4, wd - 18, h - 8);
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
        /* The window is the host's rectangle, not the pill's: a window sized to the pill keeps the
           coordinate space it was created in, so after a rotation the pill stayed where portrait
           put it. Covering the host makes the space follow the game; hitTest below keeps every
           touch outside the pill going to the game. */
        RDHudWindow *w = [[RDHudWindow alloc] initWithFrame:rd_host_bounds()];
        w.windowLevel = UIWindowLevelStatusBar + 10;
        w.backgroundColor = [UIColor clearColor];
        w.userInteractionEnabled = YES;   /* only for dragging; hitTest narrows the area */
        w.hidden = YES;

        UIViewController *vc = [[UIViewController alloc] init];
        vc.view.backgroundColor = [UIColor clearColor];

        UIView *box = [[UIView alloc] initWithFrame:CGRectMake(14, 14, 126, 28)];
        box.backgroundColor = [UIColor colorWithWhite:0.0 alpha:0.45];
        box.layer.cornerRadius = 9;
        box.layer.masksToBounds = YES;
        box.userInteractionEnabled = YES;
        [box addGestureRecognizer:[[UIPanGestureRecognizer alloc]
                                  initWithTarget:(id)w action:@selector(handlePan:)]];

        UILabel *l = [[UILabel alloc] initWithFrame:CGRectMake(9, 4, 58, 20)];
        l.numberOfLines = 0;
        l.font = [UIFont fontWithName:@"Menlo" size:13];
        if (!l.font) l.font = [UIFont systemFontOfSize:13];
        l.textColor = [UIColor colorWithRed:0.35 green:1.00 blue:0.55 alpha:1];
        l.userInteractionEnabled = NO;
        [box addSubview:l];

        [vc.view addSubview:box];
        w.rootViewController = vc;
        /* Not makeKeyAndVisible: that would take RetroArch's key window, which may disturb its
           keyboard and controller overlay. Turning hidden off and raising the level is enough. */
        w.hidden = YES;                   /* stays hidden until a pad shows up */

        gHudWin = w;
        gHudBox = box;
        gHudLabel = l;
        RDLog("[v5] latency pill created (draggable)");
        rd_hud_tick();
    });
}

/* Each injected app owns its own loopback port: RetroArch on 9003, PPSSPP on 9004. The daemon
   fans frames out to both, so a stuck background app holding its fd cannot block the other app's
   input. The background app still releases its fd on resignActive and rebinds on becomeActive;
   the fd is released so a later launch of the same app can rebind cleanly. */
static int gUdpFD = -1;
static pthread_mutex_t gUdpLock = PTHREAD_MUTEX_INITIALIZER;

static void rd_udp_close(void)
{
    pthread_mutex_lock(&gUdpLock);
    if (gUdpFD >= 0) { close(gUdpFD); gUdpFD = -1; }
    pthread_mutex_unlock(&gUdpLock);
}

static void rd_udp_bind(void)
{
    pthread_mutex_lock(&gUdpLock);
    if (gUdpFD >= 0) { close(gUdpFD); gUdpFD = -1; }
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) { RDLog("[v5] socket fail"); pthread_mutex_unlock(&gUdpLock); return; }

    int one = 1, rcv = 1 << 20;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof(rcv));

    struct sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    /* Loopback only: dsipadd and the target app run on the same iPad, and binding
       INADDR_ANY would let LAN scan packets into this hot path. */
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons(gUdpPort);
    if (bind(fd, (struct sockaddr *)&a, sizeof(a)) < 0) {
        RDLog("[v5] bind %d fail (held by another injected app?)", gUdpPort);
        close(fd);
        pthread_mutex_unlock(&gUdpLock);
        return;
    }
    struct timeval tv = { 0, 200000 };   /* 200ms timeout: the thread wakes to rebind after the background app released */
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    gUdpFD = fd;
    pthread_mutex_unlock(&gUdpLock);
    RDLog("[v5] UDP listening %d", gUdpPort);
}

/* Heartbeat: announce this injected tweak's loopback frame port to the daemon on 9000. The
   daemon forwards frames to a target only while it keeps hearing this; a closed listener stops
   heartbeating and goes quiet. Sends only while the frame port stays bound (gUdpFD >= 0), so a
   backgrounded app that released its fd drops off automatically. */
static void rd_heartbeat_thread(void)
{
    struct sockaddr_in daemon;
    memset(&daemon, 0, sizeof daemon);
    daemon.sin_family = AF_INET;
    daemon.sin_port = htons(PORT_DATA);
    daemon.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    while (1) {
        pthread_mutex_lock(&gUdpLock);
        int fd = gUdpFD;
        pthread_mutex_unlock(&gUdpLock);
        if (fd >= 0) {
            char b[32];
            int bl = snprintf(b, sizeof b, "%s%d", TOK_RDMFI_UP, gUdpPort);
            sendto(fd, b, bl, 0, (struct sockaddr *)&daemon, sizeof daemon);
        }
        sleep(2);
    }
}

static void rd_udp_thread(void)
{
    rd_udp_bind();

    /* 2048, not 256: a combo arrives as one datagram and a long one (3 hits at 9 frames a step,
       ~540 bytes unmerged) used to be silently truncated to its first 25 frames — the last hits
       simply never existed. `recv` truncation raises no error, so the cut was invisible. */
    char buf[2048];
    for (;;) {
        pthread_mutex_lock(&gUdpLock);
        int fd = gUdpFD;
        pthread_mutex_unlock(&gUdpLock);
        if (fd < 0) { sleep(1); continue; }

        ssize_t n = recv(fd, buf, sizeof(buf) - 1, 0);
        if (n <= 0) continue;
        buf[n] = 0;

        RDPadPacket pk;

        /* RTT pushed per port by dsipadd; the pill reads it, the pad path does not */
        if (buf[0] == 'R' && buf[1] == 'T' && buf[2] == 'T') {
            double rv = 0;
            int rp = RDParseRtt(buf, &rv);
            if (rp >= 0) gRtt[rp] = rv;
            continue;
        }

        /* GONE <port> — the phone moved that slot elsewhere (or muted it), so this port is done.
           Left unhandled, the iPad keeps a fake pad that never leaves: two "not connected" chips
           in the same cell on screen, and an unused pad inside RetroArch. */
        if (!strncmp(buf, "GONE ", 5)) {
            int gp = RDParseGone(buf);
            if (gp >= 0) gp = RDCollapsePort(gIsPsp, gp);   /* collapse every slot onto P1 (PPSSPP binds only P1) */
            if (gp >= 0) {
                gPorts[gp].have = 0;
                /* A rebuilt port starts a new baseline for the frame counters too: keeping hi from
                   the old session would hide every loss until the phone's seq climbed past it, and
                   an old seq would make the first frames of the new one read as stale. */
                gPorts[gp].seq = 0;
                gPorts[gp].hi = 0;
                gPorts[gp].stale = 0;
                gPorts[gp].missed = 0;
                gPorts[gp].lastPkt = 0;
                gPorts[gp].bits = 0;
                gPorts[gp].hatX = gPorts[gp].hatY = 0;
                gPorts[gp].lx = gPorts[gp].ly = gPorts[gp].rx = gPorts[gp].ry = 0;
                if (gUseFake && gCtls[gp]) {
                    rd_post_disconnect(gp);
                    gCtls[gp] = nil;              /* really gone; a later packet rebuilds it */
                }
                RDLog("[v5] GONE P%d released the fake pad", gp + 1);
            }
            continue;
        }

        if (!strncmp(buf, "MTRIG ", 6)) {
            /* MTRIG <port> hx,hy,bits,ms;hx,hy,bits,ms;… — a whole combo arrives at once and is
               replayed on this clock from here, no longer at the mercy of per-frame Wi-Fi jitter */
            int mp = -1, off = 0;
            if (sscanf(buf, "MTRIG %d %n", &mp, &off) == 1 && mp >= 0 && mp < N_PORTS) {
                /* PPSSPP binds only P1: collapse every slot onto it. */
                mp = RDCollapsePort(gIsPsp, mp);
                MSched *s = &gMs[mp];
                /* The phone resends the same packet against loss; a second copy inside 60 ms is
                   dropped, or the timeline would jump back to its start. */
                if (RDMacroIsDuplicate(s->act != 0, rd_now_ms(), s->t0)) continue;
                RDParseMacro(buf + off, s);
                s->t0 = rd_now_ms();
                s->act = (s->n > 0);
                RDLog("[v5] MTRIG P%d %d frames", mp + 1, s->n);
            }
            continue;
        }

        if (!RDParsePad(buf, &pk)) continue;
        int p = pk.port;
        /* PPSSPP binds only the prebuilt P1: a later-built P2/P3 installs no handlers and its
           input is dropped, so collapse every incoming slot onto P1. */
        p = RDCollapsePort(gIsPsp, p);
        unsigned bits = pk.bits;

        RDPort *s = &gPorts[p];
        /* Nothing under this protocol promises order: the phone's own threads did not, and neither
           does UDP once the packet leaves — Wi-Fi retries, a router queue, a NIC steering packets
           across receive queues can swap two of them. The phone cannot repair that, so this is the
           only place order can be judged, and it is judged, not acted on: a stale packet is applied
           as it always was, because every frame is an absolute snapshot and the next one overwrites
           it — the cost is one beat of old state, not a stuck key. Dropping stale packets needs a
           window (a restarted app sends seq 0 again), which needs these numbers first.
           `hi` is the highest seq ever seen on this port, kept apart from the applied baseline so a
           stale packet cannot drag the yardstick backwards and inflate the loss count. */
        if (s->have) {
            if (pk.seq < s->seq) {
                int st = ++s->stale;
                if (st == 1 || st % 50 == 0)
                    RDLog("[v5] P%d out of order: seq %d after %d (%d so far)",
                          p + 1, pk.seq, s->seq, st);
            } else if (pk.seq > s->hi + 1) {
                int gap = pk.seq - s->hi - 1;
                int mi = (s->missed += gap);
                if (mi < 5 || (mi % 100) < gap)
                    RDLog("[v5] P%d lost %d: seq %d after %d (%d so far)",
                          p + 1, gap, pk.seq, s->hi, mi);
            }
        }
        if (pk.seq > s->hi) s->hi = pk.seq;
        s->seq = pk.seq;
        s->bits = bits; s->hatX = pk.hatX; s->hatY = pk.hatY;
        /* "Forward is forward", as the user puts it: the Android side already normalised ABS_X
           and ABS_Y to -1..1, so the values go to RetroArch as they are. Flipping Y here made
           push-up read as down in arcade titles. */
        s->lx = pk.lx; s->ly = pk.ly; s->rx = pk.rx; s->ry = pk.ry;
        s->l2 = pk.l2; s->r2 = pk.r2;
        s->have = 1;
        s->lastPkt = time(NULL);
        int cnt = ++s->pkts;

        /* First packet on a port: build the controller and tell RetroArch about it */
        if (gUseFake && !gCtls[p]) {
            gCtls[p] = [[RDController alloc] initPort:p];
            gAnnounceTries[p] = 0;
            RDLog("[v5] created the fake pad on P%d", p + 1);
            /* The controller is already in the list `+[GCController controllers]` answers with, so
               the announcement exists only to make the app look again. It used to wait a full second,
               and that second was the pad not answering the first time a slot landed on P2..P4.
               50 ms is enough for the app's own start-up; the 3 s retry still covers an app that was
               not listening yet. If the app has queried the list by then, rd_announce() skips the
               second post entirely, so nothing is announced twice on a busy main thread. */
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.05 * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{ rd_announce(p); });
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3.0 * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{ rd_announce(p); });
        }

        /* Fire stored valueChangedHandler blocks for any element that changed.
           RetroArch polls instead and ignores these; PPSSPP only receives input
           through this callback, so without this refresh its handlers never fire. */
        rd_refresh_controller(p);

        /* iOS 12: Start / Select can only pulse through controllerPausedHandler */
        int st = (bits >> 10) & 1;
        if (RDRisingEdge(st, gStartPrev[p])) rd_fire_pause(p);
        gStartPrev[p] = st;

        int se = (bits >> 11) & 1;
        if (RDRisingEdge(se, gSelPrev[p]) && gPaused[p]) {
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
                  p + 1, cnt, bits, pk.hatX, pk.hatY, pk.lx, pk.ly, pk.rx, pk.ry);
    }
}

/* ---------------- watchdog ---------------- */
static void rd_watchdog(void)
{
    time_t t0 = time(NULL);
    for (;;) {
        sleep(5);
        if (!gUseFake) continue;
        RDLog("[v5] watchdog: %.0fs, reads %d/%d/%d/%d, controllers queries %d",
              (double)(time(NULL) - t0),
              gPorts[0].reads, gPorts[1].reads, gPorts[2].reads, gPorts[3].reads, gQueries);
        int any = 0;
        for (int p = 0; p < N_PORTS; p++) {
            if (gPorts[p].have) any = 1;
        }

        /* A port nobody uses any more: drop the fake pad and announce the disconnect, so RetroArch
           does not keep an empty slot around. P1 is never recycled — it is the resident one; the
           decision itself lives in rdlogic.h. */
        for (int p = 1; p < N_PORTS; p++) {
            if (RDShouldRecycle(p, gCtls[p] != nil, gPorts[p].have != 0,
                                gPorts[p].lastPkt, time(NULL), 8)) {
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
            RDLog("[v5] note: %ds without a read, fake pads kept (rolling back would lose the pad)",
                  STALL_SEC);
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

/* ---------------- last resort ---------------- */
static void rd_exception_handler(NSException *e)
{
    RDLog("[v5] uncaught exception: %s / %s", [[e name] UTF8String], [[e reason] UTF8String]);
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

/* ---------------- entry ---------------- */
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

    NSString *bid = [[NSBundle mainBundle] bundleIdentifier];
    gIsPsp = [bid isEqualToString:@"org.ppsspp.ppsspp"] ? 1 : 0;
    gUdpPort = rd_port_for_bundle(bid);
    RDLog("[v5] bundle %s -> port %d", [bid UTF8String] ?: "(null)", gUdpPort);

    NSString *modeText = rd_read_mode();
    RDMode mode = RDModeFromText(modeText);
    RDLog("[v5] mode = %s", [modeText UTF8String]);
    if (mode == RDModeOff) return;

    rd_install_hook();

    /* The app releases its fd on resignActive and rebinds on becomeActive; each app already
       owns its own port, so this just keeps the socket reusable across a later relaunch.
       A background app has no main thread to run callbacks on: queueing there only builds a
       backlog that fires in one burst on resume, so gActive gates the queue as well. */
    NSNotificationCenter *nc = [NSNotificationCenter defaultCenter];
    [nc addObserverForName:UIApplicationDidBecomeActiveNotification object:nil queue:nil
        usingBlock:^(NSNotification *note) {
            for (int p = 0; p < N_PORTS; p++) gFirePending[p] = 0;
            gActive = 1;
            rd_udp_bind();
        }];
    [nc addObserverForName:UIApplicationWillResignActiveNotification object:nil queue:nil
        usingBlock:^(NSNotification *note) {
            gActive = 0;
            rd_udp_close();
        }];

    rd_spawn(rd_udp_thread);
    rd_spawn(rd_heartbeat_thread);

    if (mode == RDModeFake) {
        gUseFake = 1;
        /* RetroArch's mfi driver caches the controller list at init, so waiting for the first
           packet would be too late: P1 is built up front and announced again if the app never
           listed it. Only P1: an extra port reads as "one more pad" to RetroArch, and a real second
           pad builds its own port on its first packet (see the receive loop). */
        for (int p = 0; p < 1; p++) {
            if (!gCtls[p]) {
                gCtls[p] = [[RDController alloc] initPort:p];
                gAnnounceTries[p] = 0;
                RDLog("[v5] pre-built the fake pad on P%d at startup", p + 1);
            }
        }
        for (double d = 1.0; d <= 4.0; d += 3.0) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(d * NSEC_PER_SEC)),
                           dispatch_get_main_queue(), ^{
                rd_announce(0);
            });
        }
        RDLog("[v5] fake enabled (P1 pre-built, other ports on their first packet)");
        rd_spawn(rd_watchdog);
        rd_hud_start();
    } else {
        RDLog("[v5] probe: hook and receive only");
    }
}