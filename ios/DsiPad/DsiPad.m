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
static NSMutableArray *gLog;
static NSString *gLastHex;
static BOOL gRelay;
static int gRelayPort = 0;
static int gRAPid = -1;
static NSDate *gRALast = nil;

/* 界面语言：跟随系统，中文之外一律英文。T(中文, 英文) 就地给两版。 */
static BOOL gZh = YES;
static NSString *T(NSString *zh, NSString *en) { return gZh ? zh : en; }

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

/* 只发不等：给安卓控制口（9101）发一条一次性命令，比如 FORGET */
static void udp_send_once(NSString *ip, int port, NSString *msg)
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

static int allocSlot(NSMutableDictionary *devs) {
    for (int s = 1; s <= 8; s++) {
        BOOL used = NO;
        for (NSString *k in devs) if ([devs[k][@"slot"] intValue] == s) { used = YES; break; }
        if (!used) return s;
    }
    return 8;
}

/* 一包数据的分发：要么是 relay 状态报文，要么是手柄报文 */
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
                info[@"src"] = @"9002";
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

    snap_push(padNo, src, btn, fA, fB, ax, ay, ip, sport, port, (int)n, hexc);
}


/* 每 0.5 秒向安卓伪造口测一次 RTT，只用来画卡片上的延时数字。
   只探「还在线的」设备：离线格子不探，安静的设备就该被真正放过。
   日志里不写每一次采样（每秒两条、全是噪音），只在链路真的断了/接回来时记一笔。 */
