package cn.edu.btbu.whiteboard.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class NetworkMonitorTest {
    @Test public void detachingOldSessionPreservesNewSession() {
        List<Runnable> callbacks = new ArrayList<>();
        NetworkMonitor monitor = new NetworkMonitor(callback -> {
            callbacks.add(callback);
            return () -> callbacks.remove(callback);
        });
        AtomicInteger old = new AtomicInteger(), current = new AtomicInteger();
        Runnable detachOld = monitor.subscribe(old::incrementAndGet);
        Runnable queued = callbacks.get(0);
        Runnable detachCurrent = monitor.subscribe(current::incrementAndGet);
        detachOld.run();
        detachOld.run();
        queued.run();
        callbacks.forEach(Runnable::run);
        assertEquals(0, old.get());
        assertEquals(1, current.get());
        detachCurrent.run();
        assertEquals(0, callbacks.size());
    }
}
