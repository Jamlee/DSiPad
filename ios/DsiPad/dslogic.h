// Pure decisions shared by the app and its on-device unit harness.
//
// The iPad has no test target (no Mac, no Xcode), so anything that is only testable by tapping a
// screen never gets a small case. These are the parts that are just arithmetic and string work:
// the saved theme index, the language mode, the probe's background field, the recipient list.
// Header-only `static inline` on purpose — the app keeps compiling from DsiPad.m alone, and the
// harness compiles the same text, so the case and the app can never drift.

#ifndef DSI_LOGIC_H
#define DSI_LOGIC_H

#import <Foundation/Foundation.h>
#include <math.h>

/// Index clamped into 0..count-1; an empty table reads as 0.
static inline NSInteger DSIClampIndex(NSInteger i, NSUInteger count) {
    if (count == 0) return 0;
    if (i < 0 || i >= (NSInteger)count) return 0;
    return i;
}

/// The saved theme index from the text file: trimmed, parsed, clamped; `fallback` when empty or
/// not a number. The file exists because NSUserDefaults does not persist on this device.
static inline NSInteger DSIIndexFromText(NSString *text, NSInteger fallback, NSUInteger count) {
    NSString *s = [text stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (!s.length) return DSIClampIndex(fallback, count);
    NSScanner *sc = [NSScanner scannerWithString:s];
    NSInteger v = 0;
    if (![sc scanInteger:&v]) return DSIClampIndex(fallback, count);
    return DSIClampIndex(v, count);
}

/// Where a theme key sits in the table, NSNotFound when the key is unknown (an older phone may
/// name a theme this build dropped).
static inline NSInteger DSIIndexOfKey(NSString *key, NSArray *keys) {
    if (!key.length) return NSNotFound;
    for (NSUInteger i = 0; i < keys.count; i++) {
        if ([keys[i] isEqualToString:key]) return (NSInteger)i;
    }
    return NSNotFound;
}

/// The probe's `bg` field: a theme that hides the art reports an empty name, not a stale one.
static inline NSString *DSIBgFor(NSString *bgName, BOOL hideBg) {
    if (hideBg) return @"";
    return bgName ?: @"";
}

/// Language mode from disk: trimmed, empty means "follow the system".
static inline NSString *DSILangOrDefault(NSString *saved) {
    NSString *s = [saved stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    return s.length ? s : @"auto";
}

/// Whether the UI speaks Chinese: forced by zh/en, otherwise the system language decides
/// (zh-Hans / zh-Hant / zh all count).
static inline BOOL DSIZhForMode(NSString *mode, NSString *systemLang) {
    if ([mode isEqualToString:@"zh"]) return YES;
    if ([mode isEqualToString:@"en"]) return NO;
    return [[systemLang lowercaseString] hasPrefix:@"zh"];
}

/// A card is never deleted on the first lost packet: grey says "this one was here and stopped",
/// which a vanished card cannot say. Past the limit it is a ghost holding a slot nobody can use.
#define DSI_OFFLINE_GREY 2.0
#define DSI_OFFLINE_LIMIT 30.0

/// Whether a card silent for this long is drawn as offline.
static inline BOOL DSICardOffline(double silentFor) {
    return silentFor > DSI_OFFLINE_GREY;
}

/// Whether a card silent for this long has to leave the wall entirely.
static inline BOOL DSICardExpired(double silentFor) {
    return silentFor > DSI_OFFLINE_LIMIT;
}

/// Recipients of a theme packet: the device table's IPs plus the handsets that checked in, each
/// address once, empty entries dropped. A repeat address is a second packet for no reason.
static inline NSArray *DSIMergeIps(NSArray *deviceIps, NSArray *phoneIps) {
    NSMutableArray *out = [NSMutableArray array];
    NSMutableSet *seen = [NSMutableSet set];
    for (NSArray *list in @[deviceIps ?: @[], phoneIps ?: @[]]) {
        for (NSString *ip in list) {
            if (![ip isKindOfClass:[NSString class]] || !ip.length) continue;
            if ([seen containsObject:ip]) continue;
            [seen addObject:ip];
            [out addObject:ip];
        }
    }
    return out;
}

/// One row of the theme picker's grid on a given screen: column count, row count and the size of
/// one cell. Cell gaps and the surrounding insets are not included in `cellW`/`cellH`.
typedef struct {
    NSInteger cols;
    NSInteger rows;
    CGFloat cellW;
    CGFloat cellH;
} DSIThemeGrid;

/// The theme picker fills the screen in both orientations. Columns follow the shape of the free
/// area (`sqrt(cells * width / height)`), so a 4:3 landscape lands on 5 columns x 3 rows and the
/// same iPad held upright lands on 3 x 5; the cell height is then solved from the row count, which
/// is what makes the last row end exactly at the bottom edge instead of leaving a floor of empty
/// space. Returns zeros for a box that cannot hold a grid.
static inline DSIThemeGrid DSIThemeGridFor(CGFloat w, CGFloat h, NSInteger cells,
                                           CGFloat gap, CGFloat left,
                                           CGFloat head, CGFloat footH) {
    DSIThemeGrid g = {0, 0, 0, 0};
    CGFloat aw = w - left * 2;
    CGFloat ah = h - head - footH;
    if (cells < 1 || aw <= 0 || ah <= 0) return g;
    NSInteger cols = (NSInteger)lround(sqrt((double)cells * (double)(aw / ah)));
    if (cols < 2) cols = 2;
    if (cols > 8) cols = 8;
    NSInteger rows = (cells + cols - 1) / cols;
    g.cols = cols;
    g.rows = rows;
    g.cellW = (aw - gap * (cols - 1)) / cols;
    g.cellH = (ah - gap * (rows - 1)) / rows;
    return g;
}

#endif
