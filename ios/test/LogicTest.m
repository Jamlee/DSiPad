// Small cases for the iPad-side pure decisions, compiled and run on the Mac host.
//
// There is no test target to build (no Mac project, no Xcode), so the suite compiles this file
// with clang over SSH. It compiles the same headers the app (dslogic.h) and the RetroArch tweak
// (rdlogic.h) compile, so a case cannot pass against a copy of the logic that has drifted.
// Nothing here touches the iPad; with no Mac answering, the runner fails with that reason.
//
// Case names carry an area prefix ("index:", "lang:", "probe:", "ips:", "pad:", "macro:",
// "hud:", "theme:", "wire:"); `--only <prefix>` runs one area, which is how the report gets one
// entry per area instead of a single blob.
// Output: "PASS <name>" per case, "FAIL <name> — expected …, got …" per failure, "ok N/M" at the end.
// Exit code 0 only when every case that ran passed.

#import <Foundation/Foundation.h>
#import "dslogic.h"
#import "rdlogic.h"

static int gRun = 0;
static int gBad = 0;
static const char *gOnly = NULL;
static const char *gGolden = NULL;

static BOOL wanted(NSString *name) {
    return gOnly == NULL || strncmp(gOnly, name.UTF8String, strlen(gOnly)) == 0;
}

static void check(BOOL ok, NSString *name, NSString *detail) {
    if (!wanted(name)) return;
    gRun++;
    if (ok) {
        printf("PASS %s\n", name.UTF8String);
        return;
    }
    gBad++;
    printf("FAIL %s — %s\n", name.UTF8String, detail.length ? detail.UTF8String : "no detail");
}

static void checkInt(NSInteger got, NSInteger want, NSString *name) {
    check(got == want, name, got == want ? @"" :
          [NSString stringWithFormat:@"expected %ld, got %ld", (long)want, (long)got]);
}

static void checkStr(NSString *got, NSString *want, NSString *name) {
    check([got isEqualToString:want], name, [got isEqualToString:want] ? @"" :
          [NSString stringWithFormat:@"expected \"%@\", got \"%@\"", want, got]);
}

static void checkBool(BOOL got, BOOL want, NSString *name) {
    check(got == want, name, got == want ? @"" :
          [NSString stringWithFormat:@"expected %@, got %@", want ? @"YES" : @"NO",
           got ? @"YES" : @"NO"]);
}

static void checkFloat(float got, float want, NSString *name) {
    BOOL ok = fabsf(got - want) < 1e-6f;
    check(ok, name, ok ? @"" :
          [NSString stringWithFormat:@"expected %f, got %f", want, got]);
}

/* Layout numbers are points: a 0.6 pt slack absorbs the division, and nothing else. */
static void checkClose(CGFloat got, CGFloat want, CGFloat tol, NSString *name) {
    BOOL ok = fabs((double)(got - want)) <= (double)tol;
    check(ok, name, ok ? @"" :
          [NSString stringWithFormat:@"expected %.2f ±%.2f, got %.2f",
           (double)want, (double)tol, (double)got]);
}

