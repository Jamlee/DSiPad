package com.jamlee.adbkeep;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What the app decides, given the only two things it can observe. */
class AdbStateTest {

    @Test
    @DisplayName("端口有人应答时什么都不做，哪怕 property 已经不对")
    void listeningWinsOverProperty() {
        AdbState.Mode mode = AdbState.read("", true, AdbState.PORT);
        assertEquals(AdbState.Mode.LISTENING, mode);
        assertEquals(AdbState.Action.NONE, AdbState.next(mode, true));
    }

    @Test
    @DisplayName("property 是 5555 但没人应答：有授权就重启 adbd")
    void propertyReadyWithGrantRestarts() {
        AdbState.Mode mode = AdbState.read("5555", false, AdbState.PORT);
        assertEquals(AdbState.Mode.PROP_READY, mode);
        assertEquals(AdbState.Action.RESTART, AdbState.next(mode, true));
    }

    @Test
    @DisplayName("property 是 5555 但没授权：先说缺一次 pm grant，不假装重启")
    void propertyReadyWithoutGrantAsksForIt() {
        assertEquals(AdbState.Action.NEED_GRANT,
                AdbState.next(AdbState.Mode.PROP_READY, false));
    }

    @Test
    @DisplayName("property 空着时不去重启：重启只会让 adbd 回到不监听，还要丢一次连接")
    void emptyPropertyIsHostOnly() {
        AdbState.Mode mode = AdbState.read("", false, AdbState.PORT);
        assertEquals(AdbState.Mode.HOST_ONLY, mode);
        assertEquals(AdbState.Action.NONE, AdbState.next(mode, true));
    }

    @Test
    @DisplayName("property 指着别的端口也算 HOST_ONLY：不是 5555 就不是这台机器要的状态")
    void otherPortIsHostOnly() {
        assertEquals(AdbState.Mode.HOST_ONLY, AdbState.read("5556", false, AdbState.PORT));
    }
}