static void startLatencyProbe(void) {
    dispatch_async(dispatch_get_global_queue(0, 0), ^{
        int s = socket(AF_INET, SOCK_DGRAM, 0);
        if (s < 0) return;
        struct timeval tv; tv.tv_sec = 0; tv.tv_usec = 250000;
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        NSMutableDictionary *lostMap = [NSMutableDictionary dictionary];
        while (1) {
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
                a.sin_port = htons(9000);   /* 探针走数据口，安卓在同一端口回 STATUS */
                inet_pton(AF_INET, ip.UTF8String, &a.sin_addr);
                char junk[256]; struct sockaddr_in jf; socklen_t jl = sizeof(jf);
                while (recvfrom(s, junk, sizeof(junk) - 1, 0, (struct sockaddr *)&jf, &jl) > 0) { }
                NSDate *t0 = [NSDate date];
                sendto(s, "PING", 4, 0, (struct sockaddr *)&a, sizeof(a));
                char rb[128]; struct sockaddr_in from; socklen_t fl = sizeof(from);
                ssize_t rn = recvfrom(s, rb, sizeof(rb) - 1, 0, (struct sockaddr *)&from, &fl);
                double ms = (rn > 0) ? [[NSDate date] timeIntervalSinceDate:t0] * 1000.0 : -1.0;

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
    /* 9001 是虚拟手柄的实际目标，App 独占；relay 改到 9002 收转发 */
    /* 设备数据统一由后台守护进程 dsipadd 收（9000），它再镜像一份到 9009 给界面；
       DsiPad 自己不再占 9000，也不再转发——它被系统挂起也不影响手柄 */
    int ports[] = {9009};
    for (int i = 0; i < 1; i++) listen_on(ports[i]);
}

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
    self.backgroundColor = [UIColor colorWithWhite:1 alpha:0.08];
    self.layer.cornerRadius = 17;
    self.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.layer.borderColor = [UIColor colorWithWhite:1 alpha:0.14].CGColor;

    _icon = [[UILabel alloc] initWithFrame:CGRectMake(12, 0, 22, 34)];
    _icon.text = icon;
    _icon.font = [UIFont systemFontOfSize:15];
    _icon.textAlignment = NSTextAlignmentCenter;
    [self addSubview:_icon];

    _dot = [[UIView alloc] initWithFrame:CGRectMake(36, 14, 6, 6)];
    _dot.layer.cornerRadius = 3;
    [self addSubview:_dot];

    _label = [[UILabel alloc] initWithFrame:CGRectMake(46, 0, 10, 34)];
    _label.font = [UIFont fontWithName:@"AvenirNext-Medium" size:12] ?: [UIFont systemFontOfSize:12];
    _label.textColor = [UIColor colorWithWhite:0.85 alpha:1];
    [self addSubview:_label];
    return self;
}
- (void)setOn:(BOOL)on color:(UIColor *)color text:(NSString *)text {
    _dot.backgroundColor = on ? color : [UIColor colorWithWhite:0.4 alpha:1];
    _label.text = text;
    _label.textColor = on ? [UIColor whiteColor] : [UIColor colorWithWhite:0.6 alpha:1];
    CGFloat fixed = 46 + 6;
    [_label sizeToFit];
    CGFloat w = fixed + _label.frame.size.width + 14;
    CGRect f = self.frame; f.size.width = w; self.frame = f;
    _label.frame = CGRectMake(46, 0, _label.frame.size.width, 34);
    if (on) {
        CABasicAnimation *a = [CABasicAnimation animationWithKeyPath:@"opacity"];
        a.fromValue = @1; a.toValue = @0.3; a.duration = 1.0; a.autoreverses = YES; a.repeatCount = HUGE_VALF;
        [_dot.layer addAnimation:a forKey:@"p"];
    } else [_dot.layer removeAnimationForKey:@"p"];
}
@end

/* ---------- device card ---------- */
/* 每 1 秒一根柱子，保留最近 24 秒；对数刻度，1 包/秒和 60 包/秒都能看出来 */
@interface TrafficBars : UIView
@property (nonatomic, strong) NSArray *vals;
@end

@implementation TrafficBars
- (void)setVals:(NSArray *)v {
    _vals = v;
    [self setNeedsDisplay];
}
- (void)drawRect:(CGRect)r {
    [[UIColor colorWithWhite:1 alpha:0.03] setFill];
    UIRectFill(r);
    if (self.vals.count == 0) return;
    double mx = 0;
    for (NSNumber *n in self.vals) mx = MAX(mx, n.doubleValue);
    if (mx <= 0) mx = 1;
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;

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
        [[UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.8] setFill];
        UIRectFill(b);
    }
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
@property (nonatomic, strong) NSMutableArray *dpad;
@property (nonatomic, strong) UIView *stickBase;
@property (nonatomic, strong) UIView *knob;
@property (nonatomic, strong) NSMutableArray *pills;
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
    self.backgroundColor = [UIColor colorWithWhite:1 alpha:0.07];
    self.layer.cornerRadius = 14;
    self.layer.borderWidth = 1.0;
    self.layer.borderColor = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.28].CGColor;
    self.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.layer.borderColor = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.28].CGColor;

    _badge = [[UILabel alloc] initWithFrame:CGRectMake(14, 12, 34, 34)];
    _badge.text = @"P1";
    _badge.font = [UIFont fontWithName:@"AvenirNext-Bold" size:13] ?: [UIFont boldSystemFontOfSize:13];
    _badge.textColor = [UIColor colorWithRed:0.45 green:0.9 blue:1 alpha:1];
    _badge.textAlignment = NSTextAlignmentLeft;
    [self addSubview:_badge];

    _pulse = [[UIView alloc] initWithFrame:CGRectMake(44, 14, 8, 8)];
    _pulse.layer.cornerRadius = 4;
    _pulse.backgroundColor = [UIColor colorWithRed:0.3 green:0.9 blue:0.55 alpha:1];
    _pulse.hidden = YES;
    [self addSubview:_pulse];

    _ip = [[UILabel alloc] initWithFrame:CGRectMake(54, 9, frame.size.width - 180, 20)];
    _ip.text = ip;
    _ip.font = [UIFont fontWithName:@"Menlo-Bold" size:13] ?: [UIFont boldSystemFontOfSize:13];
    _ip.textColor = [UIColor whiteColor];
    [self addSubview:_ip];

    _meta = [[UILabel alloc] initWithFrame:CGRectMake(54, 29, frame.size.width - 180, 16)];
    _meta.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    _meta.textColor = [UIColor colorWithWhite:0.55 alpha:1];
    [self addSubview:_meta];

    /* 原来这里有个 hex 标签，离线时只有一个「—」，在线时是一串 16 进制按键码：
       对使用者没有信息量，还挤掉了手柄名字，整块去掉 */

    _forget = [UIButton buttonWithType:UIButtonTypeCustom];
    _forget.frame = CGRectMake(frame.size.width - 40, 13, 28, 28);
    [_forget setTitle:@"\u2715" forState:UIControlStateNormal];
    [_forget setTitleColor:[UIColor colorWithWhite:0.45 alpha:1] forState:UIControlStateNormal];
    _forget.titleLabel.font = [UIFont systemFontOfSize:16];
    [_forget addTarget:self action:@selector(tapForget) forControlEvents:UIControlEventTouchUpInside];
    [self addSubview:_forget];

    self.chips = [NSMutableArray array];
    NSArray *sym = @[@"△", @"○", @"✕", @"□"];
    CGFloat x0 = 14, cw = 20, gap = 8;
    for (int i = 0; i < 4; i++) {
        /* y 从 42 抬到 52：上一行状态文字到 45，原来按钮顶边直接压上去 */
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectMake(x0 + i * (cw + gap), 52, cw, cw)];
        v.text = sym[i];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:13];
        v.textColor = [UIColor colorWithWhite:1 alpha:0.35];
        v.backgroundColor = [UIColor colorWithWhite:1 alpha:0.10];
        v.layer.cornerRadius = 5;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.chips addObject:v];
    }

    self.chart = [[TrafficBars alloc] initWithFrame:CGRectMake(14, 124, 200, 66)];
    self.chart.layer.cornerRadius = 5;
    self.chart.layer.masksToBounds = YES;
    [self addSubview:self.chart];

    self.pills = [NSMutableArray array];
    NSArray *plabels = @[@"L1", @"R1", @"SEL", @"STA"];
    CGFloat px = 132, pw = 30;
    for (int i = 0; i < 4; i++) {
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectMake(px, 86, pw, 22)];
        v.text = plabels[i];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:10];
        v.textColor = [UIColor colorWithWhite:1 alpha:0.32];
        v.backgroundColor = [UIColor colorWithWhite:1 alpha:0.06];
        v.layer.cornerRadius = 11;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.pills addObject:v];
        px += pw + 6;
    }

    self.stickBase = [[UIView alloc] initWithFrame:CGRectMake(0, 44, 88, 56)];
    self.stickBase.backgroundColor = [UIColor colorWithWhite:1 alpha:0.05];
    self.stickBase.layer.cornerRadius = 10;
    self.stickBase.layer.borderWidth = 0.5;
    self.stickBase.layer.borderColor = [UIColor colorWithWhite:1 alpha:0.12].CGColor;
    [self addSubview:self.stickBase];

    self.knob = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 18, 18)];
    self.knob.backgroundColor = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.9];
    self.knob.layer.cornerRadius = 9;
    [self.stickBase addSubview:self.knob];

    self.dpad = [NSMutableArray array];
    NSArray *arrows = @[@"▲", @"▼", @"◀", @"▶"];
    CGFloat dy = 86, dw = 22, dgap = 6;
    for (int i = 0; i < 4; i++) {
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectMake(14 + i * (dw + dgap), dy, dw, dw)];
        v.text = arrows[i];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:12];
        v.textColor = [UIColor colorWithWhite:1 alpha:0.3];
        v.backgroundColor = [UIColor colorWithWhite:1 alpha:0.06];
        v.layer.cornerRadius = 4;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.dpad addObject:v];
    }
    return self;
}
- (void)layoutSubviews {
    [super layoutSubviews];
    CGFloat cw = self.bounds.size.width;
    self.stickBase.frame = CGRectMake(cw - 14 - 88, 44, 88, 56);
    self.forget.frame = CGRectMake(cw - 40, 8, 28, 28);
    self.chart.frame = CGRectMake(14, 124, cw - 28, 66);
}

