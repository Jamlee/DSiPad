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

/* The identity line in the top bar: market name plus OS version ("iPad mini 2 · iOS 12.5.8").
   The identifier iPad4,4 means nothing to a user; the model name is what they recognise. */
static NSString *RDDeviceLabel(void) {
    struct utsname u;
    const char *ident = (uname(&u) == 0 && u.machine[0]) ? u.machine : "";
    const char *name = rd_device_name(ident);
    NSString *ver = [[UIDevice currentDevice] systemVersion] ?: @"?";
    /* From 13 on the iPad OS is called iPadOS while the version number stays 13/14…; the label
       splits on that */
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

/* ---------- shared state ---------- */
static NSMutableDictionary *gDevices;
/* Android phone IPs that have checked in: the device table is keyed by pad, so it is empty while no
   pad is attached, but a theme change still needs to know which phone to send to */
static NSMutableSet *gPhoneIPs;
static void writeStateJSON(void);   /* the receive thread writes the probe too; forward-declared */
/* Pads that stopped sending and whose card is gone: name and port only, so the same pad shows its
   real name again on reconnect without waiting for the next NAME packet, and no offline card is
   left behind for it */
static NSMutableDictionary *gGone;
static NSMutableArray *gLog;
/* View-layer probe: which skin the screen was actually painted with, and how many cards are grey.
   The model (theme/devices) says what should be; these two say what is on the screen now — when
   they disagree the probe goes red first, not the user's screenshot. */
static NSString *gPaintedTheme;
static NSMutableSet *gGreyCards;
static NSString *gLastHex;
/* The MODE-key target mirrored from the phone: which app the guide key opens. Defaults to
   RetroArch until a TARGET packet lands; the card hint and the guide label both follow it. */
static NSString *gOpenTarget = @"retroarch";

static NSString *targetDisplayName(void) {
    return [gOpenTarget isEqualToString:@"ppsspp"] ? @"PPSSPP" : @"RetroArch";
}

/* The chosen guide-key target survives a restart the same way the language does: a plain text
   file in Documents, because NSUserDefaults does not persist on this machine. An inbound TARGET
   packet from the phone overrides this local pick. */
static NSString *targetPath(void) {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
    return [docs stringByAppendingPathComponent:@"dsipad.target"];
}
static NSString *targetLoad(void) {
    NSString *s = [NSString stringWithContentsOfFile:targetPath() encoding:NSUTF8StringEncoding error:NULL];
    s = [s stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    return ([s isEqualToString:@"ppsspp"] || [s isEqualToString:@"retroarch"]) ? s : @"retroarch";
}
static void targetSave(NSString *t) {
    [t writeToFile:targetPath() atomically:YES encoding:NSUTF8StringEncoding error:NULL];
}

/* UI language: auto follows the system, zh / en forced by the settings page. T(zh, en) returns
   both versions inline. */
static NSString *gLangMode = @"auto";
static BOOL gZh = YES;
static BOOL langIsZh(NSString *mode) {
    NSString *l = [[NSLocale preferredLanguages] firstObject] ?: @"en";
    return DSIZhForMode(mode, l);
}
/* NSUserDefaults does not persist on this machine (sandbox directory permissions), so the language
   setting is also written as plain text into Documents; both are read, the file wins, and a
   reinstall does not lose the setting */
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

/* ---------------- narrow snapshot: receive thread -> UI ----------------
   No longer dispatch 60 pps of packets to the main thread packet by packet: the receive thread
   only writes this plain C data and the UI takes it in one go on a 0.12 s timer. One writer, and
   the reader uses a seqlock against tearing. */
typedef struct {
    volatile unsigned long long seq;
    int  used;
    int  padNo, btn, fA, fB, sport, port, plen;
    char src;
    double ax, ay, rx, ry, l2, r2;
    long n;              /* running count of changes, heartbeats excluded */
    long bucket;         /* 3-second bucket index */
    long bucketBytes;    /* bytes counted in this bucket */
    int  lb, lfa, lfb, lax, lay, lrx, lry, ll2, lr2;   /* previous state, used to detect a change */
    int  firstDone;      /* the first packet is only a baseline and draws no bar */
    long long lastMs;    /* arrival time of this packet in ms; the UI derives "how long ago" */
    char ip[48];
    char hex[80];
    char name[56];       /* the pad's real name passed through by Android, e.g. "Microsoft X-Box 360 pad" */
    char did[64];        /* stable device id (Android's uniq, otherwise the name, or name#2) */
    int  hasId;
    unsigned long long lastSeenSeq;  /* which seq the UI has handled: no new packet, no rework */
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
                      double ax, double ay, double rx, double ry, double l2, double r2,
                      const char *ip, int sport, int port,
                      int plen, const char *hexc)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    int aq = q1000(ax), bq = q1000(ay), rq = q1000(rx), sq = q1000(ry);
    int tq = q1000(l2), uq = q1000(r2);
    long bk = (long)(time(NULL) / 3);

    s->seq++;
    if (!s->used) {
        s->used = 1;
        s->n = 0;
        s->bucket = bk;
        s->bucketBytes = 0;
        s->lb = -999; s->lfa = -999; s->lfb = -999;
        s->lax = -999999; s->lay = -999999;
        s->lrx = -999999; s->lry = -999999; s->ll2 = -999999; s->lr2 = -999999;
        s->firstDone = 0;
    }
    if (bk != s->bucket) { s->bucket = bk; s->bucketBytes = 0; }

    int changed = (btn != s->lb || fA != s->lfa || fB != s->lfb ||
                   aq != s->lax || bq != s->lay ||
                   rq != s->lrx || sq != s->lry || tq != s->ll2 || uq != s->lr2);
    if (changed) {
        s->n++;
        s->lb = btn; s->lfa = fA; s->lfb = fB; s->lax = aq; s->lay = bq;
        s->lrx = rq; s->lry = sq; s->ll2 = tq; s->lr2 = uq;
        /* Only a real state change counts bytes: a 30 Hz heartbeat must not fill the bar.
           The first packet is a baseline only, otherwise the bar is full from the moment it
           starts */
        if (s->firstDone) s->bucketBytes += plen;
        else s->firstDone = 1;
    }

    s->padNo = padNo; s->src = src;
    s->btn = btn; s->fA = fA; s->fB = fB;
    s->ax = ax; s->ay = ay; s->rx = rx; s->ry = ry; s->l2 = l2; s->r2 = r2;
    s->sport = sport; s->port = port; s->plen = plen;
    {   struct timespec ts;
        clock_gettime(CLOCK_REALTIME, &ts);
        s->lastMs = (long long)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000; }
    snprintf(s->ip, sizeof(s->ip), "%s", ip);
    snprintf(s->hex, sizeof(s->hex), "%s", hexc);
    s->seq++;
    gSnapAny = 1;
}

/* The name is low-rate information (Android sends a NAME packet every 2 s), so it travels apart
   and is not stuffed into the 30 Hz data packet */
static void snap_name(int padNo, char src, const char *nm)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    s->seq++;
    snprintf(s->name, sizeof(s->name), "%s", nm ? nm : "");
    s->seq++;
}

/* Device id: Android sends one ID packet right after NAME; low rate, small, id only */
static void snap_id(int padNo, char src, const char *id)
{
    DsSnap *s = &gSnap[snap_idx(padNo, src)];
    s->seq++;
    snprintf(s->did, sizeof(s->did), "%s", id ? id : "");
    s->hasId = s->did[0] ? 1 : 0;
    s->seq++;
}

/* Fire and forget: send one one-shot command to the phone's 9000 port (only FORGET so far) and
   never wait for a reply */static void udp_send_once(NSString *ip, int port, NSString *msg)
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

/* Once a skin is chosen here, THEME goes to every Android end that has reported an IP; when not a
   single one went out, say why — otherwise it shows up as "the iPad changed, the phone did not"
   and there is nothing left to do but guess */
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

/* Dispatch of one incoming pad-report packet. */
/* Android sends "THEME <key>" after a theme change; the implementation sits at the end of the file
   because it needs PadVC */
static void applyRemoteTheme(NSString *key);
/* Android asks for the current skin when it returns to the foreground; implemented after RDTheme */
static NSString *currentThemeKey(void);

/* Android clears a slot (「P空」 on screen) or moves it and says `GONE <port>`: no packet will
   arrive on that port again, so the card has to go with it — otherwise the screen keeps a ghost
   pad that still animates while nobody controls it (that is how older versions behaved: the phone
   said P空 and the iPad card stayed lit, so the user believed a pad was still connected).
   Dropping the device-table entry is not enough: the 8 fps pump rebuilds the card from the receive
   snapshot, so the snapshot is cleared too.
   seq is left alone here (it is the parity lock between the receive thread and the UI thread);
   only lastSeenSeq is aligned with the current value. */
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
    /* the daemon adds a "@<real source IP>#" prefix when mirroring; strip it and parse the rest
       with the normal protocol */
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
        BOOL dev = [cmd isEqualToString:@"DSIPAD|DEV"] || isPkt;
        dispatch_async(dispatch_get_main_queue(), ^{
            if (dev) {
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

    /* The receive thread only writes the C snapshot: no NSString, no dictionaries, no dispatch to
       the main thread. All 60 pps are consumed off the main thread and the UI takes them in one
       go on a 0.12 s timer. */
    int sport = ntohs(from.sin_port);
    /* The pad's real name passed through by Android: low rate, small, name only — it changes
       neither the bar nor liveness.
       Format NAME <pad> <K|V> <name>, K = physical, V = on-screen virtual pad */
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
    /* Stable device id: Android sends one ID <pad> <K|V> <id> packet right after NAME.
       From here on cards merge by id, not by port — a port change or a replug is still the same
       card */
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
                /* A device id is logged the first time it is seen: when a card is still named
                   after the port, this line separates "Android sent no id" from "the UI ignored
                   it" */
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
    /* Android cleared this slot (「P空」): no more packets on it, so the card goes too.
       Slot numbers are 0-based, the same numbering as padNo in gDevices */
    if (strncmp(buf, "GONE ", 5) == 0) {
        int gone = atoi(buf + 5);
        dispatch_async(dispatch_get_main_queue(), ^{
            dropPortNow(gone);
        });
        return;
    }
    /* Android deleted the record of this pad: drop the card on the iPad as well, so neither side
       keeps a shadow */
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
    /* Android announces that this slot moved: the old card is dropped on a port change without
       waiting for the 3 s offline decision. The tail is the device id (new) or the name (old).
       Card keys are K:<id> and unrelated to the port, so this mainly clears historical leftovers
       (old keys pad%dK, and old cards that used the name as id) */
    if (strncmp(buf, "MOVED ", 6) == 0) {
        int a = -1, b = -1, used = 0;
        char sc = 'K';
        int got = sscanf(buf, "MOVED %d %d %c %n", &a, &b, &sc, &used);
        if (got < 2 || a < 0 || a >= 8) return;
        if (got >= 3 && sc == 'V') return;      /* a screen pad keeps its identity, a move is not a new card */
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
            /* Only the old port-named cards are cleaned up here: pad0K and the like. The K:<id> card is
               independent of the port, and deleting it on a move would only have the next data
               packet rebuild it — which reads as "switching P makes a new pad" */
            [keys addObject:[NSString stringWithFormat:@"pad%dK", a]];
            if (rid && ![rid hasPrefix:@"K:"]) [keys addObject:rid];   /* very old builds: the key was the name */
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
    /* Android checking in exists for one reason: after an iPad restart the device table is empty, and
       without a single data packet there is no way to know where the phone is — a theme change
       would only log 「THEME not sent: no device IP yet」. Whoever checks in, its IP is
       remembered */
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
                /* Send the current skin on check-in: after a restart the theme push can land before
                   the check-in and go unheard */
                NSString *k = currentThemeKey();
                if (k.length) udp_send_once(ip, PORT_DATA, [NSString stringWithFormat:@"%s%@", TOK_THEME, k]);
            });
        }
        return;
    }
    /* Both ends share one set of skins: when the other side changes theme it reports the key */
    if (strncmp(buf, TOK_THEMEQ, 6) == 0) {
        /* Android just came back from the background: the THEME it missed is not resent, so the
           current one is handed to it here */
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
    /* The phone mirrors the chosen MODE-key target here: the card hint and the guide label follow
       it. Unknown values fall back to RetroArch instead of being rendered as-is. */
    if (strncmp(buf, "TARGET ", 7) == 0) {
        char tb[24];
        snprintf(tb, sizeof(tb), "%s", buf + 7);
        size_t l = strlen(tb);
        while (l > 0 && (tb[l - 1] == '\r' || tb[l - 1] == '\n' || tb[l - 1] == ' ')) tb[--l] = 0;
        NSString *t = tb[0] ? [NSString stringWithUTF8String:tb] : nil;
        dispatch_async(dispatch_get_main_queue(), ^{
            gOpenTarget = ([t isEqualToString:@"ppsspp"] || [t isEqualToString:@"retroarch"])
                    ? t : @"retroarch";
            [[NSNotificationCenter defaultCenter] postNotificationName:@"DsiPadUpdate" object:nil];
        });
        return;
    }
    /* PS / XBOX key edge: toggle the target chooser. UI state only; the daemon does not forward MODE. */
    if (strcmp(buf, TOK_MODE) == 0) {
        dispatch_async(dispatch_get_main_queue(), ^{
            [[NSNotificationCenter defaultCenter] postNotificationName:@"DsiPadOpenChooser" object:nil];
        });
        return;
    }
    if (strncmp(buf, "DS4P ", 5) != 0) return;   /* other packets build no card (the daemon mirrors all traffic) */

    int padNo = 0, btn = 0, fA = 0, fB = 0;
    double ax = 0, ay = 0, rx = 0, ry = 0, l2 = 0, r2 = 0;
    char src = 0;
    size_t blen = strlen(buf);
    /* The packet may end in \r\n (different send paths on Android): trim the whitespace first and
       only then read the source marker, otherwise src cannot be told and the card badge falls back
       to "P1" with the physical/screen part lost */
    while (blen > 0 && (buf[blen - 1] == '\n' || buf[blen - 1] == '\r' ||
                        buf[blen - 1] == ' ' || buf[blen - 1] == '\t')) blen--;
    if (blen > 0 && (buf[blen - 1] == 'K' || buf[blen - 1] == 'V')) src = buf[blen - 1];
    /* Frame: DS4P port seq bits lx ly rx ry l2 r2 hatX hatY [K|V]. The right stick and trigger
       travel with the frame so the card can mirror them; the daemon injection keeps its own copy. */
    sscanf(buf, "DS4P %d %*ld %x %lf %lf %lf %lf %lf %lf %d %d",
           &padNo, &btn, &ax, &ay, &rx, &ry, &l2, &r2, &fA, &fB);

    char hexc[80];
    int hn = 0;
    hexc[0] = 0;
    for (int i = 0; i < n && i < 16 && hn < (int)sizeof(hexc) - 4; i++)
        hn += snprintf(hexc + hn, sizeof(hexc) - hn, "%02X ", (unsigned char)buf[i]);

    /* Did the screen-pad (V) packet reach the app: the first three always, then one line every 300
       packets (~10 s). The iPad cannot be screenshotted, so when "the card did not show up" this
       counter rising is the only evidence */
    if (src == 'V') {
        static long vIn = 0;
        if (vIn < 3 || (vIn % 300) == 0)
            logLine([NSString stringWithFormat:@"V packet #%ld padNo=%d %zuB", vIn + 1, padNo, (size_t)n]);
        vIn++;
    }

    snap_push(padNo, src, btn, fA, fB, ax, ay, rx, ry, l2, r2, ip, sport, port, (int)n, hexc);
}


/* Measure RTT against the Android pad port every 0.5 s, only to draw the latency number on the
   card.
   Only devices that are still online are probed: an offline cell is not probed, a quiet device
   deserves to be left alone.
   Not every sample is logged (two lines a second is pure noise); only a real link drop or
   recovery gets a line. */
