package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;

import android.view.KeyEvent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.MediumTest;

import com.jamlee.ds4ipad.HardwarePad;
import com.jamlee.ds4ipad.core.KeyBits;
import com.jamlee.ds4ipad.core.KeyMap;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * 映射表在发送端真的被读了。
 *
 * <p>纯计算那半边有 {@code KeyMapTest}，它证明表算得对；这一条证明发出去的时候真用上了这张表。
 * 两者缺一都是假绿：先前映射页能把十二格写进 prefs，而 {@code HardwarePad} 只按物理键码置位，
 * 于是用户在页面上把 ✕ 改成 ○，按下去发的还是 ✕——页面、日志、卡片全都正常。
 *
 * <p>用的是插座层入口 {@code HardwarePad.onKey}，不碰 UDP，所以在真机上一次几毫秒。
 */
@RunWith(AndroidJUnit4.class)
@MediumTest
public class MapAppliedTest {

    private static final String SWAPPED = "1,0,2,3,4,5,6,7,8,9,10,11";

    private static KeyEvent down(int code) {
        return new KeyEvent(KeyEvent.ACTION_DOWN, code);
    }

    private static KeyEvent up(int code) {
        return new KeyEvent(KeyEvent.ACTION_UP, code);
    }

    private static boolean press(HardwarePad.Slot s, KeyEvent e, String map) {
        return HardwarePad.onKey(s, e, 1, true, null, map);
    }

    @Test
    @Doc("没改过映射时按 ✕，位图里点亮的必须是第 0 位。这是恒等基线：表读错的一位就会被这条先红掉。")
    public void 没改过映射时按X发的是X() {
        HardwarePad.Slot s = HardwarePad.create();
        press(s, down(KeyBits.A), KeyMap.IDENTITY);
        assertEquals("按 ✕ 亮的不是第 0 位", 1 << 0, s.bits);
    }

    @Test
    @Doc("把映射第一行改成 ○ 之后按物理 ✕，点亮的是第 1 位（○），不是第 0 位。"
            + "失败就是本次报的那个缺陷：页面保存成功、报文没变。")
    public void 映射改过之后按X发的是映射后的那一位() {
        HardwarePad.Slot s = HardwarePad.create();
        press(s, down(KeyBits.A), SWAPPED);
        assertEquals("映射把 ✕ 指到 ○，报文里亮的却是 ✕", 1 << 1, s.bits);
    }

    @Test
    @Doc("按下再松开同一个物理键，位图必须回到 0。只给按下路径做映射、松开路径照物理键码清位，"
            + "会留下一个永远按着的 ○：游戏里角色自己往前走，而手指早就松开了。")
    public void 松开之后那一位要清干净() {
        HardwarePad.Slot s = HardwarePad.create();
        press(s, down(KeyBits.A), SWAPPED);
        press(s, up(KeyBits.A), SWAPPED);
        assertEquals("松开 ✕ 之后还有位亮着", 0, s.bits);
    }

    /* 十二个物理键码，顺序同 KeyMap：✕ ○ △ □ L1 R1 L2 R2 L3 R3 START SELECT */
    private static final int[] CODES = {KeyBits.A, KeyBits.B, KeyBits.Y, KeyBits.X,
            KeyBits.L1, KeyBits.R1, KeyBits.L2, KeyBits.R2, KeyBits.L3, KeyBits.R3,
            KeyBits.START, KeyBits.SELECT};
    private static final String[] NAMES = {"✕", "○", "△", "□", "L1", "R1",
            "L2", "R2", "L3", "R3", "START", "SELECT"};

    @Test
    @Doc("十二格逐格改：一次只动一格，把它指到 +5 取模的那一位，按下点亮它、松开清掉它，"
            + "其余十一格保持恒等。发送端只读第一格（或只认部分键码）时，用户改的恰好是后面几格，"
            + "表现是「保存成功、按键没变」，而第一格永远正常——这是映射缺陷最容易漏掉的一半。")
    public void 十二格每一格在发送端都生效() {
        for (int i = 0; i < CODES.length; i++) {
            int target = (i + 5) % CODES.length;
            StringBuilder csv = new StringBuilder();
            for (int k = 0; k < CODES.length; k++) {
                if (k > 0) csv.append(',');
                csv.append(k == i ? target : k);
            }
            HardwarePad.Slot s = HardwarePad.create();
            press(s, down(CODES[i]), csv.toString());
            assertEquals("第 " + i + " 格（" + NAMES[i] + "）改成 " + NAMES[target]
                    + " 之后，按下去亮的不是那一位", 1 << target, s.bits);
            press(s, up(CODES[i]), csv.toString());
            assertEquals("第 " + i + " 格（" + NAMES[i] + "）松开之后还有位亮着", 0, s.bits);
        }
    }
}