- (void)tapForget { if (self.onForget) self.onForget(); }

- (void)setButtons:(int)btn {
    NSArray *sym = @[@"△", @"○", @"✕", @"□"];
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.chips[i];
        BOOL on = (btn & (1 << i)) != 0;
        v.backgroundColor = on ? [UIColor colorWithRed:1 green:0.72 blue:0.3 alpha:1]
                               : [UIColor colorWithWhite:1 alpha:0.10];
        v.textColor = on ? [UIColor colorWithRed:0.1 green:0.08 blue:0.05 alpha:1]
                         : [UIColor colorWithWhite:1 alpha:0.35];
        v.text = sym[i];
    }
    int st[4] = { (btn & 0x1000) != 0, (btn & 0x0800) != 0, (btn & 0x0010) != 0, (btn & 0x0020) != 0 };
    /* SEL=bit11(0x800) STA=bit10(0x400) L1=bit4 R1=bit5 → 顺序对上 */
    st[0] = (btn & 0x0010) != 0;
    st[1] = (btn & 0x0020) != 0;
    st[2] = (btn & 0x0800) != 0;
    st[3] = (btn & 0x0400) != 0;
    NSArray *pl = @[@"L1", @"R1", @"SEL", @"STA"];
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.pills[i];
        v.backgroundColor = st[i] ? [UIColor colorWithRed:1 green:0.72 blue:0.3 alpha:1]
                                  : [UIColor colorWithWhite:1 alpha:0.06];
        v.textColor = st[i] ? [UIColor colorWithRed:0.1 green:0.08 blue:0.05 alpha:1]
                           : [UIColor colorWithWhite:1 alpha:0.32];
        v.text = pl[i];
    }

}
- (void)setTraffic:(NSArray *)bars {
    [self.chart setVals:bars];
}

