package cn.edu.btbu.whiteboard.sync;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

/**
 * 张18 · 网络监听：默认网络可用/丢失时通知会话，离开房间时撤销监听。
 *
 * <p>用 {@code registerDefaultNetworkCallback}（API 24+，与 minSdk 24 一致），
 * 并要求网络具备 {@code NET_CAPABILITY_INTERNET} 才回调“可用”——
 * 连上 Wi-Fi 但没网的情况不应该触发重连风暴。</p>
 *
 * <p>用法：进房时 {@link #start(Listener)}，离开房间（或页面销毁）时 {@link #stop()}。
 * 回调在主线程。</p>
 *
 * <p><b>需要权限</b>：{@code android.permission.ACCESS_NETWORK_STATE}
 * （已在 AndroidManifest 里声明）。</p>
 */
public final class NetworkMonitor {

    /** 网络状态回调。 */
    public interface Listener {

        /** 有可用网络（可尝试立即重连，跳过退避等待）。 */
        void onNetworkAvailable();

        /** 默认网络丢失（会话应进入重连等待）。 */
        void onNetworkLost();
    }

    private final ConnectivityManager connectivityManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ConnectivityManager.NetworkCallback callback;

    public NetworkMonitor(Context context) {
        this.connectivityManager = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    /** 当前是否已有可用默认网络。 */
    public boolean isOnline() {
        if (connectivityManager == null) {
            return false;
        }
        Network network = connectivityManager.getActiveNetwork();
        if (network == null) {
            return false;
        }
        NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
        return capabilities != null
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /** 开始监听；重复调用会先撤销旧的。 */
    public void start(Listener listener) {
        if (connectivityManager == null || listener == null) {
            return;
        }
        stop();
        NetworkRequest request = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                mainHandler.post(listener::onNetworkAvailable);
            }

            @Override
            public void onLost(Network network) {
                mainHandler.post(listener::onNetworkLost);
            }
        };
        connectivityManager.registerNetworkCallback(request, callback);
    }

    /** 撤销监听；离开房间时必须调用，否则回调会打到已关闭的会话上。 */
    public void stop() {
        if (callback == null || connectivityManager == null) {
            return;
        }
        try {
            connectivityManager.unregisterNetworkCallback(callback);
        } catch (IllegalArgumentException alreadyGone) {
            // 已经被系统注销，忽略。
        } finally {
            callback = null;
        }
    }
}
