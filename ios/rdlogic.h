// Pure decisions shared by the RetroArch tweak (rdmfi.m) and its host-compiled unit harness.
//
// Same pattern as DsiPad/dslogic.h: header-only `static inline`, so the tweak and the cases
// compile the same text and can never drift. Everything here is arithmetic, parsing or a
// decision on plain values — no sockets, no UIKit, no globals — which is what lets the most
// fragile part of the chain (the fake MFi controller) get small cases without a jailbroken
// iPad in the loop. Foundation only, so it compiles on a Mac host as-is.

#ifndef RD_LOGIC_H
#define RD_LOGIC_H

#import <Foundation/Foundation.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "proto.h"

#define RD_MAX_PORTS   4
#define RD_STALL_SEC   15
#define RD_MF_MAX      128
#define RD_MTRIG_DEDUP_MS 60.0

/* ---------------- axis handed to RetroArch ---------------- */

/// GCController's yAxis points up, evdev's ABS_Y points down. Storage keeps the wire direction
/// (push up = negative); only the hand-off flips Y. Flipping in storage instead once turned
/// "push up" into "walk down" in every arcade core.
static inline float RDAxisForGamepad(int axis, float lx, float ly, float rx, float ry) {
    switch (axis) {
        case 0: return lx;
        case 1: return -ly;
        case 2: return rx;
        default: return -ry;
    }
}

/* ---------------- directions ---------------- */

/// D-pad is the hat verbatim: dir 0=up 1=down 2=left 3=right, no dead zone.
static inline BOOL RDHatPressed(int dir, int hx, int hy) {
    if (dir == 0) return hy < 0;
    if (dir == 1) return hy > 0;
    if (dir == 2) return hx < 0;
    return hx > 0;
}

/// A stick counts as a direction as soon as it leaves the centre. RetroArch carries its own dead
/// zone; a second one here would filter the same drift twice and hide what the pad reported.
static inline BOOL RDStickPressed(int dir, float x, float y) {
    if (dir == 0) return y < 0;
    if (dir == 1) return y > 0;
    if (dir == 2) return x < 0;
    return x > 0;
}

/* ---------------- target app, mode and announce ---------------- */

/// The injected app's loopback frame port. PPSSPP keeps its own port so a stuck background app
/// cannot hold the RetroArch input port; RetroArch takes the other.
static inline int RDPortForBundle(NSString *bid) {
    return [bid isEqualToString:@"org.ppsspp.ppsspp"] ? PORT_RDMFI_PSP : PORT_RDMFI;
}

/// PPSSPP binds only its built-in P1; every incoming slot collapses onto that one.
static inline int RDCollapsePort(BOOL isPsp, int port) {
    return isPsp ? 0 : port;
}

typedef enum { RDModeOff = 0, RDModeFake, RDModeProbe } RDMode;

