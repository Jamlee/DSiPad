import com.jamlee.ds4ipad.core.StickMath;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 摇杆读数：夹取与死区判定。单元测试，规模 small。
 *
 * 守的是「摇杆一直显示在抖」和「推到底还差一点点」这两类错，肉眼都很难归因。
 */
@DisplayName("摇杆读数")
@Epic("单元 · 纯计算（small）")
@Feature("手柄状态显示")
class StickMathTest {

    private static final float EPS = 0.0001f;

    @Test
    @DisplayName("超出 ±1 的读数被夹回边界")
    @Description("不同手柄报的满量程不一样，有的给 1.2。夹不住的话摇杆帽会画出圆外。")
    void clampsBeyondRange() {
        assertEquals(1f, StickMath.clampUnit(1.4f), EPS);
        assertEquals(-1f, StickMath.clampUnit(-3f), EPS);
        assertEquals(0.5f, StickMath.clampUnit(0.5f), EPS);
    }

    @Test
    @DisplayName("死区内（含边界）判为死区")
    @Description("死区取闭区间：正好在半径上算没动，这样手感是「必须先离开圆才动」，不会在边界来回跳。")
    void insideDeadZone() {
        assertTrue(StickMath.insideDeadZone(0f, 0f, 0.15f), "原点在死区里");
        assertTrue(StickMath.insideDeadZone(0.15f, 0f, 0.15f), "正好在边界上算死区");
    }

    @Test
    @DisplayName("离开死区即判为动了，方向无关")
    @Description("判定用的是到原点的距离，四个方向必须一样；只按单轴比会让斜推更难触发。")
    void outsideDeadZone() {
        assertFalse(StickMath.insideDeadZone(0.16f, 0f, 0.15f), "向右推出");
        assertFalse(StickMath.insideDeadZone(-0.16f, 0f, 0.15f), "向左推出");
        assertFalse(StickMath.insideDeadZone(0f, -0.16f, 0.15f), "向上推出");
        assertFalse(StickMath.insideDeadZone(0.12f, 0.12f, 0.15f), "斜推到 0.17 也算出了死区");
    }
}