static volatile int gProbeGen = 0;   /* +1 per start; an old thread sees the change and leaves */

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
                    /* Probe only the live slots: a card already goes offline after 3 s without a packet,
                       and firing a PING into an offline cell every 0.5 s is wasted power and wasted
                       log space. A device that starts sending again comes back online by itself,
                       so the probe does not need to watch it */
                    NSDate *last = gDevices[k][@"last"];
                    if (last && [now timeIntervalSinceDate:last] >= 3.0) continue;
                    [set addObject:ip];
                }
                liveN = set.count;
                ips = [set allObjects];
            });
            if (liveN == 0) {   /* all offline: sleep through this round without sending anything */
                [NSThread sleepForTimeInterval:0.5];
                continue;
            }
            for (NSString *ip in ips) {
                struct sockaddr_in a; memset(&a, 0, sizeof(a));
                a.sin_family = AF_INET;
                a.sin_port = htons(PORT_DATA);   /* the probe goes out on the data port, Android answers on the same one */
                inet_pton(AF_INET, ip.UTF8String, &a.sin_addr);
                char junk[256]; struct sockaddr_in jf; socklen_t jl = sizeof(jf);
                while (recvfrom(s, junk, sizeof(junk) - 1, 0, (struct sockaddr *)&jf, &jl) > 0) { }
                NSDate *t0 = [NSDate date];
                sendto(s, "PING", 4, 0, (struct sockaddr *)&a, sizeof(a));
                char rb[128]; struct sockaddr_in from; socklen_t fl = sizeof(from);
                ssize_t rn = recvfrom(s, rb, sizeof(rb) - 1, 0, (struct sockaddr *)&from, &fl);
                double ms = (rn > 0) ? [[NSDate date] timeIntervalSinceDate:t0] * 1000.0 : -1.0;
                /* One probe result every 5 s: when the number does not appear, this separates "no reply came
                   back" from "it came back but was not drawn" */
                {
                    static double lastProbeLog = 0;
                    double nowS = [[NSDate date] timeIntervalSince1970];
                    if (nowS - lastProbeLog > 5) {
                        lastProbeLog = nowS;
                        logLine([NSString stringWithFormat:@"probe %@ -> %@",
                                 ip, ms < 0 ? @"timeout" : [NSString stringWithFormat:@"%.0f ms", ms]]);
                    }
                }

                /* Three seconds (six beats) without a reply counts as down; a single lost beat says nothing —
                   Wi-Fi hiccups are normal */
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
                        if (ms < 0) {   /* on a lost sample keep the last real value, only count the loss */
                            gDevices[k][@"lostN"] = @([gDevices[k][@"lostN"] intValue] + 1);
                            continue;
                        }
                        gDevices[k][@"lostN"] = @0;
                        NSNumber *old = gDevices[k][@"rtt"];
                        /* Exponential smoothing (α=0.3): settles within 2 s instead of waiting for 8 samples */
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

/* The listener this screen currently runs. After iOS suspends the app the old UDP binding stops
   receiving (in the log it is "nothing happens after coming back to the foreground"), so the whole
   thing is rebuilt on foreground return */
static volatile int gLisFd = -1;
static volatile int gLisPort = 0;

static void listen_on(int port) {
    /* Close the old one first: binding the same port twice fails, and the old thread is still
       blocked in recvfrom */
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
            if (gLisFd != s) break;          /* replaced by a newer listener; this thread should retire */
            struct sockaddr_in from; socklen_t fl = sizeof(from);
            memset(&from, 0, sizeof(from));
            ssize_t n = recvfrom(s, buf, sizeof(buf), 0, (struct sockaddr *)&from, &fl);
            if (n < 0) {
                if (gLisFd != s) break;
                usleep(20000);               /* no busy loop: wait for the next beat or for replacement */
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
    /* Device data is received by the background daemon dsipadd (9000), which then mirrors a copy to
       9009 for the UI. DsiPad no longer binds 9000 itself and no longer forwards — a suspend by
       the system therefore cannot stop the pads */
    int ports[] = {PORT_APP};
    for (int i = 0; i < 1; i++) listen_on(ports[i]);
}

/* Opacity of the readability veil over the background art at the top, middle and bottom of the
   screen. The art is blurred first, then washed in the skin's own background colour at these
   stops: weak enough that the colours still come through, strong enough that text drawn straight
   on the art clears WCAG AA (4.5:1) on every skin. Android keeps the same values in Ui.VEIL_ALPHA. */
static const CGFloat kBgVeilA[3] = {0.82, 0.90, 0.96};

/* ---------- skins: every colour comes from here, no literals elsewhere ----------
   Default pink-violet (anime), ink wash (paper and ochre-red), galaxy (deep blue-violet).
   The switch sits at the right of the title bar and the choice is kept in NSUserDefaults, so it
   survives a restart. */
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
/* Glyph and font flavour of the empty state: the period themes use a serif, the rest sans-serif */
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

    /* 1. juuren: 巨人 */
    RDTheme *t1 = [RDTheme new];
    t1.key = @"juuren"; t1.label = @"巨人"; t1.glyph = @"人"; t1.serif = NO; t1.dark = YES; t1.hideBg = NO; t1.bgName = @"bg_juuren.jpg";
    t1.c = @{@"bg": @0x0E1110, @"bg2": @0x141917, @"bg3": @0x0B0E0D,
             @"card": @0x171D1B, @"card2": @0x202824, @"card3": @0x27332C,
             @"text": @0xF2F5F2, @"sub": @0xC0CEC4, @"dim": @0x96A89A, @"dim2": @0x556058,
             @"ink": @0xCFDAD2, @"ink2": @0xC8D4CB,
             @"accent": @0x7FB37A, @"accent2": @0x8FC1E0,
             @"accentDeep": @0x7FB37A, @"accentSoft": @0x1C2A31,
             @"line": @0x2A332E, @"line2": @0x3A473F, @"lineOn": @0x495F4C,
             @"lineBtn": @0x344237, @"onText": @0x0B100E,
             @"barBG": @0x0B0E0D, @"good": @0x6FBF8A, @"warn": @0xE0B256, @"bad": @0xE0604F,
             @"veil1": @0x0E1110, @"veil2": @0x0E1110, @"veil3": @0x0E1110};
    [a addObject:t1];

    /* 2. haizei: 海贼 */
    RDTheme *t2 = [RDTheme new];
    t2.key = @"haizei"; t2.label = @"海贼"; t2.glyph = @"贼"; t2.serif = NO; t2.dark = YES; t2.hideBg = NO; t2.bgName = @"bg_haizei.jpg";
    t2.c = @{@"bg": @0x120E0A, @"bg2": @0x1A140E, @"bg3": @0x0E0B07,
             @"card": @0x1E1710, @"card2": @0x282017, @"card3": @0x33261A,
             @"text": @0xFFF4E4, @"sub": @0xD8C3A4, @"dim": @0xA8957A, @"dim2": @0x615444,
             @"ink": @0xE4D2B7, @"ink2": @0xDECAAE,
             @"accent": @0xF0A03C, @"accent2": @0xFFC86E,
             @"accentDeep": @0xF0A03C, @"accentSoft": @0x33220F,
             @"line": @0x32271B, @"line2": @0x453324, @"lineOn": @0x6B4B29,
             @"lineBtn": @0x49361F, @"onText": @0x1A1208,
             @"barBG": @0x0E0B07, @"good": @0x64C08A, @"warn": @0xF0C040, @"bad": @0xE05540,
             @"veil1": @0x120E0A, @"veil2": @0x120E0A, @"veil3": @0x120E0A};
    [a addObject:t2];

    /* 3. sishen: 死神 */
    RDTheme *t3 = [RDTheme new];
    t3.key = @"sishen"; t3.label = @"死神"; t3.glyph = @"神"; t3.serif = NO; t3.dark = YES; t3.hideBg = NO; t3.bgName = @"bg_sishen.jpg";
    t3.c = @{@"bg": @0x0B0C0F, @"bg2": @0x12141A, @"bg3": @0x08090C,
             @"card": @0x16181E, @"card2": @0x1F222A, @"card3": @0x272B34,
             @"text": @0xF4F5F7, @"sub": @0xC2C7D0, @"dim": @0x8F97A3, @"dim2": @0x50565E,
             @"ink": @0xD1D5DC, @"ink2": @0xCACED6,
             @"accent": @0xE4523F, @"accent2": @0xFF7A5C,
             @"accentDeep": @0xE4523F, @"accentSoft": @0x2B1512,
             @"line": @0x2A2E36, @"line2": @0x3A3F49, @"lineOn": @0x5F4347,
             @"lineBtn": @0x403237, @"onText": @0x0A0B0E,
             @"barBG": @0x08090C, @"good": @0x62C08F, @"warn": @0xE0A24B, @"bad": @0xD9453F,
             @"veil1": @0x0B0C0F, @"veil2": @0x0B0C0F, @"veil3": @0x0B0C0F};
    [a addObject:t3];

    /* 4. longzhu: 龙珠 */
    RDTheme *t4 = [RDTheme new];
    t4.key = @"longzhu"; t4.label = @"龙珠"; t4.glyph = @"珠"; t4.serif = NO; t4.dark = NO; t4.hideBg = NO; t4.bgName = @"bg_longzhu.jpg";
    t4.c = @{@"bg": @0xFDF6EA, @"bg2": @0xF5EBD8, @"bg3": @0xFFFFFA,
             @"card": @0xFFFFFF, @"card2": @0xF4EEE0, @"card3": @0xECE2CE,
             @"text": @0x1A1612, @"sub": @0x4E463B, @"dim": @0x585045, @"dim2": @0xA39F99,
             @"ink": @0x716B62, @"ink2": @0x8C8780,
             @"accent": @0xC8500F, @"accent2": @0x9C3B0E,
             @"accentDeep": @0xC64F0F, @"accentSoft": @0xF6E2C8,
             @"line": @0xE2D8C4, @"line2": @0xD0C4AC, @"lineOn": @0xCEAA89,
             @"lineBtn": @0xDFC8AE, @"onText": @0xFFFFFF,
             @"barBG": @0xFFFFFA, @"good": @0x2E7A57, @"warn": @0x8A5A12, @"bad": @0x9C2B22,
             @"veil1": @0xFDF6EA, @"veil2": @0xFDF6EA, @"veil3": @0xFDF6EA};
    [a addObject:t4];

    /* 5. zhoushu: 咒术 */
    RDTheme *t5 = [RDTheme new];
    t5.key = @"zhoushu"; t5.label = @"咒术"; t5.glyph = @"术"; t5.serif = NO; t5.dark = YES; t5.hideBg = NO; t5.bgName = @"bg_zhoushu.jpg";
    t5.c = @{@"bg": @0x0A0B12, @"bg2": @0x11131C, @"bg3": @0x07080D,
             @"card": @0x151822, @"card2": @0x1D2130, @"card3": @0x252A3B,
             @"text": @0xF2F4FA, @"sub": @0xC3C9DC, @"dim": @0x8E96AD, @"dim2": @0x505464,
             @"ink": @0xD1D6E5, @"ink2": @0xCACFE0,
             @"accent": @0x60D2E8, @"accent2": @0x9AE6F5,
             @"accentDeep": @0x60D2E8, @"accentSoft": @0x12303C,
             @"line": @0x262B3A, @"line2": @0x363D4F, @"lineOn": @0x3F5E71,
             @"lineBtn": @0x2D3F4F, @"onText": @0x071019,
             @"barBG": @0x07080D, @"good": @0x5DCB99, @"warn": @0xE5B45A, @"bad": @0xE0556D,
             @"veil1": @0x0A0B12, @"veil2": @0x0A0B12, @"veil3": @0x0A0B12};
    [a addObject:t5];

    /* 6. lieren: 猎人 */
    RDTheme *t6 = [RDTheme new];
    t6.key = @"lieren"; t6.label = @"猎人"; t6.glyph = @"人"; t6.serif = NO; t6.dark = YES; t6.hideBg = NO; t6.bgName = @"bg_lieren.jpg";
    t6.c = @{@"bg": @0x0B1109, @"bg2": @0x121A11, @"bg3": @0x080D07,
             @"card": @0x162016, @"card2": @0x1F2A1E, @"card3": @0x273427,
             @"text": @0xF3F7EF, @"sub": @0xC8D4C0, @"dim": @0x9AA994, @"dim2": @0x566252,
             @"ink": @0xD5DECE, @"ink2": @0xCED9C7,
             @"accent": @0x7CCB5A, @"accent2": @0xB4E884,
             @"accentDeep": @0x7CCB5A, @"accentSoft": @0x1C3018,
             @"line": @0x2A3524, @"line2": @0x3A4732, @"lineOn": @0x49643B,
             @"lineBtn": @0x34472A, @"onText": @0x0A1208,
             @"barBG": @0x080D07, @"good": @0x68C08A, @"warn": @0xE4B95C, @"bad": @0xE05F4E,
             @"veil1": @0x0B1109, @"veil2": @0x0B1109, @"veil3": @0x0B1109};
    [a addObject:t6];

    /* 7. guimie: 鬼灭 */
    RDTheme *t7 = [RDTheme new];
    t7.key = @"guimie"; t7.label = @"鬼灭"; t7.glyph = @"灭"; t7.serif = NO; t7.dark = YES; t7.hideBg = NO; t7.bgName = @"bg_guimie.jpg";
    t7.c = @{@"bg": @0x120D09, @"bg2": @0x16100B, @"bg3": @0x0E0A07,
             @"card": @0x1D1610, @"card2": @0x292017, @"card3": @0x362213,
             @"text": @0xFFFFFF, @"sub": @0xE6D8C5, @"dim": @0xC7B095, @"dim2": @0x6E6050,
             @"ink": @0xEEE4D6, @"ink2": @0xEADECE,
             @"accent": @0xFF9F4D, @"accent2": @0xFFC25C,
             @"accentDeep": @0xFF9F4D, @"accentSoft": @0x422714,
             @"line": @0x4D3623, @"line2": @0x915022, @"lineOn": @0xA9612B,
             @"lineBtn": @0x624328, @"onText": @0x120B06,
             @"barBG": @0x0E0A07, @"good": @0x38A169, @"warn": @0xFFD277, @"bad": @0xF87171,
             @"veil1": @0x120D09, @"veil2": @0x120D09, @"veil3": @0x120D09};
    [a addObject:t7];

    /* 8. guimie_giyu: 义勇 */
    RDTheme *t8 = [RDTheme new];
    t8.key = @"guimie_giyu"; t8.label = @"义勇"; t8.glyph = @"勇"; t8.serif = NO; t8.dark = YES; t8.hideBg = NO; t8.bgName = @"bg_guimie_giyu.jpg";
    t8.c = @{@"bg": @0x0A111A, @"bg2": @0x0D1622, @"bg3": @0x080E16,
             @"card": @0x121F2E, @"card2": @0x1A2D42, @"card3": @0x19334D,
             @"text": @0xFFFFFF, @"sub": @0xCDE0F0, @"dim": @0x92B3CC, @"dim2": @0x506477,
             @"ink": @0xDCE9F4, @"ink2": @0xD4E5F2,
             @"accent": @0x6BCBFF, @"accent2": @0x8CDDFF,
             @"accentDeep": @0x6BCBFF, @"accentSoft": @0x1A3C5C,
             @"line": @0x294D6E, @"line2": @0x3373A6, @"lineOn": @0x3F86BA,
             @"lineBtn": @0x315C7F, @"onText": @0x071019,
             @"barBG": @0x080E16, @"good": @0x38BDF8, @"warn": @0x6EE7B7, @"bad": @0xF87171,
             @"veil1": @0x0A111A, @"veil2": @0x0A111A, @"veil3": @0x0A111A};
    [a addObject:t8];

    /* 9. guimie_yiye: 义夜 */
    RDTheme *t9 = [RDTheme new];
    t9.key = @"guimie_yiye"; t9.label = @"义夜"; t9.glyph = @"夜"; t9.serif = NO; t9.dark = YES; t9.hideBg = NO; t9.bgName = @"bg_guimie_yiye.jpg";
    t9.c = @{@"bg": @0x0B0F17, @"bg2": @0x0E131D, @"bg3": @0x090C13,
             @"card": @0x131B28, @"card2": @0x1B2638, @"card3": @0x2B1921,
             @"text": @0xFFFFFF, @"sub": @0xCEDAEB, @"dim": @0x8896AB, @"dim2": @0x4B5464,
             @"ink": @0xDDE5F1, @"ink2": @0xD5E0EE,
             @"accent": @0x55CBFF, @"accent2": @0x70DCFF,
             @"accentDeep": @0x55CBFF, @"accentSoft": @0x173252,
             @"line": @0x2A415E, @"line2": @0x3273AB, @"lineOn": @0x3A86BD,
             @"lineBtn": @0x2F5271, @"onText": @0x06101A,
             @"barBG": @0x090C13, @"good": @0xE14B4B, @"warn": @0xF59E0B, @"bad": @0x34D399,
             @"veil1": @0x0B0F17, @"veil2": @0x0B0F17, @"veil3": @0x0B0F17};
    [a addObject:t9];

    /* 10. guimie_wuyi: 无一 */
    RDTheme *t10 = [RDTheme new];
    t10.key = @"guimie_wuyi"; t10.label = @"无一"; t10.glyph = @"一"; t10.serif = NO; t10.dark = YES; t10.hideBg = NO; t10.bgName = @"bg_guimie_wuyi.jpg";
    t10.c = @{@"bg": @0x091317, @"bg2": @0x0C181D, @"bg3": @0x070F13,
             @"card": @0x112228, @"card2": @0x1A333B, @"card3": @0x183942,
             @"text": @0xFFFFFF, @"sub": @0xCDE5EA, @"dim": @0x8EBAC2, @"dim2": @0x4D6970,
             @"ink": @0xDCEDF0, @"ink2": @0xD4E9ED,
             @"accent": @0x87EEF7, @"accent2": @0xA8F5FF,
             @"accentDeep": @0x87EEF7, @"accentSoft": @0x1A4650,
             @"line": @0x295863, @"line2": @0x308391, @"lineOn": @0x439BA7,
             @"lineBtn": @0x346A75, @"onText": @0x071216,
             @"barBG": @0x070F13, @"good": @0x2DD4BF, @"warn": @0x60A5FA, @"bad": @0xFBBF24,
             @"veil1": @0x091317, @"veil2": @0x091317, @"veil3": @0x091317};
    [a addObject:t10];

    /* 11. guimie_dieren: 蝶忍 */
    RDTheme *t11 = [RDTheme new];
    t11.key = @"guimie_dieren"; t11.label = @"蝶忍"; t11.glyph = @"忍"; t11.serif = NO; t11.dark = YES; t11.hideBg = NO; t11.bgName = @"bg_guimie_dieren.jpg";
    t11.c = @{@"bg": @0x100C18, @"bg2": @0x140F1F, @"bg3": @0x0D0914,
             @"card": @0x1B1429, @"card2": @0x261C3B, @"card3": @0x33234F,
             @"text": @0xFFFFFF, @"sub": @0xDFD2F2, @"dim": @0xBAA3D4, @"dim2": @0x67597A,
             @"ink": @0xE9E0F6, @"ink2": @0xE4D9F4,
             @"accent": @0xD1ABFF, @"accent2": @0xE0C4FF,
             @"accentDeep": @0xD1ABFF, @"accentSoft": @0x3B275C,
             @"line": @0x4C3570, @"line2": @0x794DB5, @"lineOn": @0x8C62C5,
             @"lineBtn": @0x5C4381, @"onText": @0x0F091A,
             @"barBG": @0x0D0914, @"good": @0xF472B6, @"warn": @0x38BDF8, @"bad": @0x34D399,
             @"veil1": @0x100C18, @"veil2": @0x100C18, @"veil3": @0x100C18};
    [a addObject:t11];

    /* 12. guimie_shanyi: 善逸 */
    RDTheme *t12 = [RDTheme new];
    t12.key = @"guimie_shanyi"; t12.label = @"善逸"; t12.glyph = @"逸"; t12.serif = NO; t12.dark = YES; t12.hideBg = NO; t12.bgName = @"bg_guimie_shanyi.jpg";
    t12.c = @{@"bg": @0x121008, @"bg2": @0x17140A, @"bg3": @0x0E0C06,
             @"card": @0x1F1A0D, @"card2": @0x2B2413, @"card3": @0x382C12,
             @"text": @0xFFFFFF, @"sub": @0xE8DFC2, @"dim": @0xC9BA8E, @"dim2": @0x70674C,
             @"ink": @0xEFE9D4, @"ink2": @0xEBE4CB,
             @"accent": @0xFFE066, @"accent2": @0xFFEB8A,
             @"accentDeep": @0xFFE066, @"accentSoft": @0x473712,
             @"line": @0x54431C, @"line2": @0x91701D, @"lineOn": @0xA9892D,
             @"lineBtn": @0x695625, @"onText": @0x120E05,
             @"barBG": @0x0E0C06, @"good": @0xF59E0B, @"warn": @0x38BDF8, @"bad": @0xFB7185,
             @"veil1": @0x121008, @"veil2": @0x121008, @"veil3": @0x121008};
    [a addObject:t12];

    /* 13. huoying: 火影 */
    RDTheme *t13 = [RDTheme new];
    t13.key = @"huoying"; t13.label = @"火影"; t13.glyph = @"影"; t13.serif = NO; t13.dark = YES; t13.hideBg = NO; t13.bgName = @"bg_huoying.jpg";
    t13.c = @{@"bg": @0x120F0C, @"bg2": @0x1E1813, @"bg3": @0x16120E,
             @"card": @0x1A1511, @"card2": @0x241C15, @"card3": @0x2C221A,
             @"text": @0xF6EEE4, @"sub": @0xC6B4A2, @"dim": @0x9E8D7C, @"dim2": @0x5E5248,
             @"ink": @0xD4C5B6, @"ink2": @0xCDBDAC,
             @"accent": @0xF07A28, @"accent2": @0xF2C14E,
             @"accentDeep": @0xF07A28, @"accentSoft": @0x33231A,
             @"line": @0x3A2C21, @"line2": @0x49382A, @"lineOn": @0x6E472A,
             @"lineBtn": @0x503522, @"onText": @0x1A1208,
             @"barBG": @0x16120E, @"good": @0x6BC98A, @"warn": @0xE8B33C, @"bad": @0xD8443C,
             @"veil1": @0x120F0C, @"veil2": @0x120F0C, @"veil3": @0x120F0C};
    [a addObject:t13];

    /* 14. jojo: 乔乔 */
    RDTheme *t14 = [RDTheme new];
    t14.key = @"jojo"; t14.label = @"乔乔"; t14.glyph = @"乔"; t14.serif = NO; t14.dark = YES; t14.hideBg = NO; t14.bgName = @"bg_jojo.jpg";
    t14.c = @{@"bg": @0x120A1C, @"bg2": @0x1E1030, @"bg3": @0x150C22,
             @"card": @0x1A0F29, @"card2": @0x241537, @"card3": @0x2C1B42,
             @"text": @0xF4EBF8, @"sub": @0xC4ACD2, @"dim": @0x9E86AC, @"dim2": @0x5E4B6E,
             @"ink": @0xD2BFDD, @"ink2": @0xCBB5D8,
             @"accent": @0xB45CF0, @"accent2": @0xE4B23C,
             @"accentDeep": @0xB45CF0, @"accentSoft": @0x2B1742,
             @"line": @0x3A2450, @"line2": @0x4A2F63, @"lineOn": @0x613982,
             @"lineBtn": @0x492B63, @"onText": @0x120A1C,
             @"barBG": @0x150C22, @"good": @0x58D6A8, @"warn": @0xE4B23C, @"bad": @0xE0405A,
             @"veil1": @0x120A1C, @"veil2": @0x120A1C, @"veil3": @0x120A1C};
    [a addObject:t14];

    /* 15. xianni: 仙逆 */
    RDTheme *t15 = [RDTheme new];
    t15.key = @"xianni"; t15.label = @"仙逆"; t15.glyph = @"逆"; t15.serif = YES; t15.dark = NO; t15.hideBg = NO; t15.bgName = @"bg_xianni.jpg";
    t15.c = @{@"bg": @0xF4F5F7, @"bg2": @0xE8EAEF, @"bg3": @0xFAFAFB,
             @"card": @0xFFFFFF, @"card2": @0xF2F3F6, @"card3": @0xE9EBF0,
             @"text": @0x14161A, @"sub": @0x474C55, @"dim": @0x5A6068, @"dim2": @0xA4A8AC,
             @"ink": @0x6C7077, @"ink2": @0x878B90,
             @"accent": @0x1F2A44, @"accent2": @0x9E2B22,
             @"accentDeep": @0x1F2A44, @"accentSoft": @0xE4E6EB,
             @"line": @0xD2D6DD, @"line2": @0xC0C5CE, @"lineOn": @0x9DA3B0,
             @"lineBtn": @0xBDC1CB, @"onText": @0xFFFFFF,
             @"barBG": @0xFAFAFB, @"good": @0x2E7A5A, @"warn": @0x8A6420, @"bad": @0x96261F,
             @"veil1": @0xF4F5F7, @"veil2": @0xF4F5F7, @"veil3": @0xF4F5F7};
    [a addObject:t15];

    /* 16. mushenji: 牧神 */
    RDTheme *t16 = [RDTheme new];
    t16.key = @"mushenji"; t16.label = @"牧神"; t16.glyph = @"神"; t16.serif = YES; t16.dark = YES; t16.hideBg = NO; t16.bgName = @"bg_mushenji.jpg";
    t16.c = @{@"bg": @0x14120B, @"bg2": @0x201C12, @"bg3": @0x181509,
             @"card": @0x1B170F, @"card2": @0x262014, @"card3": @0x2E2718,
             @"text": @0xF2EADA, @"sub": @0xC0B49A, @"dim": @0x9C917A, @"dim2": @0x5E5646,
             @"ink": @0xCFC4AD, @"ink2": @0xC8BCA4,
             @"accent": @0xB98A3E, @"accent2": @0x6FA88F,
             @"accentDeep": @0xB98A3E, @"accentSoft": @0x2E2515,
             @"line": @0x3A3223, @"line2": @0x4A4030, @"lineOn": @0x625033,
             @"lineBtn": @0x493D26, @"onText": @0x14120B,
             @"barBG": @0x181509, @"good": @0x68C08C, @"warn": @0xD6A94A, @"bad": @0xD0483C,
             @"veil1": @0x14120B, @"veil2": @0x14120B, @"veil3": @0x14120B};
    [a addObject:t16];

    /* 17. fanren: 凡人 */
    RDTheme *t17 = [RDTheme new];
    t17.key = @"fanren"; t17.label = @"凡人"; t17.glyph = @"人"; t17.serif = YES; t17.dark = YES; t17.hideBg = NO; t17.bgName = @"bg_fanren.jpg";
    t17.c = @{@"bg": @0x0A0F0C, @"bg2": @0x131A15, @"bg3": @0x0D140F,
             @"card": @0x101812, @"card2": @0x17211B, @"card3": @0x1E2A22,
             @"text": @0xEAF2E8, @"sub": @0xAEC0AE, @"dim": @0x8FA48F, @"dim2": @0x515F52,
             @"ink": @0xC0CFBF, @"ink2": @0xB7C8B7,
             @"accent": @0x63B06A, @"accent2": @0xC9A85C,
             @"accentDeep": @0x63B06A, @"accentSoft": @0x1B2A1D,
             @"line": @0x212F24, @"line2": @0x2C3E30, @"lineOn": @0x38573D,
             @"lineBtn": @0x293E2C, @"onText": @0x060C08,
             @"barBG": @0x0D140F, @"good": @0x6BC98A, @"warn": @0xC9A85C, @"bad": @0xD0483C,
             @"veil1": @0x0A0F0C, @"veil2": @0x0A0F0C, @"veil3": @0x0A0F0C};
    [a addObject:t17];

    /* 18. default: pink-violet */
    RDTheme *t18 = [RDTheme new];
    t18.key = @"default"; t18.label = @"默认"; t18.glyph = @"柄"; t18.dark = NO; t18.hideBg = NO; t18.bgName = @"bg.jpg";
    t18.c = @{@"bg": @0xFBEFFF, @"bg2": @0xEDE6FE, @"bg3": @0xFBF3FF,
             @"card": @0xFFFFFF, @"card2": @0xF3EBFB, @"card3": @0xF0E6FB,
             @"text": @0x3B2E4F, @"sub": @0x74658D, @"dim": @0xA99BBE, @"dim2": @0xC9BFD6,
             @"ink": @0x6B5B80, @"ink2": @0x7C6C92,
             @"accent": @0xFF8FBE, @"accent2": @0xA98CFF,
             @"accentDeep": @0xE0559B, @"accentSoft": @0xFFCFE4,
             @"line": @0xE3D2F6, @"line2": @0xD8C3F0, @"lineOn": @0xF3C9DE,
             @"lineBtn": @0xFFD3E6, @"onText": @0xFFFFFF,
             @"barBG": @0xF8F2FF, @"good": @0x35C8A0, @"warn": @0xD9A21B, @"bad": @0xD2453F,
             @"veil1": @0xFFFFFF, @"veil2": @0xFFFFFF, @"veil3": @0xFFFFFF};
    [a addObject:t18];

    /* 19. ink wash: paper ground, ink text, cinnabar dots, pine-soot green. The illustration is off, since only whitespace reads as paper */
    RDTheme *t19 = [RDTheme new];
    t19.key = @"ink"; t19.label = @"水墨"; t19.glyph = @"墨"; t19.serif = YES; t19.dark = NO; t19.hideBg = NO; t19.bgName = @"bg_ink.jpg";
    t19.c = @{@"bg": @0xF3EEE4, @"bg2": @0xE5DBCB, @"bg3": @0xF8F4EC,
             @"card": @0xFCFAF4, @"card2": @0xEFE8DA, @"card3": @0xE8DFCE,
             @"text": @0x211E19, @"sub": @0x5E564A, @"dim": @0x938A7B, @"dim2": @0xC2B8A5,
             @"ink": @0x4A4237, @"ink2": @0x6A6152,
             @"accent": @0xA63B2A, @"accent2": @0x35564B,
             @"accentDeep": @0x7C2A1E, @"accentSoft": @0xDCC8B4,
             @"line": @0xD8CCB8, @"line2": @0xC6B8A0, @"lineOn": @0xCBB098,
             @"lineBtn": @0xD1BDA5, @"onText": @0xFCFAF4,
             @"barBG": @0xEEE6D8, @"good": @0x4E7A57, @"warn": @0xB5852F, @"bad": @0x9C3A2C,
             @"veil1": @0xF3EEE4, @"veil2": @0xF3EEE4, @"veil3": @0xF3EEE4};
    [a addObject:t19];

    /* 20. galaxy: deep-space ground, star blue and violet glow, the illustration dimmed into a nebula */
    RDTheme *t20 = [RDTheme new];
    t20.key = @"galaxy"; t20.label = @"星河"; t20.glyph = @"星"; t20.dark = YES; t20.hideBg = NO; t20.bgName = @"bg_galaxy.jpg";
    t20.c = @{@"bg": @0x0B1020, @"bg2": @0x1A2244, @"bg3": @0x121A33,
             @"card": @0x161E38, @"card2": @0x1E2745, @"card3": @0x222C4E,
             @"text": @0xE6ECFF, @"sub": @0x93A0C8, @"dim": @0x6B789E, @"dim2": @0x404B70,
             @"ink": @0xA8B6E0, @"ink2": @0x8E9CC6,
             @"accent": @0x5C8DFF, @"accent2": @0xB47CFF,
             @"accentDeep": @0x3E63C8, @"accentSoft": @0x2A3C68,
             @"line": @0x2A3358, @"line2": @0x333E6A, @"lineOn": @0x3A4775,
             @"lineBtn": @0x39456F, @"onText": @0xFFFFFF,
             @"barBG": @0x111A32, @"good": @0x4FE0C0, @"warn": @0xE0B14A, @"bad": @0xE05A50,
             @"veil1": @0x0B1020, @"veil2": @0x0B1020, @"veil3": @0x0B1020};
    [a addObject:t20];

    /* 21. abyss: black hills under a thin moon, cold blue light, dark */
    RDTheme *t21 = [RDTheme new];
    t21.key = @"abyss"; t21.label = @"大墟"; t21.glyph = @"墟"; t21.serif = YES; t21.dark = YES; t21.hideBg = NO; t21.bgName = @"bg_abyss.jpg";
    t21.c = @{@"bg": @0x0C1220, @"bg2": @0x161F30, @"bg3": @0x111A29,
             @"card": @0x141C2C, @"card2": @0x1B2436, @"card3": @0x212B40,
             @"text": @0xDCE6F5, @"sub": @0x94A3BC, @"dim": @0x6B7A94, @"dim2": @0x3E4A61,
             @"ink": @0xA9B8D2, @"ink2": @0x8C9CB8,
             @"accent": @0xE8823C, @"accent2": @0x4E7FC8,
             @"accentDeep": @0xB05F26, @"accentSoft": @0x2C3448,
             @"line": @0x29334A, @"line2": @0x33405A, @"lineOn": @0x3B4A66,
             @"lineBtn": @0x2F3B54, @"onText": @0xFFFFFF,
             @"barBG": @0x101828, @"good": @0x4FE0C0, @"warn": @0xE0B14A, @"bad": @0xE05A50,
             @"veil1": @0x0C1220, @"veil2": @0x0C1220, @"veil3": @0x0C1220};
    [a addObject:t21];

    /* 22. blood sect: dark red sky, blood moon and sigils, dark */
    RDTheme *t22 = [RDTheme new];
    t22.key = @"blood"; t22.label = @"天魔"; t22.glyph = @"魔"; t22.serif = YES; t22.dark = YES; t22.hideBg = NO; t22.bgName = @"bg_blood.jpg";
    t22.c = @{@"bg": @0x140A0C, @"bg2": @0x231114, @"bg3": @0x1A0D10,
             @"card": @0x201014, @"card2": @0x2A161A, @"card3": @0x322024,
             @"text": @0xF0DCD8, @"sub": @0xC0908C, @"dim": @0x8C625F, @"dim2": @0x55393A,
             @"ink": @0xD8AEA8, @"ink2": @0xC09490,
             @"accent": @0xC0222B, @"accent2": @0xC79A4E,
             @"accentDeep": @0x8A141B, @"accentSoft": @0x3A1D20,
             @"line": @0x3B2226, @"line2": @0x48292D, @"lineOn": @0x533035,
             @"lineBtn": @0x452629, @"onText": @0xFFF3F0,
             @"barBG": @0x180C0E, @"good": @0x59C08E, @"warn": @0xE0B14A, @"bad": @0xE0483E,
             @"veil1": @0x140A0C, @"veil2": @0x140A0C, @"veil3": @0x140A0C};
    [a addObject:t22];

    /* 23. qingshan: a rainy alley, paper ground and ink green, light */
    RDTheme *t23 = [RDTheme new];
    t23.key = @"qingshan"; t23.label = @"青衫"; t23.glyph = @"衫"; t23.serif = YES;
    t23.dark = NO; t23.hideBg = NO; t23.bgName = @"bg_qingshan.jpg";
    t23.c = @{@"bg": @0xEDF0E9, @"bg2": @0xDDE4DC, @"bg3": @0xF4F6F0,
             @"card": @0xFAFBF7, @"card2": @0xE8EDE6, @"card3": @0xDFE6DE,
             @"text": @0x1F2A26, @"sub": @0x55605A, @"dim": @0x8A948D, @"dim2": @0xBDC6BE,
             @"ink": @0x3E4A44, @"ink2": @0x5E6A62,
             @"accent": @0x3A6B5E, @"accent2": @0x8C6A3E,
             @"accentDeep": @0x27503F, @"accentSoft": @0xCFDDD4,
             @"line": @0xD2DCD4, @"line2": @0xC0CCC3, @"lineOn": @0xC2CFC4,
             @"lineBtn": @0xC9D6CB, @"onText": @0xFAFBF7,
             @"barBG": @0xE7EEE6, @"good": @0x3F7A57, @"warn": @0xA17A2E, @"bad": @0x9C3A2C,
             @"veil1": @0xEDF0E9, @"veil2": @0xEDF0E9, @"veil3": @0xEDF0E9};
    [a addObject:t23];

    /* 24. jianqi: a thousand swords above the wall, cold blue night, dark */
    RDTheme *t24 = [RDTheme new];
    t24.key = @"jianqi"; t24.label = @"剑气"; t24.glyph = @"剑"; t24.serif = YES;
    t24.dark = YES; t24.hideBg = NO; t24.bgName = @"bg_jianqi.jpg";
    t24.c = @{@"bg": @0x0B1420, @"bg2": @0x152233, @"bg3": @0x101C2B,
             @"card": @0x131F2E, @"card2": @0x1B2839, @"card3": @0x223043,
             @"text": @0xE4EEF7, @"sub": @0x9AAFBF, @"dim": @0x6E8398, @"dim2": @0x40536A,
             @"ink": @0xAEC4D6, @"ink2": @0x90A6B8,
             @"accent": @0x6FB8D8, @"accent2": @0xD9B36B,
             @"accentDeep": @0x3E7E9C, @"accentSoft": @0x1F3042,
             @"line": @0x27374A, @"line2": @0x304256, @"lineOn": @0x3A4E63,
             @"lineBtn": @0x2C3D50, @"onText": @0xFFFFFF,
             @"barBG": @0x0E1826, @"good": @0x55C7A6, @"warn": @0xD9B36B, @"bad": @0xE05A50,
             @"veil1": @0x0B1420, @"veil2": @0x0B1420, @"veil3": @0x0B1420};
    [a addObject:t24];

    /* 25. sword god: one blade drawn against a night wall, white-gold light, dark */
    RDTheme *t25 = [RDTheme new];
    t25.key = @"swordgod"; t25.label = @"剑神"; t25.glyph = @"剑"; t25.serif = YES;
    t25.dark = YES; t25.hideBg = NO; t25.bgName = @"bg_swordgod.jpg";
    t25.c = @{@"bg": @0x070B14, @"bg2": @0x111A2A, @"bg3": @0x0C1320,
             @"card": @0x101826, @"card2": @0x18222F, @"card3": @0x1F2A3A,
             @"text": @0xF1EBDE, @"sub": @0xA9A597, @"dim": @0x7B7A72, @"dim2": @0x494A4A,
             @"ink": @0xC9C2B2, @"ink2": @0xA8A292,
             @"accent": @0xE3C98F, @"accent2": @0x8FB6D8,
             @"accentDeep": @0xA88B52, @"accentSoft": @0x23283A,
             @"line": @0x252D3C, @"line2": @0x2F394A, @"lineOn": @0x394556,
             @"lineBtn": @0x2B3546, @"onText": @0x1A1408,
             @"barBG": @0x0A111C, @"good": @0x5BD0A8, @"warn": @0xE3C98F, @"bad": @0xE06055,
             @"veil1": @0x070B14, @"veil2": @0x070B14, @"veil3": @0x070B14};
    [a addObject:t25];

    /* 26. zixu: a lone blade in white on snow, cold white ground, light */
    RDTheme *t26 = [RDTheme new];
    t26.key = @"zixu"; t26.label = @"子虚"; t26.glyph = @"虚"; t26.serif = YES;
    t26.dark = NO; t26.hideBg = NO; t26.bgName = @"bg_zixu.jpg";
    t26.c = @{@"bg": @0xF2F4F6, @"bg2": @0xE2E7EC, @"bg3": @0xF8FAFB,
             @"card": @0xFFFFFF, @"card2": @0xEDF1F5, @"card3": @0xE4EAF0,
             @"text": @0x1A2028, @"sub": @0x4E5866, @"dim": @0x8A94A2, @"dim2": @0xC2CAD4,
             @"ink": @0x39424E, @"ink2": @0x55606C,
             @"accent": @0x6E8CA8, @"accent2": @0x8E6A72,
             @"accentDeep": @0x4C6A86, @"accentSoft": @0xD4DFE8,
             @"line": @0xD6DDE5, @"line2": @0xC4CDD7, @"lineOn": @0xC9C2CE,
             @"lineBtn": @0xCCD5DF, @"onText": @0xFFFFFF,
             @"barBG": @0xECF0F4, @"good": @0x3F7A6A, @"warn": @0xA17A2E, @"bad": @0x9C3A2C,
             @"veil1": @0xF2F4F6, @"veil2": @0xF2F4F6, @"veil3": @0xF2F4F6};
    [a addObject:t26];

    /* 27. yuanying: leaving the body on a peak, jade and gold, dark */
    RDTheme *t27 = [RDTheme new];
    t27.key = @"yuanying"; t27.label = @"元婴"; t27.glyph = @"婴"; t27.serif = YES;
    t27.dark = YES; t27.hideBg = NO; t27.bgName = @"bg_yuanying.jpg";
    t27.c = @{@"bg": @0x07120F, @"bg2": @0x122019, @"bg3": @0x0D1714,
             @"card": @0x101C18, @"card2": @0x18261F, @"card3": @0x1F2E27,
             @"text": @0xE6F0E8, @"sub": @0x9BB0A6, @"dim": @0x6E837A, @"dim2": @0x41534B,
             @"ink": @0xB4C8BD, @"ink2": @0x96AA9F,
             @"accent": @0x4FD8A8, @"accent2": @0xE4C36A,
             @"accentDeep": @0x2E9873, @"accentSoft": @0x1C2E28,
             @"line": @0x263530, @"line2": @0x30403A, @"lineOn": @0x3A4C45,
             @"lineBtn": @0x2C3D36, @"onText": @0x06110D,
             @"barBG": @0x0A1512, @"good": @0x4FD8A8, @"warn": @0xE4C36A, @"bad": @0xE06055,
             @"veil1": @0x07120F, @"veil2": @0x07120F, @"veil3": @0x07120F};
    [a addObject:t27];

    /* 28. jianma: the sword bearer under the bridge, reflection on the river, dark and cool */
    RDTheme *t28 = [RDTheme new];
    t28.key = @"jianma"; t28.label = @"剑妈"; t28.glyph = @"桥"; t28.serif = YES;
    t28.dark = YES; t28.hideBg = NO; t28.bgName = @"bg_jianma.jpg";
    t28.c = @{@"bg": @0x0A1218, @"bg2": @0x14202A, @"bg3": @0x0E1922,
             @"card": @0x121D26, @"card2": @0x1A2732, @"card3": @0x20303C,
             @"text": @0xE4EEF4, @"sub": @0x9CB0BC, @"dim": @0x6C8090, @"dim2": @0x3F505C,
             @"ink": @0xB2C4D0, @"ink2": @0x94A8B4,
             @"accent": @0xBFE6FF, @"accent2": @0x7FA8C4,
             @"accentDeep": @0x6E9EBF, @"accentSoft": @0x1D2C38,
             @"line": @0x26343F, @"line2": @0x30404C, @"lineOn": @0x3A4C59,
             @"lineBtn": @0x2C3A46, @"onText": @0x08131A,
             @"barBG": @0x0C161E, @"good": @0x5FD0B4, @"warn": @0xD9BE85, @"bad": @0xE06055,
             @"veil1": @0x0A1218, @"veil2": @0x0A1218, @"veil3": @0x0A1218};
    [a addObject:t28];

    /* 29. aliang: one cut through mountain and cloud, warm gold light, dark */
    RDTheme *t29 = [RDTheme new];
    t29.key = @"aliang"; t29.label = @"阿良"; t29.glyph = @"良"; t29.serif = YES;
    t29.dark = YES; t29.hideBg = NO; t29.bgName = @"bg_aliang.jpg";
    t29.c = @{@"bg": @0x12100C, @"bg2": @0x241F18, @"bg3": @0x1A1712,
             @"card": @0x1E1A15, @"card2": @0x28231C, @"card3": @0x302A22,
             @"text": @0xF2EADA, @"sub": @0xB3A794, @"dim": @0x847968, @"dim2": @0x514A40,
             @"ink": @0xCFC2AC, @"ink2": @0xB0A490,
             @"accent": @0xE8C27A, @"accent2": @0x9FB8C4,
             @"accentDeep": @0xB08A48, @"accentSoft": @0x2E2820,
             @"line": @0x312A21, @"line2": @0x3C3429, @"lineOn": @0x473E31,
             @"lineBtn": @0x383024, @"onText": @0x1A1408,
             @"barBG": @0x14110D, @"good": @0x62C89C, @"warn": @0xE8C27A, @"bad": @0xE06055,
             @"veil1": @0x12100C, @"veil2": @0x12100C, @"veil3": @0x12100C};
    [a addObject:t29];

    /* 30. zhenhun: rough impasto, blood threads pulling, ghost hands reaching up, dark and high contrast */
    RDTheme *t30 = [RDTheme new];
    t30.key = @"zhenhun"; t30.label = @"镇魂"; t30.glyph = @"魂"; t30.serif = YES;
    t30.dark = YES; t30.hideBg = NO; t30.bgName = @"bg_zhenhun.jpg";
    t30.c = @{@"bg": @0x0F0A0C, @"bg2": @0x201214, @"bg3": @0x170D10,
             @"card": @0x1B1114, @"card2": @0x261619, @"card3": @0x2E1C1F,
             @"text": @0xF0E6E2, @"sub": @0xBB9A97, @"dim": @0x8A6B6A, @"dim2": @0x553C3C,
             @"ink": @0xD6BDB8, @"ink2": @0xB89C98,
             @"accent": @0xD8202A, @"accent2": @0x4A6FD8,
             @"accentDeep": @0x9A1119, @"accentSoft": @0x3A1A1E,
             @"line": @0x3A2226, @"line2": @0x452A2E, @"lineOn": @0x513236,
             @"lineBtn": @0x42272B, @"onText": @0xFFF6F4,
             @"barBG": @0x130C0E, @"good": @0x5CC0A0, @"warn": @0xD9B060, @"bad": @0xE0483E,
             @"veil1": @0x0F0A0C, @"veil2": @0x0F0A0C, @"veil3": @0x0F0A0C};
    [a addObject:t30];

    arr = a;
    return arr;
}

/* NSUserDefaults does not persist on this machine, so the theme index also goes into a text file.
   With defaults only, a rebuild after a skin change reads the old index back, which shows up as
   "picked it and the background did not change" */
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

/* Test probe: the current state goes into a fixed-format state.json that the cases read instead
   of the log wording. Logs are for people, and a reworded line must not turn a BDD case red; the
   fields of this file are the contract, so renaming one means editing test/bdd/domain.py with it.
   The device table is only refreshed on launch, skin change and language change, so that no disk
   write happens per data packet. */
static NSString *statePath(void) {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
    return [docs stringByAppendingPathComponent:@"state.json"];
}

static void writeStateJSON(void) {
    NSMutableArray *devs = [NSMutableArray array];
    NSDate *now = [NSDate date];
    for (NSString *k in gDevices) {
        NSDictionary *d = gDevices[k];
        /* Liveness is derived from the last packet rather than stored as a flag: the card stays
           but is marked offline, which is what the user sees (a card does not vanish, it greys) */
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
        /* Two view-layer fields: theme is the skin that should be painted, renderedTheme is the
           one the screen was last built with. They differ briefly while a skin change is in flight,
           which is exactly a rebuild that did not happen; a case reading theme alone goes green on
           that failure */
        @"renderedTheme": gPaintedTheme ?: @"",
        @"cardGrey": @(gGreyCards.count > 0),
        @"bg": DSIBgFor([RDTheme cur].bgName, [RDTheme cur].hideBg),
        @"hideBg": @([RDTheme cur].hideBg),
        @"langMode": gLangMode ?: @"auto",
        /* Probe for the settings-page event-stream length: a case reads "clear really cleared",
           not "the button can be tapped". */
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

/* Colour by meaning: RDt(@"card", 1); the whole screen follows a theme change */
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
/* ---------- theme picker: two per row, four per screen, the rest scroll ---------- */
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

/* Recompute for landscape and portrait: cell count and aspect follow the current screen. This
   used to be computed once in viewDidLoad, so after a rotation the portrait column width was
   reused sideways and a whole empty floor showed at the bottom */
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

    /* A theme repaints the whole device, so it takes the full screen; a small popover would read as
       a change to this panel only */
    CGFloat gap = 16, left = 24, head = 58, footH = 24;
    NSArray *allThemes = [RDTheme all];
    /* The tiles plus two spare cells reserved for the note card at the end: the cell size is
       derived from filling this screen, so the last row always ends against the bottom edge */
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

    /* The small round badge left of the title: the theme, status and settings pages all carry the
       same mark, and it identifies the page without reading the title */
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
        /* A dim while the finger is down: the tile is a custom button around an image view, so
           UIKit gives it no highlight of its own and a press read as a dead tap */
        [b addTarget:self action:@selector(tileDown:) forControlEvents:UIControlEventTouchDown];
        [b addTarget:self action:@selector(tileUp:)
            forControlEvents:UIControlEventTouchUpInside | UIControlEventTouchUpOutside
                             | UIControlEventTouchCancel];
        /* The self-tap hook finds a tile by name, tile:<theme key>. Coordinates follow the
           layout, the name does not */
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

        /* In the design the name sits straight on the art with no dark bar behind it: white on a
           dark image, dark on a light one */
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

    /* When the tiles leave columns free in the last row, the design fills that gap with a note
       card rather than an empty floor — which is also where "why both sides change" gets explained */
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

    /* The small line at bottom right: how many tiles, and that the current one is live */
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

- (void)tileDown:(UIButton *)b {
    b.alpha = 0.82;
}

- (void)tileUp:(UIButton *)b {
    b.alpha = 1.0;
}

- (void)pick:(UIButton *)b {
    /* Only "which cell" is decided here: applying the skin is PadVC's applyThemeAtIndex:, so a
       tile tap and the picktheme hook share one copy of that code */
    if (self.onPick) self.onPick((NSUInteger)b.tag);
    [self dismissViewControllerAnimated:NO completion:nil];
}

- (void)closeMe {
    [self dismissViewControllerAnimated:NO completion:nil];
}
@end

/* The guide-key target chooser: which app the PS / XBOX key opens. Picking remembers the choice
   locally; the daemon still does the actual OPEN when the key is pressed on the pad. */
@interface AppTargetVC : UIViewController
@property (nonatomic, copy) void (^onPick)(NSString *target);
@end

@implementation AppTargetVC
{
    NSArray *_targets;
    NSMutableArray *_rows;
    NSUInteger _cursor;
    NSTimer *_poll;
    int _prevBits, _prevHy;
    BOOL _closed;
}

- (BOOL)prefersStatusBarHidden { return YES; }

/* The two launch targets. The cancel row is appended after them; the pad moves a cursor over
   the whole list, so the count below includes that last row. */
- (NSArray *)targets {
    return @[
        @{@"key": @"retroarch", @"name": @"RetroArch", @"why": T(@"默认", @"Default")},
        @{@"key": @"ppsspp", @"name": @"PPSSPP", @"why": @""},
    ];
}

- (NSUInteger)rowCount { return _targets.count + 1; }

- (void)viewDidLoad {
    [super viewDidLoad];
    _targets = [self targets];
    _rows = [NSMutableArray array];
    CGFloat pw = self.view.bounds.size.width, ph = self.view.bounds.size.height;
    self.view.backgroundColor = [UIColor colorWithWhite:0 alpha:0.55];

    CGFloat cardW = MIN(360.0, pw - 48);
    CGFloat rowH = 56, gap = 10;
    CGFloat titleH = 30, subH = 22;
    CGFloat cardH = 20 + titleH + subH + gap + rowH * 2 + gap + rowH;
    UIView *card = [[UIView alloc] initWithFrame:CGRectMake((pw - cardW) / 2, (ph - cardH) / 2, cardW, cardH)];
    card.backgroundColor = RD_CARD;
    card.layer.cornerRadius = 14;
    card.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    card.layer.borderColor = RD_LINE.CGColor;
    [self.view addSubview:card];

    UILabel *title = [[UILabel alloc] initWithFrame:CGRectMake(20, 16, cardW - 40, titleH)];
    title.text = T(@"PS / XBOX 键打开哪个应用", @"Which app the PS / XBOX key opens");
    title.font = [UIFont fontWithName:@"AvenirNext-Bold" size:16] ?: [UIFont boldSystemFontOfSize:16];
    title.textColor = RD_TEXT;
    [card addSubview:title];

    UILabel *sub = [[UILabel alloc] initWithFrame:CGRectMake(20, titleH + 12, cardW - 40, subH)];
    sub.text = T(@"选一次记住；再按一次该键回到卡墙", @"Remember once; press the key again to return to the board");
    sub.font = [UIFont fontWithName:@"Menlo" size:10] ?: [UIFont systemFontOfSize:10];
    sub.textColor = RD_SUB;
    [card addSubview:sub];

    CGFloat y = titleH + subH + gap + 12;
    for (NSUInteger i = 0; i < _targets.count; i++) {
        NSDictionary *t = _targets[i];
        NSString *key = t[@"key"];
        UIButton *row = [UIButton buttonWithType:UIButtonTypeCustom];
        row.frame = CGRectMake(16, y, cardW - 32, rowH);
        row.tag = (NSInteger)i;
        row.backgroundColor = RD_CARD2;
        row.layer.cornerRadius = 12;
        row.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
        row.layer.borderColor = RD_LINE.CGColor;
        row.accessibilityIdentifier = [@"appTarget:" stringByAppendingString:key];
        [row addTarget:self action:@selector(pick:) forControlEvents:UIControlEventTouchUpInside];

        UILabel *name = [[UILabel alloc] initWithFrame:CGRectMake(16, 0, 104, rowH)];
        name.text = t[@"name"];
        name.font = [UIFont fontWithName:@"AvenirNext-DemiBold" size:14] ?: [UIFont boldSystemFontOfSize:14];
        name.textColor = RD_TEXT;
        name.userInteractionEnabled = NO;
        [row addSubview:name];

        UILabel *why = [[UILabel alloc] initWithFrame:CGRectMake(120, 0, cardW - 32 - 120 - 26, rowH)];
        why.text = t[@"why"];
        why.font = [UIFont fontWithName:@"Menlo" size:10] ?: [UIFont systemFontOfSize:10];
        why.textColor = RD_SUB;
        why.textAlignment = NSTextAlignmentLeft;
        why.userInteractionEnabled = NO;
        [row addSubview:why];

        UILabel *mark = [[UILabel alloc] initWithFrame:CGRectMake(cardW - 32 - 26, 0, 26, rowH)];
        mark.font = [UIFont boldSystemFontOfSize:16];
        mark.textAlignment = NSTextAlignmentCenter;
        mark.userInteractionEnabled = NO;
        [row addSubview:mark];

        [card addSubview:row];
        [_rows addObject:row];
        y += rowH + gap;
    }

    UIButton *cancel = [UIButton buttonWithType:UIButtonTypeCustom];
    cancel.frame = CGRectMake(16, y, cardW - 32, rowH);
    cancel.tag = (NSInteger)_targets.count;
    cancel.accessibilityIdentifier = @"appTarget:cancel";
    [cancel setTitle:T(@"取消", @"Cancel") forState:UIControlStateNormal];
    [cancel setTitleColor:RD_TEXT forState:UIControlStateNormal];
    cancel.titleLabel.font = [UIFont boldSystemFontOfSize:14];
    cancel.backgroundColor = [UIColor clearColor];
    [cancel addTarget:self action:@selector(pick:) forControlEvents:UIControlEventTouchUpInside];
    [card addSubview:cancel];
    [_rows addObject:cancel];

    /* Land the cursor on the current selection; otherwise start on the first row. */
    _cursor = 0;
    for (NSUInteger i = 0; i < _targets.count; i++)
        if ([gOpenTarget isEqualToString:_targets[i][@"key"]]) { _cursor = i; break; }

    [self paint];

    /* The pad frames are mirrored to this app on 9009; poll the P1 snapshot instead of reading a
       GCController, which this config app does not register for. */
    _poll = [NSTimer scheduledTimerWithTimeInterval:0.12 target:self
            selector:@selector(pollPad) userInfo:nil repeats:YES];
}

- (void)paint {
    for (NSUInteger i = 0; i < _rows.count; i++) {
        UIButton *row = _rows[i];
        BOOL isCancel = (i == _targets.count);
        BOOL on = !isCancel && [gOpenTarget isEqualToString:_targets[i][@"key"]];
        BOOL cur = (i == _cursor);
        row.backgroundColor = cur ? RDt(@"accentSoft", 1) : (isCancel ? [UIColor clearColor] : RD_CARD2);
        row.layer.borderColor = cur ? RDt(@"accent", 1).CGColor : RD_LINE.CGColor;
        row.layer.borderWidth = cur ? 1.5 / [UIScreen mainScreen].scale : 1.0 / [UIScreen mainScreen].scale;
        if (!isCancel) {
            UILabel *mark = (UILabel *)row.subviews.lastObject;
            mark.text = on ? @"✓" : (cur ? @"▸" : @"›");
            mark.textColor = on ? RD_GOOD : (cur ? RDt(@"accent", 1) : RD_SUB);
        }
    }
}

/* Face bits: bit0 ✕(A) confirm, bit1 ○(B) back. D-pad hatY: up negative, down positive.
   Edges only — a held button must not machine-gun the cursor at 60 Hz. */
- (void)pollPad {
    if (_closed) return;
    DsSnap *s = &gSnap[0];
    int bits = s->btn;
    int hy = s->fB;
    BOOL up = (hy < 0) && !(_prevHy < 0);
    BOOL down = (hy > 0) && !(_prevHy > 0);
    BOOL confirm = (bits & 1) && !(_prevBits & 1);
    BOOL back = (bits & 2) && !(_prevBits & 2);
    _prevBits = bits;
    _prevHy = hy;

    if (up) { _cursor = (_cursor + self.rowCount - 1) % self.rowCount; [self paint]; }
    else if (down) { _cursor = (_cursor + 1) % self.rowCount; [self paint]; }
    if (back) { [self close]; return; }
    if (confirm) { [self activate]; return; }
}

- (void)activate {
    if (_cursor < _targets.count) [self pick:_rows[_cursor]];
    else [self close];
}

- (void)pick:(UIButton *)b {
    if (_closed) return;
    if (b.tag < (NSInteger)_targets.count) {
        NSString *key = _targets[b.tag][@"key"];
        if (self.onPick) self.onPick(key);
    }
    [self close];
}

- (void)close {
    if (_closed) return;
    _closed = YES;
    [_poll invalidate];
    _poll = nil;
    [self dismissViewControllerAnimated:NO completion:nil];
}

- (void)dealloc {
    [_poll invalidate];
}
@end

/* ---------- top-bar status badge ---------- */
static UIImage *DSISignalIcon(CGFloat size);

/* The link badge is a drawn signal icon tinted by link health (green / amber / red, grey while no
   pad answers). No words: a text pill in the top bar read as a label rather than a status light,
   and the number itself still lands in the log when it moves */
@interface Pill : UIView
@property (nonatomic, strong) UIImageView *iconView;
- (void)setOn:(BOOL)on color:(UIColor *)color text:(NSString *)text;
@end

@implementation Pill
- (instancetype)init {
    self = [super initWithFrame:CGRectMake(0, 0, 34, 34)];
    if (!self) return nil;
    self.backgroundColor = RD_CARD;
    self.layer.cornerRadius = 12;
    self.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.layer.borderColor = RD_LINE.CGColor;
    _iconView = [[UIImageView alloc] initWithFrame:CGRectMake(7, 7, 20, 20)];
    _iconView.image = DSISignalIcon(20);
    _iconView.contentMode = UIViewContentModeCenter;
    [self addSubview:_iconView];
    return self;
}
- (void)setOn:(BOOL)on color:(UIColor *)color text:(NSString *)text {
    _iconView.tintColor = on ? color : RDt(@"dim2", 1);
    self.accessibilityLabel = text;
    if (on) {
        CABasicAnimation *a = [CABasicAnimation animationWithKeyPath:@"opacity"];
        a.fromValue = @1; a.toValue = @0.35; a.duration = 1.0; a.autoreverses = YES;
        a.repeatCount = HUGE_VALF;
        [_iconView.layer addAnimation:a forKey:@"p"];
    } else [_iconView.layer removeAnimationForKey:@"p"];
}
@end

/* The card takes only a strip on the left, leaving the right to the character in the artwork;
   every element sits within 200 pt of the left edge, so a narrow screen is not cramped */
static CGFloat RDCardW(CGFloat w) { return MAX(300.0, (w - 64) / 2); }
/* ---------- device card ---------- */
/* One bar per second, the last 24 s kept; a log scale, so both 1 pps and 60 pps are readable */
@interface TrafficBars : UIView
@property (nonatomic, strong) NSArray *vals;
/* Offline: the bars flatten into a line, matching the frozen buttons and stick — a dropped link
   is not expressed through opacity */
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

    /* 22 pt per slot, 20 pt per bar (a 2 pt gap); as many as fit, which is more in landscape */
    CGFloat slotW = 22.0, barW = 20.0;
    NSInteger fit = (NSInteger)(w / slotW);
    NSInteger total = (NSInteger)self.vals.count;
    NSInteger show = MIN(fit, total);
    CGFloat x0 = w - show * slotW;
    for (NSInteger j = 0; j < show; j++) {
        NSUInteger i = total - show + j;
        double v = [self.vals[i] doubleValue];
        if (v <= 0) continue;                       /* no press, no bar */
        double k = log10(v + 1) / log10(mx + 1);
        CGFloat bh = MAX(2.0, k * (h - 4));
        CGRect b = CGRectMake(x0 + j * slotW, h - bh - 1, barW, bh);
        [RDt(@"accent", 0.9) setFill];
        UIRectFill(b);
    }
}
@end

/* ---------- empty slot ---------- */
/* An empty slot is not "no card": the grid is a fixed 2x2, and an unused cell draws a dashed
   outline plus 「未接」, so connecting a second pad does not rearrange the whole wall and a glance
   tells how many slots are still free */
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
    /* Over a bright part of the artwork the dashed outline almost disappears, so a translucent
       fill lifts it off the background */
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
@property (nonatomic, copy) void (^onGuide)(void);
@property (nonatomic, strong) NSMutableArray *chips;
@property (nonatomic, strong) UILabel *extra;
@property (nonatomic, strong) UIView *stickBase;
@property (nonatomic, strong) UIView *knob;
@property (nonatomic, strong) UIView *stickBaseR;
@property (nonatomic, strong) UIView *knobR;
@property (nonatomic, strong) NSMutableArray *pills;
@property (nonatomic, strong) UIButton *guideBox;
@property (nonatomic, strong) UILabel *guide, *guideTip;
@property (nonatomic, strong) TrafficBars *chart;
@property (nonatomic, strong) NSMutableArray *shoulders;
@property (nonatomic, strong) NSMutableArray *trigFill;
@property (nonatomic) CFTimeInterval lastPulse;
@property (nonatomic, strong) NSString *ipKey;
- (void)setHexText:(NSString *)hex pulse:(BOOL)pulse;
- (void)setOnline:(BOOL)online;
- (void)setButtons:(int)btn;
- (void)setDpadX:(int)ax y:(int)ay;
- (void)setStickX:(double)ax y:(double)ay;
- (void)setRightStickX:(double)ax y:(double)ay;
- (void)setShoulders:(int)btn l2:(double)l2 r2:(double)r2;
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
    /* No shadow on a light ground, or a white card smears into the background */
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

    /* A hex label used to sit here: a single dash when offline, a run of hex key codes when
       online. It told a user nothing and squeezed out the pad name, so the whole block is gone */

    _forget = [UIButton buttonWithType:UIButtonTypeCustom];
    /* A 44 pt square with the glyph kept at its old centre: the ✕ is the only way to clear a
       saved card, and a 28 pt target sat under Apple's 44 pt minimum */
    _forget.frame = CGRectMake(frame.size.width - 48, 5, 44, 44);
    [_forget setTitle:@"\u2715" forState:UIControlStateNormal];
    [_forget setTitleColor:RDt(@"dim", 1) forState:UIControlStateNormal];
    _forget.titleLabel.font = [UIFont systemFontOfSize:16];
    [_forget addTarget:self action:@selector(tapForget) forControlEvents:UIControlEventTouchUpInside];
    [self addSubview:_forget];

    /* The four face buttons sit in a diamond as on the real pad: ✕ down, ○ right, △ up, □ left
       (bit0..3 = down, right, up, left). They used to be a row of 20 pt keys, which made four cards
       look like a list of tags; back in the pad's own arrangement a glance maps them to the hand */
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
    /* Only SEL / STA are drawn. The shoulders stay out: a physical pad forwards them either way,
       but the on-screen pad turns L1/R1 into the combo modifier while the macro is armed, so the
       same row would be lit for one kind of pad and dark for the other and say nothing about the
       game. Outline at rest, filled when pressed, which separates them from the four face
       buttons */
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

    /* Shoulder cluster: L1/L2/L3 on the left, R1/R2/R3 on the right. Bitmap bit4..9. L2 and R2
       are triggers: a soft fill behind the label follows the analog travel; the other four are
       plain chips that light when their bit is set. The labels change with the pad type (DS / Xbox) */
    self.shoulders = [NSMutableArray array];
    self.trigFill = [NSMutableArray array];
    for (int i = 0; i < 6; i++) {
        UILabel *v = [[UILabel alloc] initWithFrame:CGRectZero];
        v.textAlignment = NSTextAlignmentCenter;
        v.font = [UIFont boldSystemFontOfSize:10];
        v.textColor = RD_SUB;
        v.backgroundColor = RDt(@"card2", 1);
        v.layer.cornerRadius = 6;
        v.layer.borderWidth = 0.5;
        v.layer.borderColor = RD_LINE.CGColor;
        v.layer.masksToBounds = YES;
        [self addSubview:v];
        [self.shoulders addObject:v];
        UIView *fill = [[UIView alloc] initWithFrame:CGRectZero];
        fill.backgroundColor = RDt(@"accentSoft", 1);
        fill.hidden = YES;
        [v addSubview:fill];
        [self.trigFill addObject:fill];
    }

    /* The stick indicator is a disc: a real stick has a round gate, and inside a square a diagonal
       never reaches the corner, so it always looks short of full. The card draws the stick only,
       no cross — the 8-way decision is visible on the mapping page, and a cross here would read as
       tappable */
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

    /* The right stick mirrors the left: a second disc, with its own knob. Same gate, no cross */
    self.stickBaseR = [[UIView alloc] initWithFrame:CGRectZero];
    self.stickBaseR.backgroundColor = RDt(@"card2", 1);
    self.stickBaseR.layer.cornerRadius = 37;
    self.stickBaseR.layer.borderWidth = 0.5;
    self.stickBaseR.layer.borderColor = RD_LINE.CGColor;
    [self addSubview:self.stickBaseR];

    self.knobR = [[UIView alloc] initWithFrame:CGRectMake(0, 0, 24, 24)];
    self.knobR.backgroundColor = RD_ACCENT;
    self.knobR.layer.cornerRadius = 12;
    [self.stickBaseR addSubview:self.knobR];

    /* The middle column: the gap between stick and face buttons cannot stay empty. It holds the
       guide-key note (PS / XBOX brings RetroArch up), on a soft block so the three parts weigh
       about the same */
    self.guideBox = [UIButton buttonWithType:UIButtonTypeCustom];
    self.guideBox.backgroundColor = [UIColor colorWithWhite:1 alpha:0.04];
    self.guideBox.layer.cornerRadius = 10;
    self.guideBox.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.guideBox.layer.borderColor = RD_LINE.CGColor;
    self.guideBox.accessibilityIdentifier = @"guideKey";
    [self.guideBox addTarget:self action:@selector(tapGuide) forControlEvents:UIControlEventTouchUpInside];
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
    self.guideTip.text = targetDisplayName();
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
    self.forget.frame = CGRectMake(cw - 48, 5, 44, 44);

    /* The card bands: header (pad name), shoulder row, the echo band (left stick, mid guide, right
       stick, face diamond), SEL/STA pills, traffic bars at the bottom */
    CGFloat chartH = 50;
    CGFloat bodyTop = 46, bodyBot = ch - 12 - chartH - 8;
    CGFloat midY = (bodyTop + bodyBot) / 2;

    /* Face diamond sits at the far right; the right stick keeps between the guide box and the face */
    CGFloat ks = 20, kg = 3, block = ks * 3 + kg * 2;
    CGFloat kx = cw - 16 - block, ky = midY - block / 2;
    /* Index follows bit0..3: 0 down, 1 right, 2 up, 3 left */
    CGPoint pos[4] = {
        CGPointMake(1, 2),      /* down */
        CGPointMake(2, 1),      /* right */
        CGPointMake(1, 0),      /* up */
        CGPointMake(0, 1),      /* left */
    };
    for (int i = 0; i < 4; i++) {
        UILabel *v = self.chips[i];
        v.frame = CGRectMake(kx + pos[i].x * (ks + kg),
                             ky + pos[i].y * (ks + kg), ks, ks);
    }

    CGFloat s = 56;
    CGFloat lx = 16;
    CGFloat rx = kx - 10 - s;
    self.stickBase.frame = CGRectMake(lx, midY - s / 2, s, s);
    self.stickBaseR.frame = CGRectMake(rx, midY - s / 2, s, s);

    /* The middle block fills the gap between the two sticks */
    CGFloat bw = 80, bh = s;
    CGFloat mx = (lx + s + rx) / 2;
    self.guideBox.frame = CGRectMake(mx - bw / 2, midY - bh / 2, bw, bh);
    self.guide.frame = CGRectMake((bw - 46) / 2, 10, 46, 26);
    self.guideTip.frame = CGRectMake(0, 10 + 26 + 4, bw, 12);

    /* Shoulder row: L1/L2 above the left stick, R1/R2 above the right one; L3/R3 ride under the
       sticks. Index order: 0 L1, 1 L2, 2 L3, 3 R1, 4 R2, 5 R3 */
    CGFloat sw = 26, sh = 20, sg = 6;
    CGFloat sy = bodyTop;
    UILabel *shL1 = self.shoulders[0], *shL2 = self.shoulders[1], *shL3 = self.shoulders[2];
    UILabel *shR1 = self.shoulders[3], *shR2 = self.shoulders[4], *shR3 = self.shoulders[5];
    shL1.frame = CGRectMake(lx, sy, sw, sh);
    shL2.frame = CGRectMake(lx + sw + sg, sy, sw, sh);
    shR1.frame = CGRectMake(cw - 16 - sw - sg - sw, sy, sw, sh);
    shR2.frame = CGRectMake(cw - 16 - sw, sy, sw, sh);
    shL3.frame = CGRectMake(lx + s / 2 - sw / 2, midY + s / 2 + 3, sw, sh);
    shR3.frame = CGRectMake(rx + s / 2 - sw / 2, midY + s / 2 + 3, sw, sh);

    /* SEL/STA sit under the middle block, the place the touch pad holds on the pad itself, and
       centre on that block rather than on the card: the block sits between the two sticks and
       is not the card's own centre, so centring on cw left the pair looking off to one side. */
    CGFloat pw = 34, ph = 22, pg = 8;
    CGFloat px = mx - (pw * 2 + pg) / 2;
    CGFloat py = CGRectGetMaxY(self.guideBox.frame) + 4;
    for (int i = 0; i < 2; i++) {
        UILabel *v = self.pills[i];
        v.frame = CGRectMake(px + i * (pw + pg), py, pw, ph);
    }

    self.chart.frame = CGRectMake(14, ch - 12 - chartH, cw - 28, chartH);
}

- (void)tapForget { if (self.onForget) self.onForget(); }
- (void)tapGuide { if (self.onGuide) self.onGuide(); }

/** An Xbox pad reports ABXY, so the card must not draw ✕○△□ for it */
static BOOL isXboxName(NSString *nm)
{
    if (!nm.length) return NO;
    NSString *s = nm.lowercaseString;
    return [s containsString:@"xbox"] || [s containsString:@"x-box"] || [s containsString:@"xinput"];
}

- (void)setButtons:(int)btn {
    /* Bitmap bit0..3 = down, right, up, left; Xbox A/B/Y/X land in the same four places */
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
    /* SEL = bit11 (0x800), STA = bit10 (0x400); the shoulder bits are no longer shown */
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

/* Latency is no longer drawn on the card: it belongs to the iPad <-> Android pipe and is not
   per pad. Each card used to tint its outline by its own ms, which implied "this pad is slow", and
   with a second pad two differently coloured rings meant even less. One link reading now lives in
   the top bar and the card outline only says online/selected */
- (void)setLatency:(double)ms online:(BOOL)online {
}

- (void)setStickX:(double)ax y:(double)ay {
    CGFloat bx = self.stickBase.bounds.size.width;
    CGFloat by = self.stickBase.bounds.size.height;
    CGFloat R = MIN(bx, by) / 2 - 14 - 2;       /* radius minus the knob radius, 2 px of margin left */
    CGFloat vx = ax, vy = ay;
    /* Round gate: the data is normalised as a square, so both axes go full on a diagonal; a
       length above 1 is pressed back onto the circle, which puts a diagonal at 45 degrees on the
       rim instead of outside it */
    CGFloat len = sqrt(vx * vx + vy * vy);
    if (len > 1.0 && len > 0.0001) { vx /= len; vy /= len; }
    CGPoint p = CGPointMake(bx / 2 + vx * R, by / 2 + vy * R);
    if (CGPointEqualToPoint(self.knob.center, p)) return;
    /* The 0.08 s ease here existed because the data had only nine discrete positions (-1/0/1) and
       assigning directly jumped. The stream now pushes a continuous value at 125 Hz while the stick
       moves, and the easing became a drag: every new value cut the previous animation short, the
       knob could never keep up with the hand and never reached the rim. Set the position outright
       and let the display follow the data. */
    self.knob.center = p;
}

- (void)setRightStickX:(double)ax y:(double)ay {
    CGFloat bx = self.stickBaseR.bounds.size.width;
    CGFloat by = self.stickBaseR.bounds.size.height;
    CGFloat R = MIN(bx, by) / 2 - 12 - 2;       /* radius minus the knob radius, 2 px margin */
    CGFloat vx = ax, vy = ay;
    /* Same round gate as the left stick: a length above 1 is pressed back onto the circle */
    CGFloat len = sqrt(vx * vx + vy * vy);
    if (len > 1.0 && len > 0.0001) { vx /= len; vy /= len; }
    CGPoint p = CGPointMake(bx / 2 + vx * R, by / 2 + vy * R);
    if (CGPointEqualToPoint(self.knobR.center, p)) return;
    self.knobR.center = p;
}

- (void)setShoulders:(int)btn l2:(double)l2 r2:(double)r2 {
    BOOL xbox = isXboxName(self.ip.text);
    /* Order: 0 L1, 1 L2, 2 L3, 3 R1, 4 R2, 5 R3; bitmap bit4..9 */
    NSArray *labels = xbox
        ? @[@"LB", @"LT", @"LSB", @"RB", @"RT", @"RSB"]
        : @[@"L1", @"L2", @"L3", @"R1", @"R2", @"R3"];
    int bits[6] = { 4, 6, 8, 5, 7, 9 };
    double trig[6] = { -1, l2, -1, -1, r2, -1 };
    for (int i = 0; i < 6; i++) {
        UILabel *v = self.shoulders[i];
        BOOL on = (btn & (1 << bits[i])) != 0;
        v.text = labels[i];
        UIView *fill = self.trigFill[i];
        if (trig[i] >= 0) {
            double t = trig[i];
            if (t > 1.0) t /= 255.0;              /* 0..255 raw travel, normalised to 0..1 */
            t = MAX(0.0, MIN(1.0, t));
            fill.hidden = (t <= 0.02);
            fill.frame = CGRectMake(0, 0, v.bounds.size.width * t, v.bounds.size.height);
        } else {
            fill.hidden = YES;
        }
        v.backgroundColor = on ? RDt(@"accent", 1) : RDt(@"card2", 1);
        v.textColor = on ? RDt(@"onText", 1) : RD_SUB;
    }
}

- (void)setDpadX:(int)ax y:(int)ay {
    /* The card no longer draws a cross: the direction decision is visible on the mapping page.
       The method stays because the main loop still calls it and removing it would break the loop —
       it takes the arguments and draws nothing */
}

- (void)setOnline:(BOOL)online {
    /* Offline is not invisible: the card stays opaque and solid; tinting the white ground to pale
       violet and deepening the outline is enough. Name and badge drop to secondary colour, the bars
       flatten, and buttons and stick freeze on the last frame (the caller feeds no new values) */
    self.backgroundColor = online ? RD_CARD : RDt(@"card2", 1);
    self.layer.borderColor = (online ? RDt(@"lineOn", 1) : RDt(@"line2", 1)).CGColor;
    self.pulse.backgroundColor = online ? RD_GOOD
                                        : RDt(@"dim2", 1);
    self.badge.textColor = online ? RDt(@"accentDeep", 1)
                                  : RDt(@"ink2", 1);
    self.knob.backgroundColor = online ? RD_ACCENT : RDt(@"dim2", 1);
    self.knobR.backgroundColor = online ? RD_ACCENT : RDt(@"dim2", 1);
    self.ip.textColor = online ? RD_TEXT : RDt(@"sub", 1);
    self.meta.textColor = online ? RDt(@"ink", 1) : RDt(@"dim", 1);
    self.guide.textColor = online ? RD_SUB : RDt(@"dim", 1);
    self.guideTip.alpha = online ? 0.85 : 0.45;
    self.chart.flat = !online;
    self.alpha = 1.0;
    /* The grey state is not inferred from the model: it is recorded only when the card really
       painted itself offline. ipKey is this card's identity, and a rebuild clears the whole table so
       an old key does not linger in the set */
    if (self.ipKey.length) {
        if (!gGreyCards) gGreyCards = [NSMutableSet set];
        if (online) [gGreyCards removeObject:self.ipKey];
        else [gGreyCards addObject:self.ipKey];
    }
}
- (void)setHexText:(NSString *)hex pulse:(BOOL)pulse {
    if (!pulse) return;
    /* At a high packet rate an animation per packet turns into a twitch, so it is rate-limited to
       one per 0.5 s */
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
@property (nonatomic, strong) UIView *header;
@property (nonatomic, strong) UIView *langCard;
@property (nonatomic, strong) UIView *logCard;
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

    /* A full log cannot be read any more, so there is a one-tap clear; it clears the display and
       the file only and does not change runtime state */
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

    /* Language: the same three modes as the phone; the whole screen rewords at once, no restart */
    self.langCard = [[UIView alloc] initWithFrame:CGRectMake(16, 72, w - 32, 96)];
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
    /* The self-tap hook finds it by name and then selects a segment: a segmented control exposes
       no tappable view for "one segment" */
    self.langPick.accessibilityIdentifier = @"langPick";
    [self.langCard addSubview:self.langPick];

    /* Log sits in a card of its own, like the language block, and starts right under it instead
       of leaving a two-hundred-point blank band at the top of the sheet */
    self.logCard = [[UIView alloc] initWithFrame:CGRectMake(16, 204, w - 32, 200)];
    self.logCard.backgroundColor = RD_CARD;
    self.logCard.layer.cornerRadius = 14;
    self.logCard.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.logCard.layer.borderColor = RD_LINE.CGColor;
    self.logCard.clipsToBounds = YES;
    [self.view addSubview:self.logCard];

    self.logHead = [[UILabel alloc] initWithFrame:CGRectMake(20, 180, w - 40, 18)];
    self.logCount = [[UILabel alloc] initWithFrame:CGRectMake(20, 180, w - 40, 18)];
    self.logCount.textAlignment = NSTextAlignmentRight;
    self.logCount.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.logCount.textColor = RDt(@"dim", 1);
    self.logHead.text = T(@"今日事件流（最新在上）", @"Today (newest first)");
    self.logHead.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.logHead.textColor = RDt(@"dim", 1);
    [self.view addSubview:self.logHead];
    [self.view addSubview:self.logCount];

    self.table = [[UITableView alloc] initWithFrame:CGRectMake(0, 0, w - 32, 200)
                                               style:UITableViewStylePlain];
    self.table.dataSource = self;
    self.table.backgroundColor = [UIColor clearColor];
    /* A very faint rule between rows: with timestamps aligned in a monospaced font, only the rule
       tells the rows apart */
    self.table.separatorStyle = UITableViewCellSeparatorStyleSingleLine;
    self.table.separatorColor = RDt(@"line2", 0.55);
    self.table.separatorInset = UIEdgeInsetsMake(0, 14, 0, 14);
    self.table.rowHeight = 26;
    [self.logCard addSubview:self.table];

    /* A fixed bottom line: where the log is written plus the line count, visible anywhere in the
       list */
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
    self.langCard.frame = CGRectMake(16, 72, w - 32, 96);
    self.langPick.frame = CGRectMake(16, 54, w - 64, 32);
    self.logHead.frame = CGRectMake(20, 180, w - 40, 18);
    self.logCount.frame = CGRectMake(20, 180, w - 40, 18);
    self.logCard.frame = CGRectMake(16, 204, w - 32, MAX(60, h - 204 - 48));
    self.table.frame = CGRectMake(0, 0, w - 32, MAX(60, h - 204 - 48));
    self.footer.frame = CGRectMake(0, h - 34, w, 34);
    self.footLeft.frame = CGRectMake(20, 0, w - 140, 34);
    for (UIView *v in self.header.subviews) {
        if (v.tag == 99) v.frame = CGRectMake(w - 96, 14, 76, 32);
        if (v.tag == 98) v.frame = CGRectMake(w - 172, 14, 66, 32);
    }
}

/* A language change has to rebuild the root controller (every string is assembled in
   viewDidLoad); once that is done the settings page is presented again */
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

/* Clear the log: the in-memory list and the file on disk together, so the next open does not show
   a screen of old lines */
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
    /* A bad line gets a colour, so a glance separates it from the routine lines */
    /* Both the Chinese and the English keywords are matched, or the colouring stops working as
       soon as the language is English */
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
    /* Theme tokens, not fixed dark colours: the skin can be a light one where pale grey log text
       disappears into the card */
    c.textLabel.textColor = bad ? RDt(@"bad", 1)
                       : good ? RDt(@"good", 1)
                              : RDt(@"sub", 1);
    return c;
}
@end

/* ---------- home ---------- */
/* Gear icon: eight teeth, one body ring and a centre hole, outline only. Drawing it costs a few
   microseconds and buys a shape that follows the skin colour and stays sharp at any scale — the
   glyph version gets taken over by the emoji font at 20 pt */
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

/* Theme mark: a pad outline with a d-pad and two face buttons, drawn in a 36-unit box so the
   Android top bar can use the same geometry. Template only, so the skin tint supplies the colour
   and nothing baked into the art can clash with a theme */
static UIImage *DSIPadMark(CGFloat size) {
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(size, size), NO, 0);
    CGContextRef g = UIGraphicsGetCurrentContext();
    if (!g) { UIGraphicsEndImageContext(); return nil; }
    CGContextScaleCTM(g, size / 36.0, size / 36.0);
    [[UIColor whiteColor] setStroke];
    [[UIColor whiteColor] setFill];
    UIBezierPath *body = [UIBezierPath bezierPathWithRoundedRect:CGRectMake(7.5, 11, 21, 14) cornerRadius:7];
    body.lineWidth = 1.9;
    [body stroke];
    UIBezierPath *across = [UIBezierPath bezierPath];
    [across moveToPoint:CGPointMake(11.8, 18)]; [across addLineToPoint:CGPointMake(16.2, 18)];
    across.lineWidth = 1.9; across.lineCapStyle = kCGLineCapRound;
    [across stroke];
    UIBezierPath *down = [UIBezierPath bezierPath];
    [down moveToPoint:CGPointMake(14, 15.8)]; [down addLineToPoint:CGPointMake(14, 20.2)];
    down.lineWidth = 1.9; down.lineCapStyle = kCGLineCapRound;
    [down stroke];
    UIBezierPath *b1 = [UIBezierPath bezierPathWithOvalInRect:CGRectMake(22.0 - 1.45, 17.2 - 1.45, 2.9, 2.9)];
    [b1 fill];
    UIBezierPath *b2 = [UIBezierPath bezierPathWithOvalInRect:CGRectMake(24.7 - 1.45, 17.2 - 1.45, 2.9, 2.9)];
    [b2 fill];
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    return [img imageWithRenderingMode:UIImageRenderingModeAlwaysTemplate];
}

