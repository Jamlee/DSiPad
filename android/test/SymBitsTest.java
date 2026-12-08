import com.jamlee.ds4ipad.core.SymBits;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 面键名字 → 位号。单元测试，规模 small。
 *
 * 守的是「按 ○ 出 ✕」这一类错：映射错一位不会报错，只有拿手柄的人知道自己按错了。
 * 两套写法都要认：界面自己的形状字符，和手柄报上来的拉丁字母。
 */
@DisplayName("面键位号")
@Epic("单元 · 纯计算（small）")
@Feature("面键符号")
class SymBitsTest {

    @Test
    @DisplayName("形状字符：✕ ○ △ □ 依次是 0 1 2 3")
    @Description("界面画的是这四个字，位号必须和 PadProto 的位顺序一致，否则画出来和发出去的错位。")
    void shapeCharacters() {
        assertEquals(0, SymBits.bitOf("✕"), "✕ 是 0 号位");
        assertEquals(1, SymBits.bitOf("○"), "○ 是 1 号位");
        assertEquals(2, SymBits.bitOf("△"), "△ 是 2 号位");
        assertEquals(3, SymBits.bitOf("□"), "□ 是 3 号位");
    }

    @Test
    @DisplayName("拉丁字母：X O T S 与形状字符同号")
    @Description("手柄驱动报的是 X/O/T/S，映射表里两套名字指同一颗键，不然 Xbox 手柄整列错位。")
    void latinLetters() {
        assertEquals(SymBits.bitOf("✕"), SymBits.bitOf("X"));
        assertEquals(SymBits.bitOf("○"), SymBits.bitOf("O"));
        assertEquals(SymBits.bitOf("△"), SymBits.bitOf("T"));
        assertEquals(SymBits.bitOf("□"), SymBits.bitOf("S"));
    }

    @Test
    @DisplayName("不是面键的返回 -1：L1、空串、null、两个字符")
    @Description("肩键和扳机也走这张表，认不出来时必须返回 -1 让调用方跳过，不能当成 0 号键乱发。")
    void notAFaceButton() {
        assertEquals(SymBits.NONE, SymBits.bitOf("L1"), "肩键不是面键");
        assertEquals(SymBits.NONE, SymBits.bitOf(""), "空串不是面键");
        assertEquals(SymBits.NONE, SymBits.bitOf(null), "null 不是面键");
        assertEquals(SymBits.NONE, SymBits.bitOf("✕✕"), "两个字符不是面键");
    }

    @Test
    @DisplayName("isFace 只对四个面键为真")
    @Description("设置页靠它决定画手绘符号还是写文字，判错会让肩键位置画出一个空框。")
    void isFace() {
        assertTrue(SymBits.isFace("✕"));
        assertTrue(SymBits.isFace("S"));
        assertFalse(SymBits.isFace("R2"));
        assertFalse(SymBits.isFace(null));
    }

    @Test
    @DisplayName("不是四个面键的字一律算无")
    @Description("手柄名里会出现 START、SELECT、空串、长一点的字；这些都不能被当成面键，"
            + "否则按下会亮错一个圈。")
    void otherTextIsNoFaceButton() {
        assertEquals(SymBits.NONE, SymBits.bitOf("Z"));
        assertEquals(SymBits.NONE, SymBits.bitOf("START"));
        assertEquals(SymBits.NONE, SymBits.bitOf(""));
        assertFalse(SymBits.isFace("Z"));
    }
}
