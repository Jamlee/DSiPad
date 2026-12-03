// ds4net.c —— 安卓端手柄转发（热插拔，最多 4 个手柄 → iPad 的 1P–4P）
//
// 运行身份：adb shell（需 input 组权限），无需 root
// 行为：每 2s 扫 /dev/input/event*，接上就抓取并开始转发，拔掉就释放；端口归属由 App 下发。
// 上行：UDP → iPad，60Hz
//   DS4P <port> <seq> <bits> <lx> <ly> <rx> <ry> <l2> <r2> <hatX> <hatY>
// 控制：本机 UDP 127.0.0.1:9101
//   PING   → "STATUS run=1 pads=<n>\nDEV <port> <pkts> <name>..."
//   CONF   → 应用配置并落盘（k=v;k=v;...）
//   LOG    → 回最近 40 行运行日志
//   SAVE   → 立即落盘
// 配置文件：/data/local/tmp/ds4ipad.conf
//   IP=192.168.31.123
//   PORT=9000
//   TIMEOUT=10
//   DEV0NAME=Wireless Controller / DEV0PORT=1     (名字 → 端口，0=未分配)
//   MAP1=0,1,2,3,4,5,6,7,8,9,10,11                (RetroPad 目标位 ← 源 bit)
//
// 编译（NDK）：
//   aarch64-linux-android26-clang -O2 -o ds4net ds4net.c

#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/ioctl.h>
#include <sys/select.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <linux/input.h>
#include <pthread.h>
#include <time.h>

#define MAXP     4
#define CONFIG   "/data/local/tmp/ds4ipad.conf"
#define CTRL_PORT 9101
#define RING     64

/* 老 NDK 的 input.h 里没有十字键的 BTN_DPAD_*，Xbox 手柄会走这几个码 */
#ifndef BTN_DPAD_UP
#define BTN_DPAD_UP    0x220
#define BTN_DPAD_DOWN  0x221
#define BTN_DPAD_LEFT  0x222
#define BTN_DPAD_RIGHT 0x223
#endif
#ifndef ABS_GAS
#define ABS_GAS   0x09
#define ABS_BRAKE 0x0a
#endif

/* 老 NDK 的 input.h 没有 uniq，自己按内核的 ioctl 编码补一个 */
#ifndef EVIOCGUNIQ
#define EVIOCGUNIQ(len) _IOC(_IOC_READ, 'E', 0x08, len)
#endif

typedef struct {
    int  fd;
    char path[64];
    char name[96];
    /* 设备唯一身份：优先生成 uniq（蓝牙手柄就是它的 MAC），
       没有 uniq 的退回名字，同型号多支再排 name#2、name#3。
       上线/离线/忘记、iPad 上的卡片，全都认这个 id，不认端口号 */
    char id[64];
    volatile int present;
    volatile int dead;
    volatile int port;          /* 1..4，0 = 未分配 */

    struct input_absinfo ax, ay, arx, ary, az, arz;

    volatile int bits;
    volatile int hatX, hatY;
    volatile int lx, ly, rx, ry, l2, r2;
    volatile long pkts;
    int dpUp, dpDown, dpLeft, dpRight;   /* 十字键走按键码的手柄（Xbox 360 等） */
} Pad;

static Pad  gPads[MAXP];
static char gDevName[MAXP][96];      /* 名字→端口 绑定表 */
static char gDevId[MAXP][64];        /* 设备 id→端口 绑定表（新，优先用这个） */
static int  gDevPort[MAXP];
/* 本次 CONF 里这条记录是否明确带了端口：
   只有用户在 App 里亲手挪动手柄才会带。其余下发（改映射、静音、刷新回写）
   一律不带，这时不能拿表里的旧端口去纠正正在跑的设备 —— 那就是
   「P1 改成 P3，过一会儿自己变回去」的来源 */
static int  gPortExp[MAXP];
/* 用户显式"关闭"的手柄：扫到了也不打开、不独占、不发包，而且不参与自动分配 */
static char gOffName[8][96];
static char gOffId[8][64];
static int  gOffCnt;
/* 按端口静音：手柄照抓、本地照用，只是不推给 iPad（P1..P4 各一位） */
static volatile int gMute[MAXP];
static int  gMap[MAXP][12];
static char gIP[64]  = "192.168.31.123";
static int  gPort    = 9000;
static int  gTimeout = 10;
static int  gRunning;          /* 进程活着 */
static int  gRun = 1;          /* 转发开关：0 = 放开手柄，不再独占、不再发数据 */
/* 推送闸门：App 那头绑好了 iPad 地址（界面显示身份卡）才往 iPad 推。
   还停在「扫描 / 手动填写」这一步时是 0 —— 地址都没定，推给谁？ */
static volatile int gPush = 0;
static int  gSock = -1;


static pthread_mutex_t gCfgLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t gLogLock = PTHREAD_MUTEX_INITIALIZER;

/* 事件驱动：手柄一有数据就唤醒发送线程，不再等 16ms 轮询的下一格 */
static pthread_mutex_t gSendMtx  = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t  gSendCond = PTHREAD_COND_INITIALIZER;
static int             gSendPing = 0;
static char gLogRing[RING][192];
static int  gLogNext, gLogCount;
static char gLastConf[2048];   /* 上一次生效的 CONF 原文，用来判定「真的变了」 */
/* 下拉刷新用：让 monitor 线程立刻扫一轮，别干等那 2 秒 */
static pthread_mutex_t gScanMtx  = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t  gScanCond = PTHREAD_COND_INITIALIZER;
static int             gScanNow = 0;

/* ---------------- 日志（stderr + 环形缓冲，App 可读） ---------------- */
static void logf(const char *fmt, ...)
{
    char line[192];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);

    fprintf(stderr, "%s\n", line);
    fflush(stderr);

    pthread_mutex_lock(&gLogLock);
    snprintf(gLogRing[gLogNext], sizeof(gLogRing[0]), "%s", line);
    gLogNext = (gLogNext + 1) % RING;
    if (gLogCount < RING) gLogCount++;
    pthread_mutex_unlock(&gLogLock);
}

/* WiFi 断线重连后，旧 socket 可能仍挂在已销毁的 network 上，
   sendto 会一直返回 ENETUNREACH。这里重建一个挂到当前默认网络的 socket。 */
static int reopen_socket(void)
{
    struct sockaddr_in da;
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return -1;
    memset(&da, 0, sizeof(da));
    da.sin_family = AF_INET;
    da.sin_addr.s_addr = htonl(INADDR_ANY);
    da.sin_port = htons(9000);
    if (bind(fd, (struct sockaddr *)&da, sizeof(da)) < 0) {
        /* 旧 fd 还占着 9000：先关掉再绑一次 */
        int t = gSock;
        gSock = -1;
        close(fd);
        if (t >= 0) close(t);
        fd = socket(AF_INET, SOCK_DGRAM, 0);
        if (fd < 0) return -1;
        if (bind(fd, (struct sockaddr *)&da, sizeof(da)) < 0) {
            logf("重建数据口失败: %s", strerror(errno));
            close(fd);
            return -1;
        }
    }
    fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) | O_NONBLOCK);
    gSock = fd;
    logf("数据口已重建 fd=%d（WiFi 重连自愈）", fd);
    return fd;
}

