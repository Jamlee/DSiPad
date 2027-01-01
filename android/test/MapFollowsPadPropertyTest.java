import com.jamlee.ds4ipad.Cfg;
import com.jamlee.ds4ipad.core.KeyMap;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A pad's mapping table follows the pad, not the slot — checked over generated tables, not one
 * hand-picked one.
 *
 * <p>{@code CfgTest} pins the rule with a single table. That catches a change that drops the rule
 * outright, but not one that holds for twelve distinct targets and breaks on a table that repeats
 * one, or that lets one pad's table leak into the next pad's slot. Every table is twelve numbers in
 * 0..11 and the slot order is four values, so the state space is small enough to sample: 400 tables,
 * each moved to a second slot and read back, all from one seeded generator, so a red run names the
 * seed and repeats exactly.
 *
 * <p>The samples are one case each, not one case per sample: the claim is about every table.
 *
 * <p>Indices here are the 0-based slot index {@code Cfg.owner/map} take, which is {@code port - 1}
 * for {@code Cfg.bind}; the slots are P1..P4 as the user sees them.
 */
@Epic("设置行为")
@Feature("映射跟着手柄走")
public class MapFollowsPadPropertyTest {

    /** Fixed so a failure is reproducible; every message carries it. */
    private static final long SEED = 0x5DEECE66DL;

    private static final int SAMPLES = 400;

    /** 1 means "the next slot, wrapping", so a move always lands somewhere else. */
    private static final int SLOTS = 4;

    private Cfg cfg;

    @BeforeEach
    void fresh() {
        cfg = new Cfg(new MapPrefs());
    }

    @Test
    @DisplayName("任意十二格映射表：换到别的位号还在，原位号回到原样")
    @Description("前置：一块按种子生成的映射表，绑在某个位号的手柄上。期望：搬到别的位号之后读到的"
            + "仍是同一张表，空出来的位号读回 0..11 的原样。失败说明表还挂在位号上，用户把"
            + "手柄换一个口就要重调十二格。")
    void tableFollowsThePad() {
        long s = SEED;
        for (int n = 0; n < SAMPLES; n++) {
            s = s * 6364136223846793005L + 1442695040888963407L;
            String table = table(s);
            int from = (int) ((s >>> 33) % SLOTS);
            int to = (from + 1 + (int) ((s >>> 43) % (SLOTS - 1))) % SLOTS;
            String id = "hw:" + n;
            cfg.bind(id, "Pad " + n, from + 1);
            cfg.setMap(from, table);
            assertEquals(table, cfg.map(from),
                    "seed " + SEED + " sample " + n + ": the table did not land on P" + (from + 1));
            cfg.bind(id, "Pad " + n, to + 1);
            assertEquals(table, cfg.map(to),
                    "seed " + SEED + " sample " + n + ": table lost when the pad moved P"
                            + (from + 1) + " -> P" + (to + 1));
            assertEquals(KeyMap.IDENTITY, cfg.map(from),
                    "seed " + SEED + " sample " + n + ": P" + (from + 1) + " still reads the moved"
                            + " pad's table, so the next pad there shows a row nobody set");
        }
    }

    @Test
    @DisplayName("两块手柄各存各的表：写一块不动另一块")
    @Description("前置：两台手柄分别绑在 P1 和 P2，各带一张按种子生成的表。期望：反复给其中一台"
            + "改表，另一台读到的永远是它自己那张。失败说明表存错了地方，一台手柄的映射会"
            + "盖掉另一台。")
    void padsKeepTheirOwnTables() {
        long s = SEED ^ 0x9E3779B97F4A7C15L;
        cfg.bind("hw:a", "Pad A", 1);
        cfg.bind("hw:b", "Pad B", 2);
        String tableB = table(s);
        cfg.setMap(1, tableB);
        for (int n = 0; n < SAMPLES; n++) {
            s = s * 6364136223846793005L + 1442695040888963407L;
            cfg.setMap(0, table(s));
            assertEquals(tableB, cfg.map(1),
                    "seed " + SEED + " sample " + n + ": Pad B's table changed when Pad A's did");
        }
    }

    /** Twelve targets in 0..11, repeats allowed, taken from the generator's own bits. */
    private static String table(long s) {
        StringBuilder out = new StringBuilder();
        for (int cell = 0; cell < 12; cell++) {
            if (cell > 0) out.append(',');
            out.append((int) ((s >>> (cell * 4 + 8)) % 12));
        }
        return out.toString();
    }
}
