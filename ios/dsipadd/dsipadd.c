/* dsipadd —— 独立后台守护进程：9000 收安卓数据，转给 rdmfi(9003)，同时镜像给 DsiPad(9009) */
#include <stdio.h>
#include <stdarg.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <time.h>
#include <fcntl.h>
#include <errno.h>
#include <sys/stat.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <pthread.h>
#include <sys/utsname.h>

/* 设备标识符 → 市场名。认不出来的原样返回标识符，宁可丑也别编。 */
static const char *ipad_market_name(const char *ident)
{
    static const struct { const char *id; const char *nm; } tab[] = {
        {"iPad1,1", "iPad"},        {"iPad2,1", "iPad 2"},      {"iPad2,2", "iPad 2"},
        {"iPad2,3", "iPad 2"},      {"iPad2,4", "iPad 2"},
        {"iPad2,5", "iPad mini"},   {"iPad2,6", "iPad mini"},   {"iPad2,7", "iPad mini"},
        {"iPad3,1", "iPad 3"},      {"iPad3,2", "iPad 3"},      {"iPad3,3", "iPad 3"},
        {"iPad3,4", "iPad 4"},      {"iPad3,5", "iPad 4"},      {"iPad3,6", "iPad 4"},
        {"iPad4,1", "iPad Air"},    {"iPad4,2", "iPad Air"},    {"iPad4,3", "iPad Air"},
        {"iPad4,4", "iPad mini 2"}, {"iPad4,5", "iPad mini 2"}, {"iPad4,6", "iPad mini 2"},
        {"iPad4,7", "iPad mini 3"}, {"iPad4,8", "iPad mini 3"}, {"iPad4,9", "iPad mini 3"},
        {"iPad5,1", "iPad mini 4"}, {"iPad5,2", "iPad mini 4"},
        {"iPad5,3", "iPad Air 2"},  {"iPad5,4", "iPad Air 2"},
        {"iPad6,3", "iPad Pro 9.7"},{"iPad6,4", "iPad Pro 9.7"},
        {"iPad6,7", "iPad Pro 12.9"},{"iPad6,8", "iPad Pro 12.9"},
        {"iPad6,11","iPad 5"},      {"iPad6,12","iPad 5"},
        {"iPad7,1", "iPad Pro 12.9 (2)"}, {"iPad7,2", "iPad Pro 12.9 (2)"},
        {"iPad7,3", "iPad Pro 10.5"},{"iPad7,4", "iPad Pro 10.5"},
        {"iPad7,5", "iPad 6"},      {"iPad7,6", "iPad 6"},
        {NULL, NULL}
    };
    for (int i = 0; tab[i].id; i++)
        if (strcmp(tab[i].id, ident) == 0) return tab[i].nm;
    return ident;
}

/* 系统版本：/System/Library/CoreServices/SystemVersion.plist 里的 ProductVersion */
static void os_version(char *out, size_t cap)
{
    out[0] = 0;
    FILE *f = fopen("/System/Library/CoreServices/SystemVersion.plist", "r");
    if (!f) return;
    char line[512];
    int wantNext = 0;
    while (fgets(line, sizeof line, f)) {
        if (wantNext) {
            char *a = strstr(line, "<string>"), *b = strstr(line, "</string>");
            if (a && b && b > a) { a += 8; *b = 0; snprintf(out, cap, "%s", a); break; }
        }
        if (strstr(line, "<key>ProductVersion</key>")) {
            char *a = strstr(line, "<string>"), *b = a ? strstr(a, "</string>") : NULL;
            if (a && b) { a += 8; *b = 0; snprintf(out, cap, "%s", a); break; }
            wantNext = 1;
        }
    }
    fclose(f);
}

/* 扫网段时回报的身份：型号 + 系统版本。
   名字（hostname）对用户没意义——满屏 iPad 分不清谁是谁，型号和版本才能对上机器。 */
static void device_name(char *out, size_t cap)
{
    const char *model = "iPad";
    struct utsname u;
    if (uname(&u) == 0 && u.machine[0]) model = ipad_market_name(u.machine);
    char ver[32];
    os_version(ver, sizeof ver);
    if (ver[0]) snprintf(out, cap, "%s · iOS %s", model, ver);
    else        snprintf(out, cap, "%s", model);
}

#define LOG_PATH  "/chimera/demo/dsipadd.log"
#define LOG_MAX   (2 * 1024 * 1024)