static int key_to_bit(unsigned short code)
{
    switch (code) {
        case BTN_SOUTH:  return 0;
        case BTN_EAST:   return 1;
        case BTN_NORTH:  return 2;
        case BTN_WEST:   return 3;
        case BTN_TL:     return 4;
        case BTN_TR:     return 5;
        case BTN_TL2:    return 6;
        case BTN_TR2:    return 7;
        case BTN_THUMBL: return 8;
        case BTN_THUMBR: return 9;
        case BTN_START:  return 10;
        case BTN_SELECT: return 11;
        case BTN_MODE:   return 12;
        default:         return -1;
    }
}

static unsigned int pack_bits(Pad *p)
{
    unsigned int src = (unsigned int)p->bits;
    unsigned int out = 0;
    int pi = p->port - 1;
    if (pi < 0 || pi >= MAXP) pi = 0;
    for (int t = 0; t < 12; t++) {
        int b = gMap[pi][t];
        if (b >= 0 && b < 32 && ((src >> b) & 1u))
            out |= (1u << t);
    }
    return out;
}

/* 街机口径：摇杆只出方向，不出程度。
   ±0.38 正好是 22.5° 的分界，量化后就是 8 向的 -1/0/1；斜向双满值。 */
static float norm_stick(const struct input_absinfo *ai, int v)
{
    int mid  = (ai->minimum + ai->maximum) / 2;
    int half = (ai->maximum - ai->minimum) / 2;
    if (half <= 0) return 0.0f;
    float f = (float)(v - mid) / (float)half;
    if (f > 0.38f)  return 1.0f;
    if (f < -0.38f) return -1.0f;
    return 0.0f;
}

static float norm_trigger(const struct input_absinfo *ai, int v)
{
    int span = ai->maximum - ai->minimum;
    if (span <= 0) return 0.0f;
    float f = (float)(v - ai->minimum) / (float)span;
    return f < 0.0f ? 0.0f : (f > 1.0f ? 1.0f : f);
}

static void load_abs(int fd, int code, struct input_absinfo *ai)
{
    memset(ai, 0, sizeof(*ai));
    if (ioctl(fd, EVIOCGABS(code), ai) != 0 || ai->maximum <= ai->minimum) {
        ai->minimum = 0; ai->maximum = 255; ai->value = 128;
    }
}

/* ---------------- 设备发现 ---------------- */
static int is_gamepad_name(const char *n)
{
    if (!n[0]) return 0;
    if (strstr(n, "Motion") || strstr(n, "Touchpad") || strstr(n, "Sensor")) return 0;
    if (strstr(n, "Wireless Controller")) return 1;
    if (strstr(n, "Xbox") || strstr(n, "X-Box") || strstr(n, "XINPUT") ||
        strstr(n, "Microsoft")) return 1;     /* Xbox One / Series / 360 */
    if (strstr(n, "Gamepad") || strstr(n, "Joystick") || strstr(n, "Controller")) return 1;
    return 0;
}

static int scan_devices(char paths[][64], char names[][96], char ids[][64], int max)
{
    int n = 0;
    for (int i = 0; i < 32 && n < max; i++) {
        char path[64], name[128], uniq[64];
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        memset(name, 0, sizeof(name));
        if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0 && is_gamepad_name(name)) {
            /* uniq 是内核给的设备唯一串：蓝牙手柄就是适配器侧的 MAC。
               有线杂牌柄常常是空串，那就退回名字，同型号再多支时排 #2/#3 */
            memset(uniq, 0, sizeof(uniq));
            ioctl(fd, EVIOCGUNIQ(sizeof(uniq) - 1), uniq);
            uniq[sizeof(uniq) - 1] = 0;
            for (char *q = uniq; *q; q++) if (*q == ' ') *q = '_';
            snprintf(paths[n], 64, "%s", path);
            snprintf(names[n], 96, "%s", name);
            if (uniq[0]) snprintf(ids[n], 64, "%s", uniq);
            else         snprintf(ids[n], 64, "%s", name);
            /* 同型号且都拿不到 uniq：按 event 号升序编号，让两个槽位能共存。
               序号只表示"另一支同款"，不绑定具体某一支，插拔顺序变了就换号 */
            int dup = 1;
            for (int k = 0; k < n; k++) if (!strcmp(ids[k], ids[n])) dup++;
            if (dup > 1) {
                char nb[64];
                snprintf(nb, sizeof(nb), "%s#%d", ids[n], dup);
                snprintf(ids[n], 64, "%s", nb);
            }
            n++;
        }
        close(fd);
    }
    return n;
}

/* id → 端口（1..4，0 表示未分配） */
static int port_for_id(const char *id)
{
    if (!id || !id[0]) return 0;
    for (int i = 0; i < MAXP; i++)
        if (gDevId[i][0] && !strcmp(gDevId[i], id)) return gDevPort[i];
    return 0;
}

/* 老配置里只存了名字，没有 id：靠它把旧绑定认回来一次 */
static int port_for_name(const char *name)
{
    for (int i = 0; i < MAXP; i++)
        if (gDevName[i][0] && !strcmp(gDevName[i], name)) return gDevPort[i];
    return 0;
}

/* 这次 CONF 里，这台设备的端口是不是用户亲手给的 */
static int port_given(const char *id, const char *name)
{
    for (int i = 0; i < MAXP; i++) {
        if (id && id[0] && gDevId[i][0] && !strcmp(gDevId[i], id)) return gPortExp[i];
        if (name && name[0] && gDevName[i][0] && !strcmp(gDevName[i], name)) return gPortExp[i];
    }
    return 0;
}

/* 写一条设备记录：一支手柄在表里只能有一条。
   清除三类旧记录后再写：同 id 的、同一支的"老名字记录"（id 空或 id 就是名字）、
   占着同一端口的。老版本按名字存过一条，新版本又按 MAC 存一条，
   两支"双胞胎"会让端口在 P1/P3 之间来回跳，iPad 一直在删卡建卡 */