/* 延时 → 卡片描边/底色：≤20ms 青，20→80ms 过渡到琥珀，80→200ms 过渡到红，>200ms 全红 */
- (void)setLatency:(double)ms online:(BOOL)online {
    UIColor *c;
    if (ms <= 0 || !online) {
        c = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.28];
    } else if (ms <= 30) {
        c = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.55];
    } else if (ms <= 70) {
        CGFloat k = (ms - 30) / 40.0;
        c = [UIColor colorWithRed:0.35 + 0.65 * k
                             green:0.8 - 0.08 * k
                              blue:1 - 0.7 * k
                             alpha:0.55];
    } else if (ms <= 130) {
        CGFloat k = MIN(1.0, (ms - 70) / 60.0);
        c = [UIColor colorWithRed:1.0
                             green:0.72 - 0.37 * k
                              blue:0.3 - 0.0 * k
                             alpha:0.6];
    } else {
        c = [UIColor colorWithRed:1 green:0.35 blue:0.3 alpha:0.65];
    }
    self.layer.borderWidth = 1.0;
    self.layer.borderColor = c.CGColor;
    self.backgroundColor = [c colorWithAlphaComponent:online ? 0.10 : 0.05];
}
- (void)setStickX:(double)ax y:(double)ay {
    CGFloat bx = self.stickBase.bounds.size.width;
    CGFloat by = self.stickBase.bounds.size.height;
    CGFloat k = 9;
    CGFloat cx = bx / 2 + ax * (bx / 2 - k - 2);
    CGFloat cy = by / 2 + ay * (by / 2 - k - 2);
    CGPoint p = CGPointMake(cx, cy);
    if (CGPointEqualToPoint(self.knob.center, p)) return;
    /* 数据本来就只有 9 个离散位置（-1/0/1 组合），直接赋值就是跳变。
       80ms 缓动让"跳"变成"滑"，不改数据、只改观感 */
    [UIView animateWithDuration:0.08 delay:0
                        options:UIViewAnimationOptionBeginFromCurrentState | UIViewAnimationOptionCurveLinear
                     animations:^{ self.knob.center = p; }
                     completion:nil];
}
- (void)setDpadX:(int)ax y:(int)ay {
    int st[4] = { (ay < 0), (ay > 0), (ax < 0), (ax > 0) };
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.dpad[i];
        v.backgroundColor = st[i] ? [UIColor colorWithRed:0.45 green:0.9 blue:1 alpha:0.9]
                                  : [UIColor colorWithWhite:1 alpha:0.06];
        v.textColor = st[i] ? [UIColor colorWithRed:0.03 green:0.1 blue:0.14 alpha:1]
                            : [UIColor colorWithWhite:1 alpha:0.3];
    }
}
- (void)setOnline:(BOOL)online {
    UIColor *c = online ? [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.5]
                        : [UIColor colorWithWhite:1 alpha:0.12];
    self.layer.borderColor = c.CGColor;
    self.pulse.backgroundColor = online ? [UIColor colorWithRed:0.3 green:0.9 blue:0.55 alpha:1]
                                        : [UIColor colorWithWhite:0.4 alpha:1];
    self.badge.textColor = online ? [UIColor colorWithRed:0.45 green:0.9 blue:1 alpha:1]
                                  : [UIColor colorWithWhite:0.45 alpha:1];
    self.alpha = online ? 1.0 : 0.55;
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
@end

@implementation SettingsVC
- (void)viewDidLoad {
    [super viewDidLoad];
    CGFloat w = self.view.bounds.size.width;
    self.view.backgroundColor = [UIColor colorWithRed:0.06 green:0.06 blue:0.10 alpha:1];

    self.header = [[UIView alloc] initWithFrame:CGRectMake(0, 0, w, 60)];
    self.header.backgroundColor = [UIColor colorWithRed:0.09 green:0.09 blue:0.15 alpha:1];
    [self.view addSubview:self.header];

    UILabel *t = [[UILabel alloc] initWithFrame:CGRectMake(20, 14, 240, 32)];
    t.text = T(@"设置 · 日志", @"Settings · Log");
    t.font = [UIFont fontWithName:@"AvenirNext-Bold" size:20] ?: [UIFont boldSystemFontOfSize:20];
    t.textColor = [UIColor whiteColor];
    [self.header addSubview:t];

    UIButton *close = [UIButton buttonWithType:UIButtonTypeCustom];
    close.tag = 99;
    close.frame = CGRectMake(w - 96, 14, 76, 32);
    [close setTitle:T(@"关闭 ✕", @"Close ✕") forState:UIControlStateNormal];
    [close setTitleColor:[UIColor whiteColor] forState:UIControlStateNormal];
    close.titleLabel.font = [UIFont boldSystemFontOfSize:14];
    close.backgroundColor = [UIColor colorWithRed:0.25 green:0.5 blue:0.95 alpha:1];
    close.layer.cornerRadius = 14;
    [close addTarget:self action:@selector(done) forControlEvents:UIControlEventTouchUpInside];
    [self.header addSubview:close];

    /* 日志攒满就是看不下去，给个一键清空；只清显示和文件，不影响运行状态 */
    UIButton *clr = [UIButton buttonWithType:UIButtonTypeCustom];
    clr.tag = 98;
    clr.frame = CGRectMake(w - 172, 14, 66, 32);
    [clr setTitle:T(@"清空", @"Clear") forState:UIControlStateNormal];
    [clr setTitleColor:[UIColor colorWithWhite:0.85 alpha:1] forState:UIControlStateNormal];
    clr.titleLabel.font = [UIFont boldSystemFontOfSize:14];
    clr.backgroundColor = [UIColor colorWithWhite:1 alpha:0.12];
    clr.layer.cornerRadius = 14;
    [clr addTarget:self action:@selector(clearLog) forControlEvents:UIControlEventTouchUpInside];
    [self.header addSubview:clr];

    self.relaySwitch = [[UISwitch alloc] initWithFrame:CGRectMake(20, 74, 60, 30)];
    self.relaySwitch.on = gRelay;
    [self.relaySwitch addTarget:self action:@selector(toggleRelay) forControlEvents:UIControlEventValueChanged];
    [self.view addSubview:self.relaySwitch];
    UILabel *rl = [[UILabel alloc] initWithFrame:CGRectMake(96, 78, w - 120, 24)];
    rl.text = T(@"转发到 RetroArch 内的 relay", @"Forward to relay inside RetroArch");
    rl.font = [UIFont systemFontOfSize:14];
    rl.textColor = [UIColor colorWithWhite:0.8 alpha:1];
    [self.view addSubview:rl];

    UILabel *lt = [[UILabel alloc] initWithFrame:CGRectMake(20, 112, w - 40, 18)];
    lt.text = T(@"事件日志（最新在上）", @"Event log (newest first)");
    lt.font = [UIFont systemFontOfSize:12];
    lt.textColor = [UIColor colorWithWhite:0.45 alpha:1];
    [self.view addSubview:lt];

    self.table = [[UITableView alloc] initWithFrame:CGRectMake(0, 136, w, self.view.bounds.size.height - 136)
                                               style:UITableViewStylePlain];
    self.table.dataSource = self;
    self.table.backgroundColor = [UIColor clearColor];
    self.table.separatorStyle = UITableViewCellSeparatorStyleNone;
    self.table.rowHeight = 26;
    [self.view addSubview:self.table];

    UISwipeGestureRecognizer *sw = [[UISwipeGestureRecognizer alloc] initWithTarget:self action:@selector(done)];
    sw.direction = UISwipeGestureRecognizerDirectionDown;
    [self.view addGestureRecognizer:sw];

    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(reload) name:@"DsiPadUpdate" object:nil];
}
- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    CGFloat w = self.view.bounds.size.width, h = self.view.bounds.size.height;
    self.header.frame = CGRectMake(0, 0, w, 60);
    self.table.frame = CGRectMake(0, 136, w, h - 136);
    for (UIView *v in self.header.subviews) {
        if (v.tag == 99) v.frame = CGRectMake(w - 96, 14, 76, 32);
        if (v.tag == 98) v.frame = CGRectMake(w - 172, 14, 66, 32);
    }
}

