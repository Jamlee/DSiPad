#import <UIKit/UIKit.h>
#import <math.h>
#import <sys/sysctl.h>
#import <sys/socket.h>
#import <netinet/in.h>
#import <errno.h>
#import <objc/runtime.h>
#import <objc/message.h>
#import <dlfcn.h>
#import <arpa/inet.h>
#import <QuartzCore/QuartzCore.h>
#import <sys/utsname.h>
#import "proto.h"
#import "devices.h"
#import "dslogic.h"

/* 顶栏那行身份：市场名 + 系统版本（如「iPad mini 2 · iOS 12.5.8」）。
   标识符 iPad4,4 只有我们自己看得懂，用户认的是机型名。 */
static NSString *RDDeviceLabel(void) {
    struct utsname u;
    const char *ident = (uname(&u) == 0 && u.machine[0]) ? u.machine : "";
    const char *name = rd_device_name(ident);
    NSString *ver = [[UIDevice currentDevice] systemVersion] ?: @"?";
    /* iPad 从 13 起系统叫 iPadOS，版本号却还是 13/14…；界面上按这个分 */
    BOOL ipados = strncmp(name, "iPad", 4) == 0 && [ver integerValue] >= 13;
    return [NSString stringWithFormat:@"%s · %@ %@", name, ipados ? @"iPadOS" : @"iOS", ver];
}

static int find_pid(const char *name) {
    int mib[4] = {CTL_KERN, KERN_PROC, KERN_PROC_ALL, 0};
    size_t sz = 0;
    if (sysctl(mib, 4, NULL, &sz, NULL, 0) != 0) return -1;
    struct kinfo_proc *p = malloc(sz);
    if (!p) return -1;
    if (sysctl(mib, 4, p, &sz, NULL, 0) != 0) { free(p); return -1; }
    int n = (int)(sz / sizeof(struct kinfo_proc)), pid = -1;
    for (int i = 0; i < n; i++)
        if (strcmp(p[i].kp_proc.p_comm, name) == 0) { pid = p[i].kp_proc.p_pid; break; }
    free(p);
    return pid;
}

static int isJailbroken(void) {
    const char *marks[] = {"/chimera", "/usr/lib/TweakInject", "/usr/bin/ldid", "/var/jb", NULL};
    int hits = 0;
    for (int i = 0; marks[i]; i++) if (access(marks[i], F_OK) == 0) hits++;
    return hits;
}

static void openApp(NSString *bundleID) {
    void *h = dlopen("/System/Library/Frameworks/MobileCoreServices.framework/MobileCoreServices", RTLD_LAZY);
    if (!h) h = dlopen("/System/Library/PrivateFrameworks/MobileCoreServices.framework/MobileCoreServices", RTLD_LAZY);
    if (!h) return;
    Class cls = (Class)objc_getClass("LSApplicationWorkspace");
    if (!cls) return;
    id ws = ((id (*)(id, SEL))objc_msgSend)((id)cls, sel_registerName("defaultWorkspace"));
    ((BOOL (*)(id, SEL, id))objc_msgSend)(ws, sel_registerName("openApplicationWithBundleID:"), bundleID);
}

/* ---------- shared state ---------- */
static NSMutableDictionary *gDevices;
/* 报到过的安卓手机 IP：设备表按手柄建卡，没有手柄时是空的，但换肤要知道往哪台手机发 */
static NSMutableSet *gPhoneIPs;
static void writeStateJSON(void);   /* 探针在收包线程里也要写，先给个前置声明 */
/* 已经停推、卡片已消失的手柄：只留名字和端口，同一支再插回来时立刻显示真名，
   不用等下一轮 NAME 包，也绝不因此留一张离线卡 */
static NSMutableDictionary *gGone;
static NSMutableArray *gLog;
/* 视图层探针：界面真的按哪套皮肤画完、有几张卡是灰的。
   模型（theme/devices）说「该是什么」，这两个说「屏幕上现在是什么」——
   两者不一致时，先红的是探针，不是用户的截图。 */
static NSString *gPaintedTheme;
static NSMutableSet *gGreyCards;
static NSString *gLastHex;
static BOOL gRelay;
static int gRelayPort = 0;
static int gRAPid = -1;
static NSDate *gRALast = nil;

/* 界面语言：auto 跟随系统，zh / en 由设置页强制。T(中文, 英文) 就地给两版。 */
static NSString *gLangMode = @"auto";
static BOOL gZh = YES;
static BOOL langIsZh(NSString *mode) {
    NSString *l = [[NSLocale preferredLanguages] firstObject] ?: @"en";
    return DSIZhForMode(mode, l);
}
/* 这台机器上 NSUserDefaults 不落盘（沙盒目录权限问题），语言档位同时写一份
   纯文本到 Documents，读的时候两边都看，文本优先，重装 App 也不会丢 */
static NSString *langCfgPath(void) {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
    return [docs stringByAppendingPathComponent:@"dsipad.lang"];
}
static NSString *langLoad(void) {
    NSString *s = [NSString stringWithContentsOfFile:langCfgPath() encoding:NSUTF8StringEncoding error:NULL];
    s = [s stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (s.length) return s;
    return DSILangOrDefault([[NSUserDefaults standardUserDefaults] stringForKey:@"dsipad.lang"]);
}
static void langSave(NSString *m) {
    [[NSUserDefaults standardUserDefaults] setObject:m forKey:@"dsipad.lang"];
    [[NSUserDefaults standardUserDefaults] synchronize];
    [m writeToFile:langCfgPath() atomically:YES encoding:NSUTF8StringEncoding error:NULL];
}
static NSString *T(NSString *zh, NSString *en) { return gZh ? zh : en; }
static void setLangMode(NSString *m);

/* ---------------- 收包线程 → UI 的窄快照 ----------------
   60pps 的包不再逐包往主线程 dispatch，收包线程只写这块纯 C 数据，
   UI 用 0.12s 定时器一次取走。写方只有一个，读方用 seqlock 防撕裂。 */
typedef struct {
    volatile unsigned long long seq;
    int  used;
    int  padNo, btn, fA, fB, sport, port, plen;
    char src;
    double ax, ay;
    long n;              /* 累计"变化"次数，心跳不计 */
    long bucket;         /* 3 秒桶序号 */
    long bucketBytes;    /* 本桶累计字节 */
    int  lb, lfa, lfb, lax, lay;   /* 上次状态，判变化用 */
    int  firstDone;      /* 首包只当基线，不画柱子 */
    long long lastMs;    /* 这包到达的时间（ms），UI 靠它算"最后多久前" */
    char ip[48];
    char hex[80];
    char name[56];       /* 安卓透传过来的手柄真名，如 "Microsoft X-Box 360 pad" */
    char did[64];        /* 设备唯一 id（安卓给的 uniq，没有时是名字/名字#2） */
    int  hasId;
    unsigned long long lastSeenSeq;  /* UI 已经处理到哪个 seq：没新包就别重复处理 */
} DsSnap;

static DsSnap gSnap[16];
static volatile int gSnapAny = 0;

static int snap_idx(int padNo, char src)
{
    int i = (padNo & 7) * 2;
    return (src == 'V') ? i + 1 : i;
}

static int q1000(double v) { return (int)(v * 1000.0 + (v >= 0 ? 0.5 : -0.5)); }

static void snap_push(int padNo, char src, int btn, int fA, int fB,
                      double ax, double ay, const char *ip, int sport, int port,
                      int plen, const char *hexc)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    int aq = q1000(ax), bq = q1000(ay);
    long bk = (long)(time(NULL) / 3);

    s->seq++;
    if (!s->used) {
        s->used = 1;
        s->n = 0;
        s->bucket = bk;
        s->bucketBytes = 0;
        s->lb = -999; s->lfa = -999; s->lfb = -999;
        s->lax = -999999; s->lay = -999999;
        s->firstDone = 0;
    }
    if (bk != s->bucket) { s->bucket = bk; s->bucketBytes = 0; }

    int changed = (btn != s->lb || fA != s->lfa || fB != s->lfb ||
                   aq != s->lax || bq != s->lay);
    if (changed) {
        s->n++;
        s->lb = btn; s->lfa = fA; s->lfb = fB; s->lax = aq; s->lay = bq;
        /* 只有状态真的变了才计字节：30Hz 心跳包不能把柱子顶满。
           首包只当基线，否则一开机就是一根满柱 */
        if (s->firstDone) s->bucketBytes += plen;
        else s->firstDone = 1;
    }

    s->padNo = padNo; s->src = src;
    s->btn = btn; s->fA = fA; s->fB = fB;
    s->ax = ax; s->ay = ay;
    s->sport = sport; s->port = port; s->plen = plen;
    {   struct timespec ts;
        clock_gettime(CLOCK_REALTIME, &ts);
        s->lastMs = (long long)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000; }
    snprintf(s->ip, sizeof(s->ip), "%s", ip);
    snprintf(s->hex, sizeof(s->hex), "%s", hexc);
    s->seq++;
    gSnapAny = 1;
}

/* 名字是低频信息（安卓每 2 秒发一次 NAME 包），单独走一趟，不塞进 30Hz 的数据包 */
static void snap_name(int padNo, char src, const char *nm)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    s->seq++;
    snprintf(s->name, sizeof(s->name), "%s", nm ? nm : "");
    s->seq++;
}

/* 设备 id：安卓发完 NAME 紧跟一包 ID，低频、小包，只更新 id */
static void snap_id(int padNo, char src, const char *id)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    s->seq++;
    snprintf(s->did, sizeof(s->did), "%s", id ? id : "");
    s->hasId = s->did[0] ? 1 : 0;
    s->seq++;
}

/* 只发不等：给安卓的 9000 口发一条一次性命令（目前只有 FORGET），不等回包 */static void udp_send_once(NSString *ip, int port, NSString *msg)
{
    if (!ip.length) return;
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return;
    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_port = htons(port);
    inet_pton(AF_INET, ip.UTF8String, &a.sin_addr);
    const char *m = msg.UTF8String;
    if (m) sendto(fd, m, strlen(m), 0, (struct sockaddr *)&a, sizeof a);
    close(fd);
}

static NSString *gLogPath = nil;static void logLine(NSString *s) {
    if (!gLogPath) {
        NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
        gLogPath = [docs stringByAppendingPathComponent:@"dsipad.log"];
    }
    NSString *plain = s;
    dispatch_async(dispatch_get_main_queue(), ^{
        NSDateFormatter *f = [NSDateFormatter new];
        f.dateFormat = @"HH:mm:ss";
        NSString *line = [NSString stringWithFormat:@"%@  %@", [f stringFromDate:[NSDate date]], plain];
        static int writes = 0;
        writes++;
        if (writes % 200 == 0) {
            NSFileManager *fm = [NSFileManager defaultManager];
            NSDictionary *attr = [fm attributesOfItemAtPath:gLogPath error:nil];
            if ([attr fileSize] > 1024 * 1024) {
                NSString *bak = [gLogPath stringByAppendingString:@".1"];
                [fm removeItemAtPath:bak error:nil];
                [fm moveItemAtPath:gLogPath toPath:bak error:nil];
            }
        }
        FILE *lf = fopen([gLogPath UTF8String], "a");
        if (lf) { fprintf(lf, "%s\n", [line UTF8String]); fclose(lf); }
        [gLog insertObject:line atIndex:0];
        if (gLog.count > 200) [gLog removeLastObject];
    });
}

/* 本机选了皮肤就把 THEME 甩给所有上报过 IP 的安卓端；一台没发出去也要说明原因，
   否则表现成「iPad 换了、手机没动」，只能靠猜 */
static void sendThemeToPhones(NSString *key) {
    if (!key.length) return;
    NSMutableArray *deviceIps = [NSMutableArray array];
    for (NSString *k in gDevices) {
        NSString *ip = gDevices[k][@"ip"];
        if (ip.length) [deviceIps addObject:ip];
    }
    NSArray *ips = DSIMergeIps(deviceIps, [gPhoneIPs allObjects]);
    if (!ips.count) {
        logLine(T(@"THEME 没发出去：还没有设备上报过 IP", @"THEME not sent: no device IP yet"));
        return;
    }
    for (NSString *ip in ips) {
        udp_send_once(ip, PORT_DATA, [NSString stringWithFormat:@"%s%@", TOK_THEME, key]);
        logLine([NSString stringWithFormat:T(@"THEME -> %@ · %@", @"THEME -> %@ · %@"), ip, key]);
    }
}

static int allocSlot(NSMutableDictionary *devs) {
    for (int s = 1; s <= 8; s++) {
        BOOL used = NO;
        for (NSString *k in devs) if ([devs[k][@"slot"] intValue] == s) { used = YES; break; }
        if (!used) return s;
    }
    return 8;
}

/* 一包数据的分发：要么是 relay 状态报文，要么是手柄报文 */
/* 安卓换了主题会发 "THEME <key>" 过来，实现对落在文件末尾（要用到 PadVC） */
static void applyRemoteTheme(NSString *key);
/* 安卓回到前台会问一次当前皮肤，实现在 RDTheme 之后 */
static NSString *currentThemeKey(void);

/* 安卓把一位置空（界面上的「P空」）或搬走时会说一句 `GONE <位号>`：这一位以后不再有包。
   卡要跟着消失——否则界面上留着一只永远在动、其实没人控的幽灵手柄（老版本就是这样：
   手机写着 P空，iPad 上那张卡还亮着，用户以为还有一只手柄连着）。
   只删设备表的记录不够：8fps 的泵会拿收包快照把卡立刻建回来，所以快照也要清。
   这里不碰 seq（收包线程与 UI 线程之间的奇偶锁），只把 lastSeenSeq 对齐当前值。 */
static void dropPortNow(int port) {
    if (port < 0 || port >= 16) return;
    NSMutableArray *keys = [NSMutableArray array];
    for (NSString *k in gDevices) {
        if ([gDevices[k][@"padNo"] intValue] == port) [keys addObject:k];
    }
    for (NSString *k in keys) {
        [gDevices removeObjectForKey:k];
        [gGone removeObjectForKey:k];
        logLine([NSString stringWithFormat:T(@"%@ 的位号 P%d 被置空，卡片移除",
                                            @"%@ dropped: slot P%d released"), k, port + 1]);
    }
    for (int i = 0; i < 16; i++) {
        DsSnap *s = &gSnap[i];
        if (s->padNo != port) continue;
        s->used = 0;
        s->hasId = 0;
        s->did[0] = 0;
        s->lastSeenSeq = s->seq;
    }
    writeStateJSON();
}

static void dsipadHandle(const char *buf, ssize_t n, struct sockaddr_in from, int port) {
    char ip[64]; inet_ntop(AF_INET, &from.sin_addr, ip, sizeof(ip));
    /* 守护进程镜像时会加 "@<真实来源IP>#" 前缀，剥掉它，后面的报文按原协议解析 */
    if (n > 2 && buf[0] == '@') {
        const char *h = memchr(buf, '#', (size_t)n);
        if (h && h > buf + 1 && (size_t)(h - buf) < sizeof(ip)) {
            size_t l = (size_t)(h - buf - 1);
            memcpy(ip, buf + 1, l); ip[l] = 0;
            n -= (ssize_t)(h + 1 - buf);
            buf = h + 1;
        }
    }

    if (memcmp(buf, "DSIPAD|", 7) == 0) {
        NSString *line = [NSString stringWithUTF8String:buf];
        NSArray *ps = [line componentsSeparatedByString:@" "];
        NSString *cmd = ps.count ? ps[0] : @"";
        NSString *ipv = ps.count > 1 ? ps[1] : @"?";
        int sport = ps.count > 2 ? [ps[2] intValue] : 0;
        BOOL isPkt = [cmd isEqualToString:@"DSIPAD|PKT"];
        NSString *hexv = (isPkt && ps.count > 3) ? ps[3] : @"";
        int cnt = (!isPkt && ps.count > 3) ? [ps[3] intValue] : 0;
        NSString *key = sport > 0 ? [NSString stringWithFormat:@"%@:%d", ipv, sport] : ipv;
        BOOL up = [cmd isEqualToString:@"DSIPAD|RELAY_UP"];
        BOOL alive = [cmd isEqualToString:@"DSIPAD|ALIVE"];
        BOOL dev = [cmd isEqualToString:@"DSIPAD|DEV"] || isPkt;
        dispatch_async(dispatch_get_main_queue(), ^{
            if (up) {
                int lp = ps.count > 2 ? [ps[2] intValue] : 0;
                if (lp > 0) {
                    gRelayPort = lp;
                    gRAPid = [ps[1] intValue];
                    gRALast = [NSDate date];
                    logLine([NSString stringWithFormat:T(@"relay 已就绪 pid=%d 回发端口=%d",
                                                        @"relay ready, pid=%d replies on %d"), gRAPid, lp]);
                }
            } else if (alive) {
                int p = [ipv intValue];
                if (gRAPid != p) logLine([NSString stringWithFormat:T(@"relay 心跳：RetroArch pid=%d",
                                                                      @"relay heartbeat: RetroArch pid=%d"), p]);
                gRAPid = p; gRALast = [NSDate date];
                [[NSNotificationCenter defaultCenter] postNotificationName:@"DsiPadUpdate" object:nil];
            } else if (dev) {
                NSMutableDictionary *info = gDevices[key];
                if (!info) {
                    info = [NSMutableDictionary dictionary];
                    info[@"n"] = @0;
                    info[@"slot"] = @(allocSlot(gDevices));
                    info[@"ip"] = ipv;
                    info[@"sport"] = @(sport);
                    gDevices[key] = info;
                }
                info[@"last"] = [NSDate date];
                if (sport) info[@"sport"] = @(sport);
                int cur = [info[@"n"] intValue];
                info[@"n"] = @(cnt > cur ? cnt : cur + 1);
                if (hexv.length) { info[@"hex"] = hexv; gLastHex = hexv; }
                [[NSNotificationCenter defaultCenter] postNotificationName:@"DsiPadUpdate" object:nil];
            } else {
                logLine(line);
            }
        });
        return;
    }

    /* 收包线程只写 C 快照：不建 NSString、不碰字典、不往主线程 dispatch。
       60pps 的包全在主线程外消化，UI 由 0.12s 定时器统一取走。 */
    int sport = ntohs(from.sin_port);
    /* 安卓透传的手柄真名：低频、小包，只更新名字，不影响柱子/在线判定
       格式 NAME <pad> <K|V> <名字>，K=实体、V=屏幕虚拟手柄 */
    if (strncmp(buf, "NAME ", 5) == 0) {
        const char *q = buf + 5;
        char *end = NULL;
        int pn = (int)strtol(q, &end, 10);
        if (end && *end == ' ' && pn >= 0 && pn < 8) {
            q = end + 1;
            char sc = *q;
            if (sc == 'K' || sc == 'V') {
                q++;
                while (*q == ' ') q++;
                char nm[56];
                snprintf(nm, sizeof(nm), "%s", q);
                size_t l = strlen(nm);
                while (l > 0 && (nm[l - 1] == '\r' || nm[l - 1] == '\n' ||
                                 nm[l - 1] == ' ')) nm[--l] = 0;
                snap_name(pn, sc, nm);
            }
        }
        return;
    }
    /* 设备唯一 id：安卓在 NAME 之后紧跟一包 ID <pad> <K|V> <id>。
       卡片从此按 id 归并，不按端口 —— 换口、拔插都还是同一张卡 */
    if (strncmp(buf, "ID ", 3) == 0) {
        const char *q = buf + 3;
        char *end = NULL;
        int pn = (int)strtol(q, &end, 10);
        if (end && *end == ' ' && pn >= 0 && pn < 8) {
            q = end + 1;
            char sc = *q;
            if (sc == 'K' || sc == 'V') {
                q++;
                while (*q == ' ') q++;
                char idb[64];
                snprintf(idb, sizeof(idb), "%s", q);
                size_t l = strlen(idb);
                while (l > 0 && (idb[l - 1] == '\r' || idb[l - 1] == '\n' ||
                                 idb[l - 1] == ' ')) idb[--l] = 0;
                snap_id(pn, sc, idb);
                /* 一台设备的 id 只在第一次见到时记一笔：排查"卡片还是按端口命名"时，
                   有这行就能分清是安卓没发 id，还是界面没认 */
                static char logged[16][64];
                int seen = 0;
                for (int i = 0; i < 16; i++) if (!strcmp(logged[i], idb)) { seen = 1; break; }
                if (!seen) {
                    for (int i = 0; i < 16; i++) if (!logged[i][0]) {
                        snprintf(logged[i], sizeof(logged[i]), "%s", idb); break;
                    }
                    NSString *msg = [NSString stringWithFormat:T(@"设备 id · P%d · %@",
                                                                @"device id · P%d · %@"),
                                     pn + 1, [NSString stringWithUTF8String:idb] ?: @""];
                    dispatch_async(dispatch_get_main_queue(), ^{ logLine(msg); });
                }
            }
        }
        return;
    }
    /* 安卓把这一位置空了（「P空」）：这一位不再发包，卡也一起收掉。
       位号 0 起，和 gDevices 里的 padNo 是同一套编号 */
    if (strncmp(buf, "GONE ", 5) == 0) {
        int gone = atoi(buf + 5);
        dispatch_async(dispatch_get_main_queue(), ^{
            dropPortNow(gone);
        });
        return;
    }
    /* 安卓那边删了这台设备的记录：iPad 这张卡也一并删掉，两边不留残影 */
    if (strncmp(buf, "FORGET ", 7) == 0) {
        char idb[64];
        snprintf(idb, sizeof(idb), "%s", buf + 7);
        size_t l = strlen(idb);
        while (l > 0 && (idb[l - 1] == '\r' || idb[l - 1] == '\n' ||
                         idb[l - 1] == ' ')) idb[--l] = 0;
        NSString *key = [NSString stringWithFormat:@"K:%s", idb];
        dispatch_async(dispatch_get_main_queue(), ^{
            if (gDevices[key]) {
                [gDevices removeObjectForKey:key];
                logLine([NSString stringWithFormat:T(@"%@ 已被安卓端删除，卡片移除",
                                                    @"%@ was forgotten on Android, card removed"), key]);
            }
        });
        return;
    }
    /* 安卓主动通知"这一格搬走了"：换端口时立刻删旧卡，不等 3 秒离线判定。
       尾巴是设备 id（新版）或名字（老版）。卡片键是 K:<id>，跟端口无关，
       所以这里主要是清掉历史残卡（老键 pad%dK、名字当 id 的老卡） */
    if (strncmp(buf, "MOVED ", 6) == 0) {
        int a = -1, b = -1, used = 0;
        char sc = 'K';
        int got = sscanf(buf, "MOVED %d %d %c %n", &a, &b, &sc, &used);
        if (got < 2 || a < 0 || a >= 8) return;
        if (got >= 3 && sc == 'V') return;      /* 屏幕手柄身份固定，换位不换卡 */
        char tail[128];
        tail[0] = 0;
        if (got >= 3 && used > 0 && used < n) {
            snprintf(tail, sizeof(tail), "%s", buf + used);
            size_t tl = strlen(tail);
            while (tl > 0 && (tail[tl-1] == ' ' || tail[tl-1] == '\r' || tail[tl-1] == '\n')) tail[--tl] = 0;
        }
        NSString *rid = tail[0] ? [NSString stringWithUTF8String:tail] : nil;
        dispatch_async(dispatch_get_main_queue(), ^{
            NSMutableArray *keys = [NSMutableArray array];
            /* 只收拾"按端口命名"的老卡：pad0K 这种。K:<id> 这张卡跟端口无关，
               换位时删了它，下一个数据包又会重建 —— 表现就是"切个 P 变成新手柄" */
            [keys addObject:[NSString stringWithFormat:@"pad%dK", a]];
            if (rid && ![rid hasPrefix:@"K:"]) [keys addObject:rid];   /* 极老版本：键就是名字 */
            for (NSString *key in keys) {
                if (!gDevices[key]) continue;
                [gDevices removeObjectForKey:key];
                logLine([NSString stringWithFormat:T(@"%@ 搬家，删旧卡（新位置 P%d）",
                                                    @"%@ moved, old card dropped (now P%d)"),
                         key, (b >= 0 && b < 8) ? b + 1 : 0]);
            }
        });
        return;
    }
    /* 安卓报个到：只为一件事——iPad 重启后设备表是空的，没人发过数据包就不知道手机在哪，
       换肤就只剩一句「THEME 没发出去：还没有设备上报过 IP」。谁报到就记下它的 IP */
    if (strncmp(buf, "HELLO", 5) == 0) {
        NSString *ip = [NSString stringWithUTF8String:inet_ntoa(from.sin_addr)];
        if (ip.length) {
            dispatch_async(dispatch_get_main_queue(), ^{
                if (!gPhoneIPs) gPhoneIPs = [NSMutableSet set];
                NSUInteger before = gPhoneIPs.count;
                [gPhoneIPs addObject:ip];
                if (gPhoneIPs.count != before) {
                    logLine([NSString stringWithFormat:T(@"安卓报到 · %@", @"Android checked in · %@"), ip]);
                    writeStateJSON();
                }
                /* 报到就补发当前皮肤：重启后那一下换肤可能赶在报到之前，发了没人收 */
                NSString *k = currentThemeKey();
                if (k.length) udp_send_once(ip, PORT_DATA, [NSString stringWithFormat:@"%s%@", TOK_THEME, k]);
            });
        }
        return;
    }
    /* 两端共用一套皮肤：对面换了主题就把 key 报过来 */
    if (strncmp(buf, "THEME?", 6) == 0) {
        /* 安卓刚从后台回来：它错过的那条 THEME 不会重发，这里把当前这套告诉它 */
        NSString *k = currentThemeKey();
        if (k.length) {
            int fd = socket(AF_INET, SOCK_DGRAM, 0);
            if (fd >= 0) {
                char out[64];
                snprintf(out, sizeof(out), "THEME %s", k.UTF8String);
                sendto(fd, out, strlen(out), 0, (struct sockaddr *)&from, sizeof(from));
                close(fd);
            }
        }
        return;
    }
    if (strncmp(buf, "THEME ", 6) == 0) {
        char kb[40];
        snprintf(kb, sizeof(kb), "%s", buf + 6);
        size_t l = strlen(kb);
        while (l > 0 && (kb[l - 1] == '\r' || kb[l - 1] == '\n' || kb[l - 1] == ' ')) kb[--l] = 0;
        NSString *tk = kb[0] ? [NSString stringWithUTF8String:kb] : nil;
        dispatch_async(dispatch_get_main_queue(), ^{ applyRemoteTheme(tk); });
        return;
    }
    if (strncmp(buf, "DS4P ", 5) != 0) return;   /* 杂包不建卡（守护进程会镜像所有流量） */

    int padNo = 0, btn = 0, fA = 0, fB = 0;
    double ax = 0, ay = 0;
    char src = 0;
    size_t blen = strlen(buf);
    /* 报文末尾可能带 \r\n（安卓侧不同发送路径），先退掉空白再取来源标记，
       否则 src 判不出来，卡片徽标就只剩 "P1" 而丢了"实体/屏幕" */
    while (blen > 0 && (buf[blen - 1] == '\n' || buf[blen - 1] == '\r' ||
                        buf[blen - 1] == ' ' || buf[blen - 1] == '\t')) blen--;
    if (blen > 0 && (buf[blen - 1] == 'K' || buf[blen - 1] == 'V')) src = buf[blen - 1];
    sscanf(buf, "DS4P %d %*ld %x %lf %lf %*lf %*lf %*lf %*lf %d %d",
           &padNo, &btn, &ax, &ay, &fA, &fB);

    char hexc[80];
    int hn = 0;
    hexc[0] = 0;
    for (int i = 0; i < n && i < 16 && hn < (int)sizeof(hexc) - 4; i++)
        hn += snprintf(hexc + hn, sizeof(hexc) - hn, "%02X ", (unsigned char)buf[i]);

    /* 屏幕手柄(V)的包有没有进到 App：头三包必记，之后每 300 包（约 10 秒）一行。
       iPad 抓不了图，"卡片没出来"时这个计数在不在涨就是唯一证据 */
    if (src == 'V') {
        static long vIn = 0;
        if (vIn < 3 || (vIn % 300) == 0)
            logLine([NSString stringWithFormat:@"V包 #%ld padNo=%d %zuB", vIn + 1, padNo, (size_t)n]);
        vIn++;
    }

    snap_push(padNo, src, btn, fA, fB, ax, ay, ip, sport, port, (int)n, hexc);
}