static void dev_bind(const char *id, const char *name, int port)
{
    if (!id || !id[0] || port < 1 || port > MAXP) return;
    int slot = -1;
    for (int i = 0; i < MAXP; i++) {
        int sameId = gDevId[i][0] && !strcmp(gDevId[i], id);
        int legacy = (!gDevId[i][0] || (gDevName[i][0] && !strcmp(gDevId[i], gDevName[i])))
                     && gDevName[i][0] && name && name[0] && !strcmp(gDevName[i], name);
        int samePort = gDevPort[i] == port;
        if (sameId || legacy || samePort) {
            gDevId[i][0] = 0;
            gDevName[i][0] = 0;
            gDevPort[i] = 0;
        }
        if (slot < 0 && !gDevId[i][0]) slot = i;
    }
    if (slot < 0) slot = 0;
    snprintf(gDevId[slot], sizeof(gDevId[slot]), "%s", id);
    if (name) snprintf(gDevName[slot], sizeof(gDevName[slot]), "%s", name);
    gDevPort[slot] = port;
}

static int id_is_off(const char *id, const char *name)
{
    for (int i = 0; i < gOffCnt; i++) {
        if (id && id[0] && gOffId[i][0] && !strcmp(gOffId[i], id)) return 1;
        if (name && name[0] && gOffName[i][0] && !strcmp(gOffName[i], name)) return 1;
    }
    return 0;
}

/* 端口变了立刻告诉 iPad "这一格搬走了"，让它当场删旧卡，
   不用等 3 秒离线判定（否则同一支手柄会短暂出现两张卡）。
   尾巴带的是设备 id 而不是名字：iPad 的卡片键就是 id，按 id 删才不会删错卡
   （同型号两支手柄名字一模一样） */
static void notify_moved(const char *name, const char *id, int oldPort, int newPort)
{
    if (gSock < 0 || oldPort < 1) return;
    if (!gPush) return;   /* 还没扫过：iPad 那边一张卡都没有，谈不上搬家 */
    struct sockaddr_in to;
    memset(&to, 0, sizeof(to));
    to.sin_family = AF_INET;
    to.sin_port = htons(gPort);
    inet_pton(AF_INET, gIP, &to.sin_addr);
    char b[192];
    const char *tag = (id && id[0]) ? id : name;
    int n = snprintf(b, sizeof(b), "MOVED %d %d K %s",
                     oldPort - 1, (newPort >= 1 ? newPort - 1 : -1), tag);
    sendto(gSock, b, n, 0, (struct sockaddr *)&to, sizeof(to));
    /* 立刻补发身份：NAME/ID 平时 2 秒一轮，端口刚变时界面可能只拿到数据包，
       那一瞬间没有 id 就会当成新设备建一张卡 */
    if (newPort >= 1) {
        n = snprintf(b, sizeof(b), "NAME %d K %s", newPort - 1, name);
        sendto(gSock, b, n, 0, (struct sockaddr *)&to, sizeof(to));
        if (id && id[0]) {
            n = snprintf(b, sizeof(b), "ID %d K %s", newPort - 1, id);
            sendto(gSock, b, n, 0, (struct sockaddr *)&to, sizeof(to));
        }
    }
    logf("通知 iPad：%s 从 P%d 搬走（新位置 P%d）", name, oldPort, newPort);
}

/* ---------------- 每设备读取线程 ---------------- */
static void build_status(char *out, size_t cap);

/* 会话内探针：
     "PING"      → 整机状态，老探针/手工排查用
     "PING <n>"  → "PONG <n>"，iPad 侧按手柄分路测 RTT（应答只回一个短串，
                   免得 4KB 的 STATUS 自己在链路上占时间，把延时测虚高） */
static void reply_ping(int fd, const char *in, struct sockaddr_in *frm, socklen_t fl,
                       char *rep, size_t replen)
{
    int want = -1;
    if (sscanf(in, "PING %d", &want) == 1 && want >= 0 && want < MAXP) {
        char pg[24];
        int k = snprintf(pg, sizeof(pg), "PONG %d", want);
        sendto(fd, pg, k, 0, (struct sockaddr *)frm, fl);
        return;
    }
    build_status(rep, replen);
    sendto(fd, rep, strlen(rep), 0, (struct sockaddr *)frm, fl);
}

static void *pad_thread(void *arg)
{
    Pad *p = (Pad *)arg;
    struct input_event ev;

    while (p->present) {
        /* release_pad 会把 fd 置 -1（另一条线程调用，比如用户点"关闭"/"忘记"）。
           这里先抓一份局部副本：直接 FD_SET(-1) 会撞上 bionic 的 FORTIFY，
           整个进程 abort —— 表现就是"点了一下忘记，服务就没了" */
        int pfd = p->fd;
        if (pfd < 0) break;
        fd_set rfds;
        FD_ZERO(&rfds);
        FD_SET(pfd, &rfds);
        int maxfd = pfd;
        /* 数据口也挂进 select：PING 一到立刻醒着回 STATUS。
           以前靠 send_thread 16ms 节拍顺手应答，探针平均被拖慢 8ms。 */
        if (gSock >= 0) {
            FD_SET(gSock, &rfds);
            if (gSock > maxfd) maxfd = gSock;
        }
        struct timeval tv = { 0, 200000 };   /* 事件由 select 本身唤醒，这里只管检查 present */
        int r = select(maxfd + 1, &rfds, NULL, NULL, &tv);
        if (r < 0) {
            if (errno == EBADF) break;
            continue;
        }
        if (r == 0) continue;

        if (gSock >= 0 && FD_ISSET(gSock, &rfds)) {
            char in[64], rep[4096];
            struct sockaddr_in frm;
            socklen_t fl = sizeof(frm);
            ssize_t rn;
            while ((rn = recvfrom(gSock, in, sizeof(in) - 1, 0,
                                  (struct sockaddr *)&frm, &fl)) > 0) {
                in[rn] = 0;
                if (!strncmp(in, "PING", 4)) {
                    reply_ping(gSock, in, &frm, fl, rep, sizeof(rep));
                }
            }
            if (!FD_ISSET(pfd, &rfds)) continue;
        }

        ssize_t got;
        int dirty = 0;
        while ((got = read(pfd, &ev, sizeof(ev))) == (ssize_t)sizeof(ev)) {
            dirty = 1;
            if (ev.type == EV_KEY) {
                /* Xbox 360 / 部分 Xbox One 的十字键不是 ABS_HAT0X/Y，而是四个独立按键 */
                if (ev.code >= BTN_DPAD_UP && ev.code <= BTN_DPAD_RIGHT) {
                    int on = ev.value ? 1 : 0;
                    switch (ev.code) {
                        case BTN_DPAD_UP:    p->dpUp = on; break;
                        case BTN_DPAD_DOWN:  p->dpDown = on; break;
                        case BTN_DPAD_LEFT:  p->dpLeft = on; break;
                        case BTN_DPAD_RIGHT: p->dpRight = on; break;
                    }
                    p->hatY = (p->dpDown ? 1 : 0) - (p->dpUp ? 1 : 0);
                    p->hatX = (p->dpRight ? 1 : 0) - (p->dpLeft ? 1 : 0);
                } else {
                    int b = key_to_bit(ev.code);
                    if (b >= 0 && b < 32) {
                        if (ev.value) p->bits |= (1 << b);
                        else          p->bits &= ~(1 << b);
                    }
                }
            } else if (ev.type == EV_ABS) {
                switch (ev.code) {
                    case ABS_X:     p->lx = ev.value; break;
                    case ABS_Y:     p->ly = ev.value; break;
                    case ABS_RX:    p->rx = ev.value; break;
                    case ABS_RY:    p->ry = ev.value; break;
                    case ABS_Z:     p->l2 = ev.value; break;
                    case ABS_RZ:    p->r2 = ev.value; break;
                    case ABS_GAS:   p->l2 = ev.value; break;   /* Xbox 360 扳机 */
                    case ABS_BRAKE: p->r2 = ev.value; break;
                    case ABS_HAT0X: p->hatX = ev.value; break;
                    case ABS_HAT0Y: p->hatY = ev.value; break;
                    default: break;
                }
            }
        }
        if (dirty) {
            /* 这一批读完就通知发送线程，省掉最多 16ms 的轮询等待 */
            pthread_mutex_lock(&gSendMtx);
            gSendPing = 1;
            pthread_cond_signal(&gSendCond);
            pthread_mutex_unlock(&gSendMtx);
        }
        if (got < 0 && errno != EAGAIN && errno != EINTR) {
            p->dead = 1;
            break;
        }
    }
    return NULL;
}