#define RTT_PERIOD_US 500000      /* 0.5s 一次，指数平滑后 2 秒内收敛 */

static int gLog = -1;
static long gLogLines = 0;
static char gSrcIp[64];           /* 最近一个数据来源，PING 打这里 */
static volatile long long gPadSeen[4];   /* 各端口最近一次收到包的时刻(ms) */
static volatile double gRtt[4];          /* 各端口分别平滑的往返延时 */

static long long now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

/* 日志超过上限就轮转成 .1。不做 fsync：收包线程只有这一条，
   一次 fsync 在闪存上可能几十毫秒，期间到达的包只能堆在 socket 缓冲 */
static void rotate_if_needed(void)
{
    struct stat st;
    if (fstat(gLog, &st) != 0 || st.st_size < LOG_MAX) return;
    close(gLog);
    unlink(LOG_PATH ".1");
    rename(LOG_PATH, LOG_PATH ".1");
    gLog = open(LOG_PATH, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (gLog < 0) gLog = open("/dev/null", O_WRONLY);
}

static void L(const char *fmt, ...) {
    char b[1024]; va_list ap; va_start(ap, fmt); vsnprintf(b, sizeof b, fmt, ap); va_end(ap);
    time_t t = time(NULL); struct tm tm; localtime_r(&t, &tm);
    dprintf(gLog, "%02d:%02d:%02d %s\n", tm.tm_hour, tm.tm_min, tm.tm_sec, b);
    if ((++gLogLines % 2000) == 0) rotate_if_needed();
}

/* 按端口分别量链路 RTT，量完把 "RTT <port> <ms>" 推给 rdmfi(9003)，
   由它在 RetroArch 里画悬浮条。不放在收包循环里：一次 recvfrom 阻塞
   会把这期间的手柄包全堆在缓冲里。 */
static void *rtt_thread(void *arg)
{
    (void)arg;
    int s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return NULL;
    struct timeval tv = { 0, 40000 };        /* 40ms 就够，局域网 RTT 通常 <15ms */
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);

    struct sockaddr_in out3;
    memset(&out3, 0, sizeof out3);
    out3.sin_family = AF_INET;
    out3.sin_port = htons(9003);
    out3.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    while (1) {
        char ip[64];
        snprintf(ip, sizeof ip, "%s", gSrcIp);
        if (ip[0]) {
            struct sockaddr_in tgt;
            memset(&tgt, 0, sizeof tgt);
            tgt.sin_family = AF_INET;
            tgt.sin_port = htons(9000);
            inet_pton(AF_INET, ip, &tgt.sin_addr);

            long long now = now_ms();
            for (int p = 0; p < 4; p++) {
                if (now - gPadSeen[p] > 3000) { gRtt[p] = 0; continue; }

                char j[64]; struct sockaddr_in jf; socklen_t jl = sizeof jf;
                while (recvfrom(s, j, sizeof j, 0, (struct sockaddr *)&jf, &jl) > 0) { }

                char q[16];
                int ql = snprintf(q, sizeof q, "PING %d", p);
                struct timespec t0, t1;
                clock_gettime(CLOCK_MONOTONIC, &t0);
                sendto(s, q, ql, 0, (struct sockaddr *)&tgt, sizeof tgt);

                int hit = 0;
                for (int try = 0; try < 2 && !hit; try++) {
                    char rb[64]; struct sockaddr_in rf; socklen_t rl = sizeof rf;
                    ssize_t rn = recvfrom(s, rb, sizeof rb - 1, 0, (struct sockaddr *)&rf, &rl);
                    if (rn <= 0) break;
                    rb[rn] = 0;
                    int back = -1;
                    if (sscanf(rb, "PONG %d", &back) == 1 && back == p) hit = 1;
                }
                if (hit) {
                    clock_gettime(CLOCK_MONOTONIC, &t1);
                    double ms = (t1.tv_sec - t0.tv_sec) * 1000.0
                              + (t1.tv_nsec - t0.tv_nsec) / 1000000.0;
                    gRtt[p] = (gRtt[p] > 0) ? gRtt[p] * 0.7 + ms * 0.3 : ms;
                    char b[64];
                    int bl = snprintf(b, sizeof b, "RTT %d %.1f", p, gRtt[p]);
                    sendto(s, b, bl, 0, (struct sockaddr *)&out3, sizeof out3);
                }
            }
        }
        usleep(RTT_PERIOD_US);
    }
    return NULL;
}