/* Theme button: a painter's palette — outline, three paint dots, and a thumb notch punched out of
   the alpha so the button background shows through */
static UIImage *DSIPaletteIcon(CGFloat size) {
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(size, size), NO, 0);
    CGContextRef g = UIGraphicsGetCurrentContext();
    if (!g) { UIGraphicsEndImageContext(); return nil; }
    CGContextScaleCTM(g, size / 36.0, size / 36.0);
    [[UIColor whiteColor] setStroke];
    [[UIColor whiteColor] setFill];
    UIBezierPath *ring = [UIBezierPath bezierPathWithArcCenter:CGPointMake(18, 18) radius:8
                                                       startAngle:0 endAngle:M_PI * 2 clockwise:YES];
    ring.lineWidth = 1.8;
    [ring stroke];
    for (NSValue *v in @[[NSValue valueWithCGPoint:CGPointMake(13.2, 15.4)],
                         [NSValue valueWithCGPoint:CGPointMake(17.0, 13.0)],
                         [NSValue valueWithCGPoint:CGPointMake(21.0, 14.2)]]) {
        CGPoint p = v.CGPointValue;
        UIBezierPath *dot = [UIBezierPath bezierPathWithOvalInRect:CGRectMake(p.x - 1.55, p.y - 1.55, 3.1, 3.1)];
        [dot fill];
    }
    CGContextSaveGState(g);
    CGContextSetBlendMode(g, kCGBlendModeClear);
    CGContextFillEllipseInRect(g, CGRectMake(23.2 - 3.0, 22.2 - 3.0, 6.0, 6.0));
    CGContextRestoreGState(g);
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    return [img imageWithRenderingMode:UIImageRenderingModeAlwaysTemplate];
}

