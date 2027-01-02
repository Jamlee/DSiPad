/* dsipadd — the daemon: takes the Android stream on 9000, forwards it to rdmfi on both the
   RetroArch port (9003) and the PPSSPP port (9004), and mirrors it to the DsiPad app (9009). */
#include "proto.h"
#include "daddlogic.h"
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
#include <dlfcn.h>
#include <objc/runtime.h>
#include <objc/message.h>
#include <CoreFoundation/CoreFoundation.h>

/* Device identifier -> market name: the table lives in devices.json and test/gen_devices.py
   generates devices.h from it. The app shows the same table, so the two ends cannot disagree. */
#include "devices.h"

/* OS version, read from ProductVersion in /System/Library/CoreServices/SystemVersion.plist */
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

/* What a LAN scan gets back: model plus OS version.
   The hostname means nothing to the phone's user — a screen of "iPad"s tells them nothing.
   Model and version are what matches a physical machine on the desk. */
static void device_name(char *out, size_t cap)
{
    const char *model = "iPad";
    struct utsname u;
    if (uname(&u) == 0 && u.machine[0]) model = rd_device_name(u.machine);
    char ver[32];
    os_version(ver, sizeof ver);
    /* iPads from 13 on call it iPadOS, and the phone shows this string verbatim as the bind
       identity, so naming it iOS there would be a lie on screen. */
    int ipados = d_is_ipados(model, atoi(ver));
    if (ver[0]) snprintf(out, cap, "%s · %s %s", model, ipados ? "iPadOS" : "iOS", ver);
    else        snprintf(out, cap, "%s", model);
}

#define LOG_PATH  "/chimera/demo/dsipadd.log"
#define LOG_MAX   (2 * 1024 * 1024)

#define RTT_PERIOD_US 500000      /* every 0.5 s; an exponential filter settles within 2 s */

static int gLog = -1;
static long gLogLines = 0;
static char gSrcIp[64];           /* last source address; PING goes here */
static volatile long long gPadSeen[4];   /* when each port last received a packet, ms */
static volatile double gRtt[4];          /* per-port smoothed round trip */
static d_ord gOrd[4];                    /* per-port frame order: lost, behind, counted */

/* Loopback targets by index: 0 = RDMFI/9003 (RetroArch), 1 = RDMFI_PSP/9004 (PPSSPP). A target
   is forwarded to only while its rdmfi heartbeat stays fresh; a closed listener gets no frames. */
#define TARGET_TTL_MS 5000
static volatile long long gTargetSeen[2] = { 0, 0 };

static long long now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

/* Rotate to .1 once the log passes the cap. No fsync: one fsync on flash can cost tens of
   milliseconds, during which arrivals can only pile up in the socket buffer. Two threads write here
   (the receive loop and the control worker); each line is one dprintf on an O_APPEND fd, so lines do
   not interleave, and a lost rotation count only moves the rotation slightly. */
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

/* Record one arriving frame number. A forward skip is a loss and is logged the moment it happens,
   because the number of a lost frame never comes back: a counter read at the end of a session says
   how many, not when, and "when" is what separates a busy Wi-Fi from a phone that stalled.
   A number behind the newest is either a late packet or a restart; see d_seq_restarted. */
static void seq_note(int p, long seq)
{
    d_ord *o = &gOrd[p];
    long last = o->last;
    switch (d_ord_note(o, seq)) {
        case D_ORD_LOST:
            L("P%d lost %ld: seq %ld after %ld (%ld so far)", p, seq - last - 1, seq, last, o->lost);
            break;
        case D_ORD_BEHIND:
            L("P%d behind: seq %ld after %ld (%ld so far)", p, seq, last, o->behind);
            break;
        case D_ORD_RESTART:
            L("P%d restarted: seq %ld after %ld", p, seq, last);
            break;
        default:
            break;
    }
}

/* The board app's bundle id; an OPEN that lands on the already-front target falls back to it. */
static const char *UI_BUNDLE = "com.example.dsipad";

/* The app we last brought to the front; "" means board/UI. Front state must not be
   queried through SpringBoardServices: SBFrontmostApplicationDisplayIdentifier faults the
   root daemon with EXC_BAD_ACCESS and loses this OPEN. We only track what we opened.
   Read and written by the control worker only (see ctrl_handle), so it needs no lock. */
static const char *gFront = "";

/* Bring an app to the front. The daemon is root, so LSApplicationWorkspace works here
   directly; the phone sends a friendly name and the real bundle id resolves on this side.
   open(1) is unreliable on a jailbreak, so it is not used.
   An OPEN for the app already in front falls back to the UI; any other target launches.
   This toggle lives here, not on the phone, because only the iPad knows the front app. */