- (void)toggleRelay { gRelay = self.relaySwitch.isOn; logLine(gRelay ? T(@"转发已开启 → relay", @"Forwarding on → relay") : T(@"转发已关闭", @"Forwarding off")); }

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
- (void)reload { [self.table reloadData]; }
- (NSInteger)tableView:(UITableView *)tv numberOfRowsInSection:(NSInteger)s { return (NSInteger)gLog.count; }
- (UITableViewCell *)tableView:(UITableView *)tv cellForRowAtIndexPath:(NSIndexPath *)ip {
    UITableViewCell *c = [tv dequeueReusableCellWithIdentifier:@"l"];
    if (!c) {
        c = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleDefault reuseIdentifier:@"l"];
        c.backgroundColor = [UIColor clearColor];
        c.textLabel.font = [UIFont fontWithName:@"Menlo" size:10] ?: [UIFont systemFontOfSize:10];
        c.textLabel.textColor = [UIColor colorWithWhite:0.7 alpha:1];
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
@interface PadVC : UIViewController
@property (nonatomic, strong) CAGradientLayer *bg;
@property (nonatomic, strong) Pill *pJB, *pRA, *pDev;
@property (nonatomic, strong) UIView *emptyWrap;
@property (nonatomic, strong) UILabel *emptyLabel;
@property (nonatomic, strong) NSMutableArray *radars;
@property (nonatomic, strong) UIScrollView *listWrap;
@property (nonatomic, strong) NSMutableDictionary *cards;
@property (nonatomic, strong) NSTimer *timer;
@property (nonatomic, strong) UIButton *launch;
@property (nonatomic, strong) UILabel *titleLabel, *subLabel, *emptyHint;
@property (nonatomic, strong) UIButton *gear;
@property (nonatomic, strong) UIImageView *core;
@property (nonatomic, strong) CAGradientLayer *launchGrad;
@property (nonatomic) CFTimeInterval lastRender;
@property (nonatomic, strong) NSTimer *snapTimer;
@end

@implementation PadVC

- (void)viewDidLoad {
    [super viewDidLoad];
    gDevices = [NSMutableDictionary dictionary];
    for (NSDictionary *d in [[NSUserDefaults standardUserDefaults] arrayForKey:@"dsipad.devices.v2"]) {
        NSString *k = d[@"key"];
        if (!k) continue;
        /* 老版本把屏幕手柄按端口存成 pad2V / pad3V，同一颗手柄留了一堆卡。
           现在它只有一个身份 virtV，恢复时合并成一条（留最近活动的那条） */
        if ([k hasPrefix:@"pad"] && [k hasSuffix:@"V"]) k = @"virtV";
        /* 实体手柄以设备 id 为身份（老记录没有 did，就沿用原来的键，等设备
           上线拿到 id 后由 pump 迁移合并） */
        else if ([d[@"did"] length]) k = [NSString stringWithFormat:@"K:%@", d[@"did"]];
        NSMutableDictionary *m2 = [d mutableCopy];
        m2[@"last"] = [NSDate dateWithTimeIntervalSince1970:[d[@"ts"] doubleValue]];
        m2[@"n"] = d[@"n"] ?: @0;
        m2[@"nb"] = d[@"n"] ?: @0;
        /* 恢复出来的卡一定是离线的，但名字、来源、端口号都得原样留着 */
        m2[@"padNo"] = d[@"padNo"] ?: @0;
        m2[@"name"] = d[@"name"] ?: @"";
        m2[@"did"] = d[@"did"] ?: @"";
        m2[@"srcTag"] = d[@"srcTag"] ?: @"";
        NSDictionary *old = gDevices[k];
        if (old && [old[@"last"] timeIntervalSinceNow] > [m2[@"last"] timeIntervalSinceNow]) continue;
        gDevices[k] = m2;
    }
    gLog = [NSMutableArray array];
    gRelay = YES;
    self.cards = [NSMutableDictionary dictionary];
    self.view.backgroundColor = [UIColor blackColor];

    self.bg = [CAGradientLayer layer];
    self.bg.colors = @[(id)[UIColor colorWithRed:0.03 green:0.08 blue:0.15 alpha:1].CGColor,
                       (id)[UIColor colorWithRed:0.12 green:0.04 blue:0.20 alpha:1].CGColor,
                       (id)[UIColor colorWithRed:0.02 green:0.02 blue:0.05 alpha:1].CGColor];
    self.bg.startPoint = CGPointMake(0, 0); self.bg.endPoint = CGPointMake(1, 1);
    [self.view.layer addSublayer:self.bg];

    CGFloat w = self.view.bounds.size.width;

    self.titleLabel = [[UILabel alloc] initWithFrame:CGRectMake(24, 24, 240, 40)];
    self.titleLabel.text = @"DsiPad";
    self.titleLabel.font = [UIFont fontWithName:@"AvenirNext-Heavy" size:30] ?: [UIFont boldSystemFontOfSize:30];
    self.titleLabel.textColor = [UIColor colorWithRed:0.55 green:0.92 blue:1 alpha:1];
    [self.view addSubview:self.titleLabel];

    self.subLabel = [[UILabel alloc] initWithFrame:CGRectMake(24, 62, 300, 16)];
    self.subLabel.text = @"iPad4,4 · iOS 12.5.8";
    self.subLabel.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.subLabel.textColor = [UIColor colorWithWhite:0.5 alpha:1];
    [self.view addSubview:self.subLabel];

    self.gear = [UIButton buttonWithType:UIButtonTypeSystem];
    self.gear.frame = CGRectMake(w - 62, 24, 44, 44);
    [self.gear setTitle:@"⚙" forState:UIControlStateNormal];
    self.gear.titleLabel.font = [UIFont systemFontOfSize:24];
    [self.gear setTitleColor:[UIColor colorWithWhite:0.8 alpha:1] forState:UIControlStateNormal];
    [self.gear addTarget:self action:@selector(openSettings) forControlEvents:UIControlEventTouchUpInside];
    [self.view addSubview:self.gear];

    self.pJB = [[Pill alloc] initWithIcon:@"🛡" title:T(@"越狱", @"JB")];
    self.pJB.frame = CGRectMake(24, 104, 110, 34);
    [self.view addSubview:self.pJB];

    self.pRA = [[Pill alloc] initWithIcon:@"🕹" title:@"RA"];
    self.pRA.frame = CGRectMake(142, 104, 110, 34);
    [self.view addSubview:self.pRA];

    self.pDev = [[Pill alloc] initWithIcon:@"📶" title:T(@"设备", @"Pads")];
    self.pDev.frame = CGRectMake(260, 104, 110, 34);
    [self.view addSubview:self.pDev];

    CGFloat top = 158;
    self.emptyWrap = [[UIView alloc] initWithFrame:CGRectMake(0, top, w, 300)];
    [self.view addSubview:self.emptyWrap];

    self.radars = [NSMutableArray array];
    for (int i = 0; i < 3; i++) {
        UIView *c = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 150, 150)];
        c.center = CGPointMake(w / 2, 130);
        c.layer.cornerRadius = 75;
        c.layer.borderWidth = 1;
        c.layer.borderColor = [UIColor colorWithRed:0.35 green:0.8 blue:1 alpha:0.35].CGColor;
        c.userInteractionEnabled = NO;
        [self.emptyWrap addSubview:c];
        [self.radars addObject:c];
    }
    UIImageView *core = [[UIImageView alloc] initWithFrame:CGRectMake(0, 0, 54, 54)];
    self.core = core;
    core.center = CGPointMake(w / 2, 130);
    core.image = nil;
    core.backgroundColor = [UIColor colorWithRed:0.2 green:0.6 blue:1 alpha:0.25];
    core.layer.cornerRadius = 27;
    core.layer.borderWidth = 1;
    core.layer.borderColor = [UIColor colorWithRed:0.5 green:0.85 blue:1 alpha:0.8].CGColor;
    [self.emptyWrap addSubview:core];
    UILabel *ic = [[UILabel alloc] initWithFrame:CGRectMake(0, 0, 54, 54)];
    ic.text = @"🎮"; ic.textAlignment = NSTextAlignmentCenter; ic.font = [UIFont systemFontOfSize:24];
    [core addSubview:ic];

    self.emptyLabel = [[UILabel alloc] initWithFrame:CGRectMake(0, 218, w, 22)];
    self.emptyLabel.text = T(@"等待设备上线", @"Waiting for a pad");
    self.emptyLabel.textAlignment = NSTextAlignmentCenter;
    self.emptyLabel.font = [UIFont fontWithName:@"AvenirNext-Medium" size:16] ?: [UIFont systemFontOfSize:16];
    self.emptyLabel.textColor = [UIColor colorWithWhite:0.65 alpha:1];
    [self.emptyWrap addSubview:self.emptyLabel];

    self.emptyHint = [[UILabel alloc] initWithFrame:CGRectMake(0, 242, w, 18)];
    self.emptyHint.text = T(@"安卓端发来第一个报文后自动出现",
                            @"appears after the first packet from Android");
    self.emptyHint.textAlignment = NSTextAlignmentCenter;
    self.emptyHint.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.emptyHint.textColor = [UIColor colorWithWhite:0.4 alpha:1];
    [self.emptyWrap addSubview:self.emptyHint];

    /* 卡片区必须是可滚的：P1–P4 全在线时 4 张卡 4×208 = 832pt，竖屏放不下 */
    UIScrollView *sv = [[UIScrollView alloc] initWithFrame:CGRectMake(0, top, w, self.view.bounds.size.height - top)];
    sv.backgroundColor = [UIColor clearColor];
    sv.showsVerticalScrollIndicator = YES;
    sv.indicatorStyle = UIScrollViewIndicatorStyleWhite;
    sv.alwaysBounceVertical = YES;
    sv.contentInset = UIEdgeInsetsMake(0, 0, 30, 0);
    sv.scrollIndicatorInsets = UIEdgeInsetsMake(0, 0, 30, 0);
    [self.view addSubview:sv];
    self.listWrap = sv;

    self.launch = [UIButton buttonWithType:UIButtonTypeCustom];
    self.launch.frame = CGRectMake(24, self.view.bounds.size.height - 96, w - 48, 56);
    [self.launch setTitle:T(@"▶  打开 RetroArch", @"▶  Open RetroArch") forState:UIControlStateNormal];
    self.launch.titleLabel.font = [UIFont fontWithName:@"AvenirNext-DemiBold" size:17] ?: [UIFont boldSystemFontOfSize:17];
    [self.launch setTitleColor:[UIColor whiteColor] forState:UIControlStateNormal];
    self.launch.layer.cornerRadius = 28;
    self.launch.layer.borderWidth = 1;
    self.launch.layer.borderColor = [UIColor colorWithRed:0.45 green:0.75 blue:1 alpha:0.6].CGColor;
    CAGradientLayer *gl = [CAGradientLayer layer];
    gl.frame = self.launch.bounds;
    gl.cornerRadius = 28;
    gl.colors = @[(id)[UIColor colorWithRed:0.16 green:0.38 blue:0.85 alpha:0.85].CGColor,
                  (id)[UIColor colorWithRed:0.42 green:0.18 blue:0.72 alpha:0.85].CGColor];
    gl.startPoint = CGPointMake(0, 0); gl.endPoint = CGPointMake(1, 1);
    [self.launch.layer insertSublayer:gl atIndex:0];
    self.launchGrad = gl;
    [self.launch addTarget:self action:@selector(tapLaunch) forControlEvents:UIControlEventTouchUpInside];
    [self.view addSubview:self.launch];

    [self startRadar];
    [self layoutUI];
    startListener();
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(render) name:@"DsiPadUpdate" object:nil];
    /* 收包线程不再逐包推 UI，这里 8fps 取一次快照 */
    self.snapTimer = [NSTimer scheduledTimerWithTimeInterval:0.12 target:self selector:@selector(pumpSnapshots) userInfo:nil repeats:YES];
    [self refreshPills];
    self.timer = [NSTimer scheduledTimerWithTimeInterval:1.5 target:self selector:@selector(refreshPills) userInfo:nil repeats:YES];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    self.bg.frame = self.view.bounds;
    [self layoutUI];
}