/* Link health: three signal arcs over a dot. Tinted green / amber / red by the caller; grey when
   no pad answers */
static UIImage *DSISignalIcon(CGFloat size) {
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(size, size), NO, 0);
    CGContextRef g = UIGraphicsGetCurrentContext();
    if (!g) { UIGraphicsEndImageContext(); return nil; }
    CGContextScaleCTM(g, size / 36.0, size / 36.0);
    [[UIColor whiteColor] setStroke];
    [[UIColor whiteColor] setFill];
    UIBezierPath *dot = [UIBezierPath bezierPathWithOvalInRect:CGRectMake(18 - 2.2, 25 - 2.2, 4.4, 4.4)];
    [dot fill];
    for (NSNumber *r in @[@6.0, @10.5, @15.0]) {
        UIBezierPath *arc = [UIBezierPath bezierPathWithArcCenter:CGPointMake(18, 25)
                                                           radius:r.doubleValue
                                                       startAngle:-M_PI * 0.82
                                                         endAngle:-M_PI * 0.18
                                                        clockwise:YES];
        arc.lineWidth = 2.0;
        arc.lineCapStyle = kCGLineCapRound;
        [arc stroke];
    }
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    return [img imageWithRenderingMode:UIImageRenderingModeAlwaysTemplate];
}

