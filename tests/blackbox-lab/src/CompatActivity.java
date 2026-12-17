package top.niunaijun.blackbox;

import android.app.Activity;
import android.content.ContentProviderClient;
import android.graphics.Color;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;
import top.niunaijun.blackbox.proxy.ProxyManifest;

/** A foreground request by the signed host. Only the one-use binder crosses the task boundary. */
public final class CompatActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.setStatusBarContrastEnforced(false);
        window.setNavigationBarContrastEnforced(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setNavigationBarDividerColor(Color.TRANSPARENT);
        window.getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        Bundle extras = getIntent().getExtras();
        IBinder channel = extras == null ? null : extras.getBinder("request");
        if (channel == null || state != null) {
            finish();
            return;
        }
        new Thread(() -> handle(channel), "clone-request").start();
    }

    private void handle(IBinder channel) {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            if (!channel.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)) throw new RemoteException();
            reply.readException();
            Bundle args = reply.readBundle(getClassLoader());
            // A cached manager Binder can outlive the server's active lifetime. Acquire
            // its private Android provider for this request, including the UI handoff,
            // so Android can resume the server before we use its package manager.
            ContentProviderClient server = getContentResolver()
                    .acquireUnstableContentProviderClient(ProxyManifest.getBindProvider());
            if (server == null) {
                runOnUiThread(() -> complete(channel, null, CompatControl.error("无法连接兼容引擎，请重试。")));
                return;
            }
            try {
                Bundle result = CompatControl.request(getApplicationContext(), args);
                runOnUiThread(() -> {
                    try { complete(channel, args, result); }
                    finally { server.close(); }
                });
            } catch (RuntimeException | Error failure) {
                server.close();
                throw failure;
            }
        } catch (RuntimeException | RemoteException failed) {
            runOnUiThread(() -> complete(channel, null, CompatControl.error("分身请求已失效，请重试。")));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void complete(IBinder channel, Bundle request, Bundle result) {
        if (isFinishing() || isDestroyed()) return;
        try {
            if (result.getBoolean("ok") && result.containsKey("settingsUser")) {
                startActivity(AccessActivity.intent(request.getString("package"), result.getInt("settingsUser"), 0));
            } else if (result.getBoolean("ok") && result.containsKey("user")) {
                if (!BlackBoxCore.get().launchApk(request.getString("package"), result.getInt("user"))) {
                    result = CompatControl.error("无法找到这个分身可用的启动页。");
                }
            }
        } catch (RuntimeException failed) {
            result = CompatControl.error("分身未能启动，请返回分身空间重试。");
        }
        if (!result.getBoolean("ok")) {
            Toast.makeText(this, result.getString("error"), Toast.LENGTH_LONG).show();
        }
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            result.remove("user");
            result.remove("settingsUser");
            data.writeBundle(result);
            if (channel.transact(IBinder.FIRST_CALL_TRANSACTION + 1, data, reply, 0)) reply.readException();
        } catch (RemoteException | RuntimeException callerGone) {
            // The launching activity may already be gone. Never reopen the original app.
        } finally {
            data.recycle();
            reply.recycle();
            finish();
        }
    }
}
