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
}