@interface PadVC : UIViewController
@property (nonatomic, strong) CAGradientLayer *bg;
@property (nonatomic, strong) UIImageView *bgImg;
@property (nonatomic, strong) UIVisualEffectView *bgFrost;
@property (nonatomic, strong) CAGradientLayer *bgVeil;
/* The top bar keeps only the link pill from the design: the separate jailbreak, pad count, RA
   state and latency readings are all folded away */
@property (nonatomic, strong) Pill *pLink;
@property (nonatomic, copy) NSString *cardSig;
@property (nonatomic, strong) UIView *emptyWrap;
@property (nonatomic, strong) UILabel *emptyLabel;
@property (nonatomic, strong) UIView *emptyRule;
@property (nonatomic, strong) NSMutableArray *radars;
@property (nonatomic, strong) UIScrollView *listWrap;
@property (nonatomic, strong) NSMutableDictionary *cards;
/* The unused cells of the fixed four: a dashed 「未接」 that stays put. Keyed by slot (0..3), not
   by creation order */
@property (nonatomic, strong) NSMutableDictionary *empties;
@property (nonatomic, strong) NSTimer *timer;
/* The bottom entry opens the target chooser: the physical PS / Xbox key does the same, but the
   iPad itself must reach the sheet by touch as well */
@property (nonatomic, strong) UIButton *raHint;
@property (nonatomic, strong) UILabel *fleet;   /* online / offline / empty summary */
@property (nonatomic, strong) UILabel *titleLabel, *subLabel, *emptyHint;
/* One latency number for the whole screen: there is one link, and repeating it per card is both
   cramped and contradictory */
