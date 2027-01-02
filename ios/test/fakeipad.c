/* Desktop harness for the parts of ios/dsipadd/dsipadd.c that decide what happens
   to an incoming datagram. It binds a UDP port, runs the same receive loop with the
   same daddlogic.h the device uses, and appends one line per packet to a log a test
   reads. No CoreFoundation, no dlopen: this is the daemon's front door only.

   Build (Windows, the normal case):
     clang -O1 -o android\out\fakeipad.exe ios\test\fakeipad.c -lws2_32
   Build (Linux / WSL / macOS):
     cc -O1 -o /root/linux/tmp/fakeipad ios/test/fakeipad.c

   It exists so the wire can be tested without an iPad: send real UDP, assert which
   classification came out, whether the packet would be forwarded, what the mirror
   line looks like, and that a stray datagram is ignored instead of crashing. */

#include "../daddlogic.h"

#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
typedef SOCKET sock_t;
typedef int sock_arglen;              /* Winsock wants int, POSIX wants socklen_t */
#define SOCK_INVALID INVALID_SOCKET
#define sock_close closesocket
#else
#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
typedef int sock_t;
typedef socklen_t sock_arglen;
#define SOCK_INVALID (-1)
#define sock_close close
#endif

static FILE *gOut;
static d_ord gOrd[4];   /* frame order per slot, counted exactly as the daemon counts it */

static void say(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vfprintf(gOut, fmt, ap);
    va_end(ap);
    fputc('\n', gOut);
    fflush(gOut);
}

int main(int argc, char **argv) {
    if (argc == 2 && strcmp(argv[1], "--doctor") == 0) {
        static const int kinds[] = {D_DS4P, D_NAME, D_ID, D_MOVED, D_FORGET, D_GONE, D_MTRIG,
                                    D_OPEN, D_MODE, D_WHOAMI, D_IGNORE};
        for (size_t i = 0; i < sizeof kinds / sizeof kinds[0]; i++)
            printf("%s %s\n", d_kind_name(kinds[i]), d_forward(kinds[i]) ? "forward" : "drop");
        /* Pure decisions the loopback suite cannot reach through the socket: the daemon's
           answer check and its smoothing. Printed here so a test can assert them. */
        printf("PONG_PARSED %d %d %d %d\n",
               d_pong_port("PONG 3", 6), d_pong_port("PONG 9", 6),
               d_pong_port("PONG x", 6), d_pong_port("PING 3", 6));
        printf("UP_PARSED %d %d %d\n",
               d_parse_up_port("UP 9003", 7), d_parse_up_port("UP 9004", 7),
               d_parse_up_port("UP x", 5));
        /* The DS4P slot only accepts 0..3; an out-of-range, negative or non-numeric port reads -1. */
        printf("DS4P_PORT %d %d %d %d\n",
               d_classify("DS4P 2", 6).port, d_classify("DS4P 4", 6).port,
               d_classify("DS4P -1", 7).port, d_classify("DS4P x", 6).port);
        printf("ALIVE %d %d %d\n",
               d_target_alive(1000, 2000, 5000), d_target_alive(1000, 8000, 5000),
               d_target_alive(0, 2000, 5000));
        printf("RTT_FIRST %.1f RTT_SMOOTH %.1f\n", d_rtt_update(0, 10), d_rtt_update(10, 20));
        /* Front-target and mode-key decisions the loopback socket cannot reach. */
        printf("RESOLVE %s %s %s %s\n",
               d_resolve_target("retroarch"), d_resolve_target("ppsspp"),
               d_resolve_target("dsipad"), d_resolve_target("org.unknown.app"));
        printf("BUNDLE_VALID %d %d %d\n",
               d_bundle_valid("com.libretro.dist.RetroArch"), d_bundle_valid("retroarch"),
               d_bundle_valid(NULL));
        /* Mirror copies the source prefix plus body; a buffer that cannot hold the whole packet
           returns -1 so the caller drops the mirror instead of writing past the end. */
        {
            char tiny[4];
            char fit[64];
            int mOverflow = d_mirror(tiny, sizeof tiny, "10.1.2.3", "DS4P 0 1", 8);
            int mOk = d_mirror(fit, sizeof fit, "1.2", "A", 1);
            printf("MIRROR_LEN %d %d\n", mOverflow, mOk);
        }
        printf("ALREADY_FRONT %d %d %d\n",
               d_open_already_front("com.x.game", "com.x.game"),
               d_open_already_front("com.x.game", "com.y.game"),
               d_open_already_front("", "com.x.game"));
        printf("FRONT_AFTER_OK %s FRONT_AFTER_FAIL %s\n",
               d_front_after_open("com.old", "com.x.game", 1),
               d_front_after_open("com.old", "com.x.game", 0));
        printf("MODE_ACTION %d %d\n", d_mode_action(1), d_mode_action(0));
        printf("STALE %d %d %d\n",
               d_pad_stale(2000, 1000), d_pad_stale(2000, 0), d_pad_stale(5000, 1000));
        printf("UP_INDEX %d %d %d\n",
               d_up_target_index(9003), d_up_target_index(9004), d_up_target_index(9009));
        printf("IPADOS %d %d %d\n",
               d_is_ipados("iPad7,5", 13), d_is_ipados("iPad7,5", 12),
               d_is_ipados("iPhone12,1", 13));
        /* Frame order, the receive side's only evidence of a lossy link: a forward skip is lost
           frames, a small step back is a late packet, a huge one is the phone starting over. */
        {
            d_ord o;
            d_ord_reset(&o);
            int first = d_ord_note(&o, 6);      /* nothing before it: new */
            int step = d_ord_note(&o, 7);       /* one on: new */
            int gap = d_ord_note(&o, 10);       /* 8 and 9 never came: 2 lost */
            int back = d_ord_note(&o, 9);       /* late, behind the newest */
            d_ord fresh;
            d_ord_reset(&fresh);
            d_ord_note(&fresh, 900);
            int restart = d_ord_note(&fresh, 1);
            printf("SEQ %d %d %d %d %d lost %ld behind %ld\n",
                   first == D_ORD_NEW, step == D_ORD_NEW, gap == D_ORD_LOST,
                   back == D_ORD_BEHIND, restart == D_ORD_RESTART, o.lost, o.behind);
        }
        return 0;
    }
    if (argc != 3) {
        fprintf(stderr, "usage: fakeipad <port> <logfile> | fakeipad --doctor\n");
        return 2;
    }
    int port = atoi(argv[1]);
    gOut = fopen(argv[2], "a");
    if (!gOut) { fprintf(stderr, "cannot open %s\n", argv[2]); return 2; }

#ifdef _WIN32
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) {
        fprintf(stderr, "WSAStartup failed\n");   /* without it every sendto is 10093 */
        return 4;
    }
