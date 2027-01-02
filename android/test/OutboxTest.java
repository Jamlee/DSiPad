import com.jamlee.ds4ipad.core.Outbox;

import com.jamlee.ds4ipad.test.Description;
import com.jamlee.ds4ipad.test.Epic;
import com.jamlee.ds4ipad.test.Feature;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order datagrams leave in. Small, pure, no socket.
 *
 * <p>What this guards: on the phone every control datagram used to get a thread of its own, so a
 * GONE could overtake the frame of the card it deletes (the card comes back) and MODE could cross
 * the frame beside it (the iPad reads it as "pressed it, nothing happened"). The queue is the one
 * place that decides the order now, so its order is what a case has to hold.
 */
@DisplayName("出站队列的顺序")
@Epic("单元 · 纯计算（small）")
@Feature("非手柄报文的发送顺序")
class OutboxTest {

    @Test
    @DisplayName("两条报文按入队顺序出队")
    @Description("前提：先入队 MODE，再入队 GONE 2。期望：先读到 MODE，再读到 GONE 2。"
            + "失败会怎样：顺序由调度器决定，GONE 抢到前面，iPad 上那张卡删掉又被后面的帧画回来。")
    void orderIsEnqueueOrder() {
        Outbox q = new Outbox();
        q.add("MODE", 9000);
        q.add("GONE 2", 9000);
        assertEquals("MODE", q.peekMessage());
        q.remove();
        assertEquals("GONE 2", q.peekMessage());
    }

    @Test
    @DisplayName("每条报文带着自己的目的端口，不串")
    @Description("前提：一条发往数据口 9000，一条发往 App 口 9009。期望：读回的端口跟着各自的报文。"
            + "失败会怎样：THEME 发到守护进程口，iPad 界面永远收不到换肤，看着像同步坏了。")
    void eachEntryKeepsItsPort() {
        Outbox q = new Outbox();
        q.add("MODE", 9000);
        q.add("THEME dark", 9009);
        assertEquals(9000, q.peekPort());
        q.remove();
        assertEquals(9009, q.peekPort());
    }

    @Test
    @DisplayName("出队一条，长度减一；全出完就空")
    @Description("前提：入队三条，逐条出队。期望：长度 3、2、1、0，最后为空。"
            + "失败会怎样：长度不跟着减，总线会一直在「还有报文」里空转，或者反过来早停，报文留在队列里发不出去。")
    void sizeFollowsRemoval() {
        Outbox q = filled(3);
        assertEquals(3, q.size());
        q.remove();
        assertEquals(2, q.size());
        q.remove();
        assertEquals(1, q.size());
        q.remove();
        assertTrue(q.isEmpty());
    }

    @Test
    @DisplayName("队列满了丢最老的一条，最新的还在，并记下丢了多少")
    @Description("前提：连续入队 MAX+1 条。期望：长度停在 MAX，第一条已经不在，最后一条读得到，dropped 为 1。"
            + "失败会怎样：要么爆内存，要么把最新的状态丢掉——而最新的状态才是要发的那一条。")
    void fullQueueDropsTheOldest() {
        Outbox full = filled(Outbox.MAX + 1);
        assertEquals(Outbox.MAX, full.size());
        assertEquals("m1", full.peekMessage());
        assertEquals(1, full.dropped());
        Outbox last = filled(Outbox.MAX + 1);
        drain(last, Outbox.MAX - 1);
        assertEquals("m" + Outbox.MAX, last.peekMessage());
    }

    @Test
    @DisplayName("空队列读出来是空，不抛异常")
    @Description("前提：队列为空。期望：peekMessage 为 null、peekPort 为 0、remove 什么也不做。"
            + "失败会怎样：总线在开机第一拍就空指针死掉，之后所有手柄一起失灵。")
    void emptyQueueIsHarmless() {
        Outbox q = new Outbox();
        assertNull(q.peekMessage());
        assertEquals(0, q.peekPort());
        q.remove();
        assertTrue(q.isEmpty());
    }

    /* Setup helpers, so no case carries a loop of its own. */

    private static Outbox filled(int n) {
        Outbox q = new Outbox();
        for (int i = 0; i < n; i++) q.add("m" + i, 9000);
        return q;
    }

    private static void drain(Outbox q, int n) {
        for (int i = 0; i < n; i++) q.remove();
    }
}