/* ---------------- 热插拔监控 ---------------- */
static void release_pad(Pad *p)
{
    int fd = p->fd;
    p->present = 0;
    p->dead = 0;
    p->fd = -1;
    if (fd >= 0) {
        ioctl(fd, EVIOCGRAB, 0);
        close(fd);
    }
}

static void *monitor_thread(void *arg)
{
    (void)arg;
    char paths[8][64], names[8][96], ids[8][64];

    while (1) {
        int found = scan_devices(paths, names, ids, 8);
        /* 「扫不到手柄」这类问题只看日志就能定性：是内核没枚举出来，还是我们没认 */
        {
            static int lastFound = -1;
            if (found != lastFound) {
                logf("扫描：/dev/input 里认到 %d 个手柄", found);
                lastFound = found;
            }
        }

        /* 1. 已拔掉 / 读失败的 */
        for (int s = 0; s < MAXP; s++) {
            Pad *p = &gPads[s];
            if (!p->present) continue;
            int still = 0;
            for (int i = 0; i < found; i++)
                if (!strcmp(paths[i], p->path)) { still = 1; break; }
            if (!still || p->dead) {
                int port = p->port;
                char nm[96];
                snprintf(nm, sizeof(nm), "%s", p->name);
                release_pad(p);
                logf("失联 %s%s", nm, port ? "" : "（未分配）");
            }
        }

        /* 2. 新接入 */
        for (int i = 0; i < found; i++) {
            int has = 0;
            for (int s = 0; s < MAXP; s++)
                if (gPads[s].present && !strcmp(gPads[s].path, paths[i])) { has = 1; break; }
            if (has) continue;
            if (id_is_off(ids[i], names[i])) {
                /* 用户在 App 里「关闭」过它：扫到了也不碰，但必须留一行线索，
                   否则表现就是"手柄插着却怎么都扫不到" */
                static char skipped[96];
                if (strcmp(skipped, ids[i]) != 0) {
                    snprintf(skipped, sizeof(skipped), "%s", ids[i]);
                    logf("%s 在关闭名单里，跳过（App 里点「恢复」可重新接管）", names[i]);
                }
                continue;
            }

            int slot = -1;
            for (int s = 0; s < MAXP; s++) if (!gPads[s].present) { slot = s; break; }
            if (slot < 0) { logf("%s：没有空闲槽位", names[i]); continue; }

            int fd = open(paths[i], O_RDONLY | O_NONBLOCK);
            if (fd < 0) { logf("打开 %s 失败: %s", paths[i], strerror(errno)); continue; }
            if (gRun) {
                if (ioctl(fd, EVIOCGRAB, 1) < 0)
                    logf("抓取 %s 失败（事件仍会进系统）", paths[i]);
                else
                    logf("已独占 %s", paths[i]);
            } else {
                logf("接管 %s（转发已停止，不独占）", paths[i]);
            }

            Pad *p = &gPads[slot];
            p->bits = 0; p->hatX = 0; p->hatY = 0; p->pkts = 0; p->dead = 0;
            p->fd = fd;
            snprintf(p->path, sizeof(p->path), "%s", paths[i]);
            snprintf(p->name, sizeof(p->name), "%s", names[i]);
            snprintf(p->id, sizeof(p->id), "%s", ids[i]);
            /* 认设备只认 id；老配置里只有名字，第一次靠名字认回来并就地补写 id
               （补写是把那条老记录改造成 id 记录，不是再加一条） */
            p->port = port_for_id(p->id);
            if (p->port == 0) {
                p->port = port_for_name(p->name);
                if (p->port > 0) {
                    dev_bind(p->id, p->name, p->port);
                    logf("%s 是旧配置里的设备，按名字认回到 P%d（补写 id=%s）",
                         p->name, p->port, p->id);
                }
            }
            /* 配置里没有这个手柄（比如刚插上的 Xbox），就地占一个没人用的端口，
               否则它会一直"等待分配端口"、一个包都不发 */
            if (p->port == 0 && !id_is_off(p->id, p->name)) {
                int used[MAXP + 1] = {0};
                for (int s = 0; s < MAXP; s++)
                    if (gPads[s].present && gPads[s].port >= 1 && gPads[s].port <= MAXP)
                        used[gPads[s].port] = 1;
                for (int q = 1; q <= MAXP; q++)
                    if (!used[q]) { p->port = q; break; }
                if (p->port > 0) dev_bind(p->id, p->name, p->port);
            }

            load_abs(fd, ABS_X,  &p->ax);
            load_abs(fd, ABS_Y,  &p->ay);
            load_abs(fd, ABS_RX, &p->arx);
            load_abs(fd, ABS_RY, &p->ary);
            load_abs(fd, ABS_Z,  &p->az);
            load_abs(fd, ABS_RZ, &p->arz);
            /* Xbox 360 的扳机是 ABS_GAS/ABS_BRAKE，没有 Z/RZ 时用它们顶 */
            if (p->az.maximum == 0)  load_abs(fd, ABS_GAS,  &p->az);
            if (p->arz.maximum == 0) load_abs(fd, ABS_BRAKE, &p->arz);
            p->dpUp = p->dpDown = p->dpLeft = p->dpRight = 0;
            p->lx = p->ax.value; p->ly = p->ay.value;
            p->rx = p->arx.value; p->ry = p->ary.value;
            p->l2 = p->az.value;  p->r2 = p->arz.value;
            p->present = 1;

            pthread_t th;
            pthread_create(&th, NULL, pad_thread, p);
            pthread_detach(th);

            if (p->port) logf("接入 %s → P%d", p->name, p->port);
            else         logf("接入 %s（等待分配端口）", p->name);
        }

        /* 只有一个手柄、而且它还没有端口时才给个默认的 P1。
           以前这里写成「port != 1 就改成 1」，结果用户在 App 里把 P1 改成 P3，
           下一轮就被这里静悄悄改回去 —— 用户设的端口一律当成用户意图，不做纠正 */
        {
            int n = 0, idx = -1;
            for (int s = 0; s < MAXP; s++)
                if (gPads[s].present) { n++; idx = s; }
            if (n == 1 && idx >= 0 && gPads[idx].port < 1) {
                logf("%s 未分配端口，先落在 P1", gPads[idx].name);
                dev_bind(gPads[idx].id, gPads[idx].name, 1);
                gPads[idx].port = 1;
            }
        }

        /* 3. 把手柄真名透传给 iPad：每 2 秒一轮，包很小，不塞进 30Hz 的数据包。
              没人扫过（gPush=0）就连名字都不发，否则 iPad 会凭空长出卡片 */
        if (gSock >= 0 && gPush) {
            static int nameLogged = 0;
            struct sockaddr_in to;
            memset(&to, 0, sizeof(to));
            to.sin_family = AF_INET;
            to.sin_port = htons(gPort);
            inet_pton(AF_INET, gIP, &to.sin_addr);
            for (int s = 0; s < MAXP; s++) {
                Pad *p = &gPads[s];
                if (!p->present || p->port < 1) continue;
                if (gMute[p->port - 1]) continue;      /* 静音的位不发名字 */
                char nb[160];
                int nl = snprintf(nb, sizeof(nb), "NAME %d K %s", p->port - 1, p->name);
                sendto(gSock, nb, nl, 0, (struct sockaddr *)&to, sizeof(to));
                /* id 单独一包：旧版 DsiPad 不认识这行会直接忽略，不会把 id 混进名字 */
                int il = snprintf(nb, sizeof(nb), "ID %d K %s", p->port - 1, p->id);
                sendto(gSock, nb, il, 0, (struct sockaddr *)&to, sizeof(to));
                if (!nameLogged) {
                    logf("透传手柄 %s（id=%s）→ P%d", p->name, p->id, p->port);
                    nameLogged = 1;
                }
            }
        }
        /* 平时的节奏是 2 秒一轮；收到 SCAN（下拉刷新）时立刻开始下一轮 */
        struct timespec dl;
        clock_gettime(CLOCK_REALTIME, &dl);
        dl.tv_sec += 2;
        pthread_mutex_lock(&gScanMtx);
        if (!gScanNow)
            pthread_cond_timedwait(&gScanCond, &gScanMtx, &dl);
        gScanNow = 0;
        pthread_mutex_unlock(&gScanMtx);
    }
    return NULL;
}

