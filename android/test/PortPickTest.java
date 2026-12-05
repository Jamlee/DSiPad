import com.jamlee.ds4ipad.core.PortPick;

import io.qameta.allure.Description;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 新设备落哪个端口。单元测试，规模 small。
 *
 * 守的是「Xbox 插上了，界面却没这张卡」：屏幕手柄占着 P2 时，Xbox 又被分到 P2，
 * 两张卡并成一张，总线数据照样在发，界面上就是没有。
 */
@DisplayName("端口分配")
@Epic("输入")
@Feature("端口分配")
class PortPickTest {

    @Test
    @DisplayName("有空位就落在空位，不碰别人名下的端口")
    @Description("P1 实体、P2 屏幕手柄，新插的 Xbox 必须去 P3，不能挤 P2。")
    void skipsOwnedPorts() {
        boolean[] used = {true, true, false, false};
        String[] own = {"phys:hw:11", "virt", "", ""};
        assertEquals(2, PortPick.pick(used, own, "phys:12"), "应落在 P3（下标 2）");
    }

    @Test
    @DisplayName("自己名下的端口优先于别人的空位之外")
    @Description("拔插之后这台手柄回到原位上，卡片不会跳位。")
    void keepsItsOwnPort() {
        boolean[] used = {false, true, false, false};
        String[] own = {"phys:12", "virt", "", ""};
        assertEquals(0, PortPick.pick(used, own, "phys:12"), "P1 本来就是它的，应回 P1");
    }

    @Test
    @DisplayName("端口全被认领时兜底第一个空位")
    @Description("宁可挤一个位号，也不能让手柄完全消失——总线还在发它的包。")
    void fallsBackToFirstFree() {
        boolean[] used = {false, false, true, true};
        String[] own = {"virt", "phys:hw:11", "phys:12", "phys:13"};
        assertEquals(0, PortPick.pick(used, own, "phys:14"), "应兜底 P1");
    }

    @Test
    @DisplayName("四个都占满返回 -1")
    @Description("超过四支手柄不接；调用方拿到 -1 就放弃，不能写越界。")
    void full() {
        boolean[] used = {true, true, true, true};
        String[] own = {"phys:a", "phys:b", "phys:c", "phys:d"};
        assertEquals(-1, PortPick.pick(used, own, "phys:e"));
    }
}
