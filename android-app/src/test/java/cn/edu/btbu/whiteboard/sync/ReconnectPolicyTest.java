package cn.edu.btbu.whiteboard.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

/** 张19 · 退避策略测试：指数增长、封顶、抖动范围、可复现。 */
public class ReconnectPolicyTest {

    @Test
    public void delayGrowsExponentiallyUntilCapped() {
        ReconnectPolicy policy = new ReconnectPolicy(1_000L, 30_000L, 0, new Random(1));

        assertEquals(1_000L, policy.delayFor(0));
        assertEquals(2_000L, policy.delayFor(1));
        assertEquals(4_000L, policy.delayFor(2));
        assertEquals(8_000L, policy.delayFor(3));
        assertEquals(16_000L, policy.delayFor(4));
        assertEquals("超过上限后应封顶", 30_000L, policy.delayFor(5));
        assertEquals("很大次数也不能溢出", 30_000L, policy.delayFor(100));
    }

    @Test
    public void jitterStaysWithinBounds() {
        ReconnectPolicy policy = new ReconnectPolicy(1_000L, 30_000L, 0.2, new Random(42));

        for (int attempt = 0; attempt < 50; attempt++) {
            long delay = policy.delayFor(attempt);
            assertTrue("退避不能为负", delay >= 0);
            assertTrue("退避不能超过上限", delay <= 30_000L);
        }
    }

    @Test
    public void sameSeedProducesSameSequence() {
        ReconnectPolicy first = new ReconnectPolicy(1_000L, 30_000L, 0.2, new Random(7));
        ReconnectPolicy second = new ReconnectPolicy(1_000L, 30_000L, 0.2, new Random(7));

        for (int attempt = 0; attempt < 10; attempt++) {
            assertEquals(first.delayFor(attempt), second.delayFor(attempt));
        }
    }

    @Test
    public void rejectsInvalidConfiguration() {
        try {
            new ReconnectPolicy(0, 30_000L, 0.2, new Random(1));
            throw new AssertionError("初始退避 0 应被拒绝");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            new ReconnectPolicy(5_000L, 1_000L, 0.2, new Random(1));
            throw new AssertionError("上限小于初始值应被拒绝");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            new ReconnectPolicy(1_000L, 2_000L, 1.5, new Random(1));
            throw new AssertionError("抖动比例越界应被拒绝");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