/* ---------------- 配置 ---------------- */
static void config_defaults(void)
{
    for (int p = 0; p < MAXP; p++) {
        gDevName[p][0] = 0;
        gDevId[p][0] = 0;
        gDevPort[p] = 0;
        for (int t = 0; t < 12; t++) gMap[p][t] = t;
    }
    gOffCnt = 0;
    memset(gOffName, 0, sizeof(gOffName));
    memset(gOffId, 0, sizeof(gOffId));
    memset((void *)gMute, 0, sizeof(gMute));
}

static void config_load(void)
{
    FILE *f = fopen(CONFIG, "r");
    if (!f) return;
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = 0;
        char *key = line, *val = eq + 1;
        char *nl = strchr(val, '\n'); if (nl) *nl = 0;
        if (!strcmp(key, "IP")) snprintf(gIP, sizeof(gIP), "%s", val);
        else if (!strcmp(key, "PORT")) gPort = atoi(val);
        else if (!strcmp(key, "TIMEOUT")) gTimeout = atoi(val);
        else if (!strcmp(key, "RUN")) gRun = 1;   /* 转发恒开，配置里的历史值一律忽略 */
        else if (!strcmp(key, "BOUND")) gPush = atoi(val) ? 1 : 0;
        else if (!strncmp(key, "DEV", 3) && key[3] >= '0' && key[3] <= '3') {
            int i = key[3] - '0';
            if (!strcmp(key + 4, "NAME")) snprintf(gDevName[i], sizeof(gDevName[i]), "%s", val);
            else if (!strcmp(key + 4, "ID")) snprintf(gDevId[i], sizeof(gDevId[i]), "%s", val);
            else if (!strcmp(key + 4, "PORT")) gDevPort[i] = atoi(val);
        } else if (!strncmp(key, "OFF", 3) && key[3] >= '0' && key[3] <= '7') {
            int i = key[3] - '0';
            if (!strcmp(key + 4, "ID")) snprintf(gOffId[i], sizeof(gOffId[i]), "%s", val);
            else snprintf(gOffName[i], sizeof(gOffName[i]), "%s", val);
            if (i + 1 > gOffCnt) gOffCnt = i + 1;
        } else if (!strncmp(key, "MUTE", 4) && key[4] >= '0' && key[4] <= '3') {
            gMute[key[4] - '0'] = atoi(val) ? 1 : 0;
        } else if (key[0] == 'M' && key[1] == 'A' && key[2] == 'P') {
            int p = atoi(key + 3) - 1;
            if (p >= 0 && p < MAXP)
                sscanf(val, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d",
                       &gMap[p][0], &gMap[p][1], &gMap[p][2],  &gMap[p][3],
                       &gMap[p][4], &gMap[p][5], &gMap[p][6],  &gMap[p][7],
                       &gMap[p][8], &gMap[p][9], &gMap[p][10], &gMap[p][11]);
        }
    }
    fclose(f);
}

static void config_save(void)
{
    FILE *f = fopen(CONFIG, "w");
    if (!f) return;
    fprintf(f, "IP=%s\nPORT=%d\nTIMEOUT=%d\nRUN=%d\nBOUND=%d\n", gIP, gPort, gTimeout, gRun, gPush);
    for (int i = 0; i < MAXP; i++)
        fprintf(f, "DEV%dNAME=%s\nDEV%dID=%s\nDEV%dPORT=%d\n",
                i, gDevName[i], i, gDevId[i], i, gDevPort[i]);
    for (int i = 0; i < gOffCnt; i++) {
        if (gOffName[i][0]) fprintf(f, "OFF%d=%s\n", i, gOffName[i]);
        if (gOffId[i][0])   fprintf(f, "OFF%dID=%s\n", i, gOffId[i]);
    }
    for (int i = 0; i < MAXP; i++)
        if (gMute[i]) fprintf(f, "MUTE%d=1\n", i);
    for (int p = 0; p < MAXP; p++) {
        fprintf(f, "MAP%d=%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d\n", p + 1,
                gMap[p][0], gMap[p][1], gMap[p][2],  gMap[p][3],
                gMap[p][4], gMap[p][5], gMap[p][6],  gMap[p][7],
                gMap[p][8], gMap[p][9], gMap[p][10], gMap[p][11]);
    }
    fclose(f);
}