- (void)layoutUI {
    CGFloat w = self.view.bounds.size.width, h = self.view.bounds.size.height;
    self.titleLabel.frame = CGRectMake(24, 20, 240, 40);
    self.subLabel.frame = CGRectMake(24, 58, 300, 16);
    self.gear.frame = CGRectMake(w - 62, 22, 44, 44);

    self.pJB.frame = CGRectMake(24, 82, 110, 34);
    self.pRA.frame = CGRectMake(142, 82, 110, 34);
    self.pDev.frame = CGRectMake(260, 82, 110, 34);
    [self layoutPills];

    CGFloat top = 132;
    CGFloat bottomBar = 92;
    self.emptyWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    CGPoint center = CGPointMake(w / 2, MIN(140, (h - top - bottomBar) / 2 - 30));
    for (UIView *v in self.radars) v.center = center;
    self.core.center = center;
    self.emptyLabel.frame = CGRectMake(0, center.y + 76, w, 22);
    self.emptyHint.frame = CGRectMake(0, center.y + 100, w, 18);

    self.listWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    self.launch.frame = CGRectMake(24, h - 76, w - 48, 56);
    self.launchGrad.frame = self.launch.bounds;
    self.launchGrad.cornerRadius = 28;

    /* 卡片宽度随屏幕变 */
    for (NSString *k in self.cards) {
        DevCard *c = self.cards[k];
        CGRect f = c.frame; f.size.width = w - 48; c.frame = f;
    }
    self.lastRender = 0;
    [self render];
}
- (void)tapLaunch { openApp(@"com.libretro.dist.RetroArch"); logLine(T(@"请求打开 RetroArch", @"asked to open RetroArch")); }

