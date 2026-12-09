//
//  DsiPadUITests.m
//  The iPad app's first XCUITest. It replaces nothing yet: the self-tap hook in
//  Documents/tap.json stays until these cover the same ground.
//
//  Why a query and not a coordinate: the coordinates in the old hook were typed for one screen
//  size, so a different device silently moved every tap. An accessibility identifier does not move.
//

#import <XCTest/XCTest.h>

@interface DsiPadUITests : XCTestCase
@end

@implementation DsiPadUITests

// Any type: the gear and the tiles are plain views with a tap handler, not UIButtons, so asking
// for buttons would find nothing even when the control is there.
static XCUIElement *ByIdentifier(XCUIApplication *app, NSString *ident)
{
    return [[app descendantsMatchingType:XCUIElementTypeAny]
            elementMatchingType:XCUIElementTypeAny identifier:ident];
}

/// Premise: the app is the one just built, launched clean, no pad attached.
/// Expectation: the gear in the top bar opens the settings sheet, and the sheet closes again.
/// Consequence if it fails: the gear is unreachable or its handler does nothing — the same two
/// failures the tap hook reports as found:0 and sent:true-with-no-change.
- (void)testGearOpensSettings
{
    XCUIApplication *app = [[XCUIApplication alloc] init];
    [app launch];

    XCUIElement *gear = ByIdentifier(app, @"gear");
    XCTAssertTrue([gear waitForExistenceWithTimeout:20],
                  @"the gear never appeared; the top bar did not build");

    [gear tap];

    XCUIElement *close = ByIdentifier(app, @"closeSettings");
    XCTAssertTrue([close waitForExistenceWithTimeout:10],
                  @"the settings sheet did not open after tapping the gear");

    [close tap];
    XCTAssertFalse([close exists],
                   @"the settings sheet stayed up after tapping close");
}

/// Premise: the same fresh launch.
/// Expectation: the theme button is present and opens the picker, which lists the tiles by key.
/// Consequence if it fails: a theme cannot be picked at all, so the 13-skin scenario is dead
/// before it starts.
- (void)testThemePickerListsTiles
{
    XCUIApplication *app = [[XCUIApplication alloc] init];
    [app launch];

    XCUIElement *themeBtn = ByIdentifier(app, @"themeBtn");
    XCTAssertTrue([themeBtn waitForExistenceWithTimeout:20],
                  @"the theme button never appeared");

    [themeBtn tap];

    XCUIElement *tile = ByIdentifier(app, @"tile:default");
    XCTAssertTrue([tile waitForExistenceWithTimeout:10],
                  @"the picker opened without a tile:default — the tiles did not build");
}

@end