static void config_apply(const char *text)
{
    char buf[2048];
    snprintf(buf, sizeof(buf), "%s", text);

    pthread_mutex_lock(&gCfgLock);
    gOffCnt = 0;                       /* conf 是全量，每次重来，避免关掉的手柄"复活" */
    memset(gPortExp, 0, sizeof(gPortExp));
    memset(gOffName, 0, sizeof(gOffName));
    memset(gOffId, 0, sizeof(gOffId));
    char *save = NULL;
    for (char *tok = strtok_r(buf, ";", &save); tok; tok = strtok_r(NULL, ";", &save)) {
        while (*tok == ' ') tok++;
        char *eq = strchr(tok, '=');
        if (!eq) continue;
        *eq = 0;
        const char *k = tok, *v = eq + 1;
        if (!strcmp(k, "IP")) snprintf(gIP, sizeof(gIP), "%s", v);
        else if (!strcmp(k, "PORT")) gPort = atoi(v);
        else if (!strcmp(k, "TIMEOUT")) gTimeout = atoi(v);
        else if (!strcmp(k, "BOUND")) {
            /* App 那头是「已绑定 iPad 地址」还是停在扫描/手填界面 */
            int nb = atoi(v) ? 1 : 0;
            if (nb != gPush) logf(nb ? "iPad 地址已绑定，开始推送" : "iPad 地址已解绑，暂停推送");
            gPush = nb;
        }
        else if (!strcmp(k, "RUN")) {
            /* 转发恒开：App 上已经没有「启动/停止」，老版本下发 RUN=0 也当没看见。
               否则手柄插着、守护进程活着，iPad 却什么都收不到 */
            gRun = 1;
        }
        else if (!strncmp(k, "DEV", 3) && k[3] >= '0' && k[3] <= '3') {
            int i = k[3] - '0';
            if (!strcmp(k + 4, "NAME")) snprintf(gDevName[i], sizeof(gDevName[i]), "%s", v);
            else if (!strcmp(k + 4, "ID")) snprintf(gDevId[i], sizeof(gDevId[i]), "%s", v);
            else if (!strcmp(k + 4, "PORT")) {
                /* 0 表示「这次没带端口」：App 只有用户亲手移动手柄时才带端口。
                   其余场合保留表里已有的值，免得一次无关的下发把手柄拽回旧位置 */
                int np = atoi(v);
                if (np > 0) { gDevPort[i] = np; gPortExp[i] = 1; }
            }
        } else if (!strncmp(k, "OFF", 3) && k[3] >= '0' && k[3] <= '7') {
            int i = k[3] - '0';
            if (!strcmp(k + 4, "ID")) snprintf(gOffId[i], sizeof(gOffId[i]), "%s", v);
            else snprintf(gOffName[i], sizeof(gOffName[i]), "%s", v);
            if (i + 1 > gOffCnt) gOffCnt = i + 1;
        } else if (!strncmp(k, "MUTE", 4) && k[4] >= '0' && k[4] <= '3') {
            gMute[k[4] - '0'] = atoi(v) ? 1 : 0;
        } else if (k[0] == 'M' && k[1] == 'A' && k[2] == 'P') {
            int p = atoi(k + 3) - 1;
            if (p >= 0 && p < MAXP)
                sscanf(v, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d",
                       &gMap[p][0], &gMap[p][1], &gMap[p][2],  &gMap[p][3],
                       &gMap[p][4], &gMap[p][5], &gMap[p][6],  &gMap[p][7],
                       &gMap[p][8], &gMap[p][9], &gMap[p][10], &gMap[p][11]);
        }
    }

    /* 已在线的设备按新表重新分配端口；被用户关掉的当场释放 */
    for (int s = 0; s < MAXP; s++) {
        Pad *p = &gPads[s];
        if (!p->present) continue;
        if (id_is_off(p->id, p->name)) {
            logf("关闭 %s（用户指定，不抓不发包）", p->name);
            release_pad(p);
            continue;
        }
        int np = port_for_id(p->id);
        if (np == 0) np = port_for_name(p->name);
        if (np == 0) {
            /* 表里没有它（App 重装过、或老数据里没这条）：留在这个端口并补一条记录，
               否则会被踢成"未分配"，iPad 那张卡就一直灰着 */
            np = p->port;
            if (np >= 1) dev_bind(p->id, p->name, np);
        } else if (np != p->port && !port_given(p->id, p->name)) {
            /* 这次下发没带端口，不是用户在挪手柄：以设备实际所在端口为准，
               顺手把表改过来。否则表里的历史端口每收到一次 CONF 就把手柄拽回去 */
            logf("%s 表里记的是 P%d、实际在 P%d，按实际为准", p->name, np, p->port);
            dev_bind(p->id, p->name, p->port);
            np = p->port;
        }
        if (np >= 1 && np != p->port) {
            p->pkts = 0;
            logf("%s 端口 %d → %d", p->name, p->port, np);
            notify_moved(p->name, p->id, p->port, np);
            p->port = np;
        }
    }

    /* 收敛绑定表：一条记录就代表一台设备。
       App 那边的老数据里可能留着"phys:名字"和"phys:MAC"两条指向同一支手柄，
       App 全量下发后表里就会出现双胞胎，端口在两条之间来回摆 */
    {
        char kId[MAXP][64], kNm[MAXP][96];
        int  kPort[MAXP];
        int  kn = 0;
        for (int s = 0; s < MAXP && kn < MAXP; s++) {
            Pad *p = &gPads[s];
            if (!p->present || p->port < 1) continue;
            snprintf(kId[kn], sizeof(kId[kn]), "%s", p->id);
            snprintf(kNm[kn], sizeof(kNm[kn]), "%s", p->name);
            kPort[kn] = p->port;
            kn++;
        }
        for (int i = 0; i < MAXP && kn < MAXP; i++) {
            if (!gDevId[i][0] && !gDevName[i][0]) continue;
            int dup = 0;
            for (int k = 0; k < kn; k++)
                if ((gDevId[i][0] && !strcmp(kId[k], gDevId[i])) ||
                    (gDevName[i][0] && !strcmp(kNm[k], gDevName[i]))) { dup = 1; break; }
            if (dup) continue;
            snprintf(kId[kn], sizeof(kId[kn]), "%s", gDevId[i]);
            snprintf(kNm[kn], sizeof(kNm[kn]), "%s", gDevName[i]);
            kPort[kn] = gDevPort[i];
            kn++;
        }
        for (int i = 0; i < MAXP; i++) { gDevId[i][0] = 0; gDevName[i][0] = 0; gDevPort[i] = 0; }
        for (int k = 0; k < kn; k++) {
            const char *id = kId[k][0] ? kId[k] : kNm[k];
            dev_bind(id, kNm[k], kPort[k]);
        }
    }
    config_save();
    pthread_mutex_unlock(&gCfgLock);
}