/* 每 0.5 秒向安卓伪造口测一次 RTT，只用来画卡片上的延时数字。
   只探「还在线的」设备：离线格子不探，安静的设备就该被真正放过。
   日志里不写每一次采样（每秒两条、全是噪音），只在链路真的断了/接回来时记一笔。 */
static volatile int gProbeGen = 0;   /* 每建一次 +1，老线程看到号变了就自己退场 */

static void startLatencyProbe(void) {
    int gen = ++gProbeGen;
    dispatch_async(dispatch_get_global_queue(0, 0), ^{
        int s = socket(AF_INET, SOCK_DGRAM, 0);
        if (s < 0) return;
        struct timeval tv; tv.tv_sec = 0; tv.tv_usec = 250000;
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        NSMutableDictionary *lostMap = [NSMutableDictionary dictionary];
        while (gen == gProbeGen) {
            __block NSArray *ips = nil;
            __block NSUInteger liveN = 0;
            dispatch_sync(dispatch_get_main_queue(), ^{
                NSMutableSet *set = [NSMutableSet set];
                NSDate *now = [NSDate date];
                for (NSString *k in gDevices) {
                    NSString *ip = gDevices[k][@"ip"];
                    if (!ip.length) continue;
                    /* 只探在线的那几路：卡片已经按 3 秒无包判离线了，
                       离线的格子还每 0.5 秒打一发 PING 纯属白耗电、白刷日志，
                       等它真有包回来自己就会重新变在线，探针不必守着 */
                    NSDate *last = gDevices[k][@"last"];
                    if (last && [now timeIntervalSinceDate:last] >= 3.0) continue;
                    [set addObject:ip];
                }
                liveN = set.count;
                ips = [set allObjects];
            });
            if (liveN == 0) {   /* 全离线：这一轮直接睡过去，不发任何包 */
                [NSThread sleepForTimeInterval:0.5];
                continue;
            }
            for (NSString *ip in ips) {
                struct sockaddr_in a; memset(&a, 0, sizeof(a));
                a.sin_family = AF_INET;
                a.sin_port = htons(PORT_DATA);   /* 探针走数据口，安卓在同一端口回 STATUS */
                inet_pton(AF_INET, ip.UTF8String, &a.sin_addr);
                char junk[256]; struct sockaddr_in jf; socklen_t jl = sizeof(jf);
                while (recvfrom(s, junk, sizeof(junk) - 1, 0, (struct sockaddr *)&jf, &jl) > 0) { }
                NSDate *t0 = [NSDate date];
                sendto(s, "PING", 4, 0, (struct sockaddr *)&a, sizeof(a));
                char rb[128]; struct sockaddr_in from; socklen_t fl = sizeof(from);
                ssize_t rn = recvfrom(s, rb, sizeof(rb) - 1, 0, (struct sockaddr *)&from, &fl);
                double ms = (rn > 0) ? [[NSDate date] timeIntervalSinceDate:t0] * 1000.0 : -1.0;
                /* 每 5 秒留一条探针结果：数字不出来时，先分得清是"没回包"还是"回了但没画" */
                {
                    static double lastProbeLog = 0;
                    double nowS = [[NSDate date] timeIntervalSince1970];
                    if (nowS - lastProbeLog > 5) {
                        lastProbeLog = nowS;
                        logLine([NSString stringWithFormat:@"probe %@ -> %@",
                                 ip, ms < 0 ? @"timeout" : [NSString stringWithFormat:@"%.0f ms", ms]]);
                    }
                }

                /* 连续丢 3 秒（6 拍）才算断，单拍丢了不吭声——Wi-Fi 抖一下很正常 */
                int lost = [lostMap[ip] intValue];
                if (ms < 0) {
                    lost++;
                    lostMap[ip] = @(lost);
                    if (lost == 6) logLine([NSString stringWithFormat:T(@"链路中断 · 安卓 %@ 连续无应答",
                                                                        @"link down · Android %@ not answering"), ip]);
                } else {
                    if (lost >= 6) logLine([NSString stringWithFormat:T(@"链路恢复 · 安卓 %@ %.0f ms",
                                                                        @"link back · Android %@ %.0f ms"), ip, ms]);
                    lostMap[ip] = @0;
                }

                dispatch_async(dispatch_get_main_queue(), ^{
                    for (NSString *k in gDevices) {
                        if (![gDevices[k][@"ip"] isEqualToString:ip]) continue;
                        if (ms < 0) {   /* 丢包不写 200，保留上一次真值，只累加丢失计数 */
                            gDevices[k][@"lostN"] = @([gDevices[k][@"lostN"] intValue] + 1);
                            continue;
                        }
                        gDevices[k][@"lostN"] = @0;
                        NSNumber *old = gDevices[k][@"rtt"];
                        /* 指数平滑（α=0.3）：2 秒内就收敛，不用等 8 个样本 */
                        double v = old ? old.doubleValue * 0.7 + ms * 0.3 : ms;
                        gDevices[k][@"rtt"] = @(v);
                        gDevices[k][@"win"] = @[@(v)];
                    }
                });
            }
            [NSThread sleepForTimeInterval:0.5];
        }
        close(s);
    });
}

/* 当前界面这路监听。iOS 把 App 挂起过之后，原来的 UDP 绑定会收不到包
   （日志上看就是"回到前台"之后一直没动静），所以前台恢复时要整条重建 */
static volatile int gLisFd = -1;
static volatile int gLisPort = 0;

static void listen_on(int port) {
    /* 先关掉旧的：同一个端口重复 bind 会失败，而且旧线程还阻塞在 recvfrom 上 */
    int old = gLisFd;
    gLisFd = -1;
    if (old >= 0) { shutdown(old, SHUT_RDWR); close(old); }

    int s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return;
    struct sockaddr_in a; memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_ANY);
    a.sin_port = htons(port);
    if (bind(s, (struct sockaddr *)&a, sizeof(a)) != 0) {
        logLine([NSString stringWithFormat:T(@"UDP %d 被占用 errno=%d", @"UDP %d busy, errno=%d"), port, errno]);
        close(s);
        return;
    }
    gLisFd = s;
    gLisPort = port;
    logLine([NSString stringWithFormat:T(@"开始监听 UDP %d", @"listening on UDP %d"), port]);
    logLine([NSString stringWithFormat:T(@"本机机型 %@", @"device %@"), RDDeviceLabel()]);
    dispatch_async(dispatch_get_global_queue(0, 0), ^{
        char buf[2048];
        while (1) {
            if (gLisFd != s) break;          /* 已被新的一路替换，这条线程该退了 */
            struct sockaddr_in from; socklen_t fl = sizeof(from);
            memset(&from, 0, sizeof(from));
            ssize_t n = recvfrom(s, buf, sizeof(buf), 0, (struct sockaddr *)&from, &fl);
            if (n < 0) {
                if (gLisFd != s) break;
                usleep(20000);               /* 不忙等，等下一拍或等被替换 */
                continue;
            }
            if (n == 0) continue;
            buf[n < (ssize_t)sizeof(buf) - 1 ? n : (ssize_t)sizeof(buf) - 1] = 0;
            dsipadHandle(buf, n, from, port);
        }
    });
}

static void startListener(void) {
    static BOOL started = NO;
    if (started) return;
    started = YES;
    /* 设备数据统一由后台守护进程 dsipadd 收（9000），它再镜像一份到 9009 给界面；
       DsiPad 自己不再占 9000，也不再转发——它被系统挂起也不影响手柄 */
    int ports[] = {PORT_APP};
    for (int i = 0; i < 1; i++) listen_on(ports[i]);
}

/* ---------- 皮肤：三套主题，所有颜色从这里取，别再写死 ----------
   默认粉紫（动漫）、古风水墨（宣纸赭红）、星河（深空蓝紫）。
   切换入口在标题栏右侧，选择存在 NSUserDefaults 里，重启也记得。 */
static UIColor *RDColor(NSUInteger rgb, CGFloat a) {
    return [UIColor colorWithRed:((rgb >> 16) & 255) / 255.0
                           green:((rgb >> 8) & 255) / 255.0
                            blue:(rgb & 255) / 255.0
                           alpha:a];
}

@class RDTheme;
static RDTheme *gTheme;
@interface RDTheme : NSObject
@property (nonatomic, copy) NSString *key, *label;
@property (nonatomic, strong) NSDictionary *c;
@property (nonatomic) BOOL dark, hideBg;
/* 空状态用的主题符号字与字体取向：古风主题走宋体，其余走无衬线 */
@property (nonatomic, copy) NSString *glyph;
@property (nonatomic) BOOL serif;
@property (nonatomic, copy) NSString *bgName;
+ (instancetype)cur;
+ (void)cycle;
+ (NSUInteger)index;
- (UIColor *)color:(NSString *)k alpha:(CGFloat)a;
@end

@implementation RDTheme