/// Saved mode text: trimmed; missing, empty or unknown reads as the default fake pad.
static inline RDMode RDModeFromText(NSString *text) {
    NSString *s = [text stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if ([s isEqualToString:@"off"]) return RDModeOff;
    if ([s isEqualToString:@"probe"]) return RDModeProbe;
    return RDModeFake;
}

/// Whether a second announce attempt may go out. The list is re-queried between tries: if the app
/// already re-asked, the first announce was seen and a second one would rebuild its input device
/// list for nothing.
static inline BOOL RDAnnounceShouldRetry(int tries, int queries, int queriesAtLast) {
    if (tries >= 2) return NO;
    if (tries > 0 && queries != queriesAtLast) return NO;
    return YES;
}

/* ---------------- macro replay ---------------- */

typedef struct { int hx, hy; unsigned bits; int ms; } RDMacroFrame;
typedef struct { int n, act; RDMacroFrame f[RD_MF_MAX]; double t0; } RDMacroSched;

/// Parse "hx,hy,bits,ms;hx,hy,bits,ms;..." into the schedule. A non-positive duration reads as
/// one 60 Hz frame (17 ms); parsing stops at the first malformed frame or at RD_MF_MAX, keeping
/// what came before — a truncated packet replays its good prefix instead of nothing.
/// Returns the frame count. Does not touch `act`/`t0`: arming is the caller's decision.
static inline int RDParseMacro(const char *q, RDMacroSched *s) {
    s->n = 0;
    while (q && *q && s->n < RD_MF_MAX) {
        int fhx = 0, fhy = 0, fms = 17, used = 0;
        unsigned fbits = 0;
        if (sscanf(q, "%d,%d,%x,%d%n", &fhx, &fhy, &fbits, &fms, &used) < 4) break;
        s->f[s->n].hx = fhx;
        s->f[s->n].hy = fhy;
        s->f[s->n].bits = fbits;
        s->f[s->n].ms = fms > 0 ? fms : 17;
        s->n++;
        q += used;
        if (*q == ';') q++;
    }
    return s->n;
}

/// The phone re-sends each MTRIG once against packet loss. A second copy inside this window
/// must not restart the timeline, or every combo visibly stutters at its first frame.
static inline BOOL RDMacroIsDuplicate(BOOL active, double nowMs, double t0Ms) {
    return active && (nowMs - t0Ms) < RD_MTRIG_DEDUP_MS;
}

/// The frame in effect at `nowMs`, NULL when idle or past the end. A finished schedule clears
/// `act` so control hands back to the held buttons — leaving it armed once kept the last combo
/// frame pressed forever.
static inline RDMacroFrame *RDMacroCurrent(RDMacroSched *s, double nowMs) {
    if (!s->act || s->n <= 0) return NULL;
    double el = nowMs - s->t0;
    double acc = 0;
    for (int i = 0; i < s->n; i++) {
        acc += s->f[i].ms;
        if (el < acc) return &s->f[i];
    }
    s->act = 0;
    return NULL;
}

/// Effective buttons: the held bits OR the macro frame's bits. The macro adds presses, it
/// never releases a button the player is holding.
static inline unsigned RDEffectiveBits(unsigned held, const RDMacroFrame *f) {
    return f ? (held | f->bits) : held;
}

/* ---------------- Start / Select pulses ---------------- */

/// iOS 12 has no Start/Select button on the MFi profile; both come out as a pause-handler
/// pulse on the rising edge only. Firing per packet would machine-gun the menu at 60 Hz.
static inline BOOL RDRisingEdge(int now, int prev) {
    return now && !prev;
}

/* ---------------- port lifecycle ---------------- */

/// A port whose packets stopped for more than `idleSec` gives its fake controller back.
/// P1 (index 0) is the resident one and is never recycled — RetroArch caches its controller
/// list at init, and dropping P1 makes the pad disappear until the app restarts.
static inline BOOL RDShouldRecycle(int port, BOOL hasController, BOOL have,
                                   time_t lastPkt, time_t now, int idleSec) {
    if (port <= 0 || port >= RD_MAX_PORTS) return NO;
    if (!hasController || !have) return NO;
    return (now - lastPkt) > idleSec;
}

/* ---------------- HUD ---------------- */

typedef enum { RDHudHidden = 0, RDHudUnknown, RDHudGreen, RDHudYellow, RDHudRed } RDHudState;

/// One number for the whole link: the smallest RTT among live ports, so port ordering does
/// not put a measurement artefact on screen. Colours: green up to 10 ms, yellow up to 16,
/// red above — 16.7 ms is one 60 Hz frame, past it the pad feels sticky.
static inline RDHudState RDHudPick(const BOOL have[RD_MAX_PORTS],
                                   const double rtt[RD_MAX_PORTS], double *bestOut) {
    double best = 0;
    int n = 0;
    for (int p = 0; p < RD_MAX_PORTS; p++) {
        if (!have[p]) continue;
        n++;
        double v = rtt[p];
        if (v > 0 && (best <= 0 || v < best)) best = v;
    }
    if (bestOut) *bestOut = best;
    if (n == 0) return RDHudHidden;
    if (best <= 0) return RDHudUnknown;
    if (best > 16) return RDHudRed;
    if (best > 10) return RDHudYellow;
    return RDHudGreen;
}

/// Keeps the pill inside the screen after the screen changes shape. The pill lives in its own
/// window, which is not turned with the game, so an origin saved in portrait can sit outside the
/// landscape bounds. One axis at a time; a screen narrower than the pill pins it to the origin.
static inline double RDClampPillOrigin(double v, double extent, double limit) {
    if (limit - extent < 0) return 0;
    if (v < 0) return 0;
    if (v > limit - extent) return limit - extent;
    return v;
}

/* ---------------- wire packets ---------------- */

typedef struct {
    int port, seq, hatX, hatY;
    unsigned bits;
    float lx, ly, rx, ry, l2, r2;
} RDPadPacket;

/// Parse a pad packet: "DS4P <port> <seq> <bits_hex> <lx> <ly> <rx> <ry> <l2> <r2> <hx> <hy>",
/// or the legacy "DS4 <seq> ..." which means port 0. Out-of-range ports and short packets are
/// rejected — an unchecked port index once wrote past the state table.
static inline BOOL RDParsePad(const char *buf, RDPadPacket *out) {
    if (!buf) return NO;
    RDPadPacket t;
    memset(&t, 0, sizeof(t));
    if (buf[0] == 'D' && buf[3] == 'P') {
        if (sscanf(buf, "DS4P %d %d %x %f %f %f %f %f %f %d %d",
                   &t.port, &t.seq, &t.bits, &t.lx, &t.ly, &t.rx, &t.ry,
                   &t.l2, &t.r2, &t.hatX, &t.hatY) < 11) return NO;
    } else {
        if (sscanf(buf, "DS4 %d %x %f %f %f %f %f %f %d %d",
                   &t.seq, &t.bits, &t.lx, &t.ly, &t.rx, &t.ry,
                   &t.l2, &t.r2, &t.hatX, &t.hatY) < 10) return NO;
    }
    if (t.port < 0 || t.port >= RD_MAX_PORTS) return NO;
    *out = t;
    return YES;
}

/// "RTT <port> <ms>" from the daemon, for the HUD only. Returns the port, or -1 when the
/// packet is malformed or names a port that does not exist.
static inline int RDParseRtt(const char *buf, double *msOut) {
    int rp = -1;
    double rv = 0;
    if (!buf || sscanf(buf, "RTT %d %lf", &rp, &rv) != 2) return -1;
    if (rp < 0 || rp >= RD_MAX_PORTS) return -1;
    if (msOut) *msOut = rv;
    return rp;
}

/// "GONE <port>": the phone moved that slot away. Returns the port to release, or -1.
static inline int RDParseGone(const char *buf) {
    int gp = -1;
    if (!buf || strncmp(buf, "GONE ", 5) != 0) return -1;
    if (sscanf(buf, "GONE %d", &gp) != 1) return -1;
    if (gp < 0 || gp >= RD_MAX_PORTS) return -1;
    return gp;
}

#endif
