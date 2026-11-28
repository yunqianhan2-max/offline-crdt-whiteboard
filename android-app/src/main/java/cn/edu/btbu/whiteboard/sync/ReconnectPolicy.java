package cn.edu.btbu.whiteboard.sync;

import java.util.Random;

/**
 * 张19 · 重连退避策略：指数退避 + 抖动 + 上限。
 *
 * <p>抖动的作用是避免两台设备断网后在同一毫秒一起重连（教室里常见）。
 * 退避序列例如：1s、2s、4s、8s、16s、30s、30s……（带 ±20% 抖动）。</p>
 *
 * <p>纯 Java、可注入随机源，便于测试与复现。</p>
 */
public final class ReconnectPolicy {

    private final long initialDelayMillis;
    private final long maxDelayMillis;
    private final double jitterRatio;
    private final Random random;

    public ReconnectPolicy(long initialDelayMillis, long maxDelayMillis, double jitterRatio, Random random) {
        if (initialDelayMillis <= 0) {
            throw new IllegalArgumentException("初始退避必须大于 0");
        }
        if (maxDelayMillis < initialDelayMillis) {
            throw new IllegalArgumentException("上限不能小于初始退避");
        }
        if (jitterRatio < 0 || jitterRatio > 1) {
            throw new IllegalArgumentException("抖动比例必须在 0–1 之间");
        }
        this.initialDelayMillis = initialDelayMillis;
        this.maxDelayMillis = maxDelayMillis;
        this.jitterRatio = jitterRatio;
        this.random = random;
    }

    /** 生产默认：1s 起、30s 封顶、±20% 抖动。 */
    public static ReconnectPolicy defaults() {
        return new ReconnectPolicy(1_000L, 30_000L, 0.2, new Random());
    }

    /** 第 {@code attempt} 次重连（从 0 起）应等待的毫秒数。 */
    public long delayFor(int attempt) {
        int safeAttempt = Math.max(0, Math.min(attempt, 20));
        long base = Math.min(maxDelayMillis, initialDelayMillis << safeAttempt);
        if (jitterRatio == 0) {
            return base;
        }
        double offset = base * jitterRatio * (random.nextDouble() * 2 - 1);
        return Math.max(0L, Math.min(maxDelayMillis, Math.round(base + offset)));
    }
}
