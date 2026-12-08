import com.jamlee.ds4ipad.core.TriggerScale;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 扳机条的量程与重绘门限。单元测试，规模 small。
 *
 * 守的是「扳机到底了条还没满」和「松手后条一直在闪」这两类错：都是画出来的东西，
 * 但根因在数值这一层。
 */
@DisplayName("扳机条量程")
@Epic("单元 · 纯计算（small）")
@Feature("手柄状态显示")
class TriggerScaleTest {

    private static final float EPS = 0.0001f;

    @Test
    @DisplayName("0…100 之外的读数被夹回两端")
    @Description("有些手柄报 0…255。夹不住的话条会画到轨道外面，或者一直显示满。")
    void clampsToPercent() {
        assertEquals(100f, TriggerScale.clampPercent(255f), EPS);
        assertEquals(0f, TriggerScale.clampPercent(-4f), EPS);
        assertEquals(37.5f, TriggerScale.clampPercent(37.5f), EPS);
    }

    @Test
    @DisplayName("变化不到半格不重绘，到了就重绘")
    @Description("门限就是重绘门限：太松会让静止的扳机一直重画，太紧会让最后一段行程画不出来。")
    void repaintThreshold() {
        assertFalse(TriggerScale.moved(10f, 10.4f), "0.4 的变化不值得重画");
        assertTrue(TriggerScale.moved(10f, 10.5f), "0.5 要重画");
        assertTrue(TriggerScale.moved(50f, 49f), "往回 1 也要重画");
    }
}
