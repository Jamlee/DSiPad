import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jamlee.ds4ipad.core.Route;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 没绑 iPad 时一个包都不能发。
 *
 * 这条规矩的现场表现很难查：别人的 iPad 上凭空动一下、路由器上多一串认领不了的 UDP，
 * 而手机界面上一切正常。三个条件各成一格，外加「重设之后」那一格——它是真出过事的那个。
 */
@DisplayName("发包闸门")
@Epic("单元 · 纯计算（small）")
@Feature("iPad packets")
class RouteTest {

    @Test
    @DisplayName("socket、地址、认下的这台都在，才放行")
    @Description("绑好之后每帧都要发得出去；这一格是其余几格的对照，避免把闸门写成永远关闭。")
    void 都就绪才放行() {
        assertTrue(Route.bound(true, true, true));
    }

    @Test
    @DisplayName("还没绑地址，一个包都不发")
    @Description("刚装完、还在扫描、或者手填的地址没走到 WHOAMI 应答，都属于这一格。"
            + "它一破，发包就会发到上次残留的地址上去。")
    void 没地址不发() {
        assertFalse(Route.bound(true, false, true));
    }

    @Test
    @DisplayName("socket 还没建好，一个包都不发")
    @Description("总线线程刚起来、或者端口改动后旧 socket 已关，这时地址可能还是旧的，必须先拦住。")
    void 没socket不发() {
        assertFalse(Route.bound(false, true, true));
    }

    @Test
    @DisplayName("按了重设，地址还在也不发")
    @Description("重设过去只清 iPad 名字、不清地址，闸门以为还指着那台，包继续往旧 IP 走——"
            + "表现是「重设了，别人家的 iPad 还在动」。")
    void 重设后不发() {
        assertFalse(Route.bound(true, true, false));
    }

    @Test
    @DisplayName("什么都没有，自然不发")
    @Description("冷启动的常态：还没扫到 iPad，也没有 socket。")
    void 都没有不发() {
        assertFalse(Route.bound(false, false, false));
    }
}
