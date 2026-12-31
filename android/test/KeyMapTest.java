import com.jamlee.ds4ipad.core.KeyMap;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 映射表怎么落到报文上。单元测试，规模 small。
 *
 * 守的是「映射页保存了，按键还是老一位」这一类错：页面把十二格写进 prefs，发送那边从来不读，
 * 用户在界面上看到 ✕ 挪到 ○，手指按下去发的还是 ✕，而页面上那一行写着新值——只有真按住看报文才会发现。
 */
@DisplayName("按键映射")
@Epic("单元 · 纯计算（small）")
@Feature("按键映射")
class KeyMapTest {

    private static int[] twelve(int... v) {
        return v;
    }

    @Test
    @DisplayName("没改过的时候，每个键发的还是它自己")
    @Description("新装、没进过映射页：表就是 0..11。这条钉住恒等，任何一格被悄悄挪动都会红。")
    void identity() {
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
                KeyMap.parse(KeyMap.IDENTITY));
        assertEquals(0, KeyMap.target(KeyMap.IDENTITY, 0));
        assertEquals(11, KeyMap.target(KeyMap.IDENTITY, 11));
    }

    @Test
    @DisplayName("存了 ✕○ 互换，按下 ✕ 发的是 ○")
    @Description("用户在映射页把第一行改成 ○：物理 ✕ 就该点亮第 1 位。发出去的还是第 0 位，就是这条要拦的。")
    void swapFaceButtons() {
        String csv = "1,0,2,3,4,5,6,7,8,9,10,11";
        assertEquals(1, KeyMap.target(csv, 0));
        assertEquals(0, KeyMap.target(csv, 1));
        assertEquals(2, KeyMap.target(csv, 2));
    }

    @Test
    @DisplayName("存了一半的表当作没改过")
    @Description("只有三位数的表是写坏的盘上数据。半套映射会让没被改过的键也跟着移，比全不生效更难查，所以整张表退回恒等。")
    void shortTableIsIdentity() {
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), KeyMap.parse("1,0,2"));
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), KeyMap.parse(null));
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), KeyMap.parse(""));
    }

    @Test
    @DisplayName("目标位越界或不是数字，整张表退回恒等")
    @Description("手改 prefs、旧版本残留都可能写进 99、-2 或 abc。按 99 或 -2 去置位会抛数组越界，整条输入链断掉，所以宁愿不生效。")
    void junkIsIdentity() {
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
                KeyMap.parse("99,1,2,3,4,5,6,7,8,9,10,11"));
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
                KeyMap.parse("-2,1,2,3,4,5,6,7,8,9,10,11"));
        assertArrayEquals(twelve(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11),
                KeyMap.parse("a,1,2,3,4,5,6,7,8,9,10,11"));
    }

    @Test
    @DisplayName("表外的位序原样透传")
    @Description("方向键走的是 HAT 不走位图，-1 与 12 以上的位序不该被这张表改写；改写了方向键会当成面键。")
    void outsideTablePassesThrough() {
        String csv = "1,0,2,3,4,5,6,7,8,9,10,11";
        assertEquals(-1, KeyMap.target(csv, -1));
        assertEquals(12, KeyMap.target(csv, 12));
    }

    @Test
    @DisplayName("两行指到同一位，两个键都点亮那一位")
    @Description("✕ 和 ○ 都改成 △ 是允许的：位图只有一个 △。松开任意一个就清掉，游戏里看到的是「按着就按下、松了就松开」。")
    void duplicatesShareOneBit() {
        String csv = "2,2,2,3,4,5,6,7,8,9,10,11";
        assertEquals(2, KeyMap.target(csv, 0));
        assertEquals(2, KeyMap.target(csv, 1));
        assertEquals(3, KeyMap.target(csv, 3));
    }

    private static final String[] NAMES = {"✕", "○", "△", "□", "L1", "R1",
            "L2", "R2", "L3", "R3", "START", "SELECT"};

    @Test
    @DisplayName("十二格每一格都单独生效，改一格不动别人")
    @Description("前提：一次只动一格，把它指到一个离自己很远的位（+5 取模），其余十一格保持恒等。"
            + "期望：按那个物理键发的是它新指的位，另外十一格原样。"
            + "失败会怎样：只读第一格（或只读前几格）的实现，在用户改的是后面几格时表现成「保存了没反应」，"
            + "而第一格永远是好的——这正是映射缺陷最难发现的地方。")
    void everySlotAppliesOnItsOwn() {
        for (int i = 0; i < KeyMap.N; i++) {
            int target = (i + 5) % KeyMap.N;
            StringBuilder csv = new StringBuilder();
            for (int k = 0; k < KeyMap.N; k++) {
                if (k > 0) csv.append(',');
                csv.append(k == i ? target : k);
            }
            assertEquals(target, KeyMap.target(csv.toString(), i),
                    "第 " + i + " 格（" + NAMES[i] + "）改成 " + NAMES[target] + " 之后，按它发的还是老一位");
            for (int k = 0; k < KeyMap.N; k++) {
                if (k == i) continue;
                assertEquals(k, KeyMap.target(csv.toString(), k),
                        "只改了第 " + i + " 格，第 " + k + " 格（" + NAMES[k] + "）却跟着动了");
            }
        }
    }

    @Test
    @DisplayName("Joy-Con 两只半机默认就把 △ 与 □ 换回来")
    @Description("前提：AOSP 没有为 Joy-Con 任一半提供 key layout，两只都落在 Generic.kl 上，"
            + "右手柄顶上那颗以 □(3) 报上来、左边那颗以 △(2) 报上来。"
            + "期望：不和用户打招呼就让 2↔3 对调，其余十格不动。"
            + "失败会怎样：顶上的键发成 □、左边的发成 △，用户只会看到「按键错位」，"
            + "而映射页画的是恒等表——他得自己一格一格猜着改，改完还撤销不了。")
    void joyconHalvesExchangeTriangleAndSquare() {
        assertArrayEquals(twelve(0, 1, 3, 2, 4, 5, 6, 7, 8, 9, 10, 11),
                KeyMap.parse(com.jamlee.ds4ipad.core.PadKind.defaultMap(
                        com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_R)));
        assertEquals(2, KeyMap.target(com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.JOYCON_L), 3));
    }

    @Test
    @DisplayName("有自家 key layout 的型号默认不换面键")
    @Description("前提：DS4、DS5（DualSense）、Xbox、Switch Pro 在 AOSP 里各有自己的 kl，"
            + "面键到的时候已经是正确位序；DS5 走 0ce6.kl，不能退回 DS4 的旧布局。"
            + "期望：默认表就是恒等，不做任何对调。"
            + "失败会怎样：给整族手柄都套上 Joy-Con 的交换，所有手柄的 △/□ 全部错位——"
            + "本来只是两只半机的问题，变成每一只手柄都错；DualSense 一旦误用 DS4 旧布局，"
            + "✕ 与 □ 会互换。")
    void otherFamiliesKeepIdentity() {
        assertEquals(KeyMap.IDENTITY, com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.DS4));
        assertEquals(KeyMap.IDENTITY, com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.DS5));
        assertEquals(KeyMap.IDENTITY, com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.XBOX));
        assertEquals(KeyMap.IDENTITY, com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.SWITCH_PRO));
        assertEquals(KeyMap.IDENTITY, com.jamlee.ds4ipad.core.PadKind.defaultMap(
                com.jamlee.ds4ipad.core.PadKind.Family.OTHER));
    }
}