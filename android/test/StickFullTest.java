import com.jamlee.ds4ipad.core.StickFull;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 满偏辅助：把推不到边的手柄抬到满偏，并把满偏粘住。单元测试，规模 small。
 *
 * 一条手柄一段会话里只量一次它推得到多远。健康手柄量到 1.0，增益就是 1.0，原样直通；
 * 只读 0.86 的老手柄会被抬成 1.0，跑到一半接触抖一下也不会掉回走。
 */
@DisplayName("满偏辅助")
@Epic("单元 · 纯计算（small）")
@Feature("摇杆")
class StickFullTest {

    private static final float EPS = 0.0001f;

    @Test
    @DisplayName("健康手柄推满之后原样直通")
    @Description("量到 1.0 的手柄增益必须是 1.0：中段读数 0.62、0.30 原样送出。"
            + "这条不成立，就等于给所有好手柄偷偷加了一档灵敏度。")
    void healthyPadIsUntouched() {
        StickFull f = new StickFull();
        assertEquals(1f, f.apply(StickFull.LX, 1f), EPS);
        assertEquals(0.62f, f.apply(StickFull.LX, 0.62f), EPS);
        assertEquals(0.30f, f.apply(StickFull.LX, 0.30f), EPS);
        assertEquals(1f, f.reach(StickFull.LX), EPS);
    }

    @Test
    @DisplayName("只推得到 0.86 的手柄，推到底就是满偏")
    @Description("老手柄的电位器到不了量程尽头，推到底只报 0.86；游戏要的是接近满偏，"
            + "这一下必须变成 1.0，否则角色永远只能走。")
    void shortStickReachesFull() {
        StickFull f = new StickFull();
        assertEquals(1f, f.apply(StickFull.LY, 0.86f), EPS);
        assertEquals(0.86f, f.reach(StickFull.LY), EPS);
    }

    @Test
    @DisplayName("短行程手柄的中段按同一比例抬升")
    @Description("量到 0.86 之后，0.43 就是半推，必须送 0.5：抬升是整条曲线一起抬，"
            + "不能只在顶端贴一个 1.0，那样慢走就没有中间档了。")
    void shortStickLiftsMidTravel() {
        StickFull f = new StickFull();
        f.apply(StickFull.LX, 0.86f);
        assertEquals(0.5f, f.apply(StickFull.LX, 0.43f), EPS);
    }

    @Test
    @DisplayName("推满之后接触抖一下仍算满偏")
    @Description("最外圈接触不稳时会报 1.0 -> 0.80 -> 1.0；中间那一帧如果照实送出，"
            + "游戏就把跑步判成走。粘住之后 0.80 仍送 1.0。")
    void rimFlickerHoldsFull() {
        StickFull f = new StickFull();
        assertEquals(1f, f.apply(StickFull.LY, 0.86f), EPS);
        assertEquals(1f, f.apply(StickFull.LY, 0.80f), EPS);
        assertTrue(f.heldAtFull(StickFull.LY));
    }

    @Test
    @DisplayName("主动松到慢走位置就放开粘滞")
    @Description("推到 0.40（量程的 46%）是故意的慢走，不能被粘成满偏：必须放回 0.465，"
            + "否则这个辅助等于把慢走删掉了。")
    void carefullyWalkedStickIsReleased() {
        StickFull f = new StickFull();
        f.apply(StickFull.LY, 0.86f);
        assertEquals(0.4651f, f.apply(StickFull.LY, 0.40f), 0.001f);
        assertFalse(f.heldAtFull(StickFull.LY));
    }

    @Test
    @DisplayName("没推过 0.75 的手柄一律不抬")
    @Description("还没被推到接近边缘的手柄，读数 0.60、0.70 原样送出：没有证据说它推不满，"
            + "就不能替它加增益，否则每次正常走路都会被放大一档。")
    void noEvidenceNoGain() {
        StickFull f = new StickFull();
        assertEquals(0.60f, f.apply(StickFull.RX, 0.60f), EPS);
        assertEquals(0.70f, f.apply(StickFull.RX, 0.70f), EPS);
        assertEquals(0.70f, f.reach(StickFull.RX), EPS);
    }

    @Test
    @DisplayName("增益封在 1.33")
    @Description("刚好推到 0.75 的手柄，增益是 1/0.75 = 1.33，正好读到 1.0；"
            + "再低的读数一律不抬。")
    void gainIsCappedAtMinReach() {
        StickFull f = new StickFull();
        assertEquals(1f, f.apply(StickFull.LX, 0.75f), EPS);
    }

    @Test
    @DisplayName("负方向走同一条曲线")
    @Description("反向推到底必须送 -1.0，不能因为取了绝对值就丢掉符号："
            + "丢符号就是角色永远只往一边跑。")
    void negativeSideLiftsTheSameWay() {
        StickFull f = new StickFull();
        assertEquals(-1f, f.apply(StickFull.LY, -0.86f), EPS);
        assertEquals(-0.5f, f.apply(StickFull.LY, -0.43f), EPS);
    }

    @Test
    @DisplayName("行程按两个方向分别量")
    @Description("电位器是往用的那个方向磨的，两端读数不会一样：向前只到 0.88、向后能到 0.98。"
            + "向前推 0.88 必须送 1.0——两个方向共用一条最大读数的话，向后那一侧会把增益拖小，"
            + "跑起来还是差一档，而这正是最常推的那个方向。")
    void eachSideIsMeasuredAlone() {
        StickFull f = new StickFull();
        assertEquals(-1f, f.apply(StickFull.LY, -0.98f), EPS);
        assertEquals(1f, f.apply(StickFull.LY, 0.88f), EPS);
        assertEquals(0.88f, f.reach(StickFull.LY, false), EPS);
        assertEquals(0.98f, f.reach(StickFull.LY, true), EPS);
    }

    @Test
    @DisplayName("向前粘着满偏，往回拉到 0.60 仍按 0.60 送出")
    @Description("推满之后的粘滞只属于推的那一侧。往回拉到 0.60 是主动减速，"
            + "被推侧的粘滞当成满偏就会一往回就满速；这一侧还没被推到过 0.75，也就没有理由抬它。")
    void forwardHoldDoesNotLiftThePull() {
        StickFull f = new StickFull();
        assertEquals(1f, f.apply(StickFull.LY, 0.86f), EPS);
        assertEquals(-0.60f, f.apply(StickFull.LY, -0.60f), EPS);
    }

    @Test
    @DisplayName("换了手柄就忘掉量到的行程")
    @Description("reset 之后这支手柄还没被推过，0.60 必须原样送出；"
            + "记着上一支的 0.86 会把新来的健康手柄也抬一档。")
    void resetForgetsReach() {
        StickFull f = new StickFull();
        f.apply(StickFull.LX, 0.86f);
        f.reset();
        assertEquals(0f, f.reach(StickFull.LX), EPS);
        assertEquals(0.60f, f.apply(StickFull.LX, 0.60f), EPS);
    }
}