static BOOL open_app(const char *what, size_t len)
{
    char name[96];
    size_t k = 0;
    while (k < len && k < sizeof name - 1 && what[k] != ' ' && what[k] != '\r' && what[k] != '\n') {
        name[k] = what[k];
        k++;
    }
    name[k] = 0;
    if (!name[0]) { L("OPEN: nothing named"); return NO; }
    const char *target = d_resolve_target(name);
    if (!d_bundle_valid(target)) { L("OPEN %s: neither an app name nor a bundle id", name); return NO; }
    int already = d_open_already_front(gFront, target);
    const char *bundle = already ? UI_BUNDLE : target;
    if (already) L("OPEN %s: already in front -> back to the app", target);
    if (!dlopen("/System/Library/PrivateFrameworks/MobileCoreServices.framework/MobileCoreServices", RTLD_LAZY)
        && !dlopen("/System/Library/Frameworks/MobileCoreServices.framework/MobileCoreServices", RTLD_LAZY)) {
        L("OPEN %s: MobileCoreServices will not load", bundle);
        return NO;
    }
    Class cls = (Class)objc_getClass("LSApplicationWorkspace");
    if (!cls) { L("OPEN %s: no LSApplicationWorkspace", bundle); return NO; }
    id ws = ((id (*)(id, SEL))objc_msgSend)((id)cls, sel_registerName("defaultWorkspace"));
    if (!ws) { L("OPEN %s: no workspace", bundle); return NO; }
    CFStringRef cs = CFStringCreateWithCString(NULL, bundle, kCFStringEncodingUTF8);
    BOOL ok = NO;
    if (cs) {
        ok = ((BOOL (*)(id, SEL, id))objc_msgSend)(ws, sel_registerName("openApplicationWithBundleID:"), (id)cs);
        CFRelease(cs);
    }
    L("OPEN %s -> %s", bundle, ok ? "ok" : "fail");
    /* Only a successful open updates the front state; on failure the next press still
       reads as "open target from the UI". */
    gFront = d_front_after_open(gFront, bundle, ok);
    return ok;
}

/* ---------------- control packets: OPEN / MODE run off the receive loop ---------------- */
/* open_app() loads MobileCoreServices and asks LSApplicationWorkspace for a launch; on a cold
   workspace that costs tens to hundreds of milliseconds. It used to run on the receive thread, so
   every pad packet that arrived during a MODE press waited in the socket buffer for that long — the
   game froze exactly when the player pressed the guide key. Frames must never wait for an app
   launch. The control packets do have to keep their order, because MODE reads the front state the
   previous OPEN left, so they all go through one worker: a FIFO, not a thread per packet. */
#define CTRL_Q 16
#define CTRL_MAX 256
static char gCtrlQ[CTRL_Q][CTRL_MAX];
static size_t gCtrlN[CTRL_Q];
static int gCtrlHead, gCtrlTail, gCtrlCount;
static pthread_mutex_t gCtrlLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t gCtrlWake = PTHREAD_COND_INITIALIZER;

/* The forward socket and the app address, so the worker can mirror a MODE edge exactly as the
   receive loop does. Both are set in main() before the worker starts and never change after. */
static int gFwd = -1;
static struct sockaddr_in gUiAddr;

static void ctrl_push(const char *b, size_t n)
{
    if (n == 0 || n >= CTRL_MAX) return;
    pthread_mutex_lock(&gCtrlLock);
    if (gCtrlCount == CTRL_Q) {
        /* Full: a press this far behind is already stale, so dropping it beats blocking the receive
           thread on a queue nobody is draining. */
        pthread_mutex_unlock(&gCtrlLock);
        L("control queue full: dropped %dB", (int)n);
        return;
    }
    memcpy(gCtrlQ[gCtrlTail], b, n);
    gCtrlQ[gCtrlTail][n] = 0;   /* the parsers sscanf: keep the copy as a string */
    gCtrlN[gCtrlTail] = n;
    gCtrlTail = (gCtrlTail + 1) % CTRL_Q;
    gCtrlCount++;
    pthread_cond_signal(&gCtrlWake);
    pthread_mutex_unlock(&gCtrlLock);
}