- (void)forgetDevice:(NSString *)key {
    /* 点一下就是删掉这条记录，不再弹「确认/取消」：这个动作本来就是可逆的，
       手柄再插上/再开虚拟手柄就重新出现，没必要多问一句 */
    NSDictionary *info = gDevices[key];
    NSString *ip = info[@"ip"];
    [self.cards[key] removeFromSuperview];
    [self.cards removeObjectForKey:key];
    [gDevices removeObjectForKey:key];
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
        if (hit) { s->used = 0; s->hasId = 0; s->did[0] = 0; s->seq++; }
    }
    /* 安卓那边也存着这台设备的端口绑定和按键映射：一起删掉，
       否则下次接上还是老配置，等于没忘 */
    if (ip.length && [key hasPrefix:@"K:"]) {
        NSString *id = [key substringFromIndex:2];
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            udp_send_once(ip, 9101, [NSString stringWithFormat:@"FORGET %@", id]);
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
        }
        /* ---- 会话判定：离线再上来要覆盖这一格，不能把上次的残留混进来 ----
           ① 同槽位断超过 3 秒又收到包 = 重新上线 → 柱子/延时/计数全清
           ② 同槽位名字变了 = 换了另一支手柄 → 历史同样作废
           ③ 同一支实体手柄换了端口（名字相同、旧位已离线）→ 删旧位那张卡 */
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

- (void)openSettings {
    SettingsVC *s = [[SettingsVC alloc] init];
    s.modalPresentationStyle = UIModalPresentationFullScreen;
    [self presentViewController:s animated:YES completion:nil];
}

