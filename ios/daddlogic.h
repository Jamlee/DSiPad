/* What a received datagram is, and whether it goes on to rdmfi + DsiPad.
   Shared by the device daemon (ios/dsipadd/dsipadd.c) and the desktop harness
   (ios/test/fakeipad.c), so the whitelist has exactly one definition: a token the
   daemon drops is dropped by the harness too, and the loopback suite sees it.

   Pure: no sockets, no time, no logging. Both hosts compile this file. */
#ifndef DADDLOGIC_H
#define DADDLOGIC_H

#include <stdio.h>
#include <string.h>
#include "proto.h"

enum {
    D_IGNORE = 0,   /* PING, STATUS, WHOAMI answers: never forwarded */
    D_DS4P,
    D_NAME,
    D_ID,
    D_MOVED,
    D_FORGET,
    D_GONE,         /* the phone muted a slot: the card has to leave the screen */
    D_MTRIG,
    D_OPEN,         /* control packet, stops at the daemon */
    D_MODE,         /* PS/XBOX guide-key edge; daemon returns to board or toggles chooser */
    D_UP,           /* rdmfi heartbeat: this loopback target's listener is alive */
    D_WHOAMI        /* the phone scans the subnet and asks "who is this" */
};

typedef struct {
    int kind;
    int port;       /* D_DS4P only: slot on the wire, -1 when unreadable or not 0..3 */
    long seq;       /* D_DS4P only: the phone's frame number, -1 when unreadable */
} d_msg;

static inline const char *d_kind_name(int kind) {
    switch (kind) {
        case D_DS4P:   return "DS4P";
        case D_NAME:   return "NAME";
        case D_ID:     return "ID";
        case D_MOVED:  return "MOVED";
        case D_FORGET: return "FORGET";
        case D_GONE:   return "GONE";
        case D_MTRIG:  return "MTRIG";
        case D_OPEN:   return "OPEN";
        case D_MODE:   return "MODE";
        case D_WHOAMI: return "WHOAMI";
        default:       return "IGNORE";
    }
}

/* A prefix matches only when something follows it: a bare "ID " carries no payload. */
static inline int d_starts(const char *b, size_t n, const char *lit) {
    size_t l = strlen(lit);
    return n > l && memcmp(b, lit, l) == 0;
}

static inline d_msg d_classify(const char *b, size_t n) {
    d_msg m;
    m.kind = D_IGNORE;
    m.port = -1;
    m.seq = -1;
    if (d_starts(b, n, "WHOAMI")) { m.kind = D_WHOAMI; return m; }
    if (n == 4 && memcmp(b, "MODE", 4) == 0) { m.kind = D_MODE; return m; }
    if (d_starts(b, n, "OPEN "))  { m.kind = D_OPEN;   return m; }
    if (d_starts(b, n, "UP "))    { m.kind = D_UP;     return m; }
    if (d_starts(b, n, "DS4P "))       m.kind = D_DS4P;
    else if (d_starts(b, n, "NAME "))  m.kind = D_NAME;
    else if (d_starts(b, n, "MOVED ")) m.kind = D_MOVED;
    else if (d_starts(b, n, "ID "))    m.kind = D_ID;
    else if (d_starts(b, n, "FORGET "))m.kind = D_FORGET;
    else if (d_starts(b, n, "GONE "))  m.kind = D_GONE;
    else if (d_starts(b, n, "MTRIG ")) m.kind = D_MTRIG;
    else return m;
    if (m.kind == D_DS4P) {
        int p = -1;
        long q = -1;
        /* "DS4P <slot> <seq> ...": the frame number is the only ordering evidence the daemon has,
           and it is what makes loss readable without a listener on the far side. */
        if (sscanf(b, "DS4P %d %ld", &p, &q) >= 1 && p >= 0 && p < 4) m.port = p;
        if (p >= 0 && p < 4 && q >= 0) m.seq = q;
    }
    return m;
}

/* Everything except the two control packets and IGNORE reaches both local ports. */
static inline int d_forward(int kind) {
    return kind == D_DS4P || kind == D_NAME || kind == D_ID || kind == D_MOVED
        || kind == D_FORGET || kind == D_GONE || kind == D_MTRIG;
}

/* The daemon asks each pad "are you there" every 500 ms and expects "PONG <slot>".
   A PONG that names another slot is a late answer from a pad that moved ports, and
   using it would paint the HUD with the wrong pad's latency. */
static inline int d_pong_port(const char *b, size_t n) {
    if (!d_starts(b, n, "PONG ")) return -1;
    int p = -1;
    return sscanf(b, "PONG %d", &p) == 1 ? p : -1;
}

/* "UP <port>" names the loopback frame port this injected tweak keeps bound; -1 when malformed. */
static inline int d_parse_up_port(const char *b, size_t n) {
    int p = -1;
    return d_starts(b, n, "UP ") && sscanf(b, "UP %d", &p) == 1 ? p : -1;
}

/* A target is alive only when a heartbeat landed within the TTL. No heartbeat at all (seen 0)
   is not alive, so a closed port gets no frames before the first UP arrives. */
static inline int d_target_alive(long long seen, long long now, long long ttl) {
    return seen > 0 && now - seen <= ttl;
}