@property (nonatomic, copy) NSString *latTxt;   /* last pill text; re-layout only when it changes */
@property (nonatomic, strong) UIButton *gear;
@property (nonatomic, strong) UIButton *themeBtn;
@property (nonatomic, strong) UIImageView *core;

@property (nonatomic) CFTimeInterval lastRender;
@property (nonatomic, strong) NSTimer *snapTimer;
/* Self-shot: while /tmp/dsipad_shot exists, write one Documents/ui.png every 3 s */
@property (nonatomic, strong) NSTimer *shotTimer;
/* state.json once a second: online/offline is derived from elapsed time, and writing it only on
   a packet would freeze it on the last one */
@property (nonatomic, strong) NSTimer *stateTimer;
/* A skin change rebuilds the whole page (colours, artwork and fonts are all decided in
   viewDidLoad). The rebuild is a class method rather than self.view.window: an old controller's
   timer still fires once more, and that round usually gets a window that has already been
   replaced, so the index is saved and the screen is not rebuilt — which the user sees as
   "picked it and the background stayed" */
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
        logLine(@"skin change: no usable window, screen not rebuilt");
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
    /* Nothing is rebuilt on launch: no push, no device. The history only serves as a name
       dictionary, so when a pad really comes back the first card already carries the right name.
       A skin or language change rebuilds the root controller in-process, and the device table has
       to survive that — clearing it would leave the next skin change with no phone IP, which shows
       up as "the iPad changed, the phone did not" */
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
    self.cards = [NSMutableDictionary dictionary];
    /* This new screen has not painted a card yet, so the old grey-card record is voided here; the
       next setOnline beat records it again */
    gGreyCards = [NSMutableSet set];
    self.view.backgroundColor = RD_BG;

    self.bg = [CAGradientLayer layer];
    self.bg.colors = @[(id)RD_BG.CGColor, (id)RDt(@"bg3", 1).CGColor, (id)RD_BG2.CGColor];
    self.bg.startPoint = CGPointMake(0, 0); self.bg.endPoint = CGPointMake(1, 1);
    [self.view.layer addSublayer:self.bg];

    /* Background art: the same file as on Android. A busy illustration (Longzhu's bright cover,
       for one) puts its own lettering and faces right under the title and empty-state copy, so the
       art is blurred into soft colour fields before the veil tints it. The ink theme skips the art
       entirely (paper needs the white space) */
    UIImage *bgImg = [UIImage imageNamed:[RDTheme cur].bgName ?: @"bg.jpg"];
    logLine([NSString stringWithFormat:@"skin %@ · bg %@", [RDTheme cur].key,
             [RDTheme cur].hideBg ? @"(no artwork)" : ([RDTheme cur].bgName ?: @"bg.jpg")]);
    writeStateJSON();   /* written on every rebuild: the skin on screen and the device table are
                            exactly what this file reports */
    if (bgImg && ![RDTheme cur].hideBg) {
        self.bgImg = [[UIImageView alloc] initWithFrame:self.view.bounds];
        self.bgImg.image = bgImg;
        self.bgImg.contentMode = UIViewContentModeScaleAspectFill;
        self.bgImg.clipsToBounds = YES;
        [self.view addSubview:self.bgImg];

        /* Light skins take the light material and dark skins the dark one; the veil below then
           paints the skin's own background colour over it at kBgVeilA */
        self.bgFrost = [[UIVisualEffectView alloc] initWithEffect:
                [UIBlurEffect effectWithStyle:[RDTheme cur].dark ? UIBlurEffectStyleDark
                                                                    : UIBlurEffectStyleLight]];
        self.bgFrost.frame = self.view.bounds;
        self.bgFrost.userInteractionEnabled = NO;
        [self.view addSubview:self.bgFrost];

        self.bgVeil = [CAGradientLayer layer];
        self.bgVeil.colors = @[(id)RDt(@"veil1", kBgVeilA[0]).CGColor,
                               (id)RDt(@"veil2", kBgVeilA[1]).CGColor,
                               (id)RDt(@"veil3", kBgVeilA[2]).CGColor];
        self.bgVeil.startPoint = CGPointMake(0, 0); self.bgVeil.endPoint = CGPointMake(0, 1);
        [self.view.layer addSublayer:self.bgVeil];
    }

    CGFloat w = self.view.bounds.size.width;

    /* Top bar, redrawn: the same pad emblem Android uses sits in a soft accent tile on the left,
       then the title and subtitle. On the right the link badge, theme entry and settings are all
       34 pt icon buttons, so the bar carries no words and nothing that clashes with a skin */
    UIView *markBg = [[UIView alloc] initWithFrame:CGRectMake(24, 16, 36, 36)];
    markBg.backgroundColor = RDt(@"accentSoft", 1);
    markBg.layer.cornerRadius = 12;
    [self.view addSubview:markBg];
    UIImageView *mark = [[UIImageView alloc] initWithFrame:CGRectMake(2, 2, 32, 32)];
    mark.image = DSIPadMark(32);
    mark.contentMode = UIViewContentModeCenter;
    mark.tintColor = RD_TEXT;
    [markBg addSubview:mark];

    self.titleLabel = [[UILabel alloc] initWithFrame:CGRectMake(70, 14, 180, 38)];
    self.titleLabel.text = @"DsiPad";
    self.titleLabel.font = [UIFont fontWithName:@"AvenirNext-Heavy" size:28] ?: [UIFont boldSystemFontOfSize:28];
    self.titleLabel.textColor = RD_ACCENT;
    [self.view addSubview:self.titleLabel];

    self.subLabel = [[UILabel alloc] initWithFrame:CGRectMake(24, 58, 300, 16)];
    self.subLabel.text = RDDeviceLabel();
    self.subLabel.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.subLabel.textColor = RD_SUB;
    [self.view addSubview:self.subLabel];

    self.gear = [UIButton buttonWithType:UIButtonTypeSystem];
    self.gear.frame = CGRectMake(w - 50, 21, 34, 34);
    /* The gear is a drawn outline, not the ⚙ glyph: on this machine that character comes from the
       colour emoji font, which at 20 pt is a blurred blob with coloured fringes and cannot follow
       the theme colour. A template image takes only the alpha and tintColor supplies the colour */
    [self.gear setImage:DSIGearIcon(21) forState:UIControlStateNormal];
    self.gear.tintColor = RDt(@"ink", 1);
    self.gear.backgroundColor = RD_CARD;
    self.gear.layer.cornerRadius = 12;
    self.gear.layer.borderWidth = 1.0 / [UIScreen mainScreen].scale;
    self.gear.layer.borderColor = RD_LINE.CGColor;
    [self.gear addTarget:self action:@selector(openSettings) forControlEvents:UIControlEventTouchUpInside];
    /* The self-tap hook finds a control by name: coordinates follow the layout, the name does not */
    self.gear.accessibilityIdentifier = @"gear";
    self.gear.accessibilityLabel = T(@"设置", @"Settings");
    [self.view addSubview:self.gear];

    /* Theme: one tap opens the skin picker. The button is a palette icon on solid accentSoft tinted
       in body text colour: accent on accentSoft is only 1.5:1 in the default skin and 3.5:1 in
       galaxy, while body text on accentSoft is at least 9:1 across all 30 skins */
    self.themeBtn = [UIButton buttonWithType:UIButtonTypeSystem];
    self.themeBtn.frame = CGRectMake(w - 92, 21, 34, 34);
    [self.themeBtn setImage:DSIPaletteIcon(34) forState:UIControlStateNormal];
    self.themeBtn.tintColor = RD_TEXT;
    self.themeBtn.backgroundColor = RDt(@"accentSoft", 1);
    self.themeBtn.layer.cornerRadius = 12;
    [self.themeBtn addTarget:self action:@selector(tapTheme) forControlEvents:UIControlEventTouchUpInside];
    self.themeBtn.accessibilityIdentifier = @"themeBtn";
    self.themeBtn.accessibilityLabel = T(@"主题", @"Theme");
    [self.view addSubview:self.themeBtn];

    /* Right-hand row: link health, theme, gear — three icon buttons of one size, 8 pt apart */
    self.pLink = [[Pill alloc] init];
    self.pLink.frame = CGRectMake(w - 134, 21, 34, 34);
    [self.view addSubview:self.pLink];
    [self.pLink setOn:NO color:RD_SUB text:T(@"链路 —", @"link —")];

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
    /* The empty state is the face of the whole skin: no emoji, but a seal with the theme glyph,
       set in a serif for the period themes */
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
    /* A fainter inset ring, like the rim of a seal */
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

    /* A short rule under the title separates 「等待」 from the explanation */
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

    /* The card area has to scroll: with P1-P4 all online it is 4 cards of 208 pt, 832 pt, which
       does not fit in portrait */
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

    /* Opening RetroArch no longer gets a button: the PS / Xbox key on the pad is that switch, and
       a big button only made it look mandatory. One line of text is left, and nothing has to be
       tapped first when RA is not running */
    self.raHint = [UIButton buttonWithType:UIButtonTypeCustom];
    self.raHint.frame = CGRectMake(24, self.view.bounds.size.height - 76, w - 48, 56);
    self.raHint.accessibilityIdentifier = @"guideEntry";
    NSString *targetName = targetDisplayName();
    [self.raHint setTitle:T([NSString stringWithFormat:@"PS / XBOX 键打开 %@；再按一次回到这里", targetName],
                             [NSString stringWithFormat:@"PS / XBOX button opens %@; press again to come back", targetName])
                  forState:UIControlStateNormal];
    self.raHint.titleLabel.textAlignment = NSTextAlignmentCenter;
    self.raHint.titleLabel.numberOfLines = 2;
    self.raHint.titleLabel.lineBreakMode = NSLineBreakByWordWrapping;
    self.raHint.titleLabel.font = [UIFont fontWithName:@"Menlo" size:12] ?: [UIFont systemFontOfSize:12];
    self.raHint.layer.cornerRadius = 28;
    self.raHint.layer.borderWidth = 1;
    self.raHint.layer.masksToBounds = YES;
    [self.raHint addTarget:self action:@selector(openAppChooser) forControlEvents:UIControlEventTouchUpInside];
    [self.view addSubview:self.raHint];

    /* Summary under the wall: online / offline / empty, numbers that match the four cells at a
       glance */
    self.fleet = [[UILabel alloc] initWithFrame:CGRectMake(24, self.view.bounds.size.height - 104, w - 48, 18)];
    self.fleet.font = [UIFont fontWithName:@"Menlo" size:11] ?: [UIFont systemFontOfSize:11];
    self.fleet.textColor = RDt(@"dim", 1);
    self.fleet.textAlignment = NSTextAlignmentRight;
    [self.view addSubview:self.fleet];

    [self startRadar];
    [self layoutUI];
    startListener();
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(render) name:@"DsiPadUpdate" object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(openAppChooser) name:@"DsiPadOpenChooser" object:nil];
    /* The receive thread no longer pushes the UI per packet; a snapshot is taken here at 8 fps */
    self.snapTimer = [NSTimer scheduledTimerWithTimeInterval:0.12 target:self selector:@selector(pumpSnapshots) userInfo:nil repeats:YES];
    [self refreshPills];
    self.timer = [NSTimer scheduledTimerWithTimeInterval:1.5 target:self selector:@selector(refreshPills) userInfo:nil repeats:YES];
    /* The probe file has to move with time too: a card greys because time passed, not because
       another packet arrived. Writing it only on a packet would freeze state.json on the last one
       after the phone is switched off, which reads as permanently online */
    self.stateTimer = [NSTimer scheduledTimerWithTimeInterval:1.0 target:self selector:@selector(tickState) userInfo:nil repeats:YES];
    /* For self-checks: touch /tmp/dsipad_shot on the device and the app writes the current screen
       to Documents/ui.png every 3 s. A jailbroken iPad has no screenshot tool, so a layout change
       can only be checked through an image the app produces itself */
    self.shotTimer = [NSTimer scheduledTimerWithTimeInterval:3.0 target:self selector:@selector(maybeShoot) userInfo:nil repeats:YES];
    /* Self-check: to shoot the settings or theme page, drop the matching flag file into the
       sandbox and it opens by itself after launch for the self-shot to capture */
    {
        NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];
        if ([[NSFileManager defaultManager] fileExistsAtPath:[docs stringByAppendingPathComponent:@"shot.settings"]])
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{ [self openSettings]; });
        if ([[NSFileManager defaultManager] fileExistsAtPath:[docs stringByAppendingPathComponent:@"shot.theme"]])
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{ [self tapTheme]; });
        if ([[NSFileManager defaultManager] fileExistsAtPath:[docs stringByAppendingPathComponent:@"shot.target"]])
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(3 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{ [self openAppChooser]; });
    }
}

