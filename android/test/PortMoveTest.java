import com.jamlee.ds4ipad.core.PortMove;
import com.jamlee.ds4ipad.core.SlotPort;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 换位之后要放开哪个旧位号。单元测试，规模 small。
 *
 * 守的是「iPad 上同一个格子里两个未接」：iPad 一个位号就是一只手柄，位号挪了而旧的不退场，
 * 就留一只永远不走的幽灵（P1 尤其常驻，watchdog 都不回收它）。
 */
@DisplayName("放号")
@Epic("单元 · 纯计算（small）")
@Feature("端口分配")
class PortMoveTest {

    @Test
    @DisplayName("第一次发包：没有旧位号可放")
    @Description("刚插上还没发过包，last 是 -1。这时不能凭空放掉一个位号，会把别人的槽踢掉。")
    void firstSendReleasesNothing() {
        assertEquals(PortMove.NONE, PortMove.release(-1, 2), "没发过就不该放");
    }

    @Test
    @DisplayName("从 P1 挪到 P3：放掉 P1")
    @Description("用户在面板里把这一路指到 P3。旧位号 P1 必须在同一轮里被放掉，否则 iPad 上留幽灵。")
    void movingReleasesTheOldPort() {
        assertEquals(0, PortMove.release(0, 2), "旧位号 0 要放掉");
    }

    @Test
    @DisplayName("位号没变：一个字都不用说")
    @Description("每一帧都发一句 GONE 会把 iPad 上刚建好的手柄反复拆掉，手柄会一直闪。")
    void samePortReleasesNothing() {
        assertEquals(PortMove.NONE, PortMove.release(2, 2), "没换就别说");
    }

    @Test
    @DisplayName("置成 P空：也要放掉原来那一号")
    @Description("P空 的意思是这一位不往 iPad 推。手上那只手柄必须从 iPad 上退场，不能只是不再发包。")
    void mutingReleasesThePort() {
        assertEquals(3, PortMove.release(3, SlotPort.MUTED), "置空等于放号");
    }
}