/* ---------------- frame order, measured on the receive side ----------------
   The phone numbers every frame and never goes back, so the gap between two arriving numbers is
   the loss: nothing else on the wire can report it, because the far end of a dropped packet does
   not know it was dropped. The sent count lives on the phone and the two sides cannot be joined
   without a clock; the number does it on its own.

   A frame that arrives behind the newest one is either a reordered packet (a handful late, and the
   next frame overtakes it) or the phone restarting, which begins again near zero. Those two are
   told apart by distance, and the distance is chosen from what each looks like: a Wi-Fi reorder is
   a few packets, while a restart is every frame of the session. */

#define D_SEQ_RESET_BACK 512   /* frames; at 8 ms a step, a reorder 4 s late is not a reorder */

/* Frames the link lost between the newest arrival and this one. Malformed, first, in-order and
   backward numbers all give 0: only a forward skip is a loss. */
static inline long d_seq_lost(long last, long seq) {
    if (last < 0 || seq < 0 || seq <= last) return 0;
    return seq - last - 1;
}

/* A number far enough behind the newest to be the phone starting over, not a late packet. */
static inline int d_seq_restarted(long last, long seq) {
    return last >= 0 && seq >= 0 && seq < last && (last - seq) > D_SEQ_RESET_BACK;
}

/* What one arrival did to the slot's order. The caller logs the words; the arithmetic is here so
   the daemon and the desktop harness count the same link the same way. */
enum { D_ORD_NEW = 0, D_ORD_LOST, D_ORD_BEHIND, D_ORD_RESTART };

typedef struct {
    long last;      /* newest frame number, -1 before the first */
    long lost;      /* frames the gaps added up to */
    long behind;    /* frames that arrived behind the newest */
    long frames;    /* frames counted, any category */
} d_ord;

static inline void d_ord_reset(d_ord *o) {
    o->last = -1;
    o->lost = 0;
    o->behind = 0;
    o->frames = 0;
}

static inline int d_ord_note(d_ord *o, long seq) {
    long last = o->last;
    o->frames++;
    if (d_seq_restarted(last, seq)) {
        o->last = seq;
        o->behind = 0;
        return D_ORD_RESTART;
    }
    long lost = d_seq_lost(last, seq);
    if (lost > 0) {
        o->lost += lost;
        o->last = seq;
        return D_ORD_LOST;
    }
    if (last >= 0 && seq < last) {
        o->behind++;
        return D_ORD_BEHIND;
    }
    o->last = seq;
    return D_ORD_NEW;
}

/* One number for a human to read, not a distribution: the newest sample gets 30%. */
static inline double d_rtt_update(double prev, double ms) {
    return prev > 0 ? prev * 0.7 + ms * 0.3 : ms;
}

/* The UI needs the real source address: by the time a packet reaches DsiPad it has
   come from 127.0.0.1 and the latency figure would be meaningless. */
static inline int d_mirror(char *out, size_t cap, const char *ip, const char *b, size_t n) {
    int hl = snprintf(out, cap, "@%s#", ip);
    if (hl <= 0 || (size_t)hl + n > cap) return -1;
    memcpy(out + hl, b, n);
    return hl + (int)n;
}

/* ---------------- open target, mode key ---------------- */

/* Friendly names the phone sends OPEN/MODE by, mapped to bundle ids here. An unknown name passes
   through as a raw bundle id. */
static inline const char *d_resolve_target(const char *name) {
    if (strcmp(name, "retroarch") == 0) return "com.libretro.dist.RetroArch";
    if (strcmp(name, "ppsspp") == 0) return "org.ppsspp.ppsspp";
    if (strcmp(name, "dsipad") == 0)  return "com.example.dsipad";
    return name;
}

/* A bundle id names an app only when it carries a dot; a bare name that did not resolve is not a
   launchable target. */
static inline int d_bundle_valid(const char *bid) {
    return bid && strchr(bid, '.') != NULL;
}

/* The target is already in front: OPENing it again falls back to the board instead of relaunching. */
static inline int d_open_already_front(const char *front, const char *target) {
    return front && *front && strcmp(front, target) == 0;
}

/* Front state after a launch: a successful open tracks the new target; a failed one keeps the old
   front, so the next MODE toggle still reads the real foreground. */
static inline const char *d_front_after_open(const char *front, const char *target, int ok) {
    return ok ? target : front;
}

enum { D_MODE_OPEN_BOARD = 0, D_MODE_MIRROR_UI };

/* MODE-key edge: when a target app is in front the guide returns to the board; otherwise the edge
   mirrors to the DsiPad app so its chooser toggles. */
static inline int d_mode_action(int frontNonEmpty) {
    return frontNonEmpty ? D_MODE_OPEN_BOARD : D_MODE_MIRROR_UI;
}

/* ---------------- RTT freshness ---------------- */

#define D_RTT_STALE_MS 3000

/* A pad silent past this long loses its smoothed RTT: a stale number must not colour the HUD for a
   pad that has not answered the recent probes. */
static inline int d_pad_stale(long long now, long long seen) {
    return seen <= 0 || now - seen > D_RTT_STALE_MS;
}

/* "UP <port>" -> the loopback target index (0 RetroArch, 1 PPSSPP), -1 when the port is neither. */
static inline int d_up_target_index(int port) {
    if (port == PORT_RDMFI) return 0;
    if (port == PORT_RDMFI_PSP) return 1;
    return -1;
}

/* ---------------- device label ---------------- */

/* iPadOS vs iOS label: iPads from 13 on call the system iPadOS; the model string and major version
   decide, the caller builds the readable name. */
static inline int d_is_ipados(const char *model, int majorVer) {
    return model && strncmp(model, "iPad", 4) == 0 && majorVer >= 13;
}

#endif
