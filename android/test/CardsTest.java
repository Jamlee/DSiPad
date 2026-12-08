import com.jamlee.ds4ipad.core.Cards;
import com.jamlee.ds4ipad.core.Cards.Row;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which cards the main screen builds. Unit test, small — runs on every commit.
 *
 * Two regressions are pinned here, both seen on the phone: closing a pad drew two cards for a
 * second (the closed one plus the still-live bus slot) and then one of them vanished, and tapping
 * restore made the card disappear until the next scan came round.
 */
@DisplayName("卡片列表合并")
@Epic("单元 · 纯计算（small）")
@Feature("主卡与列表")
class CardsTest {

    private static Cards.Row live(String id, String name, int port) {
        return new Cards.Row(id, name, port, false);
    }

    private static Map<String, String> closed(String id, String name) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(id, name);
        return m;
    }

    @Test
    @DisplayName("关闭后总线还没让位时只留一张")
    @Description("前提：刚点关闭，设备已进关闭名单，总线仍占着 P1。期望：只返回一条已关闭的卡。失败会怎样：同一台手柄同时出现「已关闭」和「在线」两张，一秒后在线那张消失，界面闪一下。")
    void closedPadDoesNotShowTwice() {
        List<Cards.Row> rows = Cards.compose(
                Collections.<Cards.Row>emptyList(),
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                closed("hw:11", "Wireless Controller"));

        assertEquals(1, rows.size());
        assertTrue(rows.get(0).off);
        assertEquals(0, rows.get(0).port);
    }

    @Test
    @DisplayName("关闭一台不挡另一台")
    @Description("前提：关闭的 A 仍占着 P1，B 已在 P2 上线。期望：A 一条已关闭、B 一条在线。失败会怎样：关掉一台把别的手柄也一起藏了。")
    void closedPadKeepsOthers() {
        List<Cards.Row> rows = Cards.compose(
                Collections.<Cards.Row>emptyList(),
                Arrays.asList(live("hw:11", "Wireless Controller", 1), live("hw:22", "Xbox Pad", 2)),
                closed("hw:11", "Wireless Controller"));

        assertEquals(2, rows.size());
        boolean sawClosed = false, sawLive = false;
        for (Cards.Row r : rows) {
            if ("Xbox Pad".equals(r.name)) {
                sawLive = true;
                assertFalse(r.off);
                assertEquals(2, r.port);
            } else {
                sawClosed = true;
                assertTrue(r.off);
                assertEquals(0, r.port);
            }
        }
        assertTrue(sawClosed && sawLive);
    }

    @Test
    @DisplayName("恢复后总线还没回包也要在")
    @Description("前提：点了恢复，关闭名单已清空，总线在下一次扫描前还是空的。期望：位号里那条照样返回。失败会怎样：点恢复后卡片消失约一秒，用户以为恢复没生效，又点一遍。")
    void restoredPadShowsBeforeBusCatchesUp() {
        List<Cards.Row> rows = Cards.compose(
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                Collections.<Cards.Row>emptyList(),
                Collections.<String, String>emptyMap());

        assertEquals(1, rows.size());
        assertFalse(rows.get(0).off);
        assertEquals(1, rows.get(0).port);
    }

    @Test
    @DisplayName("同一位号同一设备不重复")
    @Description("前提：位号与总线同时给出同一台设备（恢复后的正常重叠）。期望：只有一条。失败会怎样：恢复后短暂出现两张同名卡。")
    void ownedAndBusDoNotDuplicate() {
        List<Cards.Row> rows = Cards.compose(
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                Collections.<String, String>emptyMap());

        assertEquals(1, rows.size());
    }

    @Test
    @DisplayName("恢复后又被关掉，以关闭为准")
    @Description("前提：刚点过恢复，关闭名单里又有了它（手快连点）。期望：只有已关闭那一条，不再有在线卡。失败会怎样：关闭动作看起来没生效。")
    void closedWinsOverPendingRestore() {
        List<Cards.Row> rows = Cards.compose(
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                closed("hw:11", "Wireless Controller"));

        assertEquals(1, rows.size());
        assertTrue(rows.get(0).off);
    }

    @Test
    @DisplayName("老数据按名字记的关闭记录也认")
    @Description("前提：关闭名单的 key 是显示名（老版本写法），总线给的是 hw: 开头的 id。期望：仍按同一台处理，只出一条已关闭。失败会怎样：老用户升级后关不掉手柄，或者关掉后冒出第二张。")
    void closedByNameMatchesId() {
        List<Cards.Row> rows = Cards.compose(
                Collections.<Cards.Row>emptyList(),
                Collections.singletonList(live("hw:11", "Wireless Controller", 1)),
                closed("Wireless Controller", "Wireless Controller"));

        assertEquals(1, rows.size());
        assertTrue(rows.get(0).off);
    }

    @Test
    @DisplayName("什么都没有时是空的")
    @Description("前提：没握手柄、没开虚拟手柄、没有关闭记录。期望：空列表，界面显示空状态。失败会怎样：空态文案永远不出现。")
    void empty() {
        assertTrue(Cards.compose(null, null, null).isEmpty());
        assertTrue(Cards.compose(Collections.<Cards.Row>emptyList(),
                Collections.<Cards.Row>emptyList(),
                Collections.<String, String>emptyMap()).isEmpty());
    }

    @Test
    @DisplayName("已关闭的卡只认名字也要认得出")
    @Description("旧记录按显示名存，名字改过之后 id 对不上；只认 id 的话，那张已关闭的卡会以新 id 重新"
            + "长出来，用户看到自己刚关的手柄又回来了。")
    void closedRecordKeyedByNameStillWins() {
        List<Row> owned = List.of(new Row("hw:1", "8BitDo", 1, false));
        Map<String, String> closed = Map.of("hw:old", "8BitDo");
        List<Row> out = Cards.compose(owned, null, closed);
        assertEquals(1, out.size());
        assertTrue(out.get(0).off);
    }

    @Test
    @DisplayName("总线上多出来的卡撞了位号就不重复长")
    @Description("上一秒的总线表里还有刚关掉的那只，位号却已经给了新手柄；不去重就会在新卡旁边"
            + "再长一张同号的卡，然后又消失。")
    void busRowWithTakenPortIsDropped() {
        List<Row> owned = List.of(new Row("hw:2", "New", 2, false));
        List<Row> bus = List.of(new Row("hw:1", "Old", 2, false), new Row("hw:3", "Third", 3, false));
        List<Row> out = Cards.compose(owned, bus, null);
        assertEquals(2, out.size());
        assertEquals("hw:2", out.get(0).id);
        assertEquals("hw:3", out.get(1).id);
    }

    @Test
    @DisplayName("已关闭名单里已经在画面上的那张不重复")
    @Description("恢复之后，这台手柄既在已关闭名单里也在总线表里；两处都源会让屏幕上多一张死卡。")
    void closedEntryAlreadyOnScreenIsSkipped() {
        List<Row> owned = List.of(new Row("hw:1", "8BitDo", 1, false));
        Map<String, String> closed = Map.of("hw:1", "8BitDo");
        assertEquals(1, Cards.compose(owned, null, closed).size());
    }

    @Test
    @DisplayName("没有任何一份数据时不崩，空字符串也不当 id")
    @Description("首次启动三份数据可能全空；id 为 null 或空串的条目不能被当成「同一台」合并掉。")
    void composeToleratesMissingSources() {
        assertTrue(Cards.compose(null, null, null).isEmpty());
        assertTrue(Cards.compose(List.of(), List.of(), Map.of()).isEmpty());
        List<Row> bus = List.of(new Row(null, "A", 0, false), new Row(null, "B", 0, false));
        assertEquals(2, Cards.compose(null, bus, null).size());
        assertEquals(1, Cards.compose(null, List.of(), Map.of("x", "y")).size());
    }
    @Test
    @DisplayName("同一张卡在已占表里出现两次，只有第一次算")
    @Description("两处都读同一份 own 表时（迁移旧记录、手动改过 prefs）会出现重复的 id；"
            + "屏幕上长两张同名卡片、点其中一张另一张不动，就是这里漏了去重。")
    void duplicateIdInsideOwnedKeepsFirst() {
        List<Row> owned = List.of(new Row("hw:1", "8BitDo", 1, false),
                                  new Row("hw:1", "8BitDo", 3, false));
        List<Row> out = Cards.compose(owned, null, null);
        assertEquals(1, out.size());
        assertEquals(1, out.get(0).port);
    }

    @Test
    @DisplayName("已关闭名单里的 id 对上就算已关，不看名字")
    @Description("关 → 改名 → 重开：名字已经不一样，id 还是那个 id。只比名字的话这张卡会以「新手柄」身份重新冒出来。")
    void closedByIdIgnoresRename() {
        List<Row> owned = List.of(new Row("hw:1", "Renamed", 2, false));
        List<Row> out = Cards.compose(owned, null, Map.of("hw:1", "OldName"));
        assertEquals(1, out.size());
        assertTrue(out.get(0).off);
        assertEquals(0, out.get(0).port);
    }

    @Test
    @DisplayName("没有 id 的条目在非空的已关闭名单前不得被当成已关")
    @Description("iPad 应答里可能没有 id；这时只能按名字比。名字也没有就是一张普通卡，不能被当成关掉的那张。")
    void rowWithoutIdFallsBackToName() {
        List<Row> bus = List.of(new Row(null, null, 1, false));
        List<Row> out = Cards.compose(null, bus, Map.of("hw:x", "Other"));
        assertEquals(2, out.size());
        assertFalse(out.get(0).off);
        assertTrue(out.get(1).off);
    }
}