#endif
    sock_t s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s == SOCK_INVALID) { fprintf(stderr, "socket failed\n"); return 2; }
    int on = 1;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, (const char *)&on, sizeof on);
    /* Same buffer as the daemon: 30 Hz x four pads bursts harder than the default,
       and a harness that drops packets would report product bugs that are its own. */
    int rcv = 1 << 20;
    setsockopt(s, SOL_SOCKET, SO_RCVBUF, (const char *)&rcv, sizeof rcv);

    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_port = htons((unsigned short)port);
    a.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(s, (struct sockaddr *)&a, sizeof a) != 0) {
        fprintf(stderr, "bind %d: address already in use\n", port);
        return 3;
    }
    say("READY %d", port);
    for (int p = 0; p < 4; p++) d_ord_reset(&gOrd[p]);

    static char buf[2048];
    for (;;) {
        struct sockaddr_in from;
        sock_arglen fl = sizeof from;
        memset(&from, 0, sizeof from);
        long n = (long)recvfrom(s, buf, sizeof buf, 0, (struct sockaddr *)&from, &fl);
        if (n < 0) {
#ifdef _WIN32
            if (WSAGetLastError() == WSAETIMEDOUT) continue;   /* timeout is not an empty packet */
#endif
            continue;
        }
        char ip[64];
        snprintf(ip, sizeof ip, "%s", inet_ntoa(from.sin_addr));
        d_msg m = d_classify(buf, (size_t)n);
        /* Heartbeat: state only, never logged as a frame or mirrored. */
        if (m.kind == D_UP) continue;
        /* Frame numbers are the only evidence of loss and reorder a receiver can produce, so the
           harness reports what the daemon would: one ORDR line per numbered frame. */
        if (m.kind == D_DS4P && m.port >= 0 && m.seq >= 0) {
            int r = d_ord_note(&gOrd[m.port], m.seq);
            say("ORDR P%d %s %ld lost %ld behind %ld", m.port,
                r == D_ORD_LOST ? "lost" : r == D_ORD_BEHIND ? "behind"
                : r == D_ORD_RESTART ? "restart" : "new",
                m.seq, gOrd[m.port].lost, gOrd[m.port].behind);
        }
        /* One datagram stays one log line: newlines inside a payload become \n. */
        char text[512];
        size_t k = 0;
        for (long i = 0; i < n && k + 2 < sizeof text; i++) {
            unsigned char c = (unsigned char)buf[i];
            if (c == '\n' || c == '\r') { text[k++] = '\\'; text[k++] = 'n'; }
            else text[k++] = (char)c;   /* UTF-8 passes through: a name must survive verbatim */
        }
        text[k] = 0;
        say("RECV %s %ld %d %s %s", d_kind_name(m.kind), n, m.port, ip, text);

        /* WHOAMI is answered, never forwarded: it is how the phone finds the iPad. */
        if (m.kind == D_WHOAMI) {
            const char *r = "HERE fakeipad";
            sendto(s, r, (int)strlen(r), 0, (struct sockaddr *)&from, fl);
            say("REPLY HERE %s", ip);
            continue;
        }
        if (!d_forward(m.kind)) continue;
        char mb[2100];
        int ml = d_mirror(mb, sizeof mb, ip, buf, (size_t)n);
        if (ml > 0 && (size_t)ml < sizeof mb) {
            mb[ml] = 0;   /* d_mirror copies bytes, it does not terminate: printing needs a stop */
            say("MIRROR %s %.200s", ip, mb);
        }
    }
}
