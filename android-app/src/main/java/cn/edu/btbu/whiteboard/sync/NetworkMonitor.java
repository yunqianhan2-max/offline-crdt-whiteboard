package cn.edu.btbu.whiteboard.sync;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Delivers default-network recovery to each active room session on the main thread. */
public final class NetworkMonitor {
    interface Registrar {
        Runnable register(Runnable onAvailable);
    }

    private final Registrar registrar;

    public NetworkMonitor(Context context) {
        ConnectivityManager manager = context.getApplicationContext()
                .getSystemService(ConnectivityManager.class);
        Handler main = new Handler(Looper.getMainLooper());
        registrar = onAvailable -> {
            if (manager == null) return () -> {};
            ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    main.post(onAvailable);
                }
            };
            manager.registerDefaultNetworkCallback(callback);
            return () -> manager.unregisterNetworkCallback(callback);
        };
    }

    NetworkMonitor(Registrar registrar) {
        this.registrar = registrar;
    }

    /** Registers a session and returns its idempotent detach action. */
    public Runnable subscribe(Runnable listener) {
        Objects.requireNonNull(listener);
        AtomicBoolean active = new AtomicBoolean(true);
        Runnable detach = registrar.register(() -> {
            if (active.get()) listener.run();
        });
        return () -> {
            if (active.getAndSet(false)) detach.run();
        };
    }
}