+ (NSArray *)all {
    static NSArray *arr;
    if (arr) return arr;
    NSMutableArray *a = [NSMutableArray array];

    /* 1. 默认：粉紫 */
    RDTheme *t1 = [RDTheme new];
    t1.key = @"default"; t1.label = @"默认"; t1.glyph = @"柄"; t1.dark = NO; t1.hideBg = NO; t1.bgName = @"bg.jpg";
    t1.c = @{@"bg": @0xFBEFFF, @"bg2": @0xEDE6FE, @"bg3": @0xFBF3FF,
             @"card": @0xFFFFFF, @"card2": @0xF3EBFB, @"card3": @0xF0E6FB,
             @"text": @0x3B2E4F, @"sub": @0x74658D, @"dim": @0xA99BBE, @"dim2": @0xC9BFD6,
             @"ink": @0x6B5B80, @"ink2": @0x7C6C92,
             @"accent": @0xFF8FBE, @"accent2": @0xA98CFF,
             @"accentDeep": @0xE0559B, @"accentSoft": @0xFFCFE4,
             @"line": @0xE3D2F6, @"line2": @0xD8C3F0, @"lineOn": @0xF3C9DE,
             @"lineBtn": @0xFFD3E6, @"onText": @0xFFFFFF,
             @"barBG": @0xF8F2FF, @"good": @0x35C8A0, @"warn": @0xD9A21B, @"bad": @0xD2453F,
             @"veil1": @0xFFFFFF, @"veil2": @0xFFFFFF, @"veil3": @0xFFFFFF,
             @"veilA": @[@0.16, @0.62, @0.90]};
    [a addObject:t1];

    /* 2. 古风水墨：宣纸底、墨字、朱砂点、松烟绿。背景插画关掉，留白才像纸 */
    RDTheme *t2 = [RDTheme new];
    t2.key = @"ink"; t2.label = @"水墨"; t2.glyph = @"墨"; t2.serif = YES; t2.dark = NO; t2.hideBg = NO; t2.bgName = @"bg_ink.jpg";
    t2.c = @{@"bg": @0xF3EEE4, @"bg2": @0xE5DBCB, @"bg3": @0xF8F4EC,
             @"card": @0xFCFAF4, @"card2": @0xEFE8DA, @"card3": @0xE8DFCE,
             @"text": @0x211E19, @"sub": @0x5E564A, @"dim": @0x938A7B, @"dim2": @0xC2B8A5,
             @"ink": @0x4A4237, @"ink2": @0x6A6152,
             @"accent": @0xA63B2A, @"accent2": @0x35564B,
             @"accentDeep": @0x7C2A1E, @"accentSoft": @0xDCC8B4,
             @"line": @0xD8CCB8, @"line2": @0xC6B8A0, @"lineOn": @0xCBB098,
             @"lineBtn": @0xD1BDA5, @"onText": @0xFCFAF4,
             @"barBG": @0xEEE6D8, @"good": @0x4E7A57, @"warn": @0xB5852F, @"bad": @0x9C3A2C,
             @"veil1": @0xF3EEE4, @"veil2": @0xF3EEE4, @"veil3": @0xF3EEE4,
             @"veilA": @[@0.12, @0.42, @0.72]};
    [a addObject:t2];

    /* 3. 星河：深空底、星蓝与紫辉，插画压暗当星云 */
    RDTheme *t3 = [RDTheme new];
    t3.key = @"galaxy"; t3.label = @"星河"; t3.glyph = @"星"; t3.dark = YES; t3.hideBg = NO; t3.bgName = @"bg_galaxy.jpg";
    t3.c = @{@"bg": @0x0B1020, @"bg2": @0x1A2244, @"bg3": @0x121A33,
             @"card": @0x161E38, @"card2": @0x1E2745, @"card3": @0x222C4E,
             @"text": @0xE6ECFF, @"sub": @0x93A0C8, @"dim": @0x6B789E, @"dim2": @0x404B70,
             @"ink": @0xA8B6E0, @"ink2": @0x8E9CC6,
             @"accent": @0x5C8DFF, @"accent2": @0xB47CFF,
             @"accentDeep": @0x3E63C8, @"accentSoft": @0x2A3C68,
             @"line": @0x2A3358, @"line2": @0x333E6A, @"lineOn": @0x3A4775,
             @"lineBtn": @0x39456F, @"onText": @0xFFFFFF,
             @"barBG": @0x111A32, @"good": @0x4FE0C0, @"warn": @0xE0B14A, @"bad": @0xE05A50,
             @"veil1": @0x0B1020, @"veil2": @0x0B1020, @"veil3": @0x0B1020,
             @"veilA": @[@0.35, @0.75, @0.94]};
    [a addObject:t3];

    /* 4. 大墟夜景：黑山残月、冷蓝月光，暗色 */
    RDTheme *t4 = [RDTheme new];
    t4.key = @"abyss"; t4.label = @"大墟"; t4.glyph = @"墟"; t4.serif = YES; t4.dark = YES; t4.hideBg = NO; t4.bgName = @"bg_abyss.jpg";
    t4.c = @{@"bg": @0x0C1220, @"bg2": @0x161F30, @"bg3": @0x111A29,
             @"card": @0x141C2C, @"card2": @0x1B2436, @"card3": @0x212B40,
             @"text": @0xDCE6F5, @"sub": @0x94A3BC, @"dim": @0x6B7A94, @"dim2": @0x3E4A61,
             @"ink": @0xA9B8D2, @"ink2": @0x8C9CB8,
             @"accent": @0xE8823C, @"accent2": @0x4E7FC8,
             @"accentDeep": @0xB05F26, @"accentSoft": @0x2C3448,
             @"line": @0x29334A, @"line2": @0x33405A, @"lineOn": @0x3B4A66,
             @"lineBtn": @0x2F3B54, @"onText": @0xFFFFFF,
             @"barBG": @0x101828, @"good": @0x4FE0C0, @"warn": @0xE0B14A, @"bad": @0xE05A50,
             @"veil1": @0x0C1220, @"veil2": @0x0C1220, @"veil3": @0x0C1220,
             @"veilA": @[@0.38, @0.78, @0.94]};
    [a addObject:t4];

    /* 5. 天魔教血色：暗红天幕、血月魔纹，暗色 */
    RDTheme *t5 = [RDTheme new];
    t5.key = @"blood"; t5.label = @"天魔"; t5.glyph = @"魔"; t5.serif = YES; t5.dark = YES; t5.hideBg = NO; t5.bgName = @"bg_blood.jpg";
    t5.c = @{@"bg": @0x140A0C, @"bg2": @0x231114, @"bg3": @0x1A0D10,
             @"card": @0x201014, @"card2": @0x2A161A, @"card3": @0x322024,
             @"text": @0xF0DCD8, @"sub": @0xC0908C, @"dim": @0x8C625F, @"dim2": @0x55393A,
             @"ink": @0xD8AEA8, @"ink2": @0xC09490,
             @"accent": @0xC0222B, @"accent2": @0xC79A4E,
             @"accentDeep": @0x8A141B, @"accentSoft": @0x3A1D20,
             @"line": @0x3B2226, @"line2": @0x48292D, @"lineOn": @0x533035,
             @"lineBtn": @0x452629, @"onText": @0xFFF3F0,
             @"barBG": @0x180C0E, @"good": @0x59C08E, @"warn": @0xE0B14A, @"bad": @0xE0483E,
             @"veil1": @0x140A0C, @"veil2": @0x140A0C, @"veil3": @0x140A0C,
             @"veilA": @[@0.40, @0.80, @0.95]};
    [a addObject:t5];

    /* 6. 剑来·青衫：雨中小巷，纸底墨绿，浅色 */
    RDTheme *t6 = [RDTheme new];
    t6.key = @"qingshan"; t6.label = @"青衫"; t6.glyph = @"衫"; t6.serif = YES;
    t6.dark = NO; t6.hideBg = NO; t6.bgName = @"bg_qingshan.jpg";
    t6.c = @{@"bg": @0xEDF0E9, @"bg2": @0xDDE4DC, @"bg3": @0xF4F6F0,
             @"card": @0xFAFBF7, @"card2": @0xE8EDE6, @"card3": @0xDFE6DE,
             @"text": @0x1F2A26, @"sub": @0x55605A, @"dim": @0x8A948D, @"dim2": @0xBDC6BE,
             @"ink": @0x3E4A44, @"ink2": @0x5E6A62,
             @"accent": @0x3A6B5E, @"accent2": @0x8C6A3E,
             @"accentDeep": @0x27503F, @"accentSoft": @0xCFDDD4,
             @"line": @0xD2DCD4, @"line2": @0xC0CCC3, @"lineOn": @0xC2CFC4,
             @"lineBtn": @0xC9D6CB, @"onText": @0xFAFBF7,
             @"barBG": @0xE7EEE6, @"good": @0x3F7A57, @"warn": @0xA17A2E, @"bad": @0x9C3A2C,
             @"veil1": @0xEDF0E9, @"veil2": @0xEDF0E9, @"veil3": @0xEDF0E9,
             @"veilA": @[@0.10, @0.38, @0.70]};
    [a addObject:t6];

    /* 7. 剑来·剑气：长城万剑冲霄，冷蓝夜底，暗色 */
    RDTheme *t7 = [RDTheme new];
    t7.key = @"jianqi"; t7.label = @"剑气"; t7.glyph = @"剑"; t7.serif = YES;
    t7.dark = YES; t7.hideBg = NO; t7.bgName = @"bg_jianqi.jpg";
    t7.c = @{@"bg": @0x0B1420, @"bg2": @0x152233, @"bg3": @0x101C2B,
             @"card": @0x131F2E, @"card2": @0x1B2839, @"card3": @0x223043,
             @"text": @0xE4EEF7, @"sub": @0x9AAFBF, @"dim": @0x6E8398, @"dim2": @0x40536A,
             @"ink": @0xAEC4D6, @"ink2": @0x90A6B8,
             @"accent": @0x6FB8D8, @"accent2": @0xD9B36B,
             @"accentDeep": @0x3E7E9C, @"accentSoft": @0x1F3042,
             @"line": @0x27374A, @"line2": @0x304256, @"lineOn": @0x3A4E63,
             @"lineBtn": @0x2C3D50, @"onText": @0xFFFFFF,
             @"barBG": @0x0E1826, @"good": @0x55C7A6, @"warn": @0xD9B36B, @"bad": @0xE05A50,
             @"veil1": @0x0B1420, @"veil2": @0x0B1420, @"veil3": @0x0B1420,
             @"veilA": @[@0.34, @0.74, @0.93]};
    [a addObject:t7];

    /* 8. 剑神：夜墙上一剑出鞘，白金剑光，暗色 */
    RDTheme *t8 = [RDTheme new];
    t8.key = @"swordgod"; t8.label = @"剑神"; t8.glyph = @"剑"; t8.serif = YES;
    t8.dark = YES; t8.hideBg = NO; t8.bgName = @"bg_swordgod.jpg";
    t8.c = @{@"bg": @0x070B14, @"bg2": @0x111A2A, @"bg3": @0x0C1320,
             @"card": @0x101826, @"card2": @0x18222F, @"card3": @0x1F2A3A,
             @"text": @0xF1EBDE, @"sub": @0xA9A597, @"dim": @0x7B7A72, @"dim2": @0x494A4A,
             @"ink": @0xC9C2B2, @"ink2": @0xA8A292,
             @"accent": @0xE3C98F, @"accent2": @0x8FB6D8,
             @"accentDeep": @0xA88B52, @"accentSoft": @0x23283A,
             @"line": @0x252D3C, @"line2": @0x2F394A, @"lineOn": @0x394556,
             @"lineBtn": @0x2B3546, @"onText": @0x1A1408,
             @"barBG": @0x0A111C, @"good": @0x5BD0A8, @"warn": @0xE3C98F, @"bad": @0xE06055,
             @"veil1": @0x070B14, @"veil2": @0x070B14, @"veil3": @0x070B14,
             @"veilA": @[@0.32, @0.70, @0.92]};
    [a addObject:t8];

    /* 9. 子虚：雪原白衣孤剑，冷白纸底，浅色 */
    RDTheme *t9 = [RDTheme new];
    t9.key = @"zixu"; t9.label = @"子虚"; t9.glyph = @"虚"; t9.serif = YES;
    t9.dark = NO; t9.hideBg = NO; t9.bgName = @"bg_zixu.jpg";
    t9.c = @{@"bg": @0xF2F4F6, @"bg2": @0xE2E7EC, @"bg3": @0xF8FAFB,
             @"card": @0xFFFFFF, @"card2": @0xEDF1F5, @"card3": @0xE4EAF0,
             @"text": @0x1A2028, @"sub": @0x4E5866, @"dim": @0x8A94A2, @"dim2": @0xC2CAD4,
             @"ink": @0x39424E, @"ink2": @0x55606C,
             @"accent": @0x6E8CA8, @"accent2": @0x8E6A72,
             @"accentDeep": @0x4C6A86, @"accentSoft": @0xD4DFE8,
             @"line": @0xD6DDE5, @"line2": @0xC4CDD7, @"lineOn": @0xC9C2CE,
             @"lineBtn": @0xCCD5DF, @"onText": @0xFFFFFF,
             @"barBG": @0xECF0F4, @"good": @0x3F7A6A, @"warn": @0xA17A2E, @"bad": @0x9C3A2C,
             @"veil1": @0xF2F4F6, @"veil2": @0xF2F4F6, @"veil3": @0xF2F4F6,
             @"veilA": @[@0.10, @0.40, @0.72]};
    [a addObject:t9];

    /* 10. 元婴：山巅出窍，青与金，暗色 */
    RDTheme *t10 = [RDTheme new];
    t10.key = @"yuanying"; t10.label = @"元婴"; t10.glyph = @"婴"; t10.serif = YES;
    t10.dark = YES; t10.hideBg = NO; t10.bgName = @"bg_yuanying.jpg";
    t10.c = @{@"bg": @0x07120F, @"bg2": @0x122019, @"bg3": @0x0D1714,
             @"card": @0x101C18, @"card2": @0x18261F, @"card3": @0x1F2E27,
             @"text": @0xE6F0E8, @"sub": @0x9BB0A6, @"dim": @0x6E837A, @"dim2": @0x41534B,
             @"ink": @0xB4C8BD, @"ink2": @0x96AA9F,
             @"accent": @0x4FD8A8, @"accent2": @0xE4C36A,
             @"accentDeep": @0x2E9873, @"accentSoft": @0x1C2E28,
             @"line": @0x263530, @"line2": @0x30403A, @"lineOn": @0x3A4C45,
             @"lineBtn": @0x2C3D36, @"onText": @0x06110D,
             @"barBG": @0x0A1512, @"good": @0x4FD8A8, @"warn": @0xE4C36A, @"bad": @0xE06055,
             @"veil1": @0x07120F, @"veil2": @0x07120F, @"veil3": @0x07120F,
             @"veilA": @[@0.34, @0.74, @0.93]};
    [a addObject:t10];

    /* 11. 剑妈：桥洞下的持剑者，江面倒影，暗色偏冷 */
    RDTheme *t11 = [RDTheme new];
    t11.key = @"jianma"; t11.label = @"剑妈"; t11.glyph = @"桥"; t11.serif = YES;
    t11.dark = YES; t11.hideBg = NO; t11.bgName = @"bg_jianma.jpg";
    t11.c = @{@"bg": @0x0A1218, @"bg2": @0x14202A, @"bg3": @0x0E1922,
             @"card": @0x121D26, @"card2": @0x1A2732, @"card3": @0x20303C,
             @"text": @0xE4EEF4, @"sub": @0x9CB0BC, @"dim": @0x6C8090, @"dim2": @0x3F505C,
             @"ink": @0xB2C4D0, @"ink2": @0x94A8B4,
             @"accent": @0xBFE6FF, @"accent2": @0x7FA8C4,
             @"accentDeep": @0x6E9EBF, @"accentSoft": @0x1D2C38,
             @"line": @0x26343F, @"line2": @0x30404C, @"lineOn": @0x3A4C59,
             @"lineBtn": @0x2C3A46, @"onText": @0x08131A,
             @"barBG": @0x0C161E, @"good": @0x5FD0B4, @"warn": @0xD9BE85, @"bad": @0xE06055,
             @"veil1": @0x0A1218, @"veil2": @0x0A1218, @"veil3": @0x0A1218,
             @"veilA": @[@0.32, @0.72, @0.93]};
    [a addObject:t11];

    /* 12. 阿良：一剑劈开山与云，暖金天光，暗色 */
    RDTheme *t12 = [RDTheme new];
    t12.key = @"aliang"; t12.label = @"阿良"; t12.glyph = @"良"; t12.serif = YES;
    t12.dark = YES; t12.hideBg = NO; t12.bgName = @"bg_aliang.jpg";
    t12.c = @{@"bg": @0x12100C, @"bg2": @0x241F18, @"bg3": @0x1A1712,
             @"card": @0x1E1A15, @"card2": @0x28231C, @"card3": @0x302A22,
             @"text": @0xF2EADA, @"sub": @0xB3A794, @"dim": @0x847968, @"dim2": @0x514A40,
             @"ink": @0xCFC2AC, @"ink2": @0xB0A490,
             @"accent": @0xE8C27A, @"accent2": @0x9FB8C4,
             @"accentDeep": @0xB08A48, @"accentSoft": @0x2E2820,
             @"line": @0x312A21, @"line2": @0x3C3429, @"lineOn": @0x473E31,
             @"lineBtn": @0x383024, @"onText": @0x1A1408,
             @"barBG": @0x14110D, @"good": @0x62C89C, @"warn": @0xE8C27A, @"bad": @0xE06055,
             @"veil1": @0x12100C, @"veil2": @0x12100C, @"veil3": @0x12100C,
             @"veilA": @[@0.30, @0.70, @0.92]};
    [a addObject:t12];

    /* 13. 镇魂：粗砺厚涂、血线牵引、鬼手向上，暗色高对比 */
    RDTheme *t13 = [RDTheme new];
    t13.key = @"zhenhun"; t13.label = @"镇魂"; t13.glyph = @"魂"; t13.serif = YES;
    t13.dark = YES; t13.hideBg = NO; t13.bgName = @"bg_zhenhun.jpg";
    t13.c = @{@"bg": @0x0F0A0C, @"bg2": @0x201214, @"bg3": @0x170D10,
             @"card": @0x1B1114, @"card2": @0x261619, @"card3": @0x2E1C1F,
             @"text": @0xF0E6E2, @"sub": @0xBB9A97, @"dim": @0x8A6B6A, @"dim2": @0x553C3C,
             @"ink": @0xD6BDB8, @"ink2": @0xB89C98,
             @"accent": @0xD8202A, @"accent2": @0x4A6FD8,
             @"accentDeep": @0x9A1119, @"accentSoft": @0x3A1A1E,
             @"line": @0x3A2226, @"line2": @0x452A2E, @"lineOn": @0x513236,
             @"lineBtn": @0x42272B, @"onText": @0xFFF6F4,
             @"barBG": @0x130C0E, @"good": @0x5CC0A0, @"warn": @0xD9B060, @"bad": @0xE0483E,
             @"veil1": @0x0F0A0C, @"veil2": @0x0F0A0C, @"veil3": @0x0F0A0C,
             @"veilA": @[@0.34, @0.74, @0.93]};
    [a addObject:t13];

    arr = a;
    return arr;
}

/* 这台机器上 NSUserDefaults 不落盘，主题下标也存一份文本文件：
   只写 defaults 的话，换完皮肤重建界面又读回旧下标，表现就是「点了没换背景」 */
static NSString *themeIdxPath(void) {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
    return [docs stringByAppendingPathComponent:@"dsipad.theme"];
}

static NSInteger themeIdxLoad(void) {
    NSString *s = [NSString stringWithContentsOfFile:themeIdxPath() encoding:NSUTF8StringEncoding error:NULL];
    NSInteger fallback = [[NSUserDefaults standardUserDefaults] integerForKey:@"dsipad.theme"];
    return DSIIndexFromText(s, fallback, [RDTheme all].count);
}

static void themeIdxSave(NSInteger i) {
    [[NSUserDefaults standardUserDefaults] setInteger:i forKey:@"dsipad.theme"];
    [[NSUserDefaults standardUserDefaults] synchronize];
    [[NSString stringWithFormat:@"%ld", (long)i] writeToFile:themeIdxPath() atomically:YES
                                                 encoding:NSUTF8StringEncoding error:NULL];
}

/* 测试探针：当前状态写成一份固定格式的 state.json，测试读它，不读日志文案。
   日志是给人看的，措辞一改不该让 BDD 变红；这份文件的字段是契约，改字段名要同步改
   test/bdd/domain.py。设备表只在启动/换肤/换语言时刷新，避免每个数据包都落一次盘。 */
static NSString *statePath(void) {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
    return [docs stringByAppendingPathComponent:@"state.json"];
}

static void writeStateJSON(void) {
    NSMutableArray *devs = [NSMutableArray array];
    NSDate *now = [NSDate date];
    for (NSString *k in gDevices) {
        NSDictionary *d = gDevices[k];
        /* 在线与否由「最后一次收到包」算出来，不另存状态位：卡片留着但标离线，
           这才是用户看到的（卡不会凭空消失，只是变灰） */
        NSDate *last = d[@"last"];
        BOOL online = last ? [now timeIntervalSinceDate:last] < 3.0 : NO;
        [devs addObject:@{@"key": k,
                          @"name": d[@"name"] ?: @"",
                          @"padNo": d[@"padNo"] ?: @(-1),
                          @"ip": d[@"ip"] ?: @"",
                          @"online": @(online)}];
    }
    NSDictionary *st = @{
        @"theme": [RDTheme cur].key ?: @"",
        @"themeIdx": @([RDTheme index]),
        /* 视图层两个字段：theme 是「该画哪套」，renderedTheme 是「界面最后按哪套画完」。
           换肤时两者短暂不同，正说明重建没走到；只读 theme 的用例会把这种失败看绿 */
        @"renderedTheme": gPaintedTheme ?: @"",
        @"cardGrey": @(gGreyCards.count > 0),
        @"bg": DSIBgFor([RDTheme cur].bgName, [RDTheme cur].hideBg),
        @"hideBg": @([RDTheme cur].hideBg),
        @"langMode": gLangMode ?: @"auto",
        /* 设置页两件事的探针：转发开关和事件流条数。用例要读的是「开关真的拨过去了」和
           「清空真的清了」，不是「按钮点得动」 */
        @"relay": @(gRelay),
        @"logCount": @((long)gLog.count),
        @"zh": @(gZh),
        @"devices": devs,
        @"phoneIps": [gPhoneIPs allObjects] ?: @[],
        @"ts": @((long long)[[NSDate date] timeIntervalSince1970])
    };
    NSData *j = [NSJSONSerialization dataWithJSONObject:st options:0 error:NULL];
    [j writeToFile:statePath() atomically:YES];
}

+ (NSUInteger)index {
    NSInteger i = themeIdxLoad();
    if (i < 0 || i >= (NSInteger)[self all].count) i = 0;
    return (NSUInteger)i;
}

+ (instancetype)cur {
    if (gTheme) return gTheme;
    gTheme = [self all][[self index]];
    return gTheme;
}

+ (void)cycle {
    NSUInteger n = [self all].count;
    NSUInteger i = ([self index] + 1) % n;
    themeIdxSave((NSInteger)i);
    gTheme = nil;
    writeStateJSON();
}

- (UIColor *)color:(NSString *)k alpha:(CGFloat)a {
    NSNumber *h = self.c[k];
    return RDColor(h ? h.unsignedIntegerValue : 0x000000, a);
}
@end

/* 按语义取色：RDt(@"card", 1)，换主题时全界面跟着变 */
static UIColor *RDt(NSString *k, CGFloat a) {
    return [[RDTheme cur] color:k alpha:a];
}

#define RD_BG     RDt(@"bg", 1)
#define RD_BG2    RDt(@"bg2", 1)
#define RD_BG3    RDt(@"bg3", 1)
#define RD_CARD   RDt(@"card", 1)
#define RD_CARD2  RDt(@"card2", 1)
#define RD_TEXT   RDt(@"text", 1)
#define RD_SUB    RDt(@"sub", 1)
#define RD_ACCENT RDt(@"accent", 1)
#define RD_ACCENT2 RDt(@"accent2", 1)
#define RD_LINE   RDt(@"line", 1)
#define RD_GOOD   RDt(@"good", 1)
/* ---------- 主题选择：一行两个，一屏正好 4 个，多的一格往下滑 ---------- */
@interface ThemePickVC : UIViewController
@property (nonatomic, copy) void (^onPick)(NSUInteger idx);
- (void)buildForSize:(CGSize)size;
@end

@implementation ThemePickVC {
    CGSize _builtFor;
}

- (BOOL)prefersStatusBarHidden { return YES; }

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = RD_CARD;
}

/* 横屏竖屏各算一次：格子数、宽高比都按当前屏幕重排。以前只在 viewDidLoad 里算一遍，
   转屏之后照旧用竖屏的列宽横向铺开，底下就露出一整块空地板 */
- (void)viewWillLayoutSubviews {
    [super viewWillLayoutSubviews];
    CGSize s = self.view.bounds.size;
    if (s.width < 1 || s.height < 1) return;
    if (CGSizeEqualToSize(s, _builtFor) && self.view.subviews.count) return;
    _builtFor = s;
    [self buildForSize:s];
}

