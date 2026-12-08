import com.jamlee.ds4ipad.core.PullGesture;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 下拉刷新的手势判定。单元测试，规模 small：纯计算，不碰 View。
 *
 * 守的是「松手重新扫描」这条：下拉到阈值松手必须给出一次刷新，没到阈值必须不刷，
 * 刷新还没结束时的第二下拉必须不叠加。这三条以前埋在 onTouchEvent 里，
 * 只能靠手指试；判定挪进 core 以后，PC 上就能先挡住。
 */
@DisplayName("下拉刷新手势")
@Epic("单元 · 纯计算（small）")
@Feature("下拉刷新")
class PullGestureTest {

    private static final float TRIGGER = 100f;

    @Test
    @DisplayName("按下本身不接管，列表还能正常滚")
    @Description("前提：手指刚落到内容上。期望：begin 返回 false，手势不由下拉层接管。失败会怎样：列表一点都滚不动。")
    void downNeverCaptures() {
        PullGesture g = new PullGesture(TRIGGER);
        assertFalse(g.begin(500f), "按下不该被下拉层接管");
    }

    @Test
    @DisplayName("内容不在顶部时下拉不接管")
    @Description("前提：列表已经往上滚了一截，手指下拖 200px。期望：不接管。失败会怎样：用户往回翻列表时莫名触发重扫。")
    void captureNeedsTop() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        assertFalse(g.capture(200f, false), "不在顶部时不该接管");
    }

    @Test
    @DisplayName("位移刚过 0.6 个阈值就接管")
    @Description("前提：内容在顶部。期望：拖 60px 不接管，拖 61px 接管。失败会怎样：阈值太小会抢走列表的滚动，太大则下拉半天没反应。")
    void captureAtSixTenths() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        assertFalse(g.capture(60f, true), "正好 0.6 个阈值时还不该接管");
        assertTrue(g.capture(61f, true), "过了 0.6 个阈值应接管");
    }

    @Test
    @DisplayName("位移最多画到 1.8 个阈值")
    @Description("前提：一直往下拉 400px。期望：offset 停在 180px。失败会怎样：内容被拉出屏幕一大截，松手回弹像弹弓。")
    void offsetIsCapped() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(400f);
        assertEquals(TRIGGER * PullGesture.MAX, g.offset(), 1e-6f, "位移应停在 1.8 个阈值");
    }

    @Test
    @DisplayName("往上拖不产生位移")
    @Description("前提：手指反向往上拖。期望：offset 为 0。失败会怎样：内容被往上顶，露出顶部的空白。")
    void upwardDragIsZero() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(500f);
        g.drag(300f);
        assertEquals(0f, g.offset(), 1e-6f, "往上拖不该产生下拉位移");
    }

    @Test
    @DisplayName("进度到阈值封顶为 1")
    @Description("前提：拖到 50px 与 150px。期望：进度 0.5 与 1。失败会怎样：提示条透明度超过 1 被夹，视觉上突跳。")
    void progressIsCapped() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(50f);
        assertEquals(0.5f, g.progress(), 1e-6f, "一半位移应是一半进度");
        g.drag(150f);
        assertEquals(1f, g.progress(), 1e-6f, "超过阈值后进度封顶");
    }

    @Test
    @DisplayName("到阈值就提示「松开重新扫描」")
    @Description("前提：位移 99px 与 100px。期望：99 时还没到，100 时提示松手。失败会怎样：提示与真正会不会刷新对不上。")
    void armedAtTrigger() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(99f);
        assertFalse(g.armed(), "差 1px 时还不该提示松手");
        g.drag(100f);
        assertTrue(g.armed(), "到阈值应提示松手");
    }

    @Test
    @DisplayName("没到阈值松手什么都不做")
    @Description("前提：只拖了 80px。期望：结论 NONE，且不算在刷新。失败会怎样：轻轻一碰就转圈，列表被误刷。")
    void shortPullDoesNothing() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(80f);
        assertEquals(PullGesture.Release.NONE, g.release(), "没到阈值不该刷新");
        assertFalse(g.refreshing(), "没到阈值不该进入刷新态");
    }

    @Test
    @DisplayName("过阈值松手给出一次刷新")
    @Description("前提：拖到 120px 松手。期望：结论 REFRESH，进入刷新态，位移清零。失败会怎样：松手没反应，也就是「松开重新扫描失效」。")
    void longPullRefreshes() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(120f);
        assertEquals(PullGesture.Release.REFRESH, g.release(), "过阈值松手应刷新");
        assertTrue(g.refreshing(), "应立即进入刷新态");
        assertEquals(0f, g.offset(), 1e-6f, "松手后位移应清零");
    }

    @Test
    @DisplayName("按下就松手不刷新")
    @Description("前提：按下后没有任何移动。期望：结论 NONE。失败会怎样：点一下列表就重扫一次。")
    void tapDoesNotRefresh() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        assertEquals(PullGesture.Release.NONE, g.release(), "只点一下不该刷新");
    }

    @Test
    @DisplayName("刷新中再拉不叠加")
    @Description("前提：已经进入刷新态，用户再下拉过阈值并松手。期望：不接管、结论 NONE、仍只在刷新一次。"
            + "失败会怎样：一次下拉排队刷两次，界面连着闪。")
    void secondPullWhileRefreshingIsIgnored() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(120f);
        assertEquals(PullGesture.Release.REFRESH, g.release(), "第一次应刷新");
        g.begin(0f);
        assertFalse(g.capture(200f, true), "刷新中不该再接管");
        g.drag(200f);
        assertEquals(PullGesture.Release.NONE, g.release(), "刷新中松手不该再刷一次");
    }

    @Test
    @DisplayName("刷新结束后可以再拉")
    @Description("前提：刷新结束（finish）。期望：能重新接管并再刷一次。失败会怎样：只灵一次，之后就永久失效。")
    void finishReArms() {
        PullGesture g = new PullGesture(TRIGGER);
        g.begin(0f);
        g.drag(120f);
        g.release();
        g.finish();
        assertFalse(g.refreshing(), "finish 后应退出刷新态");
        g.begin(0f);
        assertTrue(g.capture(120f, true), "finish 后应能再次接管");
        g.drag(120f);
        assertEquals(PullGesture.Release.REFRESH, g.release(), "finish 后应能再刷一次");
    }
}