/* Rewrite the probe once a second: a card's online mark is derived from elapsed time, so without
   a rewrite it would never turn offline */
- (void)tickState {
    writeStateJSON();
}

- (void)maybeShoot {
    NSString *docs = [NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, YES) firstObject];

    /* For self-checks: drop a picktheme file holding a skin key and the real skin-picking flow runs
       within 3 s. The screen cannot be tapped on a jailbroken device, so "iPad changes skin, does
       the phone follow" can only be checked through this hook */
    NSString *pickFlag = [docs stringByAppendingPathComponent:@"picktheme"];
    if ([[NSFileManager defaultManager] fileExistsAtPath:pickFlag]) {
        NSString *key = [[NSString stringWithContentsOfFile:pickFlag encoding:NSUTF8StringEncoding error:NULL]
                         stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        [[NSFileManager defaultManager] removeItemAtPath:pickFlag error:nil];
        if (key.length) [self pickThemeByKey:key];
    }

    /* For self-checks: drop a tap.json ({"id":"themeBtn"}), and the control is found by name,
       hitTest is run at its own position and sendActions fires the real target-action. A jailbroken
       device cannot be tapped, but "the button reaches its handler" should not rest on a human
       reading a screenshot: a wrong landing point (covered by another view) and a broken
       connection are two different reds. */
    [self runTapRequest:docs];

    /* The flag file has to live in the app sandbox: /tmp is outside it and the app cannot see it */
    NSString *flag = [docs stringByAppendingPathComponent:@"shot.on"];
    if (![[NSFileManager defaultManager] fileExistsAtPath:flag]) return;
    /* Sheets have to be capturable too: settings and theme are presented, so the topmost layer is
       what gets shot */
    UIView *v = self.presentedViewController.view ?: self.view;
    UIGraphicsBeginImageContextWithOptions(v.bounds.size, NO, 1);
    [v.layer renderInContext:UIGraphicsGetCurrentContext()];
    UIImage *img = UIGraphicsGetImageFromCurrentImageContext();
    UIGraphicsEndImageContext();
    NSData *d = UIImagePNGRepresentation(img);
    [d writeToFile:[docs stringByAppendingPathComponent:@"ui.png"] atomically:YES];
}

/* Find a control by accessibilityIdentifier: coordinates follow the layout, the name does not */
- (UIView *)viewWithIdentifier:(NSString *)ident in:(UIView *)root {
    if (!root || ident.length == 0) return nil;
    if ([root.accessibilityIdentifier isEqualToString:ident]) return root;
    for (UIView *v in root.subviews) {
        UIView *f = [self viewWithIdentifier:ident in:v];
        if (f) return f;
    }
    return nil;
}

/* Tap by name: the hit test runs against the real layout, the trigger goes through the real
   target-action, and the result is written to tap.out.json.
   Two conclusions are reported apart:
   - landed: at a point inside the control itself, hitTest really returns it (or a subview). False
     means something covers it and a finger would not reach it.
   - sent: it is a UIControl and really dispatched TouchUpInside. False means no handler is wired.
   0.8 s later one more beat records what this tap opened (modal) and the current skin. */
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

    /* The search root has to be the topmost layer: the theme page is presented full screen and
       PadVC's view is out of the window meanwhile, so using self.view.window as the root would never
       find a tile button (found=false, which looks like "no such button") */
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
        /* Which view the hit landed on has to be readable at a glance: when the class name is not
           enough, the frame and the parent say which layer covered the button */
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

/* Run the same path a tile tap takes, keyed by name: repaint this device and send THEME to
   Android */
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

/* The only implementation of a skin change: a tile tap (ThemePickVC onPick) and the picktheme
   file hook both come here. The two paths used to be copies, and the second copy was missing the
   timer-stop step — after the rebuild the old controller's timer stayed alive and kept writing the
   probe, so a "background changed" seen in a report could come from that ghost. */
- (void)applyThemeAtIndex:(NSInteger)idx {
    NSArray *all = [RDTheme all];
    if (idx < 0 || idx >= (NSInteger)all.count) return;
    themeIdxSave(idx);
    gTheme = nil;
    writeStateJSON();
    /* Repaint this device and tell Android to switch to the same skin */
    sendThemeToPhones([all[(NSUInteger)idx] key]);
    [self stopTimersForRebuild];
    [PadVC rebuildRoot];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    self.bg.frame = self.view.bounds;    self.bgImg.frame = self.view.bounds;
    self.bgFrost.frame = self.view.bounds;
    self.bgVeil.frame = self.view.bounds;
    [self layoutUI];
}

/* The top bar is laid out right to left as three identical 34 pt icon buttons 8 pt apart: gear
   against the right edge, the palette to its left, the link badge further left, the mark, title
   and subtitle keep the left */
- (void)layoutTopBar {
    CGFloat w = self.view.bounds.size.width;
    CGFloat bh = 34, by = 21, gap = 8;
    CGFloat x = w - 16 - bh;
    self.gear.frame = CGRectMake(x, by, bh, bh);
    x -= gap + bh;
    self.themeBtn.frame = CGRectMake(x, by, bh, bh);
    x -= gap + bh;
    self.pLink.frame = CGRectMake(x, by, bh, bh);
}

- (void)layoutUI {
    CGFloat w = self.view.bounds.size.width, h = self.view.bounds.size.height;
    self.titleLabel.frame = CGRectMake(70, 14, MIN(180, w - 70 - 140), 38);
    self.subLabel.frame = CGRectMake(24, 58, 300, 16);
    [self layoutTopBar];

    /* Cards start 30 pt under the title bar: the old 132 left the 58 pt gap between a bar that
       ends at 74, which made the bar look unusually tall. The number follows the bar, it is not a
       standalone constant */
    CGFloat top = 96;
    CGFloat bottomBar = 92;
    self.emptyWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    CGPoint center = CGPointMake(w / 2, MIN(140, (h - top - bottomBar) / 2 - 30));
    for (UIView *v in self.radars) v.center = center;
    self.core.center = center;
    /* The outermost radar ring has radius 75, so text has to start below its bottom edge; the old
       hard-coded +60 sat on the ring */
    CGFloat ty = center.y + 75 + 12;
    self.emptyLabel.frame = CGRectMake(0, ty, w, 26);
    self.emptyRule.center = CGPointMake(w / 2, ty + 40);
    self.emptyHint.frame = CGRectMake(0, ty + 50, w, 18);
    self.fleet.frame = CGRectMake(24, h - 104, w - 48, 18);
    self.raHint.frame = CGRectMake(24, h - 76, w - 48, 56);
    [self refreshLatencyPill];   /* with no pad the pill still shows a dash; it must not be empty */

    self.listWrap.frame = CGRectMake(0, top, w, h - top - bottomBar);
    self.raHint.frame = CGRectMake(24, h - 76, w - 48, 56);

    /* Card width follows the screen */
    for (NSString *k in self.cards) {
        DevCard *c = self.cards[k];
        CGRect f = c.frame; f.size.width = RDCardW(w); c.frame = f;
    }
    self.lastRender = 0;
    [self render];
    /* Layout and render are both done, so only now does the skin on screen count. It is written
       here rather than in applyThemeAtIndex: that function only changes the model, and when a
       rebuild fails (no window) the screen stays on the old skin — the probe has to show that */
    gPaintedTheme = [RDTheme cur].key;
    writeStateJSON();
}