- (void)buildForSize:(CGSize)size {
    for (UIView *v in [self.view.subviews copy]) [v removeFromSuperview];

    /* 主题就是换整台机器的皮肤，本身该占满屏；做成小弹窗会让人以为只是改这一块 */
    CGFloat gap = 16, left = 24, head = 58, footH = 24;
    NSArray *allThemes = [RDTheme all];
    /* 13 格 + 右下那张说明卡跨两列，一共 15 格：格子尺寸按「铺满这块屏」反推，
       横屏落 5×3、竖屏落 3×5，最后一行永远贴着底边 */
    DSIThemeGrid gr = DSIThemeGridFor(size.width, size.height,
                                      (NSInteger)allThemes.count + 2,
                                      gap, left, head, footH);
    if (gr.cols < 2 || gr.rows < 1 || gr.cellW < 8 || gr.cellH < 8) return;
    NSInteger cols = gr.cols, nRows = gr.rows;
    CGFloat cw0 = gr.cellW, ch0 = gr.cellH;
    CGFloat pw = size.width, ph = size.height;
    CGFloat top = head;
    UIView *panel = [[UIView alloc] initWithFrame:CGRectMake(0, 0, pw, ph)];
    panel.backgroundColor = RD_CARD;
    [self.view addSubview:panel];

    /* 标题左边那枚小圆标：设计稿里主题、状态、设置三页都有同一颗标记，
       认页面靠它，不靠读完标题 */
    UILabel *ico = [[UILabel alloc] initWithFrame:CGRectMake(22, 15, 24, 24)];
    ico.text = @"柄";
    ico.textAlignment = NSTextAlignmentCenter;
    ico.font = [UIFont boldSystemFontOfSize:12];
    ico.textColor = RD_ACCENT;
    ico.backgroundColor = RDt(@"accent", 0.14);
    ico.layer.cornerRadius = 12;
    ico.layer.masksToBounds = YES;
    [panel addSubview:ico];

    UILabel *t = [[UILabel alloc] initWithFrame:CGRectMake(54, 14, 240, 28)];
    t.text = T(@"主题", @"Theme");
    t.font = [UIFont boldSystemFontOfSize:19];
    t.textColor = RD_TEXT;
    [panel addSubview:t];

    UIButton *x = [UIButton buttonWithType:UIButtonTypeSystem];
    x.frame = CGRectMake(pw - 56, 8, 44, 44);
    [x setTitle:@"\u2715" forState:UIControlStateNormal];
    x.titleLabel.font = [UIFont systemFontOfSize:17];
    [x setTitleColor:RD_SUB forState:UIControlStateNormal];
    [x addTarget:self action:@selector(closeMe) forControlEvents:UIControlEventTouchUpInside];
    [panel addSubview:x];

    UIScrollView *sc = [[UIScrollView alloc] initWithFrame:CGRectMake(0, head, pw, ph - head)];
    sc.showsVerticalScrollIndicator = NO;
    sc.alwaysBounceVertical = YES;
    [panel addSubview:sc];

    NSArray *all = allThemes;
    NSUInteger curI = [RDTheme index];
    CGFloat cw = cw0, ch = ch0;
    for (NSUInteger i = 0; i < all.count; i++) {
        RDTheme *th = all[i];
        UIButton *b = [UIButton buttonWithType:UIButtonTypeCustom];
        b.frame = CGRectMake(left + (i % (NSUInteger)cols) * (cw + gap),
                             top + (i / (NSUInteger)cols) * (ch + gap), cw, ch);
        b.tag = i;
        b.layer.cornerRadius = 12;
        b.layer.masksToBounds = YES;
        BOOL on = (i == curI);
        b.layer.borderWidth = on ? 3 : 1;
        b.layer.borderColor = (on ? RD_ACCENT : RD_LINE).CGColor;
        [b addTarget:self action:@selector(pick:) forControlEvents:UIControlEventTouchUpInside];
        /* 自检口子按名字找格子：tile:<皮肤 key>。坐标会随版式变，名字不变 */
        b.accessibilityIdentifier = [@"tile:" stringByAppendingString:th.key ?: @""];

        UIImage *img = [UIImage imageNamed:th.bgName];
        BOOL hasImg = (img != nil);
        if (hasImg) {
            UIImageView *iv = [[UIImageView alloc] initWithFrame:b.bounds];
            iv.image = img;
            iv.contentMode = UIViewContentModeScaleAspectFill;
            iv.clipsToBounds = YES;
            iv.userInteractionEnabled = NO;
            [b addSubview:iv];
        } else {
            UIView *bgv = [[UIView alloc] initWithFrame:b.bounds];
            bgv.backgroundColor = [th color:@"bg2" alpha:1];
            bgv.userInteractionEnabled = NO;
            [b addSubview:bgv];
        }

        /* 设计稿里名字是直接压在画上的，没有那条黑底：深色画用白字，浅色画用深字 */
        UILabel *nm = [[UILabel alloc] initWithFrame:CGRectMake(12, ch - 26, cw - 24, 20)];
        nm.text = th.label;
        nm.font = [UIFont boldSystemFontOfSize:13];
        nm.textColor = hasImg ? (th.dark ? [UIColor whiteColor]
                                        : [UIColor colorWithWhite:0.10 alpha:1]) : RD_TEXT;
        nm.userInteractionEnabled = NO;
        if (hasImg) {
            CGFloat sc2 = th.dark ? 0.55 : 0.75;
            nm.layer.shadowColor = [UIColor colorWithWhite:(th.dark ? 0 : 1) alpha:sc2].CGColor;
            nm.layer.shadowRadius = 3;
            nm.layer.shadowOpacity = 1;
            nm.layer.shadowOffset = CGSizeZero;
        }
        [b addSubview:nm];

        if (on) {
            UILabel *badge = [[UILabel alloc] initWithFrame:CGRectMake(9, 9, 38, 20)];
            badge.text = T(@"当前", @"NOW");
            badge.textAlignment = NSTextAlignmentCenter;
            badge.font = [UIFont boldSystemFontOfSize:10];
            badge.textColor = RDt(@"onText", 1);
            badge.backgroundColor = RD_ACCENT;
            badge.layer.cornerRadius = 10;
            badge.layer.masksToBounds = YES;
            badge.userInteractionEnabled = NO;
            [b addSubview:badge];
        }
        [sc addSubview:b];
    }

    /* 13 格铺完第三行还剩两格，设计稿把这块空位写成一张说明卡，
       而不是留一块空地板 —— 顺手把「为什么两边会一起变」讲在这里 */
    NSInteger ni = (NSInteger)all.count;
    NSInteger nCol = ni % cols;
    if (nCol > 0 && nCol < cols) {
        CGFloat nx = left + nCol * (cw + gap);
        CGFloat nw = (cols - nCol) * cw + (cols - nCol - 1) * gap;
        UIView *note = [[UIView alloc] initWithFrame:CGRectMake(nx, top + (ni / cols) * (ch + gap), nw, ch)];
        note.backgroundColor = RD_CARD2;
        note.layer.cornerRadius = 12;
        note.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
        note.layer.borderColor = RD_LINE.CGColor;
        [sc addSubview:note];

        UILabel *nh = [[UILabel alloc] initWithFrame:CGRectMake(16, 14, nw - 32, 20)];
        nh.text = T(@"两边一起换", @"both sides switch");
        nh.font = [UIFont boldSystemFontOfSize:13];
        nh.textColor = RD_TEXT;
        [note addSubview:nh];

        UILabel *nb = [[UILabel alloc] initWithFrame:CGRectMake(16, 38, nw - 32, ch - 48)];
        nb.numberOfLines = 0;
        nb.text = T(@"在这里点一套，安卓端也换成同一套，不用两边各选一遍。",
                    @"pick one here and Android switches to it too.");
        nb.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
        nb.textColor = RD_SUB;
        [note addSubview:nb];
    }

    /* 右下角一行小字：一共几格、当前这格是活的 */
    NSInteger rows = nRows;
    UILabel *foot = [[UILabel alloc] initWithFrame:CGRectMake(left, top + rows * (ch + gap) - gap + 6, pw - left * 2, 16)];
    foot.text = T([NSString stringWithFormat:@"%ld 格 · 当前已接入", (long)all.count],
                  [NSString stringWithFormat:@"%ld tiles · current one is live", (long)all.count]);
    foot.textAlignment = NSTextAlignmentRight;
    foot.font = [UIFont fontWithName:@"Menlo" size:10] ?: [UIFont systemFontOfSize:10];
    foot.textColor = RD_SUB;
    [sc addSubview:foot];

    sc.contentSize = CGSizeMake(pw, top + rows * (ch + gap) + footH);
}

- (void)pick:(UIButton *)b {
    /* 这里只负责「哪一格」：换成哪套皮肤由 PadVC 的 applyThemeAtIndex: 做，
       点格子和 picktheme 那条口子共用那一份代码 */
    if (self.onPick) self.onPick((NSUInteger)b.tag);
    [self dismissViewControllerAnimated:NO completion:nil];
}

- (void)closeMe {
    [self dismissViewControllerAnimated:NO completion:nil];
}
@end

/* ---------- pill ---------- */
@interface Pill : UIView
@property (nonatomic, strong) UIView *dot;
@property (nonatomic, strong) UILabel *label;
@property (nonatomic, strong) UILabel *icon;
- (instancetype)initWithIcon:(NSString *)icon title:(NSString *)title;
- (void)setOn:(BOOL)on color:(UIColor *)color text:(NSString *)text;
@end

@implementation Pill
- (instancetype)initWithIcon:(NSString *)icon title:(NSString *)title {
    self = [super initWithFrame:CGRectMake(0, 0, 0, 0)];
    if (!self) return nil;
    self.backgroundColor = RD_CARD;
    self.layer.cornerRadius = 17;
    self.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.layer.borderColor = RD_LINE.CGColor;

    _icon = [[UILabel alloc] initWithFrame:CGRectMake(0, 0, 0, 0)];
    _icon.text = icon;      /* 老版本用 emoji 当图标，现在只留状态圆点，参数保留兼容 */
    _icon.hidden = YES;
    [self addSubview:_icon];

    _dot = [[UIView alloc] initWithFrame:CGRectMake(14, 13, 7, 7)];
    _dot.layer.cornerRadius = 3.5;
    [self addSubview:_dot];

    _label = [[UILabel alloc] initWithFrame:CGRectMake(27, 0, 10, 34)];
    _label.font = [UIFont fontWithName:@"AvenirNext-Medium" size:12] ?: [UIFont systemFontOfSize:12];
    _label.textColor = RD_TEXT;
    [self addSubview:_label];
    return self;
}
- (void)setOn:(BOOL)on color:(UIColor *)color text:(NSString *)text {
    _dot.backgroundColor = on ? color : RDt(@"dim2", 1);
    _label.text = text;
    _label.textColor = on ? RD_TEXT : RD_SUB;
    CGFloat fixed = 27 + 8;
    [_label sizeToFit];
    CGFloat w = fixed + _label.frame.size.width + 14;
    CGRect f = self.frame; f.size.width = w; self.frame = f;
    _label.frame = CGRectMake(27, 0, _label.frame.size.width, 34);
    if (on) {
        CABasicAnimation *a = [CABasicAnimation animationWithKeyPath:@"opacity"];
        a.fromValue = @1; a.toValue = @0.3; a.duration = 1.0; a.autoreverses = YES; a.repeatCount = HUGE_VALF;
        [_dot.layer addAnimation:a forKey:@"p"];
    } else [_dot.layer removeAnimationForKey:@"p"];
}
@end

/* 卡片只占左边一条，右边留给主题里的人物；元素都在左侧 200pt 内，窄了也不挤 */
static CGFloat RDCardW(CGFloat w) { return MAX(300.0, (w - 64) / 2); }
/* ---------- device card ---------- */
/* 每 1 秒一根柱子，保留最近 24 秒；对数刻度，1 包/秒和 60 包/秒都能看出来 */
@interface TrafficBars : UIView
@property (nonatomic, strong) NSArray *vals;
/* 离线：柱图压成一条平线，和「停在这里」的按键、摇杆对齐 —— 不靠透明度表达断连 */
@property (nonatomic) BOOL flat;
@end

@implementation TrafficBars
- (void)setVals:(NSArray *)v {
    _vals = v;
    [self setNeedsDisplay];
}
- (void)setFlat:(BOOL)f {
    if (_flat == f) return;
    _flat = f;
    [self setNeedsDisplay];
}
- (void)drawRect:(CGRect)r {
    [RDt(@"barBG", 1) setFill];
    UIRectFill(r);
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;
    if (self.flat) {
        [RDt(@"dim2", 1) setFill];
        UIRectFill(CGRectMake(0, h - 1, w, 1));
        return;
    }
    if (self.vals.count == 0) return;
    double mx = 0;
    for (NSNumber *n in self.vals) mx = MAX(mx, n.doubleValue);
    if (mx <= 0) mx = 1;

    /* 每格 22pt、柱宽 20pt（只剩 2pt 缝）；能放几根放几根，横屏自然更多 */
    CGFloat slotW = 22.0, barW = 20.0;
    NSInteger fit = (NSInteger)(w / slotW);
    NSInteger total = (NSInteger)self.vals.count;
    NSInteger show = MIN(fit, total);
    CGFloat x0 = w - show * slotW;
    for (NSInteger j = 0; j < show; j++) {
        NSUInteger i = total - show + j;
        double v = [self.vals[i] doubleValue];
        if (v <= 0) continue;                       /* 没按键就不画柱 */
        double k = log10(v + 1) / log10(mx + 1);
        CGFloat bh = MAX(2.0, k * (h - 4));
        CGRect b = CGRectMake(x0 + j * slotW, h - bh - 1, barW, bh);
        [RDt(@"accent", 0.9) setFill];
        UIRectFill(b);
    }
}
@end

/* ---------- empty slot ---------- */
/* 空位不是"没有卡"：固定四格 2×2，没人占的格子画虚线 + 「未接」，
   这样接入第二支手柄时卡片不会整面墙重排，一眼也知道还差几路 */
@interface EmptyCard : UIView
@property (nonatomic, strong) UILabel *name, *hint;
@property (nonatomic, strong) CAShapeLayer *dash;
@end

@implementation EmptyCard
- (instancetype)initWithFrame:(CGRect)frame {
    self = [super initWithFrame:frame];
    if (!self) return nil;
    self.backgroundColor = [UIColor clearColor];
    self.layer.cornerRadius = 14;
    self.layer.borderWidth = 0;

    _dash = [CAShapeLayer layer];
    _dash.fillColor = [UIColor clearColor].CGColor;
    _dash.lineWidth = 1;
    _dash.lineDashPattern = @[@6, @5];
    [self.layer addSublayer:_dash];

    _name = [[UILabel alloc] initWithFrame:CGRectZero];
    _name.text = T(@"未接", @"Empty");
    _name.textAlignment = NSTextAlignmentCenter;
    _name.font = [UIFont fontWithName:@"AvenirNext-DemiBold" size:17]
            ?: [UIFont boldSystemFontOfSize:17];
    _name.textColor = RDt(@"dim", 1);
    _name.layer.shadowColor = RDt(@"bg", 0.9).CGColor;
    _name.layer.shadowRadius = 3;
    _name.layer.shadowOpacity = 1;
    _name.layer.shadowOffset = CGSizeZero;
    [self addSubview:_name];

    _hint = [[UILabel alloc] initWithFrame:CGRectZero];
    _hint.text = T(@"等待接入", @"waiting for a pad");
    _hint.textAlignment = NSTextAlignmentCenter;
    _hint.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    _hint.textColor = RDt(@"dim2", 1);
    [self addSubview:_hint];
    return self;
}
- (void)layoutSubviews {
    [super layoutSubviews];
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;
    self.dash.frame = self.bounds;
    self.dash.path = [UIBezierPath bezierPathWithRoundedRect:CGRectInset(self.bounds, 0.5, 0.5)
                                                   cornerRadius:14].CGPath;
    self.dash.strokeColor = RDt(@"dim2", 0.85).CGColor;
    /* 空位压在插画亮处时虚线几乎看不见，加一层半透明底把它从背景里托出来 */
    self.dash.fillColor = RDt(@"card", 0.42).CGColor;
    self.name.frame = CGRectMake(0, h / 2 - 26, w, 26);
    self.hint.frame = CGRectMake(0, h / 2 + 2, w, 18);
}
@end

@interface DevCard : UIView
@property (nonatomic, strong) UILabel *ip, *meta, *badge;
@property (nonatomic, strong) UILabel *hex;
@property (nonatomic, strong) UIView *pulse;
@property (nonatomic, strong) UIButton *forget;
@property (nonatomic, copy) void (^onForget)(void);
@property (nonatomic, strong) NSMutableArray *chips;
@property (nonatomic, strong) UILabel *extra;
@property (nonatomic, strong) UIView *stickBase;
@property (nonatomic, strong) UIView *knob;
@property (nonatomic, strong) NSMutableArray *pills;
@property (nonatomic, strong) UIView *guideBox;
@property (nonatomic, strong) UILabel *guide, *guideTip;
@property (nonatomic, strong) TrafficBars *chart;
@property (nonatomic) CFTimeInterval lastPulse;
@property (nonatomic, strong) NSString *ipKey;
- (void)setHexText:(NSString *)hex pulse:(BOOL)pulse;
- (void)setOnline:(BOOL)online;
- (void)setButtons:(int)btn;
- (void)setDpadX:(int)ax y:(int)ay;
- (void)setStickX:(double)ax y:(double)ay;
- (void)setTraffic:(NSArray *)bars;
- (void)setLatency:(double)ms online:(BOOL)online;
@end

@implementation DevCard
- (instancetype)initWithFrame:(CGRect)frame ip:(NSString *)ip {
    self = [super initWithFrame:frame];
    if (!self) return nil;
    self.backgroundColor = RD_CARD;
    self.layer.cornerRadius = 14;
    self.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.layer.borderColor = RD_LINE.CGColor;
    /* 浅底上不给投影，白卡会糊进背景里 */
    self.layer.shadowColor = RDt(@"accent2", 1).CGColor;
    self.layer.shadowOpacity = 0.18;
    self.layer.shadowRadius = 9;
    self.layer.shadowOffset = CGSizeMake(0, 3);

    _badge = [[UILabel alloc] initWithFrame:CGRectMake(14, 12, 34, 34)];
    _badge.text = @"P1";
    _badge.font = [UIFont fontWithName:@"AvenirNext-Bold" size:13] ?: [UIFont boldSystemFontOfSize:13];
    _badge.textColor = RDt(@"accentDeep", 1);
    _badge.textAlignment = NSTextAlignmentLeft;
    [self addSubview:_badge];

    _pulse = [[UIView alloc] initWithFrame:CGRectMake(44, 14, 8, 8)];
    _pulse.layer.cornerRadius = 4;
    _pulse.backgroundColor = RD_GOOD;
    _pulse.hidden = YES;
    [self addSubview:_pulse];

    _ip = [[UILabel alloc] initWithFrame:CGRectMake(54, 9, frame.size.width - 180, 20)];
    _ip.text = ip;
    _ip.font = [UIFont fontWithName:@"Menlo-Bold" size:13] ?: [UIFont boldSystemFontOfSize:13];
    _ip.textColor = RD_TEXT;
    [self addSubview:_ip];

    _meta = [[UILabel alloc] initWithFrame:CGRectMake(54, 29, frame.size.width - 180, 16)];
    _meta.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    _meta.textColor = RDt(@"ink", 1);
    [self addSubview:_meta];

    /* 原来这里有个 hex 标签，离线时只有一个「—」，在线时是一串 16 进制按键码：
       对使用者没有信息量，还挤掉了手柄名字，整块去掉 */

    _forget = [UIButton buttonWithType:UIButtonTypeCustom];
    _forget.frame = CGRectMake(frame.size.width - 40, 13, 28, 28);
    [_forget setTitle:@"\u2715" forState:UIControlStateNormal];
    [_forget setTitleColor:RDt(@"dim", 1) forState:UIControlStateNormal];
    _forget.titleLabel.font = [UIFont systemFontOfSize:16];
    [_forget addTarget:self action:@selector(tapForget) forControlEvents:UIControlEventTouchUpInside];
    [self addSubview:_forget];

    /* 四键按真机位置摆菱形：✕下 ○右 △上 □左（bit0..3 = 下 右 上 左）。
       原来是一排 20pt 小键横着码，四台手柄的卡看起来像一串标签，
       现在摆回手柄上的方位，一眼能对上手 */
    self.chips = [NSMutableArray array];
    NSArray *sym = @[@"✕", @"○", @"△", @"□"];
    for (int i = 0; i < 4; i++) {
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectZero];
        v.text = sym[i];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:14];
        v.textColor = RD_SUB;
        v.backgroundColor = RDt(@"card2", 1);
        v.layer.cornerRadius = 7;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.chips addObject:v];
    }

    self.pills = [NSMutableArray array];
    /* 只留 SEL / STA：肩键在手机上已经变成连招组合键，位不再发过来，画出来只会误导。
       常态描边、按下填色，跟四键区分开，不然一排实心块分不清哪个是主键 */
    NSArray *plabels = @[@"SEL", @"STA"];
    for (int i = 0; i < 2; i++) {
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectZero];
        v.text = plabels[i];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:10];
        v.textColor = RDt(@"dim", 1);
        v.backgroundColor = [UIColor clearColor];
        v.layer.cornerRadius = 11;
        v.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
        v.layer.borderColor = RD_LINE.CGColor;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.pills addObject:v];
    }

    /* 摇杆指示做成圆盘：真机的摇杆就是圆形限位，方框里斜向永远贴不到角，
       看着永远"没到头"。卡上只画摇杆不画十字 —— 八向判定在映射页的回显卡里看，
       主卡摆十字还会让人以为能点 */
    self.stickBase = [[UIView alloc] initWithFrame:CGRectZero];
    self.stickBase.backgroundColor = RDt(@"card2", 1);
    self.stickBase.layer.cornerRadius = 37;
    self.stickBase.layer.borderWidth = 0.5;
    self.stickBase.layer.borderColor = RD_LINE.CGColor;
    [self addSubview:self.stickBase];

    self.knob = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 28, 28)];
    self.knob.backgroundColor = RD_ACCENT;
    self.knob.layer.cornerRadius = 14;
    [self.stickBase addSubview:self.knob];

    /* 中轴那块：摇杆和四键之间不能空着。放的是指南键说明（PS / XBOX 拉起 RetroArch），
       一个软底块把它托住，三块比重才接近 */
    self.guideBox = [[UIView alloc] initWithFrame:CGRectZero];
    self.guideBox.backgroundColor = [UIColor colorWithWhite:1 alpha:0.04];
    self.guideBox.layer.cornerRadius = 10;
    self.guideBox.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.guideBox.layer.borderColor = RD_LINE.CGColor;
    [self addSubview:self.guideBox];

    self.guide = [[UILabel alloc] initWithFrame:CGRectZero];
    self.guide.text = @"PS";
    self.guide.font = [UIFont fontWithName:@"Menlo-Bold" size:12] ?: [UIFont boldSystemFontOfSize:12];
    self.guide.textColor = RD_SUB;
    self.guide.textAlignment = NSTextAlignmentCenter;
    self.guide.backgroundColor = RDt(@"card2", 1);
    self.guide.layer.cornerRadius = 6;
    self.guide.layer.borderWidth = 0.5;
    self.guide.layer.borderColor = RD_LINE.CGColor;
    self.guide.layer.masksToBounds = YES;
    [self.guideBox addSubview:self.guide];

    self.guideTip = [[UILabel alloc] initWithFrame:CGRectZero];
    self.guideTip.text = @"RetroArch";
    self.guideTip.font = [UIFont fontWithName:@"Menlo" size:9] ?: [UIFont systemFontOfSize:9];
    self.guideTip.textColor = RD_SUB;
    self.guideTip.alpha = 0.85;
    self.guideTip.textAlignment = NSTextAlignmentCenter;
    [self.guideBox addSubview:self.guideTip];

    self.chart = [[TrafficBars alloc] initWithFrame:CGRectZero];
    self.chart.layer.cornerRadius = 5;
    self.chart.layer.masksToBounds = YES;
    [self addSubview:self.chart];
    return self;
}
- (void)layoutSubviews {
    [super layoutSubviews];
    CGFloat cw = self.bounds.size.width, ch = self.bounds.size.height;
    self.forget.frame = CGRectMake(cw - 40, 13, 28, 28);

    /* 卡面分三段：顶栏（设备名）、中间回显区、底部流量柱。
       中间区左边摇杆、右边四键菱形、SEL/STA 居中压在底部，
       三块比重接近，中间不留一块空地 */
    CGFloat chartH = 56;
    CGFloat bodyTop = 46, bodyBot = ch - 14 - chartH - 10;
    CGFloat midY = (bodyTop + bodyBot) / 2;

    CGFloat stick = 74;
    self.stickBase.frame = CGRectMake(20, midY - stick / 2, stick, stick);

    CGFloat ks = 21, kg = 4, block = ks * 3 + kg * 2;
    CGFloat kx = cw - 20 - block, ky = midY - block / 2;
    /* 索引跟 bit0..3 走：0 下、1 右、2 上、3 左 */
    CGPoint pos[4] = {
        CGPointMake(1, 2),      /* 下 */
        CGPointMake(2, 1),      /* 右 */
        CGPointMake(1, 0),      /* 上 */
        CGPointMake(0, 1),      /* 左 */
    };
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.chips[i];
        v.frame = CGRectMake(kx + pos[i].x * (ks + kg),
                             ky + pos[i].y * (ks + kg), ks, ks);
    }

    /* 中轴块：宽高按摇杆直径定，正好把中间的空白填掉 */
    CGFloat bw = 86, bh = stick;
    self.guideBox.frame = CGRectMake((cw - bw) / 2, midY - bh / 2, bw, bh);
    self.guide.frame = CGRectMake((bw - 46) / 2, 12, 46, 26);
    self.guideTip.frame = CGRectMake(0, 12 + 26 + 4, bw, 12);

    CGFloat pw = 34, ph = 22, pg = 8;
    CGFloat px = (cw - (pw * 2 + pg)) / 2;
    for (int i = 0; i < 2; i++) {
        UILabel *v = self.pills[i];
        v.frame = CGRectMake(px + i * (pw + pg), bodyBot - ph, pw, ph);
    }

    self.chart.frame = CGRectMake(14, ch - 14 - chartH, cw - 28, chartH);
}