static void ctrl_handle(const char *b, size_t n)
{
    d_msg m = d_classify(b, n);
    if (m.kind == D_OPEN) {
        open_app(b + strlen(TOK_OPEN), n - strlen(TOK_OPEN));
        return;
    }
    if (m.kind != D_MODE) return;
    if (d_mode_action(gFront[0] ? 1 : 0) == D_MODE_OPEN_BOARD) {
        /* A target app is in front: the guide key returns to the board. Only a successful open
           clears the front state, so the next MODE toggles the chooser again. */
        if (open_app("dsipad", strlen("dsipad"))) gFront = "";
    } else if (gFwd >= 0) {
        /* Board in front: hand the edge to the app so the chooser toggles. */
        sendto(gFwd, b, n, 0, (struct sockaddr *)&gUiAddr, sizeof gUiAddr);
    }
}

static void *ctrl_thread(void *arg)
{
    (void)arg;
    char b[CTRL_MAX];
    size_t n;
    for (;;) {
        pthread_mutex_lock(&gCtrlLock);
        while (gCtrlCount == 0) pthread_cond_wait(&gCtrlWake, &gCtrlLock);
        memcpy(b, gCtrlQ[gCtrlHead], gCtrlN[gCtrlHead]);
        n = gCtrlN[gCtrlHead];
        b[n] = 0;
        gCtrlHead = (gCtrlHead + 1) % CTRL_Q;
        gCtrlCount--;
        pthread_mutex_unlock(&gCtrlLock);
        ctrl_handle(b, n);
    }
    return NULL;
}

/* Measure link RTT per port, then push "RTT <port> <ms>" to rdmfi on both loopback ports, which
   draws the pill inside each emulator. Kept out of the receive loop: one blocking recvfrom there
   would park every pad packet that arrives meanwhile in the buffer. */