int main(void) {
    gLog = open(LOG_PATH, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (gLog < 0) return 1;
    rotate_if_needed();

    int s = socket(AF_INET, SOCK_DGRAM, 0);
    int on = 1;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &on, sizeof on);
    int rcv = 1 << 20;                      /* 30Hz×多手柄，给足缓冲防丢包 */
    setsockopt(s, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof rcv);
    struct sockaddr_in a; memset(&a, 0, sizeof a);
    a.sin_family = AF_INET; a.sin_port = htons(9000); a.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(s, (struct sockaddr *)&a, sizeof a) != 0) { L("bind 0.0.0.0:9000 失败 errno=%d", errno); return 2; }
    /* 对外这一路才是真正的入口：安卓按 192.168.31.x:9000 发过来，
       9003/9009 都是本机回环，别把两者混在一起写，排查时会看错方向 */
    L("dsipadd 启动 pid=%d : 监听 0.0.0.0:9000 ← 安卓，转发 127.0.0.1:9003(rdmfi) + 127.0.0.1:9009(DsiPad)",
      getpid());

    int f = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in ra, ui; memset(&ra, 0, sizeof ra); memset(&ui, 0, sizeof ui);
    ra.sin_family = AF_INET; ra.sin_port = htons(9003); ra.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    ui.sin_family = AF_INET; ui.sin_port = htons(9009); ui.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    char buf[2048];
    long cnt = 0;
    pthread_t rt;
    if (pthread_create(&rt, NULL, rtt_thread, NULL) == 0) pthread_detach(rt);
    while (1) {
        struct sockaddr_in from; socklen_t fl = sizeof from;
        memset(&from, 0, sizeof from);
        ssize_t n = recvfrom(s, buf, sizeof buf, 0, (struct sockaddr *)&from, &fl);
        if (n <= 0) continue;
        if (n >= 6 && !strncmp(buf, "WHOAMI", 6)) {   /* 安卓端扫网段，回一句我这台是谁 */
            char hn[128];
            device_name(hn, sizeof hn);
            char r[192];
            int rl = snprintf(r, sizeof r, "HERE %s", hn);
            sendto(s, r, rl, 0, (struct sockaddr *)&from, fl);
            continue;
        }
        int isDs4 = (n > 5 && memcmp(buf, "DS4P ", 5) == 0);
        int isName = (n > 5 && memcmp(buf, "NAME ", 5) == 0);   /* 手柄真名，低频 */
        int isMoved = (n > 6 && memcmp(buf, "MOVED ", 6) == 0); /* 换端口通知，低频 */
        int isId = (n > 3 && memcmp(buf, "ID ", 3) == 0);       /* 设备唯一 id，紧跟 NAME */
        int isForget = (n > 7 && memcmp(buf, "FORGET ", 7) == 0);/* 安卓端删了这条记录 */
        if (!isDs4 && !isName && !isMoved && !isId && !isForget)
            continue;   /* 杂包（PING/STATUS）不转发也不镜像 */
        char sip[64];
        snprintf(sip, sizeof sip, "%s", inet_ntoa(from.sin_addr));
        if (strcmp(gSrcIp, sip) != 0) snprintf(gSrcIp, sizeof gSrcIp, "%s", sip);
        int pp = 0;
        if (isDs4 && sscanf(buf, "DS4P %d", &pp) == 1 && pp >= 0 && pp < 4)
            gPadSeen[pp] = now_ms();
        sendto(f, buf, n, 0, (struct sockaddr *)&ra, sizeof ra);
        /* 镜像给界面时带上真实来源 IP，界面拿它算延时（否则到界面只剩 127.0.0.1） */
        char mb[2100];
        int hl = snprintf(mb, sizeof mb, "@%s#", inet_ntoa(from.sin_addr));
        if (hl > 0 && hl + n <= (int)sizeof mb) {
            memcpy(mb + hl, buf, n);
            sendto(f, mb, hl + n, 0, (struct sockaddr *)&ui, sizeof ui);
        }
        cnt++;
        if (cnt == 1 || cnt % 500 == 0)
            L("转发 #%ld from %s:%d %zdB", cnt, inet_ntoa(from.sin_addr), ntohs(from.sin_port), n);
    }
}