- (void)tapForget { if (self.onForget) self.onForget(); }

/** Xbox 系手柄报上来的是 ABXY，卡片上就别再画 ✕○△□ */
static BOOL isXboxName(NSString *nm)
{
    if (!nm.length) return NO;
    NSString *s = nm.lowercaseString;
    return [s containsString:@"xbox"] || [s containsString:@"x-box"] || [s containsString:@"xinput"];
}

- (void)setButtons:(int)btn {
    /* 位图 bit0..3 = 下 右 上 左；Xbox 的 A/B/Y/X 正好落在同样的位置 */
    self.guide.text = isXboxName(self.ip.text) ? @"XBOX" : @"PS";
    NSArray *sym = isXboxName(self.ip.text)
            ? @[@"A", @"B", @"Y", @"X"]
            : @[@"✕", @"○", @"△", @"□"];
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.chips[i];
        BOOL on = (btn & (1 << i)) != 0;
        v.backgroundColor = on ? RDt(@"accent", 1)
                               : RDt(@"card2", 1);
        v.textColor = on ? RDt(@"onText", 1)
                         : RD_SUB;
        v.text = sym[i];
    }
    int st[4];
    /* SEL=bit11(0x800) STA=bit10(0x400)；肩键位不再显示 */
    st[0] = (btn & 0x0800) != 0;
    st[1] = (btn & 0x0400) != 0;
    NSArray *pl = @[@"SEL", @"STA"];
    for (int i = 0; i < 2; i++) {
        UILabel *v = self.pills[i];
        v.backgroundColor = st[i] ? RDt(@"accent", 1) : [UIColor clearColor];
        v.textColor = st[i] ? RDt(@"onText", 1) : RDt(@"dim", 1);
        v.layer.borderColor = (st[i] ? RDt(@"accent", 1) : RD_LINE).CGColor;
        v.text = pl[i];
    }

}
- (void)setTraffic:(NSArray *)bars {
    [self.chart setVals:bars];
}

/* 延时不再画在卡片上：它属于 iPad ⇄ 安卓 那条管道，不按手柄分。
   以前每张卡按自己的 ms 换描边色，等于暗示「这台手柄慢」，接第二台时两圈不同色更没意义。
   现在只留顶栏一处链路读数，卡片描边只表示在线/选中 */
- (void)setLatency:(double)ms online:(BOOL)online {
}

- (void)setStickX:(double)ax y:(double)ay {
    CGFloat bx = self.stickBase.bounds.size.width;
    CGFloat by = self.stickBase.bounds.size.height;
    CGFloat R = MIN(bx, by) / 2 - 14 - 2;       /* 半径减掉 knob 半径，留 2px 余量 */
    CGFloat vx = ax, vy = ay;
    /* 圆盘限位：数据是方形归一（斜向两轴都会给满），模长超 1 就压回圆周，
       这样斜推落在 45° 的盘边上，而不是跑出圆外 */
    CGFloat len = sqrt(vx * vx + vy * vy);
    if (len > 1.0 && len > 0.0001) { vx /= len; vy /= len; }
    CGPoint p = CGPointMake(bx / 2 + vx * R, by / 2 + vy * R);
    if (CGPointEqualToPoint(self.knob.center, p)) return;
    /* 以前这里挂 0.08s 缓动，是因为数据只有 -1/0/1 九个离散位置，直接赋值会跳。
       现在中继推的是连续量、摇杆一动就 125Hz，缓动反而成了拖累：
       新值一来就打断上一段动画，knob 永远追不上手，推到底也贴不到边。
       直接给位，让显示跟数据走。 */
    self.knob.center = p;
}
- (void)setDpadX:(int)ax y:(int)ay {
    /* 卡上不再画十字：方向判定在映射页的回显卡里看。
       方法留着是因为主循环还在调，删掉会断 —— 这里只吃参数不画东西 */
}

- (void)setOnline:(BOOL)online {
    /* 离线不等于隐身：卡片保持不透明实心，白底压成浅紫、描边加深就够了。
       名字与徽标降到次级色，柱图压平；按键和摇杆停最后一帧不动（调用方不再喂新值） */
    self.backgroundColor = online ? RD_CARD : RDt(@"card2", 1);
    self.layer.borderColor = (online ? RDt(@"lineOn", 1) : RDt(@"line2", 1)).CGColor;
    self.pulse.backgroundColor = online ? RD_GOOD
                                        : RDt(@"dim2", 1);
    self.badge.textColor = online ? RDt(@"accentDeep", 1)
                                  : RDt(@"ink2", 1);
    self.knob.backgroundColor = online ? RD_ACCENT : RDt(@"dim2", 1);
    self.ip.textColor = online ? RD_TEXT : RDt(@"sub", 1);
    self.meta.textColor = online ? RDt(@"ink", 1) : RDt(@"dim", 1);
    self.guide.textColor = online ? RD_SUB : RDt(@"dim", 1);
    self.guideTip.alpha = online ? 0.85 : 0.45;
    self.chart.flat = !online;
    self.alpha = 1.0;
    /* 灰态不靠读模型算：卡片真按离线画了，这里才记账。ipKey 是这张卡的身份证，
       重建时整张表会清空，旧 key 不会赖在集合里 */
    if (self.ipKey.length) {
        if (!gGreyCards) gGreyCards = [NSMutableSet set];
        if (online) [gGreyCards removeObject:self.ipKey];
        else [gGreyCards addObject:self.ipKey];
    }
}
- (void)setHexText:(NSString *)hex pulse:(BOOL)pulse {
    if (!pulse) return;
    /* 高包率时每包都放动画会变成抽搐，限频 0.5s 一跳 */
    CFTimeInterval now = CACurrentMediaTime();
    if (now - _lastPulse < 0.5) { self.pulse.hidden = NO; return; }
    _lastPulse = now;
    self.pulse.hidden = NO;
    [self.pulse.layer removeAllAnimations];
    CABasicAnimation *a = [CABasicAnimation animationWithKeyPath:@"transform.scale"];
    a.fromValue = @1.0; a.toValue = @1.45;
    a.duration = 0.12; a.autoreverses = YES;
    [self.pulse.layer addAnimation:a forKey:@"p"];
}
@end

/* ---------- settings ---------- */
@interface SettingsVC : UIViewController <UITableViewDataSource>
@property (nonatomic, strong) UITableView *table;
@property (nonatomic, strong) UISwitch *relaySwitch;
@property (nonatomic, strong) UIView *header;
@property (nonatomic, strong) UIView *relayCard;
@property (nonatomic, strong) UIView *langCard;
@property (nonatomic, strong) UISegmentedControl *langPick;
@property (nonatomic, strong) UILabel *logHead, *logCount;
@property (nonatomic, strong) UIImageView *footer;
@property (nonatomic, strong) UILabel *footLeft;
@end

@implementation SettingsVC
- (BOOL)prefersStatusBarHidden { return YES; }
- (void)viewDidLoad {
    [super viewDidLoad];
    CGFloat w = self.view.bounds.size.width;
    self.view.backgroundColor = RD_BG;

    self.header = [[UIView alloc] initWithFrame:CGRectMake(0, 0, w, 60)];
    self.header.backgroundColor = RDt(@"card", 0.97);
    [self.view addSubview:self.header];

    UILabel *t = [[UILabel alloc] initWithFrame:CGRectMake(20, 14, 240, 32)];
    t.text = T(@"设置 · 日志", @"Settings · Log");
    t.font = [UIFont fontWithName:@"AvenirNext-Bold" size:20] ?: [UIFont boldSystemFontOfSize:20];
    t.textColor = RD_TEXT;
    [self.header addSubview:t];

    UIButton *close = [UIButton buttonWithType:UIButtonTypeCustom];
    close.tag = 99;
    close.frame = CGRectMake(w - 96, 14, 76, 32);
    [close setTitle:T(@"关闭", @"Close") forState:UIControlStateNormal];
    [close setTitleColor:RDt(@"onText", 1) forState:UIControlStateNormal];
    close.titleLabel.font = [UIFont boldSystemFontOfSize:14];
    close.backgroundColor = RD_ACCENT;
    close.layer.cornerRadius = 14;
    close.accessibilityIdentifier = @"closeSettings";
    [close addTarget:self action:@selector(done) forControlEvents:UIControlEventTouchUpInside];
    [self.header addSubview:close];

    /* 日志攒满就是看不下去，给个一键清空；只清显示和文件，不影响运行状态 */
    UIButton *clr = [UIButton buttonWithType:UIButtonTypeCustom];
    clr.tag = 98;
    clr.frame = CGRectMake(w - 172, 14, 66, 32);
    [clr setTitle:T(@"清空", @"Clear") forState:UIControlStateNormal];
    [clr setTitleColor:RD_TEXT forState:UIControlStateNormal];
    clr.titleLabel.font = [UIFont boldSystemFontOfSize:14];
    clr.backgroundColor = RDt(@"card2", 1);
    clr.layer.cornerRadius = 14;
    clr.accessibilityIdentifier = @"clearLog";
    [clr addTarget:self action:@selector(clearLog) forControlEvents:UIControlEventTouchUpInside];
    [self.header addSubview:clr];

    /* relay 开关单独做成一张卡：它是一条管道开关，不是日志的一部分，
       混在事件流顶上会让人以为"日志里滚过的那行开关"才是本体 */
    self.relayCard = [[UIView alloc] initWithFrame:CGRectMake(16, 72, w - 32, 80)];
    self.relayCard.backgroundColor = RD_CARD;
    self.relayCard.layer.cornerRadius = 14;
    self.relayCard.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.relayCard.layer.borderColor = RD_LINE.CGColor;
    [self.view addSubview:self.relayCard];

    UILabel *rl = [[UILabel alloc] initWithFrame:CGRectMake(16, 14, w - 140, 22)];
    rl.text = T(@"转发到 RetroArch 内的 relay", @"Forward to relay inside RetroArch");
    rl.font = [UIFont fontWithName:@"AvenirNext-DemiBold" size:15] ?: [UIFont boldSystemFontOfSize:15];
    rl.textColor = RD_TEXT;
    [self.relayCard addSubview:rl];

    UILabel *rd = [[UILabel alloc] initWithFrame:CGRectMake(16, 38, w - 140, 18)];
    rd.text = T(@"关闭后只显示、不注入，手柄按键不传给 RetroArch",
                @"off: display only, buttons are not forwarded");
    rd.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    rd.textColor = RDt(@"dim", 1);
    [self.relayCard addSubview:rd];

    self.relaySwitch = [[UISwitch alloc] initWithFrame:CGRectMake(w - 32 - 66, 24, 60, 30)];
    self.relaySwitch.on = gRelay;
    self.relaySwitch.onTintColor = RD_ACCENT;
    /* 自检口子按名字找开关：UISwitch 没有文字，坐标又会随版式变 */
    self.relaySwitch.accessibilityIdentifier = @"relaySwitch";
    [self.relaySwitch addTarget:self action:@selector(toggleRelay) forControlEvents:UIControlEventValueChanged];
    [self.relayCard addSubview:self.relaySwitch];

    /* 语言：和手机同一套三档，切换后整屏文案立刻换，不用重启 */
    self.langCard = [[UIView alloc] initWithFrame:CGRectMake(16, 160, w - 32, 96)];
    self.langCard.backgroundColor = RD_CARD;
    self.langCard.layer.cornerRadius = 14;
    self.langCard.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.langCard.layer.borderColor = RD_LINE.CGColor;
    [self.view addSubview:self.langCard];

    UILabel *ll = [[UILabel alloc] initWithFrame:CGRectMake(16, 12, 300, 20)];
    ll.text = T(@"界面语言", @"Language");
    ll.font = [UIFont fontWithName:@"AvenirNext-DemiBold" size:15] ?: [UIFont boldSystemFontOfSize:15];
    ll.textColor = RD_TEXT;
    [self.langCard addSubview:ll];

    UILabel *lh = [[UILabel alloc] initWithFrame:CGRectMake(16, 34, 300, 16)];
    lh.text = T(@"与手机上同一套档位", @"same three modes as the phone");
    lh.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    lh.textColor = RDt(@"dim", 1);
    [self.langCard addSubview:lh];

    self.langPick = [[UISegmentedControl alloc] initWithItems:@[T(@"跟随系统", @"Auto"), @"中文", @"English"]];
    self.langPick.selectedSegmentIndex = [gLangMode isEqualToString:@"zh"] ? 1
                                      : ([gLangMode isEqualToString:@"en"] ? 2 : 0);
    self.langPick.tintColor = RD_ACCENT;
    [self.langPick addTarget:self action:@selector(pickLang) forControlEvents:UIControlEventValueChanged];
    /* 自检口子按名字找它，再按段号选：语言控件没有可点的"某一段"视图 */
    self.langPick.accessibilityIdentifier = @"langPick";
    [self.langCard addSubview:self.langPick];

    self.logHead = [[UILabel alloc] initWithFrame:CGRectMake(20, 270, w - 40, 18)];
    self.logCount = [[UILabel alloc] initWithFrame:CGRectMake(20, 270, w - 40, 18)];
    self.logCount.textAlignment = NSTextAlignmentRight;
    self.logCount.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.logCount.textColor = RDt(@"dim", 1);
    self.logHead.text = T(@"今日事件流（最新在上）", @"Today (newest first)");
    self.logHead.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.logHead.textColor = RDt(@"dim", 1);
    [self.view addSubview:self.logHead];
    [self.view addSubview:self.logCount];

    self.table = [[UITableView alloc] initWithFrame:CGRectMake(0, 294, w, self.view.bounds.size.height - 294 - 34)
                                               style:UITableViewStylePlain];
    self.table.dataSource = self;
    self.table.backgroundColor = [UIColor clearColor];
    /* 行与行之间一条极淡的分隔线：时间戳等宽对齐后，靠线才看得出哪行是哪行 */
    self.table.separatorStyle = UITableViewCellSeparatorStyleSingleLine;
    self.table.separatorColor = RDt(@"line2", 0.55);
    self.table.separatorInset = UIEdgeInsetsMake(0, 20, 0, 20);
    self.table.rowHeight = 26;
    [self.view addSubview:self.table];

    /* 底部固定一行：日志写到哪儿 + 条数，滚到哪都看得见 */
    self.footer = [[UIImageView alloc] initWithFrame:CGRectMake(0, self.view.bounds.size.height - 34, w, 34)];
    self.footer.backgroundColor = RDt(@"card", 0.96);
    [self.view addSubview:self.footer];
    self.footLeft = [[UILabel alloc] initWithFrame:CGRectMake(20, 0, w - 140, 34)];
    self.footLeft.text = T(@"日志同步写到 dsipad.log", @"also written to dsipad.log");
    self.footLeft.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.footLeft.textColor = RDt(@"dim", 1);
    [self.footer addSubview:self.footLeft];

    UISwipeGestureRecognizer *sw = [[UISwipeGestureRecognizer alloc] initWithTarget:self action:@selector(done)];
    sw.direction = UISwipeGestureRecognizerDirectionDown;
    [self.view addGestureRecognizer:sw];

    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(reload) name:@"DsiPadUpdate" object:nil];
    [self reload];
}
- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    CGFloat w = self.view.bounds.size.width, h = self.view.bounds.size.height;
    self.header.frame = CGRectMake(0, 0, w, 60);
    self.relayCard.frame = CGRectMake(16, 72, w - 32, 80);
    self.langCard.frame = CGRectMake(16, 160, w - 32, 96);
    self.langPick.frame = CGRectMake(16, 54, w - 64, 32);
    for (UIView *v in self.relayCard.subviews) {
        if ([v isKindOfClass:[UISwitch class]]) v.frame = CGRectMake(w - 32 - 66, 24, 60, 30);
        else v.frame = CGRectMake(16, v.frame.origin.y, w - 140, v.frame.size.height);
    }
    self.logHead.frame = CGRectMake(20, 270, w - 40, 18);
    self.logCount.frame = CGRectMake(20, 270, w - 40, 18);
    self.table.frame = CGRectMake(0, 294, w, h - 294 - 34);
    self.footer.frame = CGRectMake(0, h - 34, w, 34);
    self.footLeft.frame = CGRectMake(20, 0, w - 140, 34);
    for (UIView *v in self.header.subviews) {
        if (v.tag == 99) v.frame = CGRectMake(w - 96, 14, 76, 32);
        if (v.tag == 98) v.frame = CGRectMake(w - 172, 14, 66, 32);
    }
}

- (void)toggleRelay { gRelay = self.relaySwitch.isOn; logLine(gRelay ? T(@"转发已开启 → relay", @"Forwarding on → relay") : T(@"转发已关闭", @"Forwarding off")); }

/* 换语言要重建根控制器（文案全是 viewDidLoad 里现拼的），重建完把设置页再弹回来 */
- (void)pickLang {
    NSArray *modes = @[@"auto", @"zh", @"en"];
    NSInteger i = self.langPick.selectedSegmentIndex;
    if (i < 0 || i >= (NSInteger)modes.count) return;
    NSString *m = modes[(NSUInteger)i];
    if ([m isEqualToString:gLangMode]) return;
    setLangMode(m);
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{
        UIWindow *win = [UIApplication sharedApplication].keyWindow;
        UIViewController *root = win.rootViewController;
        if ([root respondsToSelector:NSSelectorFromString(@"openSettings")]) {
            [(id)root performSelector:NSSelectorFromString(@"openSettings")];
        }
    });
}

/* 清空日志：内存表 + 磁盘文件一起清，免得下次打开又是一屏旧的 */
- (void)clearLog {
    [gLog removeAllObjects];
    if (!gLogPath) {
        NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
        gLogPath = [docs stringByAppendingPathComponent:@"dsipad.log"];
    }
    FILE *f = fopen([gLogPath UTF8String], "w");
    if (f) fclose(f);
    [self.table reloadData];
}
- (void)done {
    id p = self.presentingViewController;
    if (p) [p dismissViewControllerAnimated:YES completion:nil];
    else [self dismissViewControllerAnimated:YES completion:nil];
}
- (void)reload {
    self.logCount.text = gZh ? [NSString stringWithFormat:@"%lu 条", (unsigned long)gLog.count]
                            : [NSString stringWithFormat:@"%lu lines", (unsigned long)gLog.count];
    [self.table reloadData];
}
- (NSInteger)tableView:(UITableView *)tv numberOfRowsInSection:(NSInteger)s { return (NSInteger)gLog.count; }
- (UITableViewCell *)tableView:(UITableView *)tv cellForRowAtIndexPath:(NSIndexPath *)ip {
    UITableViewCell *c = [tv dequeueReusableCellWithIdentifier:@"l"];
    if (!c) {
        c = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleDefault reuseIdentifier:@"l"];
        c.backgroundColor = [UIColor clearColor];
        c.textLabel.font = [UIFont fontWithName:@"Menlo" size:10] ?: [UIFont systemFontOfSize:10];
        c.textLabel.textColor = RDt(@"ink", 1);
        c.selectionStyle = UITableViewCellSelectionStyleNone;
    }
    NSString *line = gLog[ip.row];
    c.textLabel.text = line;
    /* 出问题的行给个颜色，扫一眼就知道哪几行不是例行通报 */
    /* 中文/英文两套关键词都要认，否则切到英文后着色就失效了 */
    BOOL bad = ([line rangeOfString:@"中断"].location != NSNotFound ||
                [line rangeOfString:@"失败"].location != NSNotFound ||
                [line rangeOfString:@"异常"].location != NSNotFound ||
                [line rangeOfString:@"!!"].location != NSNotFound ||
                [line rangeOfString:@"errno"].location != NSNotFound ||
                [line rangeOfString:@"lost"].location != NSNotFound ||
                [line rangeOfString:@"fail"].location != NSNotFound ||
                [line rangeOfString:@"error"].location != NSNotFound);
    BOOL good = ([line rangeOfString:@"恢复"].location != NSNotFound ||
                 [line rangeOfString:@"就绪"].location != NSNotFound ||
                 [line rangeOfString:@"开始监听"].location != NSNotFound ||
                 [line rangeOfString:@"recover"].location != NSNotFound ||
                 [line rangeOfString:@"ready"].location != NSNotFound ||
                 [line rangeOfString:@"listening"].location != NSNotFound);
    c.textLabel.textColor = bad ? [UIColor colorWithRed:1 green:0.45 blue:0.42 alpha:1]
                       : good ? [UIColor colorWithRed:0.4 green:0.85 blue:0.6 alpha:1]
                              : [UIColor colorWithWhite:0.7 alpha:1];
    return c;
}
@end