/* 忘记一台设备：这是真的删记录，不是「暂时关掉」。
   id 绑定、名字、端口占用、关闭标记一起清掉，端口上的按键映射也恢复默认，
   下次同一支手柄接上就是一台全新的、没配过映射的手柄 */
static void forget_device(const char *key)
{
    if (!key || !key[0]) return;
    char less[96];
    snprintf(less, sizeof(less), "%s", key);

    pthread_mutex_lock(&gCfgLock);
    for (int i = 0; i < MAXP; i++) {
        if (!(gDevId[i][0] && !strcmp(gDevId[i], less)) &&
            !(gDevName[i][0] && !strcmp(gDevName[i], less))) continue;
        int port = gDevPort[i];
        logf("已忘记 %s：绑定与 P%d 的按键映射一起清除", gDevName[i][0] ? gDevName[i] : less, port);
        gDevId[i][0] = 0;
        gDevName[i][0] = 0;
        gDevPort[i] = 0;
        if (port >= 1 && port <= MAXP)
            for (int t = 0; t < 12; t++) gMap[port - 1][t] = t;
    }
    for (int i = 0; i < gOffCnt; i++) {
        if ((gOffId[i][0] && !strcmp(gOffId[i], less)) ||
            (gOffName[i][0] && !strcmp(gOffName[i], less))) {
            gOffId[i][0] = 0;
            gOffName[i][0] = 0;
        }
    }
    for (int s = 0; s < MAXP; s++) {
        Pad *p = &gPads[s];
        if (p->present && (!strcmp(p->id, less) || !strcmp(p->name, less))) release_pad(p);
    }
    config_save();
    pthread_mutex_unlock(&gCfgLock);

    /* 告诉 iPad 把这张卡删掉：它那边也存了一份 */
    if (gSock >= 0) {
        struct sockaddr_in to;
        memset(&to, 0, sizeof(to));
        to.sin_family = AF_INET;
        to.sin_port = htons(gPort);
        inet_pton(AF_INET, gIP, &to.sin_addr);
        char mb[128];
        int ml = snprintf(mb, sizeof(mb), "FORGET %s", less);
        sendto(gSock, mb, ml, 0, (struct sockaddr *)&to, sizeof(to));
    }
}

/* ---------------- 控制端口 ---------------- */
static void build_status(char *out, size_t cap)
{
    int n = 0;
    char body[1600] = "";
    for (int s = 0; s < MAXP; s++) {
        Pad *p = &gPads[s];
        if (!p->present) continue;
        char one[224];
        /* 名字行不动（旧版 App/iPad 都靠它）；id 另起一行，谁需要谁读 */
        snprintf(one, sizeof(one), "\nDEV %d %ld %s", p->port, p->pkts, p->name);
        strncat(body, one, sizeof(body) - strlen(body) - 1);
        snprintf(one, sizeof(one), "\nIDS %d %s", p->port, p->id);
        strncat(body, one, sizeof(body) - strlen(body) - 1);
        n++;
    }
    snprintf(out, cap, "STATUS run=%d pads=%d timeout=%d fwd=%d%s", gRunning, n, gTimeout, gRun, body);
}

/* 排查用：把 /dev/input 逐个念一遍，说明为什么认/不认。
   「扫不到手柄」时要能直接看到 open 有没有失败、名字是什么 */
static void build_probe(char *out, size_t cap)
{
    char body[3800] = "PROBE";
    for (int i = 0; i < 32; i++) {
        char path[64], name[128], one[200];
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) {
            if (errno == ENOENT) continue;
            snprintf(one, sizeof(one), "\n%s ERR open:%s", path, strerror(errno));
        } else {
            memset(name, 0, sizeof(name));
            int r = ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name);
            snprintf(one, sizeof(one), "\n%s ioctl=%d pad=%d name=%s",
                     path, r, is_gamepad_name(name), name);
            close(fd);
        }
        strncat(body, one, sizeof(body) - strlen(body) - 1);
    }
    snprintf(out, cap, "%s", body);
}

static void build_log(char *out, size_t cap){
    char body[3600] = "LOG";
    pthread_mutex_lock(&gLogLock);
    int cnt = gLogCount < 40 ? gLogCount : 40;
    int start = (gLogNext - cnt + RING) % RING;
    for (int i = 0; i < cnt; i++) {
        int idx = (start + i) % RING;
        strncat(body, "\n", sizeof(body) - strlen(body) - 1);
        strncat(body, gLogRing[idx], sizeof(body) - strlen(body) - 1);
    }
    pthread_mutex_unlock(&gLogLock);
    snprintf(out, cap, "%s", body);
}

static void *ctrl_thread(void *arg)
{
    (void)arg;
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_ANY);   /* 对外监听，iPad 才能发 PING 量延时 */
    a.sin_port = htons(CTRL_PORT);
    if (bind(fd, (struct sockaddr *)&a, sizeof(a)) < 0) {
        fprintf(stderr, "控制端口 %d 绑定失败（已有实例在跑？）\n", CTRL_PORT);
        exit(1);
    }
    logf("控制端口 %d 就绪", CTRL_PORT);

    char buf[4096], rep[4096];
    for (;;) {
        struct sockaddr_in from;
        socklen_t fl = sizeof(from);
        ssize_t n = recvfrom(fd, buf, sizeof(buf) - 1, 0, (struct sockaddr *)&from, &fl);
        if (n <= 0) continue;
        buf[n] = 0;

        if (!strncmp(buf, "PING", 4)) {
            build_status(rep, sizeof(rep));
            sendto(fd, rep, strlen(rep), 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "CONF ", 5)) {
            config_apply(buf + 5);
            /* 同一份配置被反复下发（每次打开 App、每次点按钮）不该刷日志，
               只有内容真的变了才记一笔，并把目标 IP/端口写在里面 */
            if (strcmp(gLastConf, buf + 5) != 0) {
                snprintf(gLastConf, sizeof(gLastConf), "%s", buf + 5);
                char ipv[64] = "", pv[16] = "";
                sscanf(buf + 5, "IP=%63s PORT=%15s", ipv, pv);
                logf("配置已更新 → %s:%s", ipv, pv);
            }
            build_status(rep, sizeof(rep));
            sendto(fd, rep, strlen(rep), 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "LOG", 3)) {
            build_log(rep, sizeof(rep));
            sendto(fd, rep, strlen(rep), 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "PROBE", 5)) {
            build_probe(rep, sizeof(rep));
            sendto(fd, rep, strlen(rep), 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "SCAN", 4)) {
            /* 下拉刷新：叫醒 monitor 立刻重扫一次（插拔手柄不用等下一轮）。
               推不推送由「地址是否绑定」决定（BOUND），跟扫描本身无关 */
            pthread_mutex_lock(&gScanMtx);
            gScanNow = 1;
            pthread_cond_signal(&gScanCond);
            pthread_mutex_unlock(&gScanMtx);
            sendto(fd, "OK", 2, 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "FORGET ", 7)) {
            /* iPad 上点「忘记」时打过来：两端的记录一起删，才算真的忘掉 */
            forget_device(buf + 7);
            sendto(fd, "OK", 2, 0, (struct sockaddr *)&from, fl);
        } else if (!strncmp(buf, "SAVE", 4)) {
            config_save();
            sendto(fd, "OK", 2, 0, (struct sockaddr *)&from, fl);
        }
    }
    return NULL;
}

