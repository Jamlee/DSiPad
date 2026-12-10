package com.jamlee.ds4ipad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.KeyEvent;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.MediumTest;

import com.jamlee.ds4ipad.HardwarePad;
import com.jamlee.ds4ipad.MacroStore;
import com.jamlee.ds4ipad.core.KeyBits;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;

/**
 * 每一条内置连招在真机上真的会被触发。
 *
 * <p>纯计算那半边（{@code MacroPresetTest}）证明一条招能被翻译成报文；这一条证明「按住 L1 再按面键」
 * 那条路真的走到 {@code OnMacro}，而且那一刻读出来的是这条招的串。
 *
 * <p>守的缺陷：肩键绑了招、屏幕上显示已绑、按下去什么都不放——因为触发条件看的是位图里的 L1，
 * 而映射表把 L1 挪走了，或者面键的位序和 {@code bit <= 3} 的判断对不上。两种都只在真机上按出来。
 *
 * <p>代价极小：{@code HardwarePad.onKey} 是插座层入口，不碰 UDP，一条几毫秒。
 */
@RunWith(AndroidJUnit4.class)
@MediumTest
public class MacroTriggerTest {

    private final Context ctx = ApplicationProvider.getApplicationContext();
    private final int port = 2;

    @After
    public void clearTable() {
        MacroStore.clearAll(ctx);
    }

    private static KeyEvent down(int code) {
        return new KeyEvent(KeyEvent.ACTION_DOWN, code);
    }

    @Test
    @Doc("六条内置连招逐条绑到一格肩键连招位，按住 L1 再按那一格的面键，回调必须带着那一格报出来，"
            + "而那一格此刻读回的串必须还是这条招。"
            + "失败会怎样：某一条招绑上去之后按不出来，界面上一切正常，只有游戏里那一招永远不放。")
    public void 每个内置连招都能被肩键触发() {
        List<String[]> presets = new ArrayList<>();
        for (String game : MacroStore.GAMES) presets.addAll(MacroStore.presetsOf(game));
        assertTrue("内置连招表是空的，这条用例的前提就不成立", !presets.isEmpty());

        int slot = 0;
        for (String[] preset : presets) {
            String name = preset[1];
            String seq = preset[2];
            int bit = slot % 4;                       /* 四格肩键连招位轮着用 */
            slot++;
            MacroStore.set(ctx, port, bit, name, seq);

            assertEquals("「" + name + "」存进去之后读回来不是它", seq, MacroStore.seq(ctx, port, bit));
            assertTrue("「" + name + "」读回来是空的，按下去也不会有招", !MacroStore.parse(seq).isEmpty());
            final int[] fired = {-1, -1};
            final boolean[] flipped = {false};
            HardwarePad.Slot s = HardwarePad.create();
            /* 先按住 L1（位图第 4 位），再按这一格对应的面键：这是「肩键 + 面键」的触发顺序 */
            HardwarePad.onKey(s, down(KeyBits.L1), port, true, null, com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
            int face = bit == 0 ? KeyBits.A : (bit == 1 ? KeyBits.B : (bit == 2 ? KeyBits.Y : KeyBits.X));
            HardwarePad.onKey(s, down(face), port, true, new HardwarePad.OnMacro() {
                @Override
                public void macro(int p, int got, boolean flip) {
                    fired[0] = p;
                    fired[1] = got;
                    flipped[0] = flip;
                }
            }, com.jamlee.ds4ipad.core.KeyMap.IDENTITY);

            assertNotNull("「" + name + "」按下去，连招回调根本没来：这一格绑了招却发不出去", fired[0]);
            assertEquals("「" + name + "」触发时报的端口不对", port, fired[0]);
            assertEquals("「" + name + "」绑在第 " + bit + " 格，回调报的却是第 " + fired[1] + " 格",
                    bit, fired[1]);
        }
    }

    @Test
    @Doc("按住 L1 之后再按住 R1，再按面键：回调里的 flip 必须是 true。"
            + "失败会怎样：镜像方向不出招，需要往右打的招一条都放不出来，人只能自己去重录一遍。")
    public void 按住R1触发时带镜像() {
        MacroStore.set(ctx, port, 0, "普攻 3 段", "A@2|·|·|A@2");
        final boolean[] flipped = {false};
        HardwarePad.Slot s = HardwarePad.create();
        HardwarePad.onKey(s, down(KeyBits.L1), port, true, null, com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
        HardwarePad.onKey(s, down(KeyBits.R1), port, true, null, com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
        HardwarePad.onKey(s, down(KeyBits.A), port, true, new HardwarePad.OnMacro() {
            @Override
            public void macro(int p, int got, boolean flip) {
                flipped[0] = flip;
            }
        }, com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
        assertTrue("按住 L1+R1 出招，回调里 flip 还是 false：镜像没生效", flipped[0]);
    }

    @Test
    @Doc("连招开关关掉时，按住 L1 再按面键：连招不吞面键，L1/L2 与面键都亮在位图里，也不回调连招。"
            + "失败会怎样：关了开关 L1/L2 还是被连招逻辑截走，iPad 上收不到肩键。")
    public void 连招关闭时肩键面键都转发() {
        HardwarePad.Slot s = HardwarePad.create();
        HardwarePad.onKey(s, down(KeyBits.L1), port, false, null,
                com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
        HardwarePad.onKey(s, down(KeyBits.L2), port, false, null,
                com.jamlee.ds4ipad.core.KeyMap.IDENTITY);
        HardwarePad.onKey(s, down(KeyBits.A), port, false, null,
                com.jamlee.ds4ipad.core.KeyMap.IDENTITY);

        assertTrue("L1 位没进位图", (s.bits & (1 << 4)) != 0);
        assertTrue("L2 位没进位图", (s.bits & (1 << 6)) != 0);
        assertTrue("面键 ✕ 被吞了，没进位图", (s.bits & (1 << 0)) != 0);
    }
}