/* ---------- home ---------- */
/* 齿轮图标：8 颗齿 + 一圈机身 + 中间轴孔，纯描边。画一次的代价是几微秒，换来的是
   跟皮肤同色、任何倍率都不糊——字形版本在 20 点下会被 emoji 字体接管 */
static UIImage *DSIGearIcon(CGFloat size) {
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(size, size), NO, 0);
    CGPoint c = CGPointMake(size / 2, size / 2);
    CGFloat lw = size * 0.075, rBody = size * 0.255, rTooth = size * 0.40;
    UIBezierPath *ring = [UIBezierPath bezierPathWithArcCenter:c radius:rBody
                                                       startAngle:0 endAngle:M_PI * 2 clockwise:YES];
    ring.lineWidth = lw;
    [ring stroke];
    for (int i = 0; i < 8; i++) {
        CGFloat a = (CGFloat)i * M_PI / 4.0;
        UIBezierPath *tooth = [UIBezierPath bezierPath];
        [tooth moveToPoint:CGPointMake(c.x + cos(a) * (rBody + lw * 0.2),
                                       c.y + sin(a) * (rBody + lw * 0.2))];
        [tooth addLineToPoint:CGPointMake(c.x + cos(a) * rTooth, c.y + sin(a) * rTooth)];
        tooth.lineWidth = size * 0.125;
        tooth.lineCapStyle = kCGLineCapRound;
        [tooth stroke];
    }
    UIBezierPath *hub = [UIBezierPath bezierPathWithArcCenter:c radius:size * 0.095
                                                     startAngle:0 endAngle:M_PI * 2 clockwise:YES];
    hub.lineWidth = lw;
    [hub stroke];
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    return [img imageWithRenderingMode:UIImageRenderingModeAlwaysTemplate];
}

@interface PadVC : UIViewController
@property (nonatomic, strong) CAGradientLayer *bg;
@property (nonatomic, strong) UIImageView *bgImg;
@property (nonatomic, strong) CAGradientLayer *bgVeil;
/* 顶栏只留设计稿那一枚链路胶囊：越狱、台数、RA 状态、延时这些拆分读数都收掉了 */
@property (nonatomic, strong) Pill *pLink;
@property (nonatomic, copy) NSString *cardSig;
@property (nonatomic, strong) UIView *emptyWrap;
@property (nonatomic, strong) UILabel *emptyLabel;
@property (nonatomic, strong) UIView *emptyRule;
@property (nonatomic, strong) NSMutableArray *radars;
@property (nonatomic, strong) UIScrollView *listWrap;
@property (nonatomic, strong) NSMutableDictionary *cards;
/* 固定四格里没人占的格子：虚线「未接」，一直摆着。键是位号（0..3），不是创建顺序 */
@property (nonatomic, strong) NSMutableDictionary *empties;
@property (nonatomic, strong) NSTimer *timer;
/* 底部那条不是按钮：PS / Xbox 键自己就是开关，这里只写清楚这个键干什么 */
@property (nonatomic, strong) UILabel *raHint;
@property (nonatomic, strong) UILabel *fleet;   /* 在线 / 离线 / 空位 汇总 */
@property (nonatomic, strong) UILabel *titleLabel, *subLabel, *emptyHint;
/* 全局只留一个延时数字：链路就这一条，每个卡片各写一遍既挤又互相打架 */
@property (nonatomic, copy) NSString *latTxt;   /* 延时胶囊上次的文字，变了才重排 */
@property (nonatomic, strong) UIButton *gear;
@property (nonatomic, strong) UIButton *themeBtn;
@property (nonatomic, strong) UIImageView *core;

@property (nonatomic) CFTimeInterval lastRender;
@property (nonatomic, strong) NSTimer *snapTimer;
/* 自检截图：/tmp/dsipad_shot 存在时每 3 秒吐一张 Documents/ui.png */
@property (nonatomic, strong) NSTimer *shotTimer;
/* 每秒落一次 state.json：在线/离线是"时间过去了"算出来的，只在收包时写盘就永远停在最后一包 */
@property (nonatomic, strong) NSTimer *stateTimer;
/* 换肤要整页重来（颜色、插画、字体全在 viewDidLoad 里定）。
   重建走类方法而不是 self.view.window：旧控制器的定时器还会跳一轮，
   那一轮拿到的窗口常已被换掉，于是下标存了、界面没重建 —— 用户看到的就是「换了没换背景」 */
+ (void)rebuildRoot;
@end

@implementation PadVC
- (BOOL)prefersStatusBarHidden { return YES; }

+ (void)rebuildRoot {
    UIWindow *win = nil;
    for (UIWindow *w in [UIApplication sharedApplication].windows) {
        if (w.isKeyWindow) { win = w; break; }
    }
    if (!win) win = [UIApplication sharedApplication].windows.firstObject;
    if (!win) win = [[UIApplication sharedApplication].delegate window];
    if (!win) {
        logLine(@"换肤：没有可用窗口，界面没重建");
        return;
    }
    win.rootViewController = [[PadVC alloc] init];
}

- (void)dealloc {
    [_snapTimer invalidate];
    [_timer invalidate];
    [_shotTimer invalidate];
    [[NSNotificationCenter defaultCenter] removeObserver:self];
}

- (void)viewDidLoad {
    [super viewDidLoad];
    /* 开机不重建任何卡：没推送就是没设备。历史只当名字字典用，
       手柄真插回来时第一张卡就能顶着正确的名字出现。
       换肤/换语言是进程内重建根控制器，这时设备表必须留着 ——
       清掉的话下一拨换肤就找不到手机 IP，表现成「iPad 换了、手机没动」 */
    static BOOL booted = NO;
    if (!booted) {
        booted = YES;
        gDevices = [NSMutableDictionary dictionary];
        gGone = [NSMutableDictionary dictionary];
        for (NSDictionary *d in [[NSUserDefaults standardUserDefaults] arrayForKey:@"dsipad.devices.v2"]) {
            NSString *k = d[@"key"];
            if (!k) continue;
            if ([k hasPrefix:@"pad"] && [k hasSuffix:@"V"]) k = @"virtV";
            else if ([d[@"did"] length]) k = [NSString stringWithFormat:@"K:%@", d[@"did"]];
            gGone[k] = @{@"name": d[@"name"] ?: @"",
                         @"padNo": d[@"padNo"] ?: @0,
                         @"srcTag": d[@"srcTag"] ?: @""};
        }
    }
    gLog = [NSMutableArray array];
    gRelay = YES;
    self.cards = [NSMutableDictionary dictionary];
    /* 新一版界面还没画过任何卡，旧的灰卡记账在这里作废；下一拍 setOnline 会重新记 */
    gGreyCards = [NSMutableSet set];
    self.view.backgroundColor = RD_BG;

    self.bg = [CAGradientLayer layer];
    self.bg.colors = @[(id)RD_BG.CGColor, (id)RDt(@"bg3", 1).CGColor, (id)RD_BG2.CGColor];
    self.bg.startPoint = CGPointMake(0, 0); self.bg.endPoint = CGPointMake(1, 1);
    [self.view.layer addSublayer:self.bg];

    /* 背景插画：和安卓那张同一份，上面压一层纱，卡片和文字才清楚。
       水墨主题直接不铺插画（宣纸留白才像纸），星河主题把插画压暗当星云 */
    UIImage *bgImg = [UIImage imageNamed:[RDTheme cur].bgName ?: @"bg.jpg"];
    logLine([NSString stringWithFormat:@"皮肤 %@ · 背景 %@", [RDTheme cur].key,
             [RDTheme cur].hideBg ? @"(不铺插画)" : ([RDTheme cur].bgName ?: @"bg.jpg")]);
    writeStateJSON();   /* 每次重建都落一次：界面用的皮肤和设备表就是这份文件里的 */
    if (bgImg && ![RDTheme cur].hideBg) {
        self.bgImg = [[UIImageView alloc] initWithFrame:self.view.bounds];
        self.bgImg.image = bgImg;
        self.bgImg.contentMode = UIViewContentModeScaleAspectFill;
        self.bgImg.clipsToBounds = YES;
        [self.view addSubview:self.bgImg];

        NSArray *va = [RDTheme cur].c[@"veilA"];
        self.bgVeil = [CAGradientLayer layer];
        self.bgVeil.colors = @[(id)RDt(@"veil1", [va[0] doubleValue]).CGColor,
                               (id)RDt(@"veil2", [va[1] doubleValue]).CGColor,
                               (id)RDt(@"veil3", [va[2] doubleValue]).CGColor];
        self.bgVeil.startPoint = CGPointMake(0, 0); self.bgVeil.endPoint = CGPointMake(0, 1);
        [self.view.layer addSublayer:self.bgVeil];
    }

    CGFloat w = self.view.bounds.size.width;

    self.titleLabel = [[UILabel alloc] initWithFrame:CGRectMake(24, 14, 240, 38)];
    self.titleLabel.text = @"DsiPad";
    self.titleLabel.font = [UIFont fontWithName:@"AvenirNext-Heavy" size:28] ?: [UIFont boldSystemFontOfSize:28];
    self.titleLabel.textColor = RD_ACCENT;
    [self.view addSubview:self.titleLabel];

    self.subLabel = [[UILabel alloc] initWithFrame:CGRectMake(24, 62, 300, 16)];
    self.subLabel.text = RDDeviceLabel();
    self.subLabel.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.subLabel.textColor = RD_SUB;
    [self.view addSubview:self.subLabel];

    /* 延时不再单挂在标题右边，改成和「N 台」同一排的胶囊 */

    self.gear = [UIButton buttonWithType:UIButtonTypeSystem];
    self.gear.frame = CGRectMake(w - 50, 21, 34, 34);
    /* 齿轮是画出来的描边图，不是 ⚙ 字形：这个字在这台机器上走彩色 emoji 字体，
       20 点看过去是一团带彩边的糊块，也跟不了主题色。模板图只取 alpha，颜色由 tintColor 给 */
    [self.gear setImage:DSIGearIcon(21) forState:UIControlStateNormal];
    self.gear.tintColor = RDt(@"ink", 1);
    self.gear.backgroundColor = RD_CARD;
    self.gear.layer.cornerRadius = 12;
    self.gear.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.gear.layer.borderColor = RD_LINE.CGColor;
    [self.gear addTarget:self action:@selector(openSettings) forControlEvents:UIControlEventTouchUpInside];
    /* 自检口子按名字找控件：坐标会随版式变，名字不会 */
    self.gear.accessibilityIdentifier = @"gear";
    [self.view addSubview:self.gear];

    /* 主题：点一下换下一套，选中的记在 NSUserDefaults，重启还是这套。
       名字底衬用 accentSoft 的实色，字用正文色：accent 压在 accentSoft 上只有 1.5:1（默认那套）
       到 3.5:1（星河），等于没底；正文色对 accentSoft 在 13 套里最低也有 9:1 */
    self.themeBtn = [UIButton buttonWithType:UIButtonTypeSystem];
    self.themeBtn.frame = CGRectMake(w - 116, 21, 52, 34);
    [self.themeBtn setTitle:[RDTheme cur].label forState:UIControlStateNormal];
    self.themeBtn.titleLabel.font = [UIFont boldSystemFontOfSize:12];
    self.themeBtn.contentEdgeInsets = UIEdgeInsetsMake(0, 13, 0, 13);
    [self.themeBtn setTitleColor:RD_TEXT forState:UIControlStateNormal];
    self.themeBtn.backgroundColor = RDt(@"accentSoft", 1);
    self.themeBtn.layer.cornerRadius = 17;
    [self.themeBtn addTarget:self action:@selector(tapTheme) forControlEvents:UIControlEventTouchUpInside];
    self.themeBtn.accessibilityIdentifier = @"themeBtn";
    [self.view addSubview:self.themeBtn];

    /* 顶栏按设计稿：链路 · 主题名 · 齿轮，三样贴着右边排 */
    self.pLink = [[Pill alloc] initWithIcon:@"·" title:T(@"链路", @"Link")];
    self.pLink.frame = CGRectMake(w - 226, 24, 110, 34);
    [self.view addSubview:self.pLink];
    [self.pLink setOn:NO color:RD_SUB text:T(@"链路 —", @"— ")];

    CGFloat top = 108;
    self.emptyWrap = [[UIView alloc] initWithFrame:CGRectMake(0, top, w, 300)];
    [self.view addSubview:self.emptyWrap];

    self.radars = [NSMutableArray array];
    for (int i = 0; i < 3; i++) {
        UIView *c = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 150, 150)];
        c.center = CGPointMake(w / 2, 130);
        c.layer.cornerRadius = 75;
        c.layer.borderWidth = 1;
        c.layer.borderColor = RDt(@"accent", 0.45).CGColor;
        c.userInteractionEnabled = NO;
        [self.emptyWrap addSubview:c];
        [self.radars addObject:c];
    }
    /* 空状态是整套皮肤的门面：不放 emoji，放一枚「主题字印章」，古风主题走宋体 */
    RDTheme *th = [RDTheme cur];
    UIFont *glyphFont = th.serif
            ? ([UIFont fontWithName:@"STSongti-SC-Bold" size:34] ?: [UIFont boldSystemFontOfSize:34])
            : ([UIFont fontWithName:@"AvenirNext-DemiBold" size:30] ?: [UIFont boldSystemFontOfSize:30]);
    UIFont *titleFont = th.serif
            ? ([UIFont fontWithName:@"STSongti-SC-Regular" size:21] ?: [UIFont systemFontOfSize:21])
            : ([UIFont fontWithName:@"AvenirNext-Medium" size:17] ?: [UIFont systemFontOfSize:17]);

    UIImageView *core = [[UIImageView alloc] initWithFrame:CGRectMake(0, 0, 76, 76)];
    self.core = core;
    core.center = CGPointMake(w / 2, 130);
    core.image = nil;
    core.backgroundColor = RDt(@"accentSoft", th.dark ? 0.28 : 0.4);
    core.layer.cornerRadius = 38;
    core.layer.borderWidth = 1;
    core.layer.borderColor = RDt(@"accent", 0.45).CGColor;
    [self.emptyWrap addSubview:core];
    /* 内缩一圈更淡的边，像印章的边款 */
    UIView *ring = [[UIView alloc] initWithFrame:CGRectMake(5, 5, 66, 66)];
    ring.layer.cornerRadius = 33;
    ring.layer.borderWidth = 1;
    ring.layer.borderColor = RDt(@"accent", 0.16).CGColor;
    ring.userInteractionEnabled = NO;
    [core addSubview:ring];

    UILabel *ic = [[UILabel alloc] initWithFrame:CGRectMake(0, 0, 76, 76)];
    ic.text = th.glyph.length ? th.glyph : @"柄";
    ic.textAlignment = NSTextAlignmentCenter;
    ic.font = glyphFont;
    ic.textColor = RDt(@"accent", 1);
    [core addSubview:ic];

    NSString *et = T(@"等待设备上线", @"Waiting for a pad");
    NSMutableAttributedString *ea = [[NSMutableAttributedString alloc] initWithString:et];
    [ea addAttribute:NSKernAttributeName value:@(th.serif ? 5.0 : 1.8)
               range:NSMakeRange(0, ea.length)];
    [ea addAttribute:NSFontAttributeName value:titleFont range:NSMakeRange(0, ea.length)];
    self.emptyLabel = [[UILabel alloc] initWithFrame:CGRectMake(0, 218, w, 26)];
    self.emptyLabel.attributedText = ea;
    self.emptyLabel.textAlignment = NSTextAlignmentCenter;
    self.emptyLabel.textColor = RDt(@"text", 0.9);
    [self.emptyWrap addSubview:self.emptyLabel];

    /* 标题下面一条短横，把「等待」和说明分开 */
    self.emptyRule = [[UIView alloc] initWithFrame:CGRectMake(0, 246, 46, 1)];
    self.emptyRule.backgroundColor = RDt(@"accent", 0.5);
    [self.emptyWrap addSubview:self.emptyRule];

    self.emptyHint = [[UILabel alloc] initWithFrame:CGRectMake(0, 242, w, 18)];
    self.emptyHint.text = T(@"安卓端发来第一个报文后自动出现",
                            @"appears after the first packet from Android");
    self.emptyHint.textAlignment = NSTextAlignmentCenter;
    self.emptyHint.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.emptyHint.textColor = RDt(@"dim", 1);
    [self.emptyWrap addSubview:self.emptyHint];

    /* 卡片区必须是可滚的：P1–P4 全在线时 4 张卡 4×208 = 832pt，竖屏放不下 */
    UIScrollView *sv = [[UIScrollView alloc] initWithFrame:CGRectMake(0, top, w, self.view.bounds.size.height - top)];
    sv.backgroundColor = [UIColor clearColor];
    sv.showsVerticalScrollIndicator = YES;
    sv.indicatorStyle = [RDTheme cur].dark ? UIScrollViewIndicatorStyleWhite
                                          : UIScrollViewIndicatorStyleBlack;
    sv.alwaysBounceVertical = YES;
    sv.contentInset = UIEdgeInsetsMake(0, 0, 30, 0);
    sv.scrollIndicatorInsets = UIEdgeInsetsMake(0, 0, 30, 0);
    [self.view addSubview:sv];
    self.listWrap = sv;

    /* 打开 RetroArch 不再放按钮：手柄上的 PS / Xbox 键就是那个开关，
       摆一个大按钮反而让人以为非点不可。这里只留一行说明，RA 没跑时也不必先点一下 */
    self.raHint = [[UILabel alloc] initWithFrame:CGRectMake(24, self.view.bounds.size.height - 76, w - 48, 56)];
    /* The app opened is chosen on the phone (Cfg.openTarget), so this line cannot name it;
       naming RetroArch made the picker look broken to anyone who had picked PPSSPP. */
    self.raHint.text = T(@"PS / XBOX 键打开所选应用；再按一次回到这里",
                         @"PS / XBOX button opens the chosen app; press again to come back");
    self.raHint.textAlignment = NSTextAlignmentCenter;
    self.raHint.numberOfLines = 2;
    self.raHint.font = [UIFont fontWithName:@"Menlo" size:12] ?: [UIFont systemFontOfSize:12];
    self.raHint.layer.cornerRadius = 28;
    self.raHint.layer.borderWidth = 1;
    self.raHint.layer.masksToBounds = YES;
    [self.view addSubview:self.raHint];

    /* 卡墙底部的汇总：在线 / 离线 / 空位，数字一眼对得上四格 */
    self.fleet = [[UILabel alloc] initWithFrame:CGRectMake(24, self.view.bounds.size.height - 104, w - 48, 18)];
    self.fleet.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.fleet.textColor = RDt(@"dim", 1);
    self.fleet.textAlignment = NSTextAlignmentRight;
    [self.view addSubview:self.fleet];

    [self startRadar];
    [self layoutUI];
    startListener();
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(render) name:@"DsiPadUpdate" object:nil];
    /* 收包线程不再逐包推 UI，这里 8fps 取一次快照 */
    self.snapTimer = [NSTimer scheduledTimerWithTimeInterval:0.12 target:self selector:@selector(pumpSnapshots) userInfo:nil repeats:YES];
    [self refreshPills];
    self.timer = [NSTimer scheduledTimerWithTimeInterval:1.5 target:self selector:@selector(refreshPills) userInfo:nil repeats:YES];
    /* 探针文件也要按时间自己走：卡片变灰是"时间过去了"，不是"又收到了包"。
       只在收包时落盘的话，手机关掉之后 state.json 会永远停在最后一包，看着像永远在线 */
    self.stateTimer = [NSTimer scheduledTimerWithTimeInterval:1.0 target:self selector:@selector(tickState) userInfo:nil repeats:YES];
    /* 自检用：设备上 touch /tmp/dsipad_shot，App 每 3 秒把当前画面写成 Documents/ui.png。
       越狱 iPad 没有截图工具，改版式时只能靠它自己吐一张图给人核对 */
    self.shotTimer = [NSTimer scheduledTimerWithTimeInterval:3.0 target:self selector:@selector(maybeShoot) userInfo:nil repeats:YES];
    /* 自检：想拍设置页/主题页，就在沙盒里放对应标志文件，启动后自动弹出来让自检截图拍 */
    {
        NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
        if ([[NSFileManager defaultManager] fileExistsAtPath:[docs stringByAppendingPathComponent:@"shot.settings"]])
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{ [self openSettings]; });
        if ([[NSFileManager defaultManager] fileExistsAtPath:[docs stringByAppendingPathComponent:@"shot.theme"]])
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{ [self tapTheme]; });
    }
}

/* 每秒重写一次探针：设备卡片的在线标记按"距今多久"算，不重写就永远不会变成离线 */
- (void)tickState {
    writeStateJSON();
}

- (void)maybeShoot {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];

    /* 自检用：放一个 picktheme 文件（内容写皮肤 key），3 秒内走一遍真实的选皮肤流程。
       越狱机上没法点屏幕，验「iPad 换肤手机跟不跟」只能靠这条口子 */
    NSString *pickFlag = [docs stringByAppendingPathComponent:@"picktheme"];
    if ([[NSFileManager defaultManager] fileExistsAtPath:pickFlag]) {
        NSString *key = [[NSString stringWithContentsOfFile:pickFlag encoding:NSUTF8StringEncoding error:NULL]
                         stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        [[NSFileManager defaultManager] removeItemAtPath:pickFlag error:nil];
        if (key.length) [self pickThemeByKey:key];
    }

    /* 自检用：放一个 tap.json（{"id":"themeBtn"}），按名字找控件、按它自己的位置 hitTest，
       再走 sendActions 触发真正的 target-action。越狱机点不了屏幕，但「按钮连着 handler」
       这一截不该只靠人看截图：落点错了（被别的视图盖住）和连线断了，是两种不同的红。 */
    [self runTapRequest:docs];

    /* 标志文件必须放在 App 自己的沙盒里：/tmp 在沙盒外，App 看不见 */
    NSString *flag = [docs stringByAppendingPathComponent:@"shot.on"];
    if (![[NSFileManager defaultManager] fileExistsAtPath:flag]) return;
    /* 弹层也要能拍：设置页、主题页都是 presented，拍的是当前最上面那层 */
    UIView *v = self.presentedViewController.view ?: self.view;
    UIGraphicsBeginImageContextWithOptions(v.bounds.size, NO, 1);
    [v.layer renderInContext:UIGraphicsGetCurrentContext()];
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    NSData *d = UIImagePNGRepresentation(img);
    [d writeToFile:[docs stringByAppendingPathComponent:@"ui.png"] atomically:YES];
}

