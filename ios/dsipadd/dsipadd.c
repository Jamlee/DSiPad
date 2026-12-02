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

#define LOG_PATH  "/chimera/demo/dsipadd.log"
#define LOG_MAX   (2 * 1024 * 1024)

static int gLog = -1;
static long gLogLines = 0;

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
    if (bind(s, (struct sockaddr *)&a, sizeof a) != 0) { L("bind 9000 失败 errno=%d", errno); return 2; }
    L("dsipadd 启动 pid=%d 监听 9000 → 9003(rdmfi) + 9009(DsiPad)", getpid());

    int f = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in ra, ui; memset(&ra, 0, sizeof ra); memset(&ui, 0, sizeof ui);
    ra.sin_family = AF_INET; ra.sin_port = htons(9003); ra.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    ui.sin_family = AF_INET; ui.sin_port = htons(9009); ui.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    char buf[2048];
    long cnt = 0;
    while (1) {
        struct sockaddr_in from; socklen_t fl = sizeof from;
        memset(&from, 0, sizeof from);
        ssize_t n = recvfrom(s, buf, sizeof buf, 0, (struct sockaddr *)&from, &fl);
        if (n <= 0) continue;
        int isDs4 = (n > 5 && memcmp(buf, "DS4P ", 5) == 0);
        if (!isDs4) continue;   /* 只处理 DS4P，杂包（PING/STATUS）不转发也不镜像 */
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
