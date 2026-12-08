import com.jamlee.ds4ipad.core.KeyBits;
import com.jamlee.ds4ipad.core.KeyDeduper;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重复投递去重。单元测试，规模 small。
 *
 * 守的是"确定键点不开"那一类 bug：无障碍通道和蓝牙通道同时把同一个按键送进来，
 * 一条 down 变两条，游戏就只认到一次半。
 *
 * 去重器是有状态的，所以每条用例自己 new 一个，不共享、不依赖执行顺序。
 */
@DisplayName("按键去重")
@Epic("单元 · 纯计算（small）")
@Feature("按键去重")
class KeyDeduperTest {

    @Test
    @DisplayName("首条放行，40ms 窗口内同值重复被丢")
    @Description("同键同动作，时间戳 1000/1003/1039/1080。40ms 窗口从「上一次放行的时刻」算：3ms、36ms 都算重复，41ms 才放行。")
    void firstPassesThenWindowBlocks() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.A, 1, 1000), "首条必须放行");
        assertTrue(d.dup(KeyBits.A, 1, 1003), "3ms 后同值重复应被丢");
        assertTrue(d.dup(KeyBits.A, 1, 1039), "36ms 时窗口被上一次推着走，仍算重复");
        assertFalse(d.dup(KeyBits.A, 1, 1080), "41ms 后已过窗口，应放行");
    }

    @Test
    @DisplayName("不同键、或同键不同动作，都不算重复")
    @Description("换键不算重复；同键但从按下变抬起也不算。只有「同键 + 同动作 + 窗口内」才丢。")
    void differentCodeOrActionIsNotDuplicate() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.A, 1, 2000), "A 按下首条放行");
        assertFalse(d.dup(KeyBits.B, 1, 2001), "换个键不算重复");
        assertFalse(d.dup(KeyBits.B, 0, 2002), "同键但动作从按下变抬起，不算重复");
    }

    @Test
    @DisplayName("双路投递的 1 1 0 0 只出两条")
    @Description("无障碍通道和蓝牙通道各投一次，日志形状是 按-按-抬-抬。去重后只剩一下按下、一下抬起。")
    void doubleDeliveryCollapsesToOnePress() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.X, 1, 3000), "第一条按下放行");
        assertTrue(d.dup(KeyBits.X, 1, 3002), "重复的按下被丢");
        assertFalse(d.dup(KeyBits.X, 0, 3006), "第一条抬起放行");
        assertTrue(d.dup(KeyBits.X, 0, 3007), "重复的抬起被丢");
    }

    @Test
    @DisplayName("连按 down up down up 四条全放行")
    @Description("快速点两下（按抬按抬，间隔 5ms）。动作在变，四条都要放行 —— 去重不能把双击吃掉。")
    void rapidTapsAllPass() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.X, 1, 4000), "第 1 下按下");
        assertFalse(d.dup(KeyBits.X, 0, 4005), "第 1 下抬起");
        assertFalse(d.dup(KeyBits.X, 1, 4010), "第 2 下按下");
        assertFalse(d.dup(KeyBits.X, 0, 4015), "第 2 下抬起");
    }

    @Test
    @DisplayName("时钟倒退时首条不算重复")
    @Description("时间戳倒退（用事件时间时常见）。不能因为 now 比上次小，就把这一下当重复丢掉。")
    void clockGoingBackwardsStillPasses() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.A, 1, 9000), "倒退前首条放行");
        assertFalse(d.dup(KeyBits.A, 1, 8999), "时间倒退不能把这一下吃掉");
    }

    @Test
    @DisplayName("窗口设成 0 就是不去重")
    @Description("窗口设 0 等于关掉去重，同一毫秒两次也放行。排查「按键丢一半」时用的开关。")
    void zeroWindowDisablesDeduper() {
        KeyDeduper d = new KeyDeduper();
        d.setWindow(0);
        assertFalse(d.dup(KeyBits.A, 1, 10), "首条放行");
        assertFalse(d.dup(KeyBits.A, 1, 10), "窗口 0 时同一毫秒也放行");
    }

    @Test
    @DisplayName("窗口调大之后，60ms 的重复也被丢掉")
    @Description("把窗口从 40ms 调到 100ms，60ms 后的重复就该被丢。失败会怎样：调过窗口却不生效，晃动的手柄照样双击。")
    void widerWindowApplies() {
        KeyDeduper d = new KeyDeduper();
        d.setWindow(100);
        assertFalse(d.dup(KeyBits.X, 1, 5000), "首条放行");
        assertTrue(d.dup(KeyBits.X, 1, 5060), "100ms 窗口内 60ms 的重复应被丢");
        assertEquals(100, d.window(), "window() 应读回 100");
    }

    @Test
    @DisplayName("PS / Xbox 键两路各送一次，仍然只开关一次")
    @Description("这个键不是位图按键，而是「开/回 RetroArch」的开关（iPad 决定开还是回）。"
            + "无障碍和窗口各送一条按下，间隔可能到几十毫秒，所以 PadBus 给它单开一个 400ms 窗口。"
            + "失败会怎样：一次按下发两个 OPEN 包，iPad 上等于开了又立刻退回，看着像根本没反应。")
    void modeKeyDoubleDeliveryTogglesOnce() {
        KeyDeduper d = new KeyDeduper();
        d.setWindow(400);
        assertFalse(d.dup(KeyBits.MODE, 1, 10000), "第一路按下放行 → 一个 OPEN 包");
        assertTrue(d.dup(KeyBits.MODE, 1, 10300), "300ms 后第二路的重复按下必须丢掉");
        assertTrue(d.dup(KeyBits.MODE, 1, 10650), "同一次按下的后续抖动也要丢");
        /* 窗口从「上一次」往回推，所以 10650 之后要再过 400ms 才算新的一下 */
        assertFalse(d.dup(KeyBits.MODE, 1, 11100), "400ms 之后是真按下一次，放行 → 反方向再切一次");
    }

    @Test
    @DisplayName("reset 之后同一毫秒的同一次按键重新放行")
    @Description("切前台、换手柄槽位时调 reset，去重状态必须归零。失败会怎样：reset 没清干净，切换后的第一下被当成重复吃掉。")
    void resetForgetsLastKey() {
        KeyDeduper d = new KeyDeduper();
        assertFalse(d.dup(KeyBits.A, 1, 7000), "首条放行");
        assertTrue(d.dup(KeyBits.A, 1, 7000), "同一毫秒重复被丢");
        d.reset();
        assertFalse(d.dup(KeyBits.A, 1, 7000), "reset 后同一毫秒也应放行");
    }

    @Test
    @DisplayName("回放一段 logcat：按键抖动只留两条")
    @Description("按真机 logcat 的形状回放：code=96 两路各投一次，code=103 正常一下。期望只留 96 的一按一抬 + 103 的一按一抬。")
    void replayLogcatShape() {
        KeyDeduper d = new KeyDeduper();
        /* 真实日志形状：同一条 down 被两路各投一次，抬起也是两路 */
        assertFalse(d.dup(96, 1, 1000), "code=96 按下首条放行");
        assertTrue(d.dup(96, 1, 1003), "code=96 第二次按下被丢");
        assertFalse(d.dup(96, 0, 1050), "code=96 抬起首条放行");
        assertTrue(d.dup(96, 0, 1052), "code=96 第二次抬起被丢");
        assertFalse(d.dup(103, 1, 1200), "code=103 按下放行");
        assertFalse(d.dup(103, 0, 1260), "code=103 抬起放行");
    }
}