/* 按 accessibilityIdentifier 找控件：坐标随版式变，名字不变 */
- (UIView *)viewWithIdentifier:(NSString *)ident in:(UIView *)root {
    if (!root || ident.length == 0) return nil;
    if ([root.accessibilityIdentifier isEqualToString:ident]) return root;
    for (UIView *v in root.subviews) {
        UIView *f = [self viewWithIdentifier:ident in:v];
        if (f) return f;
    }
    return nil;
}

/* 按名字点一下：命中测试走真实布局，触发走真实 target-action，结果写 tap.out.json。
   两个结论分开报：
   - landed：按钮自己那块区域的落点，hitTest 回来的确实是它（或它的子视图）。false 意味着
     有东西盖在它上面，用户点下去到不了这里。
   - sent：它是个 UIControl 并且确实派发了 TouchUpInside。false 意味着控件没接 handler。
   之后 0.8 秒再补一拍，看这一下到底弹出了什么（modal）和当前皮肤。 */
- (void)runTapRequest:(NSString *)docs {
    NSString *reqPath = [docs stringByAppendingPathComponent:@"tap.json"];
    if (![[NSFileManager defaultManager] fileExistsAtPath:reqPath]) return;
    NSData *raw = [NSData dataWithContentsOfFile:reqPath];
    [[NSFileManager defaultManager] removeItemAtPath:reqPath error:nil];
    NSDictionary *req = raw ? [NSJSONSerialization JSONObjectWithData:raw options:0 error:NULL] : nil;
    NSString *ident = [req isKindOfClass:[NSDictionary class]] ? req[@"id"] : nil;

    NSMutableDictionary *out = [NSMutableDictionary dictionary];
    out[@"id"] = ident ?: @"";
    out[@"at"] = @([[NSDate date] timeIntervalSince1970]);

    /* 找控件的根要挑最上面那一层：主题页是全屏 present 的，PadVC 的 view 此时已经不在 window 里，
       拿 self.view.window 当根就永远找不到格子按钮（found=false，看着像"按钮不存在"） */
    UIViewController *topVC = self;
    while (topVC.presentedViewController) topVC = topVC.presentedViewController;
    UIView *root = topVC.view.window ?: topVC.view;
    UIWindow *win = [root isKindOfClass:[UIWindow class]] ? (UIWindow *)root
                                                          : (root.window ?: self.view.window);
    UIView *target = [self viewWithIdentifier:ident in:root];
    out[@"found"] = @(target != nil);
    out[@"root"] = NSStringFromClass([root class]);
    if (!target || !win) {
        out[@"landed"] = @NO;
        out[@"sent"] = @NO;
    } else {
        CGPoint c = [win convertPoint:CGPointMake(CGRectGetMidX(target.bounds),
                                                  CGRectGetMidY(target.bounds))
                              fromView:target];
        UIView *top = [win hitTest:c withEvent:nil];
        out[@"point"] = @[@((int)c.x), @((int)c.y)];
        out[@"topmost"] = top.accessibilityIdentifier.length ? top.accessibilityIdentifier
                                                             : NSStringFromClass([top class]);
        /* 命中在谁身上要能一眼看懂：类名不够时看 frame 和父视图，才知道是哪一层盖住了按钮 */
        out[@"topFrame"] = NSStringFromCGRect(CGRectOffset(top.frame, 0, 0));
        out[@"topParent"] = top.superview ? NSStringFromClass([top.superview class]) : @"";
        out[@"topUserInteraction"] = @(top.userInteractionEnabled);
        out[@"landed"] = @(top == target || [top isDescendantOfView:target]);

        BOOL sent = NO;
        if ([target isKindOfClass:[UISegmentedControl class]] && req[@"segment"] != nil) {
            /* A segmented control has no per-segment view to tap, and a person's tap is "select
               this segment, then report a change" — that is exactly these two lines. */
            UISegmentedControl *seg = (UISegmentedControl *)target;
            NSInteger want = [req[@"segment"] integerValue];
            if (want >= 0 && want < (NSInteger)seg.numberOfSegments) {
                seg.selectedSegmentIndex = want;
                [seg sendActionsForControlEvents:UIControlEventValueChanged];
                sent = YES;
            }
            out[@"segment"] = @(want);
        } else if ([target isKindOfClass:[UISwitch class]]) {
            /* A finger flips the switch and the switch then reports the change. Firing only the
               change on a switch that was never flipped leaves isOn as it was, so the handler
               reads the old value and nothing happens. Flip first, then report. */
            UISwitch *sw = (UISwitch *)target;
            [sw setOn:!sw.isOn animated:NO];
            [sw sendActionsForControlEvents:UIControlEventValueChanged];
            out[@"on"] = @(sw.isOn);
            sent = YES;
        } else if ([target isKindOfClass:[UIControl class]]) {
            [(UIControl *)target sendActionsForControlEvents:UIControlEventTouchUpInside];
            sent = YES;
        }
        out[@"sent"] = @(sent);
    }

    __weak typeof(self) ws = self;
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.8 * NSEC_PER_SEC)),
                   dispatch_get_main_queue(), ^{
        typeof(self) ss = ws;
        if (!ss) return;
        NSMutableDictionary *post = [out mutableCopy];
        UIViewController *pres = ss.presentedViewController;
        post[@"modal"] = pres ? NSStringFromClass([pres class]) : @"";
        post[@"theme"] = [[RDTheme cur] key] ?: @"";
        post[@"lang"] = gLangMode ?: @"auto";
        post[@"zh"] = @(gZh);
        [ss writeTapOut:docs body:post];
    });
}

- (void)writeTapOut:(NSString *)docs body:(NSDictionary *)body {
    NSData *d = [NSJSONSerialization dataWithJSONObject:body options:0 error:NULL];
    [d writeToFile:[docs stringByAppendingPathComponent:@"tap.out.json"] atomically:YES];
}

/* 按键名走一遍和点格子完全相同的路径：换本机皮肤 + 把 THEME 发给安卓 */
- (void)pickThemeByKey:(NSString *)key {
    NSArray *all = [RDTheme all];
    NSInteger idx = -1;
    for (NSUInteger i = 0; i < all.count; i++) {
        if ([[all[i] key] isEqualToString:key]) { idx = (NSInteger)i; break; }
    }
    if (idx < 0) {
        logLine([NSString stringWithFormat:T(@"picktheme：没有 %@ 这套皮肤", @"picktheme: no such theme %@"), key]);
        return;
    }
    [self applyThemeAtIndex:idx];
}

/* 换一套皮肤唯一的实现：点格子（ThemePickVC 的 onPick）和 picktheme 文件入口都走这里。
   以前这两条路各抄了一份，抄出来的第二份少了停定时器那一步——重建之后旧 controller 的
   定时器还活着，还在一遍遍写探针，报告里看到的「背景换了」可能来自那个幽灵。 */
- (void)applyThemeAtIndex:(NSInteger)idx {
    NSArray *all = [RDTheme all];
    if (idx < 0 || idx >= (NSInteger)all.count) return;
    themeIdxSave(idx);
    gTheme = nil;
    writeStateJSON();
    /* 本机换皮，顺手告诉安卓换同一套 */
    sendThemeToPhones([all[(NSUInteger)idx] key]);
    [self stopTimersForRebuild];
    [PadVC rebuildRoot];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    self.bg.frame = self.view.bounds;    self.bgImg.frame = self.view.bounds;
    self.bgVeil.frame = self.view.bounds;
    [self layoutUI];
}

/* 顶栏从右往左排：齿轮贴右边，主题胶囊在它左边，宽度跟着主题名走（星河 / 大墟 两个字，
   剑气 / 剑妈 也一样，但英文档位下的 label 更长），链路胶囊再往左，左边留给标题 */
- (void)layoutTopBar {
    CGFloat w = self.view.bounds.size.width;
    /* 顶栏三件（链路胶囊、主题胶囊、齿轮）同高 34、同一条基线：以前齿轮 40、主题名 30，
       右边一排高低不齐，看着像没排过 */
    CGFloat bh = 34, by = 21;
    self.gear.frame = CGRectMake(w - 16 - bh, by, bh, bh);
    CGFloat tw = MAX(52, [self.themeBtn.titleLabel sizeThatFits:CGSizeMake(240, 30)].width + 26);
    self.themeBtn.frame = CGRectMake(CGRectGetMinX(self.gear.frame) - 8 - tw, by, tw, bh);
    self.themeBtn.layer.cornerRadius = bh / 2;

    CGRect lf = self.pLink.frame;
    lf.origin.y = by;
    CGFloat right = CGRectGetMinX(self.themeBtn.frame) - 16;
    lf.size.width = MAX(66, MIN(110, right - 24));
    lf.size.height = bh;
    lf.origin.x = right - lf.size.width;
    self.pLink.frame = lf;
}

- (void)layoutUI {
    CGFloat w = self.view.bounds.size.width, h = self.view.bounds.size.height;
    self.titleLabel.frame = CGRectMake(24, 14, 240, 38);
    self.subLabel.frame = CGRectMake(24, 50, 300, 16);
    self.gear.frame = CGRectMake(w - 62, 16, 44, 44);
    self.themeBtn.frame = CGRectMake(w - 116, 18, 52, 40);
    [self layoutTopBar];

    /* 卡片从标题栏下面 30 点开始：以前写 132，标题栏 74 就结束，中间空掉 58 点，
       看着像顶栏特别高。数字跟着标题栏走，不是独立常量 */
    CGFloat top = 96;
    CGFloat bottomBar = 92;
    self.emptyWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    CGPoint center = CGPointMake(w / 2, MIN(140, (h - top - bottomBar) / 2 - 30));
    for (UIView *v in self.radars) v.center = center;
    self.core.center = center;
    /* 最外那圈雷达半径 75：文字必须从圈的底边之外开始，之前硬写 +60 会压在圈上 */
    CGFloat ty = center.y + 75 + 12;
    self.emptyLabel.frame = CGRectMake(0, ty, w, 26);
    self.emptyRule.center = CGPointMake(w / 2, ty + 40);
    self.emptyHint.frame = CGRectMake(0, ty + 50, w, 18);
    self.fleet.frame = CGRectMake(24, h - 104, w - 48, 18);
    self.raHint.frame = CGRectMake(24, h - 76, w - 48, 56);
    [self refreshLatencyPill];   /* 没设备时也要把「延时 —」摆出来，不能是空胶囊 */

    self.listWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    self.raHint.frame = CGRectMake(24, h - 76, w - 48, 56);

    /* 卡片宽度随屏幕变 */
    for (NSString *k in self.cards) {
        DevCard *c = self.cards[k];
        CGRect f = c.frame; f.size.width = RDCardW(w); c.frame = f;
    }
    self.lastRender = 0;
    [self render];
    /* 布局跑完、render 也跑完，此刻屏幕上的皮肤才算数。写在这里而不是 applyThemeAtIndex：
       那个函数只改模型，重建失败（没有窗口）时界面还停在旧皮肤，探针必须能看出这件事 */
    gPaintedTheme = [RDTheme cur].key;
    writeStateJSON();
}

- (void)forgetDevice:(NSString *)key {
    /* 点一下就是删掉这条记录，不再弹「确认/取消」：这个动作本来就是可逆的，
       手柄再插上/再开虚拟手柄就重新出现，没必要多问一句 */
    NSDictionary *info = gDevices[key];
    NSString *ip = info[@"ip"];
    [self.cards[key] removeFromSuperview];
    [self.cards removeObjectForKey:key];
    if (key.length) [gGreyCards removeObject:key];
    [gDevices removeObjectForKey:key];
    [gGone removeObjectForKey:key];   /* 名字缓存一起忘掉，别下次插上又冒旧名 */
    /* 连同收包快照一起清掉，否则 8fps 的 pump 会马上把卡片建回来 */
    const char *ks = key.UTF8String;
    for (int i = 0; i < 16; i++) {
        DsSnap *s = &gSnap[i];
        char kb[16];
        snprintf(kb, sizeof(kb), "pad%d%c", s->padNo, s->src ? s->src : 'K');
        int hit = !strcmp(kb, ks);
        if (!hit && s->hasId && s->did[0]) {
            char ib[80];
            snprintf(ib, sizeof(ib), "K:%s", s->did);
            hit = !strcmp(ib, ks);
        }
        /* 清掉这一格的数据，让 8fps 的泵别马上把卡建回来。
           这里不能动 seq：seq 是收包线程和 UI 线程之间的奇偶锁，主线程加一下就把它拨反，
           之后这一格的包全被当成「读到写一半」扔掉，卡片再也回不来。
           对的办法是把 lastSeenSeq 对齐当前值——数据没变，泵就不会重画。 */
        if (hit) { s->used = 0; s->hasId = 0; s->did[0] = 0; s->lastSeenSeq = s->seq; }
    }
    /* 安卓那边也存着这台设备的端口绑定和按键映射：一起删掉，
       否则下次接上还是老配置，等于没忘 */
    if (ip.length && [key hasPrefix:@"K:"]) {
        NSString *id = [key substringFromIndex:2];
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            udp_send_once(ip, PORT_DATA, [NSString stringWithFormat:@"FORGET %@", id]);
        });
        logLine([NSString stringWithFormat:T(@"已忘记 %@（安卓端记录与映射一并清除）",
                                            @"forgot %@ (Android binding and mapping cleared)"), key]);
    } else {
        logLine([NSString stringWithFormat:T(@"已忘记 %@", @"forgot %@"), key]);
    }
    self.lastRender = 0;
    [self render];
}

/* 8fps 把收包快照落进 UI 模型。60pps 的报文从此不进主线程。 */
- (void)pumpSnapshots {
    gSnapAny = 0;
    for (int i = 0; i < 16; i++) {
        DsSnap *s = &gSnap[i];
        unsigned long long q1 = s->seq;
        if (!s->used || (q1 & 1ULL)) continue;
        /* 8fps 的泵会反复扫同一格，没有新包时别再走一遍：
           否则"重新上线/重置槽位"这类日志每 0.12s 重复一次，卡片也会被反复清空 */
        if (q1 == s->lastSeenSeq) continue;
        DsSnap c = *s;
        if (s->seq != q1) continue;          /* 读到写一半，下一轮再说 */
        s->lastSeenSeq = q1;

        char kb[16];
        snprintf(kb, sizeof(kb), "pad%d%c", c.padNo, c.src ? c.src : 'K');
        /* 实体手柄既没有 id 也没有名字 —— 这是"刚开机、刚重连，NAME/ID 还没到"的瞬间。
           这时候按端口建卡，等两秒 id 到了又要并过去，用户看到的就是"切个 P 冒出个新手柄"。
           直接跳过这一帧，下个包（几十毫秒后）或 NAME 包（两秒内）会补齐身份 */
        if (c.src == 'K' && !c.name[0] && !(c.hasId && c.did[0])) continue;
        /* 卡片身份：屏幕手柄全机唯一，固定 virtV；实体手柄按安卓给的 id，
           和端口号无关 —— 换 USB 口、拔插几次都还是同一张卡。
           老版本只发 DS4P 不带 id 时，退回「端口+类型」的老键 */
        NSString *key;
        if (c.src == 'V') key = @"virtV";
        else if (c.hasId && c.did[0]) key = [NSString stringWithFormat:@"K:%s", c.did];
        else key = [NSString stringWithUTF8String:kb];
        /* id 包是低频包，App 刚重启或刚换端口时它可能晚一步到。
           这时如果已经有一张同名的 K:<id> 卡，就直接沿用那张 ——
           否则会先按端口建一张 padNK，两秒后再并过去，看起来就是"又冒出个新手柄" */
        if (c.src == 'K' && !(c.hasId && c.did[0]) && c.name[0]) {
            NSString *nm = [NSString stringWithUTF8String:c.name];
            for (NSString *k2 in gDevices) {
                if (![k2 hasPrefix:@"K:"]) continue;
                if ([gDevices[k2][@"name"] isEqualToString:nm]) { key = k2; break; }
            }
        }
        NSMutableDictionary *info = gDevices[key];
        if (!info) {
            info = [NSMutableDictionary dictionary];
            info[@"n"] = @0;
            info[@"slot"] = @((c.src == 'V') ? 2 : 1);
            gDevices[key] = info;
            /* 一行说清「谁、在哪一位、什么类型」，别拆成两条无人称的技术行 */
            logLine([NSString stringWithFormat:T(@"新设备 · P%d · %@%@", @"new pad · P%d · %@%@"),
                     c.padNo + 1,
                     (c.src == 'V') ? T(@"屏幕手柄", @"on-screen") : T(@"实体手柄", @"physical"),
                     c.name[0] ? [NSString stringWithFormat:@" · %@", [NSString stringWithUTF8String:c.name] ?: @""] : @""]);
            /* 新设备上线先补发一次当前皮肤：换肤时手机可能正睡着，醒来只记得旧档。
               手机侧收到 THEME 只应用不回发，所以这里不会来回打架 */
            {
                NSString *newIp = [NSString stringWithUTF8String:c.ip];
                NSInteger ci = [RDTheme index];
                NSArray *allTh = [RDTheme all];
                if (newIp.length && ci >= 0 && ci < (NSInteger)allTh.count) {
                    udp_send_once(newIp, PORT_DATA, [NSString stringWithFormat:@"%s%@", TOK_THEME,
                                                     [allTh[(NSUInteger)ci] key]]);
                }
            }
        }
        /* 老面孔刚回来：名字/来源先按上次的填上，NAME 包晚到也不会先闪一个空名 */
        NSDictionary *was = gGone[key];
        if (was) {
            if (!info[@"name"] && [was[@"name"] length]) info[@"name"] = was[@"name"];
            if (!info[@"srcTag"]) info[@"srcTag"] = was[@"srcTag"];
            if (!info[@"padNo"]) info[@"padNo"] = was[@"padNo"];
        }
        /* ---- 会话判定 ----
           ① 同槽位断超过 3 秒又收到包 = 重新上线：柱子/延时/计数全清
           ② 同槽位名字变了 = 换了另一支手柄：历史同样作废
           ③ 同一支实体手柄换了端口（名字相同）→ 删旧位那张卡 */
        if (info[@"last"]) {
            double offAge = -[info[@"last"] timeIntervalSinceNow];
            BOOL renamed = info[@"name"] && c.name[0] &&
                           ![info[@"name"] isEqualToString:[NSString stringWithUTF8String:c.name]];
            if (offAge > 3.0 || renamed) {
                [info removeObjectForKey:@"bars"];
                [info removeObjectForKey:@"sec"];
                [info removeObjectForKey:@"cur"];
                [info removeObjectForKey:@"rtt"];
                [info removeObjectForKey:@"win"];
                [info removeObjectForKey:@"lostN"];
                /* ds4net 侧的累计计数不会因为你重连就归零，记个基准做差 */
                info[@"nb"] = @(c.n);
                logLine([NSString stringWithFormat:T(@"%@ %@，重置该槽位数据", @"%@ %@, slot data reset"),
                         key,
                         renamed ? T(@"换了手柄", @"pad replaced") : T(@"重新上线", @"back online")]);
            }
        }
        if (c.src == 'K' && c.name[0]) {
            NSString *nm = [NSString stringWithUTF8String:c.name];
            NSMutableArray *drop = [NSMutableArray array];
            for (NSString *k2 in gDevices) {
                if ([k2 isEqualToString:key]) continue;
                /* 只收拾旧版按端口命名的卡（pad3K 这种）：新键 K:<id> 不随端口变，
                   同一台设备换口不会再留第二张 */
                if (![k2 hasPrefix:@"pad"]) continue;
                NSDictionary *o = gDevices[k2];
                if (![o[@"name"] isEqualToString:nm]) continue;
                [drop addObject:k2];
            }
            for (NSString *k2 in drop) {
                logLine([NSString stringWithFormat:T(@"%@ 换了端口，移除旧卡 %@", @"%@ changed port, dropped old card %@"), nm, k2]);
                [gDevices removeObjectForKey:k2];
            }
        }
        /* 用包的真实到达时间，不能用 now：设备断了以后 pump 还在跑，
           用 now 会让卡片永远显示"刚刚"、永远在线 */
        info[@"last"] = [NSDate dateWithTimeIntervalSince1970:(double)c.lastMs / 1000.0];
        info[@"ip"] = [NSString stringWithUTF8String:c.ip];
        info[@"n"] = @(c.n);
        info[@"hex"] = [NSString stringWithUTF8String:c.hex];
        info[@"port"] = @(c.port);
        info[@"sport"] = @(c.sport);
        info[@"btn"] = @(c.btn & 0x0FFF);
        info[@"padNo"] = @(c.padNo);
        info[@"proto"] = @"DS4P";
        if (c.name[0]) info[@"name"] = [NSString stringWithUTF8String:c.name];
        info[@"fA"] = @(c.fA);
        info[@"fB"] = @(c.fB);
        info[@"lx"] = @(c.ax);
        info[@"ly"] = @(c.ay);
        if (c.src == 'K') { info[@"slot"] = @1; info[@"srcTag"] = T(@"实体", @"Wired"); }
        if (c.hasId && c.did[0]) info[@"did"] = [NSString stringWithUTF8String:c.did];
        else if (c.src == 'V') { info[@"slot"] = @2; info[@"srcTag"] = T(@"屏幕", @"Screen"); }
        else {
            if (c.padNo >= 0 && c.padNo < 8) info[@"slot"] = @(c.padNo + 1);
            info[@"srcTag"] = @"";
        }
        gLastHex = info[@"hex"];

        /* 3 秒一桶：桶号变了就把上一桶推进 bars */
        NSMutableArray *bars = info[@"bars"];
        if (!bars) { bars = [NSMutableArray array]; info[@"bars"] = bars; }
        long cs = [info[@"sec"] longValue];
        if (cs == 0) {
            info[@"sec"] = @(c.bucket);
            info[@"cur"] = @0;
        } else if (c.bucket != cs) {
            [bars addObject:@([info[@"cur"] longValue])];
            for (long g = cs + 1; g < c.bucket && bars.count < 40; g++) [bars addObject:@0];
            while (bars.count > 40) [bars removeObjectAtIndex:0];
            info[@"sec"] = @(c.bucket);
        }
        info[@"cur"] = @(c.bucketBytes);

        /* 按键变化不再写日志：按一下刷一行，除噪音没有任何用处。
           真要排查按键，卡片上的 △○✕□ / 摇杆 / 柱图就是实时视图。 */
    }
    /* 无条件走一次 renderInner：它自己按 0.12s 节流。
       有包时靠它刷新数值，没包时靠它把"离线 N 秒"显示出来 */
    [self render];
}