- (void)refreshPills {
    int jb = isJailbroken();
    BOOL raAlive = gRALast && -[gRALast timeIntervalSinceNow] < 4.0;
    int pid = raAlive ? gRAPid : find_pid("RetroArch");


    UIColor *green = [UIColor colorWithRed:0.3 green:0.9 blue:0.55 alpha:1];
    UIColor *blue  = [UIColor colorWithRed:0.35 green:0.72 blue:1 alpha:1];
    UIColor *amber = [UIColor colorWithRed:1 green:0.72 blue:0.3 alpha:1];

    [self.pJB setOn:(jb > 0) color:green text:(jb > 0 ? T(@"已越狱", @"Jailbroken") : T(@"未越狱", @"Stock"))];
    NSString *raText = pid > 0 ? [NSString stringWithFormat:@"RA %d", pid] : T(@"RA 未运行", @"RA idle");
    [self.pRA setOn:(pid > 0) color:blue text:raText];
    [self.pDev setOn:(gDevices.count > 0) color:amber
                 text:(gZh ? [NSString stringWithFormat:@"%lu 台", (unsigned long)gDevices.count]
                           : [NSString stringWithFormat:@"%lu", (unsigned long)gDevices.count])];
    [self layoutPills];
    [self render];

    static int persistTick = 0;
    if (++persistTick % 5 == 0) {
        NSMutableArray *arr = [NSMutableArray array];
        for (NSString *k in gDevices) {
            NSDictionary *info = gDevices[k];
            [arr addObject:@{@"key": k,
                             @"ip": info[@"ip"] ?: @"?",
                             @"sport": info[@"sport"] ?: @0,
                             @"slot": info[@"slot"] ?: @1,
                             @"padNo": info[@"padNo"] ?: @0,
                             /* 名字必须落盘：离线后 ds4net 不再发 NAME，
                                没有这行，重开 DsiPad 就只剩一个空名字的离线卡 */
                             @"name": info[@"name"] ?: @"",
                             @"did": info[@"did"] ?: @"",
                             @"srcTag": info[@"srcTag"] ?: @"",
                             @"n": info[@"n"] ?: @0,
                             @"btn": info[@"btn"] ?: @0,
                             @"ts": @([(info[@"last"] ?: [NSDate date]) timeIntervalSince1970])}];
        }
        [[NSUserDefaults standardUserDefaults] setObject:arr forKey:@"dsipad.devices.v2"];
    }
}
- (void)layoutPills {
    CGFloat x = 24;
    for (Pill *p in @[self.pJB, self.pRA, self.pDev]) {
        CGRect f = p.frame; f.origin.x = x; p.frame = f;
        x += f.size.width + 8;
    }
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
    if (gDevices.count == 0) {
        self.emptyWrap.hidden = NO;
        self.listWrap.hidden = YES;
        return;
    }
    self.emptyWrap.hidden = YES;
    self.listWrap.hidden = NO;

    CGFloat w = self.view.bounds.size.width;
    NSArray *ips = [gDevices.allKeys sortedArrayUsingComparator:^(id a, id b) {
        /* 按安卓实际分配的端口号排，别再按"实体=1/屏幕=2"的假槽位 */
        int sa = [gDevices[a][@"padNo"] intValue], sb = [gDevices[b][@"padNo"] intValue];
        if (sa != sb) return sa < sb ? NSOrderedAscending : NSOrderedDescending;
        return [(NSString *)a compare:(NSString *)b];
    }];
    CGFloat y = 6;
    for (NSString *ip in ips) {
        DevCard *c = self.cards[ip];
        if (!c) {
            c = [[DevCard alloc] initWithFrame:CGRectMake(24, y, w - 48, 200) ip:ip];
            c.ipKey = ip;
            c.alpha = 0;
            [self.listWrap addSubview:c];
            self.cards[ip] = c;
            c.transform = (CGAffineTransform){1, 0, 0, 1, 0, 8};
            [UIView animateWithDuration:0.3 animations:^{ c.alpha = 1; c.transform = (CGAffineTransform){1, 0, 0, 1, 0, 0}; }];
        }
        NSMutableDictionary *info = gDevices[ip];
        c.frame = CGRectMake(24, y, w - 48, 200);
        double age = -[info[@"last"] timeIntervalSinceNow];
        /* 徽标用安卓真实分配的端口号（报文里的 pad 号），不是按来源猜的槽位。
           安卓那边实体挂在 P3，这里就必须显示 P3 */
        int padNo = [info[@"padNo"] intValue];
        int badgeNo = (info[@"padNo"] != nil) ? (padNo + 1) : 1;
        BOOL online = age < 3.0;
        NSString *tag = info[@"srcTag"] ?: @"";
        /* 徽标只留 "P3"：名字要占右边那条，"P3 实体" 会把位置吃掉 */
        c.badge.text = [NSString stringWithFormat:@"P%d", badgeNo];
        /* 原来这一行显示 IP（全是 127.0.0.1，没意义），改成安卓透传的手柄真名。
           名字一旦拿到就常驻：离线后 ds4net 不再发 NAME，这行不能跟着空掉 */
        NSString *nm = info[@"name"];
        if (!nm.length && [tag isEqualToString:T(@"屏幕", @"Screen")]) nm = T(@"屏幕手柄", @"On-screen pad");
        if (nm.length) {
            if (![info[@"name"] isEqualToString:nm]) info[@"name"] = nm;
            c.ip.text = nm;
        } else if (!c.ip.text.length) {
            c.ip.text = [NSString stringWithFormat:@"P%d", badgeNo];   /* 从没见过名字的兜底 */
        }
        double rtt = [info[@"rtt"] doubleValue];
        int lostN = [info[@"lostN"] intValue];
        NSString *latStr = (rtt > 0) ? (gZh ? [NSString stringWithFormat:@"延时 %.1f ms", rtt]
                                            : [NSString stringWithFormat:@"%.1f ms", rtt])
                                     : (lostN > 6 ? T(@"延时 无应答", @"no reply") : T(@"延时 —", @"—"));
        if (online) {
            c.meta.text = gZh
                ? [NSString stringWithFormat:@"%@在线 · %ld 次变化 · %@",
                   tag.length ? [tag stringByAppendingString:@" · "] : @"",
                   (long)([info[@"n"] longValue] - [info[@"nb"] longValue]), latStr]
                : [NSString stringWithFormat:@"%@online · %ld changes · %@",
                   tag.length ? [tag stringByAppendingString:@" · "] : @"",
                   (long)([info[@"n"] longValue] - [info[@"nb"] longValue]), latStr];
        }
        else
            c.meta.text = gZh
                ? [NSString stringWithFormat:@"%@离线 · 最后 %.0f 秒前 · %ld 次变化 · %@",
                   tag.length ? [tag stringByAppendingString:@" · "] : @"",
                   age, (long)([info[@"n"] longValue] - [info[@"nb"] longValue]), latStr]
                : [NSString stringWithFormat:@"%@offline · %.0fs ago · %ld changes · %@",
                   tag.length ? [tag stringByAppendingString:@" · "] : @"",
                   age, (long)([info[@"n"] longValue] - [info[@"nb"] longValue]), latStr];
        [c setHexText:info[@"hex"] pulse:(online && age < 0.4)];
        [c setOnline:online];
        [c setButtons:[info[@"btn"] intValue]];
        [c setDpadX:[info[@"fA"] intValue] y:[info[@"fB"] intValue]];
        [c setStickX:[info[@"lx"] doubleValue] y:[info[@"ly"] doubleValue]];
        [c setTraffic:(info[@"bars"] ?: @[])];
        [c setLatency:rtt online:online];
        NSString *kkey = ip;
        c.onForget = ^{ [self forgetDevice:kkey]; };
        y += 208;
    }
    NSMutableArray *gone = [NSMutableArray array];
    for (NSString *ip in self.cards) {
        if (!gDevices[ip]) [gone addObject:ip];
    }
    for (NSString *ip in gone) {
        [self.cards[ip] removeFromSuperview];
        [self.cards removeObjectForKey:ip];
    }
    /* 卡片总高即内容高；手柄增减时 contentSize 跟着变，否则多出来的卡片滚不到 */
    self.listWrap.contentSize = CGSizeMake(w, y + 8);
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
    listen_on(gLisPort > 0 ? gLisPort : 9009);
}
@end

int main(int argc, char *argv[]) {
    @autoreleasepool {
        NSString *lang = [[NSLocale preferredLanguages] firstObject];
        gZh = [lang.lowercaseString hasPrefix:@"zh"];   /* zh-Hans / zh-Hant / zh 都算中文 */
        return UIApplicationMain(argc, argv, nil, NSStringFromClass([AppDelegate class]));
    }
}