- (void)forgetDevice:(NSString *)key {
    /* One tap deletes the record with no confirm/cancel sheet: the action is reversible, the pad
       reappears as soon as it is plugged in or the on-screen pad is opened again, so there is
       nothing to ask */
    NSDictionary *info = gDevices[key];
    NSString *ip = info[@"ip"];
    [self.cards[key] removeFromSuperview];
    [self.cards removeObjectForKey:key];
    if (key.length) [gGreyCards removeObject:key];
    [gDevices removeObjectForKey:key];
    [gGone removeObjectForKey:key];   /* forget the cached name too, or it resurfaces on the next plug-in */
    /* Clear the receive snapshot as well, or the 8 fps pump rebuilds the card at once */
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
        /* Clear this cell so the 8 fps pump does not rebuild the card at once.
           seq must not be touched here: it is the parity lock between the receive thread and the UI
           thread, and incrementing it from the main thread flips the parity, after which every
           packet for this cell is discarded as "read while half written" and the card never comes
           back. The right move is to align lastSeenSeq with the current value — the data did not
           change, so the pump does not repaint. */
        if (hit) { s->used = 0; s->hasId = 0; s->did[0] = 0; s->lastSeenSeq = s->seq; }
    }
    /* Android also keeps this device's port binding and key mapping: delete those too, or the next
       connection comes back with the old settings and nothing was really forgotten */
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

/* At 8 fps the receive snapshot lands in the UI model; the 60 pps packets never reach the main
   thread */
- (void)pumpSnapshots {
    gSnapAny = 0;
    for (int i = 0; i < 16; i++) {
        DsSnap *s = &gSnap[i];
        unsigned long long q1 = s->seq;
        if (!s->used || (q1 & 1ULL)) continue;
        /* The 8 fps pump scans the same cell over and over; with no new packet, do not walk it
           again, or "back online / slot reset" logs repeat every 0.12 s and cards keep being
           cleared */
        if (q1 == s->lastSeenSeq) continue;
        DsSnap c = *s;
        if (s->seq != q1) continue;          /* read while half written; try again next round */
        s->lastSeenSeq = q1;

        char kb[16];
        snprintf(kb, sizeof(kb), "pad%d%c", c.padNo, c.src ? c.src : 'K');
        /* A physical pad with neither id nor name is the moment right after a boot or a reconnect
           when NAME/ID have not arrived yet. Building a card by port then would only have to be
           merged two seconds later when the id shows up, which the user sees as "switching P makes
           a new pad". Skip this frame; the next packet (tens of ms later) or the NAME packet
           (within two seconds) supplies the identity */
        if (c.src == 'K' && !c.name[0] && !(c.hasId && c.did[0])) continue;
        /* Card identity: the on-screen pad is unique per device and always virtV; a physical pad
           uses the id Android supplies and has nothing to do with the port — another USB port or
           several replugs are still one card. When an old build sends DS4P with no id, the legacy
           key of port plus type is used */
        NSString *key;
        if (c.src == 'V') key = @"virtV";
        else if (c.hasId && c.did[0]) key = [NSString stringWithFormat:@"K:%s", c.did];
        else key = [NSString stringWithUTF8String:kb];
        /* The id packet is low rate and may arrive a step late right after a restart or a port
           change. If a K:<id> card with the same name already exists, take that one over — otherwise
           a padNK card is built by port first and merged two seconds later, which looks like
           "another new pad appeared" */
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
            /* One line says who, on which slot, and of what kind, rather than two impersonal
               technical lines */
            logLine([NSString stringWithFormat:T(@"新设备 · P%d · %@%@", @"new pad · P%d · %@%@"),
                     c.padNo + 1,
                     (c.src == 'V') ? T(@"屏幕手柄", @"on-screen") : T(@"实体手柄", @"physical"),
                     c.name[0] ? [NSString stringWithFormat:@" · %@", [NSString stringWithUTF8String:c.name] ?: @""] : @""]);
            /* A new device gets the current skin once on arrival: the phone may have been asleep
               when the skin changed and only remembers the old one. Android applies THEME without
               replying, so this cannot ping-pong */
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
        /* A familiar face is back: name and source are filled from last time, so a late NAME packet
           does not flash an empty name first */
        NSDictionary *was = gGone[key];
        if (was) {
            if (!info[@"name"] && [was[@"name"] length]) info[@"name"] = was[@"name"];
            if (!info[@"srcTag"]) info[@"srcTag"] = was[@"srcTag"];
            if (!info[@"padNo"]) info[@"padNo"] = was[@"padNo"];
        }
        /* ---- session decision ----
           1. Same slot silent for over 3 s and a packet arrives = back online: bars, latency and
              counters all cleared
           2. Name on the same slot changed = another pad took it: history is void as well
           3. One physical pad changed port (same name) -> drop the old slot's card */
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
                /* The cumulative count on the ds4net side does not reset on a reconnect, so store
                   a baseline and work off the difference */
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
                /* Only the old port-named cards (pad3K and the like) are cleaned up: the new key
                   K:<id> does not follow the port, so one device cannot leave a second card behind
                   after a port change */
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
        /* Use the packet's real arrival time, never now: the pump keeps running after a device
           drops, and now would leave the card saying "just now" and looking online forever */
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
        info[@"rx"] = @(c.rx);
        info[@"ry"] = @(c.ry);
        info[@"l2"] = @(c.l2);
        info[@"r2"] = @(c.r2);
        if (c.src == 'K') { info[@"slot"] = @1; info[@"srcTag"] = T(@"实体", @"Wired"); }
        if (c.hasId && c.did[0]) info[@"did"] = [NSString stringWithUTF8String:c.did];
        else if (c.src == 'V') { info[@"slot"] = @2; info[@"srcTag"] = T(@"屏幕", @"Screen"); }
        else {
            if (c.padNo >= 0 && c.padNo < 8) info[@"slot"] = @(c.padNo + 1);
            info[@"srcTag"] = @"";
        }
        gLastHex = info[@"hex"];

        /* Three-second buckets: when the bucket id changes, the previous one is pushed into bars */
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

        /* Button changes are no longer logged: one line per press is nothing but noise. To debug a
           button, the △○✕□ chips, the stick and the bars on the card are the live view. */
    }
    /* Call renderInner unconditionally; it throttles itself to 0.12 s. With packets it refreshes
       the numbers, without packets it keeps "offline N s" on screen */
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

/* Cut this instance's timers and notifications before a rebuild: if the old controller stays alive
   after rebuildRoot it keeps polling and keeps writing the probe, and a report can no longer tell
   the new screen from a write by that ghost */
- (void)stopTimersForRebuild {
    [self.snapTimer invalidate]; self.snapTimer = nil;
    [self.timer invalidate]; self.timer = nil;
    [[NSNotificationCenter defaultCenter] removeObserver:self];
}

/* Theme change: present the grid to pick from. Colours are spread across the views, so rebuilding
   into a new VC after the pick is the cleanest way */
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

/* Guide-key target sheet: the pick persists the shared target, refreshes every card's guide
   label, and asks the resident daemon to bring that target up. The daemon tracks the front app,
   so a later guide-key edge can return to the board. */
- (void)openAppChooser {
    /* Press the key again to close the sheet, the way the ○ back does. */
    if ([self.presentedViewController isKindOfClass:[AppTargetVC class]]) {
        [self.presentedViewController dismissViewControllerAnimated:NO completion:nil];
        return;
    }
    AppTargetVC *v = [[AppTargetVC alloc] init];
    v.modalPresentationStyle = UIModalPresentationOverCurrentContext;
    v.onPick = ^(NSString *key) {
        gOpenTarget = key;
        targetSave(key);
        udp_send_once(@"127.0.0.1", PORT_DATA, [NSString stringWithFormat:@"%s%@", TOK_OPEN, key]);
        [[NSNotificationCenter defaultCenter] postNotificationName:@"DsiPadUpdate" object:nil];
    };
    [self presentViewController:v animated:NO completion:nil];
}

- (void)refreshPills {
    [self render];
    /* One line when the card set changes: this iPad cannot be screenshotted, so when a card "did
       not appear" or "flashed and went", this line in the log is the only evidence */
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
        /* Only identity is stored, never online/offline, so the first card after a restart already
           carries its real name instead of a row of grey cards at boot */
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
    /* One pill is left in the top bar and layoutUI places it against the right edge, so there is
       nothing to lay out here */
}

- (void)render {
    @try {
        [self renderInner];
    } @catch (NSException *e) {
        logLine([NSString stringWithFormat:T(@"!! render 异常 %@: %@", @"!! render error %@: %@"), e.name, e.reason]);
    }
}

- (void)renderInner {
    /* Throttling went from two layers to one: the snapshot pump already ticks at 0.12 s, and a
       second 0.12 s gate here only offset the two timers' phases and threw away half the frames,
       which made the stick look like it stuttered. Loosened to 0.05 s, the real rate is the pump's */
    CFTimeInterval now = CACurrentMediaTime();
    if (now - self.lastRender < 0.05) return;
    self.lastRender = now;
    /* The top bar icons are templates tinted by the skin, so a theme change needs no title swap
       here; refreshLatencyPill still repaints the link badge on every tick */
    NSString *targetName = targetDisplayName();
    [self.raHint setTitle:T([NSString stringWithFormat:@"PS / XBOX 键打开 %@；再按一次回到这里", targetName],
                             [NSString stringWithFormat:@"PS / XBOX button opens %@; press again to come back", targetName])
                  forState:UIControlStateNormal];
    [self.raHint setTitleColor:RD_SUB forState:UIControlStateNormal];
    self.raHint.layer.borderColor = RD_LINE.CGColor;
    self.raHint.layer.backgroundColor = RD_CARD2.CGColor;
    [self refreshLatencyPill];   /* before the return, so the empty state updates too */

    /* A dropped link does not pull the card at once: two seconds without a packet only demotes it
       to offline — same position, buttons and stick frozen on the last frame, bars flattened. The
       card used to be removed outright, which rearranged the whole wall with four pads and looked
       like "the pad jumped away by itself"; and one kill of the phone app made the whole virtual-pad
       card vanish on the iPad, leaving no way to tell a drop from a pad never connected.
       A grey card cannot stay forever, though: past the offline limit with no packet it is really
       gone (phone switched off, on-screen pad dismissed without GONE), and it would only hold the
       cell while suggesting it can still connect. The name cache in gGone keeps it recognisable */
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
        /* The receive snapshot has to go too: the 8 fps pump would rebuild the card from it */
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

    /* Cards are cleared first: a device that is gone fades out and is removed. This happens before
       the empty-list return, or the last card becomes an invisible zombie that resurfaces when the
       next pad comes online */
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
    /* A fixed 2x2 of four cells: cards take the slot Android assigned, P1..P4, and an unused cell
       shows a dashed 「未接」. Adding or removing a pad moves nothing; only that cell swaps between
       card and empty, which reads as a plug event rather than a reshuffle */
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
    /* Hide every dashed card from the previous round first and reveal the ones that get a slot
       below. They are keyed by slot, not by creation order: stored in an array and indexed by slot,
       the second round filled the wrong entries and stacked two 「未接」 in one cell */
    for (NSNumber *k in self.empties) ((EmptyCard *)self.empties[k]).hidden = YES;
    CGFloat cwid = RDCardW(w);
    double best = -1;   /* one latency for the whole screen: the smallest among live pads */
    NSInteger idx = 0;
    NSMutableArray *ips = [NSMutableArray array];   /* devices drawn this round, used to kill zombies */
    for (NSInteger slot = 0; slot <= SLOTS; slot++) {
        NSString *ip;
        BOOL isSlot = (slot < SLOTS);
        if (isSlot) ip = slotKey[@(slot)];
        else {
            /* Beyond four: keep laying them out behind, no second set of rules */
            for (NSString *k in extraKeys) { ip = k; break; }
            if (!ip) break;
            [extraKeys removeObjectAtIndex:0];
        }
        CGRect fr = CGRectMake(24 + (idx % 2) * (cwid + 16), 6 + (idx / 2) * 316, cwid, 300);
        idx++;

        if (!ip) {
            /* An empty cell: the dashed card of the fixed four, cached by slot and not rebuilt */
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
        /* The badge shows the port Android really assigned (the pad number in the packet), not a
           slot guessed from the source. A physical pad on P3 over there must read P3 here */
        int padNo = [info[@"padNo"] intValue];
        int badgeNo = (info[@"padNo"] != nil) ? (padNo + 1) : 1;
        NSString *tag = info[@"srcTag"] ?: @"";
        /* The badge keeps just "P3": the name needs the row to its right, and "P3 实体" would eat
           the space */
        c.badge.text = [NSString stringWithFormat:@"P%d", badgeNo];
        /* The guide label shows the shared target the phone chose, not per-card state */
        c.guideTip.text = targetDisplayName();
        /* This line is the pad's real name passed through by Android; a familiar face that just
           came back takes its last name from gGone first */
        NSString *nm = info[@"name"];
        if (!nm.length) nm = gGone[ip][@"name"];
        if (!nm.length && [tag isEqualToString:T(@"屏幕", @"Screen")]) nm = T(@"屏幕手柄", @"On-screen pad");
        if (nm.length) {
            if (![info[@"name"] isEqualToString:nm]) info[@"name"] = nm;
            c.ip.text = nm;
        } else if (!c.ip.text.length) {
            c.ip.text = [NSString stringWithFormat:@"P%d", badgeNo];   /* fallback for a name never seen */
        }
        double rtt = [info[@"rtt"] doubleValue];
        if (online && rtt > 0 && (best < 0 || rtt < best)) best = rtt;
        /* The subtitle says the state first, then the carried count: when offline the number is
           frozen on the last frame, and it must not look alive */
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
        /* Offline leaves buttons and stick on the last frame: no new values, so the card is still */
        if (online) {
            [c setButtons:[info[@"btn"] intValue]];
            [c setDpadX:[info[@"fA"] intValue] y:[info[@"fB"] intValue]];
            [c setStickX:[info[@"lx"] doubleValue] y:[info[@"ly"] doubleValue]];
            [c setRightStickX:[info[@"rx"] doubleValue] y:[info[@"ry"] doubleValue]];
            [c setShoulders:[info[@"btn"] intValue] l2:[info[@"l2"] doubleValue] r2:[info[@"r2"] doubleValue]];
            [c setTraffic:(info[@"bars"] ?: @[])];
        }
        [c setLatency:rtt online:online];
        NSString *kkey = ip;
        c.onForget = ^{ [self forgetDevice:kkey]; };
        c.onGuide = ^{ [self openAppChooser]; };
        /* The ✕ on a card gets a per-device name: every card differs, and the self-tap hook has to
           reach one specific card */
        c.forget.accessibilityIdentifier = [@"forget:" stringByAppendingString:kkey];
    }
    /* The dashed cards were already handled above: all hidden before this loop and revealed as
       they get a slot. This used to patch by array index, so a shifted slot hid the wrong card and
       stacked two 「未接」 in one cell */

    /* Total card height is the content height; it follows pad changes, or the extra cards cannot
       be scrolled to */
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
        [self layoutPills];   /* a change in digit count widens the pill, so the others shift along */
    }
}

/* The latency pill refreshes on its own: it used to sit at the end of renderInner, but "no device"
   returns early, so the pill stayed an empty shell in three cases — empty state, just started, and
   a device that had only just dropped */
- (void)refreshLatencyPill {
    double best = -1;
    for (NSString *k in gDevices) {
        double rtt = [gDevices[k][@"rtt"] doubleValue];
        if (rtt > 0 && (best < 0 || rtt < best)) best = rtt;
    }
    /* The wording follows the design: 「链路 18 ms」. With no device it is 「链路 —」, never an empty
       shell */
    NSString *latTxt = best > 0
            ? (gZh ? [NSString stringWithFormat:@"链路 %.0f ms", best]
                   : [NSString stringWithFormat:@"link %.0f ms", best])
            : (gZh ? @"链路 —" : @"link —");
    if ([latTxt isEqualToString:self.latTxt ?: @""]) return;
    self.latTxt = latTxt;
    /* The latency moves every 0.12 s and logging each change floods the event stream with
       "链路 155 ms": one line every 10 s at most, enough to read a trend while debugging */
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
    /* After a suspension the old UDP binding no longer receives (symptom: a pad is plugged in but
       no card ever appears). Coming back to the foreground rebuilds the whole listener, and the log
       shows a new 「开始监听」 */
    listen_on(gLisPort > 0 ? gLisPort : PORT_APP);
    /* The probe socket is equally dead after a suspension, which pins the latency at 「—」. It is
       reopened in the foreground and the old thread exits on its own through the generation check */
    startLatencyProbe();
}
@end

/* Android changed the theme: persist to NSUserDefaults, drop the cache, rebuild the whole screen.
   THEME is deliberately not echoed back here, or the two ends would keep triggering each other */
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

/* A language change swaps the whole set of strings, so rebuilding the root controller is the
   simplest route; device state lives in globals and survives the rebuild */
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
        gOpenTarget = targetLoad();
        return UIApplicationMain(argc, argv, nil, NSStringFromClass([AppDelegate class]));
    }
}