- (void)startRadar {
    for (int i = 0; i < self.radars.count; i++) {
        UIView *v = self.radars[i];
        CABasicAnimation *a = [CABasicAnimation animationWithKeyPath:@"transform.scale"];
        a.fromValue = @0.45; a.toValue = @1.55;
        a.duration = 3.0; a.beginTime = CACurrentMediaTime() + i * 1.0;
        a.repeatCount = HUGE_VALF;
        CABasicAnimation *o = [CABasicAnimation animationWithKeyPath:@"opacity"];
        o.fromValue = @0.55; o.toValue = @0.0; o.duration = 3.0;
        o.beginTime = CACurrentMediaTime() + i * 1.0; o.repeatCount = HUGE_VALF;
        [v.layer addAnimation:a forKey:@"s"];
        [v.layer addAnimation:o forKey:@"o"];
    }
}

/* 重建之前先把这一份定时器与通知断掉：rebuildRoot 之后旧 controller 还活着的话，
   它会继续轮询、继续写探针，报告里就分不清看到的是新界面还是幽灵写的 */
- (void)stopTimersForRebuild {
    [self.snapTimer invalidate]; self.snapTimer = nil;
    [self.timer invalidate]; self.timer = nil;
    [[NSNotificationCenter defaultCenter] removeObserver:self];
}

/* 换主题：弹网格选。颜色散在各个 view 里，选完重建成一个新 VC 最干净 */
- (void)tapTheme {
    ThemePickVC *p = [[ThemePickVC alloc] init];
    p.modalPresentationStyle = UIModalPresentationFullScreen;
    __weak typeof(self) ws = self;
    p.onPick = ^(NSUInteger idx) {
        [ws applyThemeAtIndex:(NSInteger)idx];
    };
    [self presentViewController:p animated:NO completion:nil];
}

- (void)openSettings {
    SettingsVC *s = [[SettingsVC alloc] init];
    s.modalPresentationStyle = UIModalPresentationFullScreen;
    [self presentViewController:s animated:YES completion:nil];
}

- (void)refreshPills {
    [self render];
    /* 卡片集合变了就记一行：这台 iPad 抓不了图，出「卡片没出来 / 闪一下就没了」时，
       日志里有没有这一行就是唯一的证据 */
    {
        NSMutableArray *keys = [NSMutableArray array];
        for (NSString *k in gDevices) [keys addObject:k];
        NSString *sig = [keys componentsJoinedByString:@","];
        if (![sig isEqualToString:self.cardSig ?: @""]) {
            self.cardSig = sig;
            logLine([NSString stringWithFormat:T(@"卡片集合 -> %@", @"card set -> %@"), sig.length ? sig : T(@"(空)", @"(none)")]);
        }
    }

    static int persistTick = 0;
    if (++persistTick % 5 == 0) {
        /* 只存身份，不存"在线/离线"：为的是重启后第一张卡就有真名，
           而不是开机先摆一排灰卡 */
        NSMutableArray *arr = [NSMutableArray array];
        for (NSString *k in gDevices) {
            NSDictionary *i = gDevices[k];
            [arr addObject:@{@"key": k,
                             @"name": i[@"name"] ?: @"",
                             @"padNo": i[@"padNo"] ?: @0,
                             @"srcTag": i[@"srcTag"] ?: @""}];
        }
        for (NSString *k in gGone) {
            if (gDevices[k]) continue;
            NSDictionary *i = gGone[k];
            [arr addObject:@{@"key": k,
                             @"name": i[@"name"] ?: @"",
                             @"padNo": i[@"padNo"] ?: @0,
                             @"srcTag": i[@"srcTag"] ?: @""}];
        }
        [[NSUserDefaults standardUserDefaults] setObject:arr forKey:@"dsipad.devices.v2"];
    }
}
- (void)layoutPills {
    /* 顶栏只剩一枚胶囊，位置由 layoutUI 贴着右边缘算，这里什么都不用排 */
}

- (void)render {
    @try {
        [self renderInner];
    } @catch (NSException *e) {
        logLine([NSString stringWithFormat:T(@"!! render 异常 %@: %@", @"!! render error %@: %@"), e.name, e.reason]);
    }
}

- (void)renderInner {
    /* 节流已经从两层变一层：快照 pump 本来就是 0.12s 一次，
       这里再卡 0.12s 只会让两次定时器相位错开、白丢一半帧，
       摇杆看着就一顿一顿的。放宽到 0.05s，实际帧率由 pump 决定 */
    CFTimeInterval now = CACurrentMediaTime();
    if (now - self.lastRender < 0.05) return;
    self.lastRender = now;
    /* 底部那行说明是常驻控件，不跟着卡片重建，换主题时得自己重新取色 */
    NSString *themeLabel = [RDTheme cur].label ?: @"";
    if (![self.themeBtn.titleLabel.text isEqualToString:themeLabel]) {
        [self.themeBtn setTitle:themeLabel forState:UIControlStateNormal];
        [self layoutTopBar];   /* 名字变长变短，胶囊宽度跟着变，左边的链路胶囊一起让位 */
    }
    self.raHint.textColor = RD_SUB;
    self.raHint.layer.borderColor = RD_LINE.CGColor;
    self.raHint.layer.backgroundColor = RD_CARD2.CGColor;
    [self refreshLatencyPill];   /* 放在 return 之前，空状态也要更新 */

    /* 掉线不立刻摘卡：2 秒没包只把这张卡降级成「离线」——位置不动、按键与摇杆停在最后一帧、
       柱图压平。以前是直接摘掉，四台手柄时整面墙跟着重排，看起来像"手柄自己跳走了"，
       而且虚拟手柄只要手机端被系统杀一次，iPad 上就整张卡消失，用户根本分不清是断连还是没接。
       但灰卡不能留一辈子：过了离线时限还没包，就是真的没了（手机被关、屏幕手柄收了却没来得及
       说 GONE），它只会占着那一格，让用户以为还能连。名字缓存 gGone 留着，回来还认得出它 */
    NSMutableArray *expired = [NSMutableArray array];
    for (NSString *k in gDevices) {
        NSMutableDictionary *i = gDevices[k];
        double silent = -[i[@"last"] timeIntervalSinceNow];
        BOOL off = DSICardOffline(silent);
        if ([i[@"off"] boolValue] != off) i[@"off"] = @(off);
        if (DSICardExpired(silent)) [expired addObject:k];
    }
    for (NSString *k in expired) {
        int p = [gDevices[k][@"padNo"] intValue];
        [gDevices removeObjectForKey:k];
        /* 收包快照也要清：8fps 的泵会拿它把卡立刻建回来 */
        for (int i = 0; i < 16; i++) {
            DsSnap *s = &gSnap[i];
            if (s->padNo != p) continue;
            s->used = 0;
            s->hasId = 0;
            s->did[0] = 0;
            s->lastSeenSeq = s->seq;
        }
        logLine([NSString stringWithFormat:T(@"%@ 沉默了 %d 秒，卡片移除",
                                            @"%@ silent for %d s, card removed"),
                 k, (int)DSI_OFFLINE_LIMIT]);
    }
    if (expired.count) writeStateJSON();

    /* 卡片先清：设备已经没了就淡出、移走。放在空列表 return 之前，
       否则最后一张卡会变成看不见的僵尸，下支手柄上线时它再冒出来 */
    NSMutableArray *gone = [NSMutableArray array];
    for (NSString *k in self.cards) if (!gDevices[k]) [gone addObject:k];
    for (NSString *k in gone) {
        UIView *v = self.cards[k];
        [self.cards removeObjectForKey:k];
        [UIView animateWithDuration:0.2 animations:^{
            v.alpha = 0;
            v.transform = CGAffineTransformMakeScale(0.96, 0.96);
        } completion:^(BOOL fin){ [v removeFromSuperview]; }];
    }

    if (gDevices.count == 0) {
        self.emptyWrap.hidden = NO;
        self.listWrap.hidden = YES;
        return;
    }
    self.emptyWrap.hidden = YES;
    self.listWrap.hidden = NO;

    CGFloat w = self.view.bounds.size.width;
    /* 固定四格 2×2：按安卓分配的端口号 P1..P4 入位，没人占的格子摆虚线「未接」。
       手柄增减时位置不动，只有那一格在"卡 ↔ 未接"之间换，看起来才是插拔而不是重排 */
    const NSInteger SLOTS = 4;
    NSMutableDictionary *slotKey = [NSMutableDictionary dictionary];
    NSMutableArray *extraKeys = [NSMutableArray array];
    for (NSString *k in gDevices) {
        int p = [gDevices[k][@"padNo"] intValue];
        NSNumber *pn = @(p);
        if (p >= 0 && p < SLOTS && !slotKey[pn]) slotKey[pn] = k;
        else [extraKeys addObject:k];
    }
    [extraKeys sortUsingComparator:^(id a, id b) { return [(NSString *)a compare:(NSString *)b]; }];

    if (!self.empties) self.empties = [NSMutableDictionary dictionary];
    /* 先把上一轮的虚线卡全部收起来，下面谁被排到哪位再放出来。按位号存，不按创建顺序存：
       以前存进数组又拿槽号当下标，第二轮回填时下标对不上，同一个格子里叠了两张「未接」 */
    for (NSNumber *k in self.empties) ((EmptyCard *)self.empties[k]).hidden = YES;
    CGFloat cwid = RDCardW(w);
    double best = -1;   /* 全场只报一个延时：取活着的手柄里最小的那个 */
    NSInteger idx = 0;
    NSMutableArray *ips = [NSMutableArray array];   /* 这一轮画了卡的设备，用来收尾杀僵尸 */
    for (NSInteger slot = 0; slot <= SLOTS; slot++) {
        NSString *ip;
        BOOL isSlot = (slot < SLOTS);
        if (isSlot) ip = slotKey[@(slot)];
        else {
            /* 超过四路的：接在后面继续排，不做第二套规则 */
            for (NSString *k in extraKeys) { ip = k; break; }
            if (!ip) break;
            [extraKeys removeObjectAtIndex:0];
        }
        CGRect fr = CGRectMake(24 + (idx % 2) * (cwid + 16), 6 + (idx / 2) * 316, cwid, 300);
        idx++;

        if (!ip) {
            /* 未接位：固定四格里的虚线卡，按位号缓存，不重建 */
            EmptyCard *e = self.empties[@(slot)];
            if (!e) {
                e = [[EmptyCard alloc] initWithFrame:fr];
                [self.listWrap addSubview:e];
                self.empties[@(slot)] = e;
            }
            e.frame = fr;
            e.hidden = NO;
            continue;
        }
        [ips addObject:ip];

        DevCard *c = self.cards[ip];
        if (!c) {
            c = [[DevCard alloc] initWithFrame:fr ip:ip];
            c.ipKey = ip;
            c.alpha = 0;
            [self.listWrap addSubview:c];
            self.cards[ip] = c;
            c.transform = (CGAffineTransform){1, 0, 0, 1, 0, 8};
            [UIView animateWithDuration:0.3 animations:^{ c.alpha = 1; c.transform = (CGAffineTransform){1, 0, 0, 1, 0, 0}; }];
        }
        NSMutableDictionary *info = gDevices[ip];
        c.frame = fr;
        double age = -[info[@"last"] timeIntervalSinceNow];
        BOOL online = (age <= 2.0);
        /* 徽标用安卓真实分配的端口号（报文里的 pad 号），不是按来源猜的槽位。
           安卓那边实体挂在 P3，这里就必须显示 P3 */
        int padNo = [info[@"padNo"] intValue];
        int badgeNo = (info[@"padNo"] != nil) ? (padNo + 1) : 1;
        NSString *tag = info[@"srcTag"] ?: @"";
        /* 徽标只留 "P3"：名字要占右边那条，"P3 实体" 会把位置吃掉 */
        c.badge.text = [NSString stringWithFormat:@"P%d", badgeNo];
        /* 这一行是安卓透传的手柄真名；刚回来的老面孔先从 gGone 里取上次的名字 */
        NSString *nm = info[@"name"];
        if (!nm.length) nm = gGone[ip][@"name"];
        if (!nm.length && [tag isEqualToString:T(@"屏幕", @"Screen")]) nm = T(@"屏幕手柄", @"On-screen pad");
        if (nm.length) {
            if (![info[@"name"] isEqualToString:nm]) info[@"name"] = nm;
            c.ip.text = nm;
        } else if (!c.ip.text.length) {
            c.ip.text = [NSString stringWithFormat:@"P%d", badgeNo];   /* 从没见过名字的兜底 */
        }
        double rtt = [info[@"rtt"] doubleValue];
        if (online && rtt > 0 && (best < 0 || rtt < best)) best = rtt;
        /* 副标题先写状态，再写搬来的计数：离线时数字冻在最后一帧，别让人以为还在动 */
        NSString *stateTxt = online ? T(@"在线", @"online") : T(@"离线", @"offline");
        c.meta.text = gZh
            ? [NSString stringWithFormat:@"%@%@ · %ld 次变化",
               tag.length ? [tag stringByAppendingString:@" · "] : @"",
               stateTxt,
               (long)([info[@"n"] longValue] - [info[@"nb"] longValue])]
            : [NSString stringWithFormat:@"%@%@ · %ld chg",
               tag.length ? [tag stringByAppendingString:@" · "] : @"",
               stateTxt,
               (long)([info[@"n"] longValue] - [info[@"nb"] longValue])];
        [c setHexText:info[@"hex"] pulse:(age < 0.4)];
        [c setOnline:online];
        /* 离线就把按键/摇杆留在最后一帧：不喂新值，卡面自然静止 */
        if (online) {
            [c setButtons:[info[@"btn"] intValue]];
            [c setDpadX:[info[@"fA"] intValue] y:[info[@"fB"] intValue]];
            [c setStickX:[info[@"lx"] doubleValue] y:[info[@"ly"] doubleValue]];
            [c setTraffic:(info[@"bars"] ?: @[])];
        }
        [c setLatency:rtt online:online];
        NSString *kkey = ip;
        c.onForget = ^{ [self forgetDevice:kkey]; };
        /* 卡上那个 ✕ 按设备临时给个名字：每张卡都不一样，自检口子要能精确点到某一张 */
        c.forget.accessibilityIdentifier = [@"forget:" stringByAppendingString:kkey];
    }
    /* 虚线卡的收尾在上面统一做过了：进这个循环之前全收起来，排到谁再放出来。
       以前这里按数组下标补一刀，位号一挪就藏错卡，同一格叠两张「未接」 */

    /* 卡片总高即内容高；手柄增减时 contentSize 跟着变，否则多出来的卡片滚不到 */
    NSInteger rowsN = (idx + 1) / 2;
    self.listWrap.contentSize = CGSizeMake(w, 6 + rowsN * 316 + 8);

    {
        NSInteger onN = 0, offN = 0;
        for (NSString *k in gDevices) {
            if ([gDevices[k][@"off"] boolValue]) offN++; else onN++;
        }
        NSInteger emptyN = MAX(0, SLOTS - (onN + offN));
        self.fleet.text = gZh
            ? [NSString stringWithFormat:@"%ld 台在线 · %ld 台离线 · %ld 空位", (long)onN, (long)offN, (long)emptyN]
            : [NSString stringWithFormat:@"%ld online · %ld offline · %ld empty", (long)onN, (long)offN, (long)emptyN];
        self.fleet.textColor = RDt(@"dim", 1);
    }
    NSString *latTxt2 = best > 0
            ? (gZh ? [NSString stringWithFormat:@"链路 %.0f ms", best]
                   : [NSString stringWithFormat:@"link %.0f ms", best])
            : (gZh ? @"链路 —" : @"link —");
    if (![latTxt2 isEqualToString:self.latTxt ?: @""]) {
        self.latTxt = latTxt2;
        [self.pLink setOn:(best > 0)
                    color:(best <= 30 ? RDt(@"good", 1)
                           : best <= 70 ? RDt(@"warn", 1)
                                        : RDt(@"bad", 1))
                     text:latTxt2];
        [self layoutPills];   /* 数字位数变化会把宽度撐开，后面几个要跟着挪 */
    }
}

/* 延时胶囊单独刷新：原来写在 renderInner 末尾，而"没有设备"会在前面直接 return，
   于是空状态、刚启动、设备刚掉线这三种情况胶囊一直是空壳 */
- (void)refreshLatencyPill {
    double best = -1;
    for (NSString *k in gDevices) {
        double rtt = [gDevices[k][@"rtt"] doubleValue];
        if (rtt > 0 && (best < 0 || rtt < best)) best = rtt;
    }
    /* 文案跟设计稿一致：链路 18 ms。没有任何设备时是「链路 —」，不是一句空壳 */
    NSString *latTxt = best > 0
            ? (gZh ? [NSString stringWithFormat:@"链路 %.0f ms", best]
                   : [NSString stringWithFormat:@"link %.0f ms", best])
            : (gZh ? @"链路 —" : @"link —");
    if ([latTxt isEqualToString:self.latTxt ?: @""]) return;
    self.latTxt = latTxt;
    /* 延时每 0.12s 跳一次，逐次记日志会把事件流冲成一片"链路 155 ms"：
       10 秒最多记一行，调试时看趋势足够 */
    {
        static CFTimeInterval lastLog = 0;
        CFTimeInterval t = CACurrentMediaTime();
        if (t - lastLog > 10.0) { lastLog = t; logLine([NSString stringWithFormat:T(@"链路胶囊 -> %@ (dev=%lu)", @"link pill -> %@ (dev=%lu)"), latTxt, (unsigned long)gDevices.count]); }
    }
    [self.pLink setOn:(best > 0)
                color:(best <= 30 ? RDt(@"good", 1)
                       : best <= 70 ? RDt(@"warn", 1)
                                    : RDt(@"bad", 1))
                 text:latTxt];
    [self layoutPills];
}

@end

@interface AppDelegate : UIResponder <UIApplicationDelegate>
@property (nonatomic, strong) UIWindow *window;
@end
@implementation AppDelegate
- (BOOL)application:(UIApplication *)app didFinishLaunchingWithOptions:(NSDictionary *)o {
    self.window = [[UIWindow alloc] initWithFrame:[[UIScreen mainScreen] bounds]];
    self.window.rootViewController = [[PadVC alloc] init];
    [[UIApplication sharedApplication] setIdleTimerDisabled:YES];
    startLatencyProbe();
    [self.window makeKeyAndVisible];
    return YES;
}
- (void)applicationDidEnterBackground:(UIApplication *)app {
    logLine(T(@"进入后台", @"entered background"));
}
- (void)applicationWillEnterForeground:(UIApplication *)app {
    logLine(T(@"回到前台", @"back to foreground"));
    /* 被系统挂起过之后，原来的 UDP 绑定就收不到包了（表现：插着手柄但界面一直没有卡）。
       回前台把这条监听整条重建，日志里会看到一条新的「开始监听」 */
    listen_on(gLisPort > 0 ? gLisPort : PORT_APP);
    /* 探针那条 UDP socket 在挂起后同样收不到回包，延时就会一直卡在「—」。
       回前台重开一条，老线程靠 generation 自行退出 */
    startLatencyProbe();
}
@end

/* 安卓端换了主题：落到 NSUserDefaults、清缓存、整页重建。
   这里刻意不再回发 THEME，否则两端会互相触发来回换 */
static NSString *currentThemeKey(void) {
    NSArray *all = [RDTheme all];
    NSUInteger i = [RDTheme index];
    return i < all.count ? [all[i] key] : nil;
}

static void applyRemoteTheme(NSString *key) {
    if (![key length]) return;
    NSArray *all = [RDTheme all];
    NSMutableArray *keys = [NSMutableArray array];
    for (RDTheme *th in all) [keys addObject:th.key ?: @""];
    NSInteger idx = DSIIndexOfKey(key, keys);
    if (idx == NSNotFound) return;
    if (themeIdxLoad() == idx) return;
    themeIdxSave(idx);
    gTheme = nil;
    writeStateJSON();
    [PadVC rebuildRoot];
    logLine([NSString stringWithFormat:T(@"主题跟随安卓 · %@", @"theme synced from Android · %@"), key]);
}

/* 换语言等于换整套文案，重建根控制器最省事；设备状态存在全局，重建不丢 */
static void setLangMode(NSString *m) {
    gLangMode = (m.length ? m : @"auto");
    langSave(gLangMode);
    gZh = langIsZh(gLangMode);
    writeStateJSON();
    [PadVC rebuildRoot];
}

int main(int argc, char *argv[]) {
    @autoreleasepool {
        gLangMode = langLoad();
        gZh = langIsZh(gLangMode);
        return UIApplicationMain(argc, argv, nil, NSStringFromClass([AppDelegate class]));
    }
}


