static void *rtt_thread(void *arg)
{
    (void)arg;
    int s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return NULL;
    struct timeval tv = { 0, 40000 };        /* 40 ms is plenty; LAN RTT is usually under 15 ms */
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);

    struct sockaddr_in out3, out4;
    memset(&out3, 0, sizeof out3);
    out3.sin_family = AF_INET;
    out3.sin_port = htons(PORT_RDMFI);
    out3.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    memset(&out4, 0, sizeof out4);
    out4.sin_family = AF_INET;
    out4.sin_port = htons(PORT_RDMFI_PSP);
    out4.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    while (1) {
        char ip[64];
        snprintf(ip, sizeof ip, "%s", gSrcIp);
        if (ip[0]) {
            struct sockaddr_in tgt;
            memset(&tgt, 0, sizeof tgt);
            tgt.sin_family = AF_INET;
            tgt.sin_port = htons(PORT_DATA);
            inet_pton(AF_INET, ip, &tgt.sin_addr);

            long long now = now_ms();
            /* Two passes: the first merely wakes the phone's Wi-Fi out of power save (that one
               always costs about 10 ms extra), the second is the real measurement. Without it the
               first port of each round carries everyone's wake-up cost and the reading says
               P1 17 ms, P2 7 ms, as if the two pads had different links. */
            for (int pass = 0; pass < 2; pass++)
            for (int p = 0; p < 4; p++) {
                if (d_pad_stale(now, gPadSeen[p])) {
                    if (pass == 1 && gRtt[p] != 0) {
                        gRtt[p] = 0;
                        char b[64];
                        int bl = snprintf(b, sizeof b, "RTT %d 0", p);
                        sendto(s, b, bl, 0, (struct sockaddr *)&out3, sizeof out3);
                        sendto(s, b, bl, 0, (struct sockaddr *)&out4, sizeof out4);
                    }
                    continue;
                }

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
                    if (d_pong_port(rb, (size_t)rn) == p) hit = 1;
                }
                if (hit && pass == 1) {
                    clock_gettime(CLOCK_MONOTONIC, &t1);
                    double ms = (t1.tv_sec - t0.tv_sec) * 1000.0
                              + (t1.tv_nsec - t0.tv_nsec) / 1000000.0;
                    gRtt[p] = d_rtt_update(gRtt[p], ms);
                    char b[64];
                    int bl = snprintf(b, sizeof b, "RTT %d %.1f", p, gRtt[p]);
                    sendto(s, b, bl, 0, (struct sockaddr *)&out3, sizeof out3);
                    sendto(s, b, bl, 0, (struct sockaddr *)&out4, sizeof out4);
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
    for (int p = 0; p < 4; p++) d_ord_reset(&gOrd[p]);

    int s = socket(AF_INET, SOCK_DGRAM, 0);
    int on = 1;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &on, sizeof on);
    int rcv = 1 << 20;                      /* 30 Hz times several pads; a generous buffer */
    setsockopt(s, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof rcv);
    struct sockaddr_in a; memset(&a, 0, sizeof a);
    a.sin_family = AF_INET; a.sin_port = htons(PORT_DATA); a.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(s, (struct sockaddr *)&a, sizeof a) != 0) { L("bind 0.0.0.0:9000 failed errno=%d", errno); return 2; }
    /* The outward path is the real entry: Android sends to <ipad>:9000. 9003 and 9009 are loopback.
       Keep the two apart in the log, or a later reader diagnoses the wrong direction. */
    L("dsipadd started pid=%d : listening 0.0.0.0:9000 <- Android, forwarding 127.0.0.1:9003(RA) + 127.0.0.1:9004(PPSSPP) + 127.0.0.1:9009(DsiPad)",
      getpid());

    int f = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in ra, psp, ui;
    memset(&ra, 0, sizeof ra); memset(&psp, 0, sizeof psp); memset(&ui, 0, sizeof ui);
    ra.sin_family = AF_INET; ra.sin_port = htons(PORT_RDMFI); ra.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    psp.sin_family = AF_INET; psp.sin_port = htons(PORT_RDMFI_PSP); psp.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    ui.sin_family = AF_INET; ui.sin_port = htons(PORT_APP); ui.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    char buf[2048];
    long cnt = 0;
    pthread_t rt, ct;
    gFwd = f;
    gUiAddr = ui;
    if (pthread_create(&rt, NULL, rtt_thread, NULL) == 0) pthread_detach(rt);
    if (pthread_create(&ct, NULL, ctrl_thread, NULL) == 0) pthread_detach(ct);
    while (1) {
        struct sockaddr_in from; socklen_t fl = sizeof from;
        memset(&from, 0, sizeof from);
        ssize_t n = recvfrom(s, buf, sizeof buf, 0, (struct sockaddr *)&from, &fl);
        if (n <= 0) continue;
        buf[n] = 0;   /* terminate: parsers use sscanf and must not read past the datagram */
        d_msg m = d_classify(buf, (size_t)n);
        if (m.kind == D_WHOAMI) {   /* the phone scans the subnet and asks who this is */
            char hn[128];
            device_name(hn, sizeof hn);
            char r[192];
            int rl = snprintf(r, sizeof r, "HERE %s", hn);
            sendto(s, r, rl, 0, (struct sockaddr *)&from, fl);
            continue;
        }
        if (m.kind == D_OPEN || m.kind == D_MODE) {
            ctrl_push(buf, (size_t)n);
            continue;   /* control packet: handled by the worker, never forwarded to rdmfi */
        }
        if (m.kind == D_UP) {
            int p = d_parse_up_port(buf, (size_t)n);
            int idx = d_up_target_index(p);
            if (idx >= 0) gTargetSeen[idx] = now_ms();
            continue;   /* heartbeat: state only, neither forwarded nor mirrored */
        }
        if (!d_forward(m.kind))
            continue;   /* strays (PING/STATUS) are neither forwarded nor mirrored */
        char sip[64];
        snprintf(sip, sizeof sip, "%s", inet_ntoa(from.sin_addr));
        if (strcmp(gSrcIp, sip) != 0) snprintf(gSrcIp, sizeof gSrcIp, "%s", sip);
        if (m.port >= 0) gPadSeen[m.port] = now_ms();
        if (m.kind == D_DS4P && m.port >= 0 && m.seq >= 0) seq_note(m.port, m.seq);
        if (m.kind == D_MTRIG) L("macro packet %dB -> rdmfi replay", (int)n);
        long long now = now_ms();
        if (d_target_alive(gTargetSeen[0], now, TARGET_TTL_MS))
            sendto(f, buf, n, 0, (struct sockaddr *)&ra, sizeof ra);
        if (d_target_alive(gTargetSeen[1], now, TARGET_TTL_MS))
            sendto(f, buf, n, 0, (struct sockaddr *)&psp, sizeof psp);
        /* The mirror carries the real source address; without it the app would only ever see
           127.0.0.1 and its latency readout would be meaningless. */
        char mb[2100];
        int ml = d_mirror(mb, sizeof mb, inet_ntoa(from.sin_addr), buf, (size_t)n);
        if (ml > 0) sendto(f, mb, ml, 0, (struct sockaddr *)&ui, sizeof ui);
        cnt++;
        if (cnt == 1 || cnt % 500 == 0) {
            L("forwarded #%ld from %s:%d %zdB", cnt, inet_ntoa(from.sin_addr), ntohs(from.sin_port), n);
            /* One line per slot that carried frames: a reader comparing two of these gets the
               link's loss without touching the phone. */
            for (int p = 0; p < 4; p++)
                if (gOrd[p].frames > 0)
                    L("P%d frames %ld lost %ld behind %ld newest %ld",
                      p, gOrd[p].frames, gOrd[p].lost, gOrd[p].behind, gOrd[p].last);
        }
    }
}