int main(int argc, const char *argv[]) {
    @autoreleasepool {
        for (int i = 1; i < argc - 1; i++) {
            if (strcmp(argv[i], "--only") == 0) gOnly = argv[i + 1];
            if (strcmp(argv[i], "--golden") == 0) gGolden = argv[i + 1];
        }

        // --- index: the saved theme index ---
        checkInt(DSIClampIndex(-1, 13), 0, @"index: below 0 falls to 0");
        checkInt(DSIClampIndex(13, 13), 0, @"index: past the table falls to 0");
        checkInt(DSIClampIndex(5, 13), 5, @"index: inside the table is kept");
        checkInt(DSIClampIndex(3, 0), 0, @"index: empty table reads as 0");

        checkInt(DSIIndexFromText(@"4", 0, 13), 4, @"index: plain number");
        checkInt(DSIIndexFromText(@" 2\n", 0, 13), 2, @"index: surrounding whitespace is trimmed");
        checkInt(DSIIndexFromText(@"", 6, 13), 6, @"index: empty file uses the saved default");
        checkInt(DSIIndexFromText(nil, 6, 13), 6, @"index: missing file uses the saved default");
        checkInt(DSIIndexFromText(@"abc", 6, 13), 6, @"index: garbage uses the saved default");
        checkInt(DSIIndexFromText(@"99", 6, 13), 0, @"index: stale index past the table falls to 0");
        checkInt(DSIIndexFromText(@"-2", 6, 13), 0, @"index: negative index falls to 0");

        // --- index: theme key lookup ---
        NSArray *keys = @[@"default", @"ink", @"blood"];
        checkInt(DSIIndexOfKey(@"blood", keys), 2, @"index: key found at its position");
        checkInt(DSIIndexOfKey(@"gone", keys), (NSInteger)NSNotFound,
                 @"index: unknown key is NSNotFound");
        checkInt(DSIIndexOfKey(@"", keys), (NSInteger)NSNotFound,
                 @"index: empty key is NSNotFound");
        checkInt(DSIIndexOfKey(nil, keys), (NSInteger)NSNotFound, @"index: nil key is NSNotFound");

        // --- probe: the fields state.json reports ---
        checkStr(DSIBgFor(@"bg_ink.jpg", NO), @"bg_ink.jpg", @"probe: art name is reported as is");
        checkStr(DSIBgFor(@"bg_ink.jpg", YES), @"",
                 @"probe: a theme that hides the art reports nothing");
        checkStr(DSIBgFor(nil, NO), @"",
                 @"probe: a missing art name reads as empty, not \"(null)\"");

        // --- lang: the language mode ---
        checkStr(DSILangOrDefault(@" zh "), @"zh", @"lang: saved mode is trimmed");
        checkStr(DSILangOrDefault(@""), @"auto", @"lang: empty mode follows the system");
        checkStr(DSILangOrDefault(nil), @"auto", @"lang: missing mode follows the system");

        checkBool(DSIZhForMode(@"zh", @"en-US"), YES,
                  @"lang: zh forces Chinese even on an English system");
        checkBool(DSIZhForMode(@"en", @"zh-Hans"), NO,
                  @"lang: en forces English even on a Chinese system");
        checkBool(DSIZhForMode(@"auto", @"zh-Hans-CN"), YES, @"lang: auto follows zh-Hans");
        checkBool(DSIZhForMode(@"auto", @"zh-Hant"), YES, @"lang: auto follows zh-Hant");
        checkBool(DSIZhForMode(@"auto", @"en-US"), NO, @"lang: auto follows en-US");
        checkBool(DSIZhForMode(@"auto", nil), NO, @"lang: no system language reads as English");

        // --- ips: who gets a theme packet ---
        NSArray *merged = DSIMergeIps(@[@"10.0.0.2", @""], @[@"10.0.0.2", @"10.0.0.3"]);
        check(merged.count == 2, @"ips: repeats and blanks are dropped",
              [NSString stringWithFormat:@"expected 2, got %lu", (unsigned long)merged.count]);
        check([merged containsObject:@"10.0.0.2"] && [merged containsObject:@"10.0.0.3"],
              @"ips: both addresses are kept", @"");
        check(DSIMergeIps(@[], @[]).count == 0, @"ips: no addresses means no recipients", @"");
        check(DSIMergeIps(nil, nil).count == 0, @"ips: nil lists mean no recipients", @"");

        // --- offline: when a silent card goes grey, and when it leaves for good ---
        // The card is never deleted on the first lost packet: a grey card tells the user "this one
        // was here and stopped". Past the limit it is a ghost that holds a slot nobody can use.
        checkBool(DSICardOffline(0), NO, @"offline: a fresh packet is online");
        checkBool(DSICardOffline(1.9), NO, @"offline: just under the grey mark stays online");
        checkBool(DSICardOffline(2.0), NO, @"offline: the grey mark itself is still online");
        checkBool(DSICardOffline(2.1), YES, @"offline: past the grey mark it turns grey");
        checkBool(DSICardExpired(-1), NO, @"offline: a clock that went backwards is not a ghost");
        checkBool(DSICardExpired(2.1), NO, @"offline: a grey card is kept for a while");
        checkBool(DSICardExpired(29.9), NO, @"offline: just under the limit the card is still there");
        checkBool(DSICardExpired(30.0), NO, @"offline: the limit itself is still there");
        checkBool(DSICardExpired(30.1), YES, @"offline: past the limit the card is gone");

        // --- pad: the fake controller's directions and axes (rdlogic.h) ---
        // The Y flip guards a real regression: flipping in storage turned "push up" into
        // "walk down" in every arcade core.
        checkFloat(RDAxisForGamepad(0, 0.5f, -0.7f, 0.2f, -0.1f), 0.5f,
                   @"pad: left X hands over as stored");
        checkFloat(RDAxisForGamepad(1, 0.5f, -0.7f, 0.2f, -0.1f), 0.7f,
                   @"pad: left Y flips sign for GCController (push up reads positive)");
        checkFloat(RDAxisForGamepad(2, 0.5f, -0.7f, 0.2f, -0.1f), 0.2f,
                   @"pad: right X hands over as stored");
        checkFloat(RDAxisForGamepad(3, 0.5f, -0.7f, 0.2f, -0.1f), 0.1f,
                   @"pad: right Y flips sign for GCController");

        checkBool(RDHatPressed(0, 0, -1), YES, @"pad: hat up is pressed");
        checkBool(RDHatPressed(1, 0, 1), YES, @"pad: hat down is pressed");
        checkBool(RDHatPressed(2, -1, 0), YES, @"pad: hat left is pressed");
        checkBool(RDHatPressed(3, 1, 0), YES, @"pad: hat right is pressed");
        checkBool(RDHatPressed(0, 0, 0), NO, @"pad: centred hat presses nothing");

        // No dead zone here: the stick counts from the first bit off centre, and RetroArch filters.
        checkBool(RDStickPressed(2, -0.01f, 0), YES, @"pad: a stick just off centre reads left");
        checkBool(RDStickPressed(2, -1.0f, 0), YES, @"pad: full deflection reads left");
        checkBool(RDStickPressed(0, 0, -1.0f), YES, @"pad: full up reads up");
        checkBool(RDStickPressed(1, 0, 1.0f), YES, @"pad: full down reads down");
        checkBool(RDStickPressed(3, 1.0f, 0), YES, @"pad: full right reads right");
        checkBool(RDStickPressed(3, 0.0f, 0), NO, @"pad: the centre presses nothing");

        // Rising edges: iOS 12 Start/Select come out as pause pulses, once per press.
        checkBool(RDRisingEdge(1, 0), YES, @"pad: Start press fires one pulse");
        checkBool(RDRisingEdge(1, 1), NO, @"pad: held Start does not re-fire");
        checkBool(RDRisingEdge(0, 1), NO, @"pad: release does not fire");
        checkBool(RDRisingEdge(0, 0), NO, @"pad: idle does not fire");

        // Port recycling: idle ports give the controller back, P1 is resident.
        checkBool(RDShouldRecycle(1, YES, YES, 100, 109, 8), YES,
                  @"pad: an idle P2 is recycled after the window");
        checkBool(RDShouldRecycle(1, YES, YES, 100, 108, 8), NO,
                  @"pad: exactly at the window is still alive");
        checkBool(RDShouldRecycle(0, YES, YES, 100, 999, 8), NO,
                  @"pad: P1 is resident and never recycled");
        checkBool(RDShouldRecycle(2, NO, YES, 100, 999, 8), NO,
                  @"pad: a port with no controller has nothing to recycle");
        checkBool(RDShouldRecycle(2, YES, NO, 100, 999, 8), NO,
                  @"pad: an already released port is not recycled twice");
        checkBool(RDShouldRecycle(4, YES, YES, 100, 999, 8), NO,
                  @"pad: a port outside the table is refused");

        // Target app: PPSSPP keeps its own loopback port; every other app takes RetroArch's.
        checkInt(RDPortForBundle(@"org.ppsspp.ppsspp"), PORT_RDMFI_PSP,
                 @"pad: PPSSPP binds its own port");
        checkInt(RDPortForBundle(@"com.libretro.dist.RetroArch"), PORT_RDMFI,
                 @"pad: RetroArch takes the main rdmfi port");
        checkInt(RDPortForBundle(@"com.example.dsipad"), PORT_RDMFI,
                 @"pad: an unknown bundle falls back to the main port");

        // PPSSPP binds only its built-in P1; incoming slots collapse onto that one.
        checkInt(RDCollapsePort(YES, 2), 0, @"pad: a PPSSPP slot collapses to P1");
        checkInt(RDCollapsePort(NO, 2), 2, @"pad: a RetroArch slot keeps its own index");

        // Saved mode text: off / probe read back, everything else defaults to the fake pad.
        checkInt(RDModeFromText(@"off"), RDModeOff, @"pad: saved off reads back off");
        checkInt(RDModeFromText(@"probe"), RDModeProbe, @"pad: saved probe reads back probe");
        checkInt(RDModeFromText(@"fake"), RDModeFake, @"pad: saved fake reads back fake");
        checkInt(RDModeFromText(@"  "), RDModeFake, @"pad: blank mode defaults to fake");
        checkInt(RDModeFromText(@"unknown"), RDModeFake, @"pad: an unknown mode defaults to fake");

        // Announce guard: a second retry only goes out if the app did not re-ask in between.
        checkBool(RDAnnounceShouldRetry(0, 0, 0), YES, @"pad: the first announce always goes out");
        checkBool(RDAnnounceShouldRetry(1, 3, 3), YES,
                  @"pad: a second announce retries when the list is unchanged");
        checkBool(RDAnnounceShouldRetry(1, 4, 3), NO,
                  @"pad: no second announce once the app re-queried the list");
        checkBool(RDAnnounceShouldRetry(2, 4, 4), NO,
                  @"pad: after the second try no further announce goes out");

        // --- macro: combo replay on the local clock (rdlogic.h) ---
        RDMacroSched ms;
        memset(&ms, 0, sizeof(ms));
        checkInt(RDParseMacro("0,-1,3,20;1,0,5,30", &ms), 2,
                 @"macro: two frames parse from one packet");
        checkInt(ms.f[0].bits, 3, @"macro: frame bits parse as hex");
        checkInt(ms.f[1].ms, 30, @"macro: frame duration is kept");

        memset(&ms, 0, sizeof(ms));
        RDParseMacro("0,0,1,0", &ms);
        checkInt(ms.f[0].ms, 17, @"macro: a non-positive duration reads as one 60 Hz frame");

        memset(&ms, 0, sizeof(ms));
        checkInt(RDParseMacro("0,0,1,20;garbage", &ms), 1,
                 @"macro: a truncated packet keeps its good prefix");

        memset(&ms, 0, sizeof(ms));
        checkInt(RDParseMacro("", &ms), 0, @"macro: an empty table parses to zero frames");

        // The phone re-sends MTRIG against loss; the copy must not restart the timeline.
        checkBool(RDMacroIsDuplicate(YES, 1050, 1000), YES,
                  @"macro: a re-send inside 60 ms is dropped");
        checkBool(RDMacroIsDuplicate(YES, 1060, 1000), NO,
                  @"macro: at 60 ms a new combo is accepted");
        checkBool(RDMacroIsDuplicate(NO, 1010, 1000), NO,
                  @"macro: an idle port accepts any combo");

        memset(&ms, 0, sizeof(ms));
        RDParseMacro("0,-1,1,20;1,0,2,30", &ms);
        ms.act = 1; ms.t0 = 1000;
        check(RDMacroCurrent(&ms, 1000) == &ms.f[0], @"macro: at t0 the first frame is live", @"");
        check(RDMacroCurrent(&ms, 1019.9) == &ms.f[0], @"macro: just before 20 ms still frame one", @"");
        check(RDMacroCurrent(&ms, 1020) == &ms.f[1], @"macro: at 20 ms frame two takes over", @"");
        check(RDMacroCurrent(&ms, 1050) == NULL, @"macro: past the end nothing is live", @"");
        checkInt(ms.act, 0, @"macro: a finished schedule hands control back to the held buttons");
        check(RDMacroCurrent(&ms, 1030) == NULL, @"macro: a finished schedule stays finished", @"");

        RDMacroFrame mf; mf.hx = 0; mf.hy = 0; mf.bits = 0x4; mf.ms = 20;
        checkInt(RDEffectiveBits(0x1, &mf), 0x5, @"macro: the frame adds to the held bits");
        checkInt(RDEffectiveBits(0x5, &mf), 0x5, @"macro: a held button is never released by the frame");
        checkInt(RDEffectiveBits(0x1, NULL), 0x1, @"macro: with no frame the held bits stand");

        // --- hud: one number, the smallest live RTT (rdlogic.h) ---
        {
            BOOL none[RD_MAX_PORTS] = {NO, NO, NO, NO};
            double zr[RD_MAX_PORTS] = {0, 0, 0, 0};
            double best = -1;
            checkInt(RDHudPick(none, zr, &best), RDHudHidden, @"hud: no live pad hides the bar");

            BOOL one[RD_MAX_PORTS] = {YES, NO, NO, NO};
            double r8[RD_MAX_PORTS] = {8, 0, 0, 0};
            checkInt(RDHudPick(one, r8, &best), RDHudGreen, @"hud: 8 ms is green");
            checkFloat((float)best, 8, @"hud: the live port's RTT is the number shown");

            double r10[RD_MAX_PORTS] = {10, 0, 0, 0};
            checkInt(RDHudPick(one, r10, &best), RDHudGreen, @"hud: exactly 10 ms is still green");
            double r16[RD_MAX_PORTS] = {16, 0, 0, 0};
            checkInt(RDHudPick(one, r16, &best), RDHudYellow, @"hud: exactly 16 ms is yellow");
            double r17[RD_MAX_PORTS] = {17, 0, 0, 0};
            checkInt(RDHudPick(one, r17, &best), RDHudRed, @"hud: past one 60 Hz frame is red");

            BOOL two[RD_MAX_PORTS] = {YES, YES, NO, NO};
            double mix[RD_MAX_PORTS] = {20, 5, 0, 0};
            checkInt(RDHudPick(two, mix, &best), RDHudGreen,
                     @"hud: the smallest live RTT wins over port order");
            checkFloat((float)best, 5, @"hud: the smaller number is the one shown");

            BOOL dead[RD_MAX_PORTS] = {NO, YES, NO, NO};
            double stale[RD_MAX_PORTS] = {3, 9, 0, 0};
            RDHudPick(dead, stale, &best);
            checkFloat((float)best, 9, @"hud: a released port's stale RTT is ignored");

            double unk[RD_MAX_PORTS] = {0, 0, 0, 0};
            checkInt(RDHudPick(one, unk, &best), RDHudUnknown,
                     @"hud: a live pad with no measurement shows the unknown colour");

            // The pill is its own window, so it does not turn with the game: an origin saved in
            // portrait can sit outside the landscape bounds.
            checkFloat((float)RDClampPillOrigin(300, 56, 1024), 300,
                       @"hud: a pill already on screen keeps its place after a rotation");
            checkFloat((float)RDClampPillOrigin(1000, 56, 1024), 968,
                       @"hud: a pill past the right edge stops one width inside it");
            checkFloat((float)RDClampPillOrigin(-4, 56, 768), 0,
                       @"hud: a pill past the left edge comes back to it");
            checkFloat((float)RDClampPillOrigin(14, 56, 40), 0,
                       @"hud: a window narrower than the pill pins it to the origin");
        }

        // --- theme: the picker grid fills the screen, whichever way the iPad is held ---
        // The picker grid used to size cells from the width and centre the grid vertically, which
        // left a wide empty floor above and below in full screen. What is pinned here is "upright or
        // landscape, tiles run from the top-left corner to the bottom edge of the last row" with the
        // tile count unchanged (13 tiles plus one explainer card).
        {
            CGFloat gap = 16, left = 24, head = 58, footH = 24;

            DSIThemeGrid up = DSIThemeGridFor(768, 1024, 15, gap, left, head, footH);
            checkInt(up.cols, 3, @"theme: portrait lays out 3 columns");
            checkInt(up.rows, 5, @"theme: portrait lays out 5 rows");
            checkClose(up.cols * up.cellW + gap * (up.cols - 1), 768 - left * 2, 0.6,
                       @"theme: portrait fills the width");
            checkClose(up.rows * up.cellH + gap * (up.rows - 1), 1024 - head - footH, 0.6,
                       @"theme: portrait fills the height");

            DSIThemeGrid side = DSIThemeGridFor(1024, 768, 15, gap, left, head, footH);
            checkInt(side.cols, 5, @"theme: landscape keeps the 5-column design");
            checkInt(side.rows, 3, @"theme: landscape lays out 3 rows");
            checkClose(side.cols * side.cellW + gap * (side.cols - 1), 1024 - left * 2, 0.6,
                       @"theme: landscape fills the width");
            checkClose(side.rows * side.cellH + gap * (side.rows - 1), 768 - head - footH, 0.6,
                       @"theme: landscape fills the height");

            checkBool(up.cellW > up.cellH, YES,
                      @"theme: an upright iPad gets wider-than-tall tiles");
            checkBool(side.cellH > side.cellW, YES,
                      @"theme: a landscape iPad keeps the tall tiles of the design");

            DSIThemeGrid none = DSIThemeGridFor(40, 40, 15, gap, left, head, footH);
            checkInt(none.cols, 0, @"theme: a box too small for the insets lays out nothing");
            checkInt(DSIThemeGridFor(768, 1024, 0, gap, left, head, footH).rows, 0,
                     @"theme: no tiles means no grid");
        }

        // --- wire: the same golden frame file the Android side freezes ---
        // A hand-typed literal only proves "this line parses", never "the parsed pad number, axes and
        // bitmask are what the other end sent". With a literal pinned on each side, inserting a field
        // in PadState.of, re-freezing the golden frame and fixing the matching JVM assertion turns all
        // three green together while the iPad reads l2 as hx — on hardware that is "the trigger does
        // nothing however hard it is pressed". So this reads test/golden/pad_frame.txt line by line and
        // checks the parse against its columns, not against a sentence written here.
        {
            NSString *path = gGolden ? [NSString stringWithUTF8String:gGolden] : @"pad_frame.txt";
            NSError *err = nil;
            NSString *txt = [NSString stringWithContentsOfFile:path encoding:NSUTF8StringEncoding
                                                         error:&err];
            checkBool(txt != nil, YES,
                      [NSString stringWithFormat:@"wire: golden frame file readable (%@)", path]);
            int rows = 0;
            for (NSString *line in [txt componentsSeparatedByString:@"\n"]) {
                NSString *row = [line stringByTrimmingCharactersInSet:
                                 [NSCharacterSet whitespaceCharacterSet]];
                if (row.length == 0 || [row hasPrefix:@"#"]) continue;
                NSArray *c = [row componentsSeparatedByString:@"|"];
                if (c.count < 5) continue;
                rows++;
                NSString *variant = c[0];
                NSString *portCol = c[1];
                NSString *seqCol = c[2];
                NSString *stateCol = c[3];
                NSString *wire = c[c.count - 1];

                if ([variant isEqualToString:@"G"]) {
                    checkInt(RDParseGone(wire.UTF8String), portCol.intValue,
                             [NSString stringWithFormat:@"wire: golden \"%@\" releases its port",
                              wire]);
                    continue;
                }

                RDPadPacket pk;
                checkBool(RDParsePad(wire.UTF8String, &pk), YES,
                          [NSString stringWithFormat:@"wire: golden \"%@\" parses", wire]);
                checkInt(pk.port, portCol.intValue,
                         [NSString stringWithFormat:@"wire: golden \"%@\" keeps its port", wire]);
                checkInt(pk.seq, seqCol.intValue,
                         [NSString stringWithFormat:@"wire: golden \"%@\" keeps its seq", wire]);

                unsigned int bits = 0;
                float lx = 0, ly = 0, rx = 0, ry = 0, l2 = 0, r2 = 0;
                int hx = 0, hy = 0;
                sscanf(stateCol.UTF8String, "%x %f %f %f %f %f %f %d %d",
                       &bits, &lx, &ly, &rx, &ry, &l2, &r2, &hx, &hy);
                NSString *tag = [NSString stringWithFormat:@"wire: golden \"%@\"", wire];
                checkInt(pk.bits, (NSInteger)bits, [tag stringByAppendingString:@" bits"]);
                checkInt(pk.hatX, hx, [tag stringByAppendingString:@" hatX"]);
                checkInt(pk.hatY, hy, [tag stringByAppendingString:@" hatY"]);
                checkFloat(pk.lx, lx, [tag stringByAppendingString:@" lx"]);
                checkFloat(pk.ly, ly, [tag stringByAppendingString:@" ly"]);
                checkFloat(pk.rx, rx, [tag stringByAppendingString:@" rx"]);
                checkFloat(pk.ry, ry, [tag stringByAppendingString:@" ry"]);
                checkFloat(pk.l2, l2, [tag stringByAppendingString:@" l2"]);
                checkFloat(pk.r2, r2, [tag stringByAppendingString:@" r2"]);
            }
            printf("rows %d\n", rows);
        }

        // --- wire: the parts of the front door the golden rows cannot express ---
        {
            RDPadPacket pk;
            checkBool(RDParsePad("DS4 7 1 0 0 0 0 0 0 0 1", &pk), YES,
                      @"wire: a legacy DS4 packet parses");
            checkInt(pk.port, 0, @"wire: the legacy format means port 0");

            checkBool(RDParsePad("DS4P 4 7 0 0 0 0 0 0 0 0 0", &pk), NO,
                      @"wire: a port past the table is refused");
            checkBool(RDParsePad("DS4P -1 7 0 0 0 0 0 0 0 0 0", &pk), NO,
                      @"wire: a negative port is refused");
            checkBool(RDParsePad("DS4P 0 7", &pk), NO, @"wire: a short packet is refused");
            checkBool(RDParsePad(NULL, &pk), NO, @"wire: no packet is refused");

            double ms = 0;
            checkInt(RDParseRtt("RTT 1 12.5", &ms), 1, @"wire: an RTT probe names its port");
            checkFloat((float)ms, 12.5f, @"wire: the RTT value parses");
            checkInt(RDParseRtt("RTT 4 12.5", &ms), -1, @"wire: an RTT for a dead port is refused");
            checkInt(RDParseRtt("RTT x", &ms), -1, @"wire: a malformed RTT is refused");

            checkInt(RDParseGone("GONE 4"), -1, @"wire: GONE past the table is refused");
            checkInt(RDParseGone("GONE x"), -1, @"wire: a malformed GONE is refused");
            checkInt(RDParseGone("DS4 1 0 0 0 0 0 0 0 0 0"), -1,
                     @"wire: a pad packet is not a GONE");
        }

        printf("ok %d/%d\n", gRun - gBad, gRun);
    }
    return gBad > 0 ? 1 : 0;
}
