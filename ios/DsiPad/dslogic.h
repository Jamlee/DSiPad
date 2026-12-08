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

#endif
