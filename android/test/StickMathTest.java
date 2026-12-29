import com.jamlee.ds4ipad.core.StickMath;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 摇杆读数：把样本夹进 -1..1。单元测试，规模 small。
 *
 * 判不判成方向只有一个地方，在 `Stick8` —— 这里只剩「画面不要画出圆外」这一件事。
 */
@DisplayName("摇杆读数")
@Epic("单元 · 纯计算（small）")
@Feature("摇杆")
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
    @DisplayName("死区为 0：原样直通")
    @Description("band=0 等于不做死区，0.137 这类残留必须原样送出，不能被默认滤掉。")
    void deadzoneDisabledPassesThrough() {
        assertEquals(0.137f, StickMath.deadzone(0.137f, 0f), EPS);
        assertEquals(-0.122f, StickMath.deadzone(-0.122f, 0f), EPS);
    }

    @Test
    @DisplayName("带内的正负残留清零")
    @Description("静止残差落在半径 R 内必须落成 0：正数、负数、边界相等都算带内，"
            + "松手后摇杆不能再把角色往静止偏置方向推。")
    void insideBandIsZeroed() {
        assertEquals(0f, StickMath.deadzone(0.10f, 0.15f), EPS);
        assertEquals(0f, StickMath.deadzone(-0.10f, 0.15f), EPS);
        assertEquals(0f, StickMath.deadzone(0.15f, 0.15f), EPS);
        assertEquals(0f, StickMath.deadzone(-0.15f, 0.15f), EPS);
    }

    @Test
    @DisplayName("带外的值原样送出")
    @Description("0.30 在 0.15 带外，必须保留 0.30，不做二次压缩；死区只滤原点附近的残留。")
    void outsideBandPassesThrough() {
        assertEquals(0.30f, StickMath.deadzone(0.30f, 0.15f), EPS);
        assertEquals(-0.30f, StickMath.deadzone(-0.30f, 0.15f), EPS);
    }

    @Test
    @DisplayName("负数死区带视同关闭，不滤任何值")
    @Description("band 为负是写坏的设置，按关闭处理：残留原样送出，不能因为 band<0 走到带内清零分支。")
    void negativeBandDisablesDeadzone() {
        assertEquals(0.137f, StickMath.deadzone(0.137f, -0.1f), EPS);
        assertEquals(-0.122f, StickMath.deadzone(-0.122f, -0.1f), EPS);
    }

    @Test
    @DisplayName("±1 边界本身保持不变")
    @Description("满量程边界不该被二次夹动；1.0 与 -1.0 原样返回。")
    void clampKeepsBoundaries() {
        assertEquals(1f, StickMath.clampUnit(1f), EPS);
        assertEquals(-1f, StickMath.clampUnit(-1f), EPS);
    }
}