/* ---------------- 发送器 ---------------- */
static void *send_thread(void *arg)
{
    (void)arg;
    long seq = 0;
    time_t last = time(NULL);
    static char lastSent[MAXP][200];
    static long lastMs[MAXP];

    while (1) {
        /* 手柄有事件就立刻醒（gSendPing 标志 + 条件变量，不丢信号）；
           没事件就 200ms 一次兜底，纯粹给接收端一个"还在"的存活信号 */
        struct timespec dl;
        clock_gettime(CLOCK_REALTIME, &dl);
        dl.tv_nsec += 200L * 1000000L;
        if (dl.tv_nsec >= 1000000000L) { dl.tv_sec++; dl.tv_nsec -= 1000000000L; }
        pthread_mutex_lock(&gSendMtx);
        if (!gSendPing) pthread_cond_timedwait(&gSendCond, &gSendMtx, &dl);
        gSendPing = 0;
        pthread_mutex_unlock(&gSendMtx);

        char ip[64];
        int port;
        pthread_mutex_lock(&gCfgLock);
        snprintf(ip, sizeof(ip), "%s", gIP);
        port = gPort;
        pthread_mutex_unlock(&gCfgLock);

        struct sockaddr_in addr;
        memset(&addr, 0, sizeof(addr));
        addr.sin_family = AF_INET;
        addr.sin_port = htons(port);
        inet_pton(AF_INET, ip, &addr.sin_addr);

        /* 先应答可能到达的 PING（同一端口，非阻塞） */
        {
            char in[64];
            struct sockaddr_in frm;
            socklen_t fl = sizeof(frm);
            ssize_t rn;
            char rep[4096];
            while ((rn = recvfrom(gSock, in, sizeof(in) - 1, 0, (struct sockaddr *)&frm, &fl)) > 0) {
                in[rn] = 0;
                if (!strncmp(in, "PING", 4)) {
                    reply_ping(gSock, in, &frm, fl, rep, sizeof(rep));
                }
            }
        }

        char buf[200];
        int sendFail = 0;   /* 连续发送失败计数，达阈值就重建 socket */
        if (gRun && gPush)
        for (int s = 0; s < MAXP; s++) {
            Pad *pd = &gPads[s];
            if (!pd->present || pd->port < 1) continue;
            if (gMute[pd->port - 1]) continue;   /* 这个位被"关闭"：识别到，但不推给 iPad */

            char state[160];
            snprintf(state, sizeof(state),
                     "%x %.3f %.3f %.3f %.3f %.3f %.3f %d %d",
                     pack_bits(pd),
                     norm_stick(&pd->ax,  pd->lx), norm_stick(&pd->ay,  pd->ly),
                     norm_stick(&pd->arx, pd->rx), norm_stick(&pd->ary, pd->ry),
                     norm_trigger(&pd->az, pd->l2), norm_trigger(&pd->arz, pd->r2),
                     pd->hatX, pd->hatY);
            snprintf(buf, sizeof(buf), "DS4P %d %ld %s K",
                     pd->port - 1, seq, state);
            struct timespec ts;
            clock_gettime(CLOCK_MONOTONIC, &ts);
            long ms = (long)ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;

            /* 状态一变立刻发；静止时 200ms 补一个（5Hz）。
               这个兜底包只有一个用途：让接收端知道设备还在
               （DsiPad 是 3 秒无包判离线），跟"保活/维持连接"无关 */
            if (strcmp(state, lastSent[s]) != 0 || ms - lastMs[s] >= 200) {
                ssize_t sr = sendto(gSock, buf, strlen(buf), 0, (struct sockaddr *)&addr, sizeof(addr));
                if (sr > 0) {
                    pd->pkts++;
                    snprintf(lastSent[s], sizeof(lastSent[s]), "%s", state);
                    lastMs[s] = ms;
                    sendFail = 0;
                } else {
                    /* 发失败不算发过：不更新 lastMs，16ms 后立刻重试；
                       连续失败到阈值就重建 socket，WiFi 刚回来时能马上恢复 */
                    if (++sendFail >= 8) {
                        sendFail = 0;
                        reopen_socket();
                    }
                }
            }
        }
        seq++;

        /* 这里原来每分钟打一条 "P1 ... seq= bits= L= R="：
           卡片上本来就实时显示这些，写进日志只是噪音，已删除 */
        /* 不再 usleep：等待已在循环开头由条件变量完成 */
    }
    return NULL;
}

/* ---------------- 主入口 ---------------- */
int main(int argc, char **argv)
{
    config_defaults();
    config_load();
    if (argc > 1) snprintf(gIP, sizeof(gIP), "%s", argv[1]);
    if (argc > 2) gPort = atoi(argv[2]);

    for (int s = 0; s < MAXP; s++) gPads[s].fd = -1;

    gSock = socket(AF_INET, SOCK_DGRAM, 0);
    /* 数据口也是控制口：iPad 往 9000 打 PING，这里就地回 STATUS，
       这样探针和手柄数据共用同一个端口，不需要额外的 9101 */
    {
        struct sockaddr_in da;
        memset(&da, 0, sizeof(da));
        da.sin_family = AF_INET;
        da.sin_addr.s_addr = htonl(INADDR_ANY);
        da.sin_port = htons(9000);
        if (bind(gSock, (struct sockaddr *)&da, sizeof(da)) < 0)
            logf("数据口 9000 绑定失败: %s", strerror(errno));
        else
            logf("数据口 9000 就绪（兼作答 PING）");
    }
    fcntl(gSock, F_SETFL, fcntl(gSock, F_GETFL, 0) | O_NONBLOCK);
    gRunning = 1;

    pthread_t ct, mt, st;
    pthread_create(&ct, NULL, ctrl_thread, NULL);
    pthread_create(&mt, NULL, monitor_thread, NULL);
    pthread_create(&st, NULL, send_thread, NULL);
    pthread_join(st, NULL);
    return 0;
}
