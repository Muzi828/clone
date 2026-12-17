package top.niunaijun.blackbox;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.os.IBinder;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;

import black.android.net.wifi.BRIWifiManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;

/** Keep network availability and Wi-Fi state, withhold identifying radio data.
 * The empty WifiInfo contains no real or invented access point identifiers. */
public final class GuestWifi extends BinderInvocationStub {
    private final IBinder wifi;
    public GuestWifi() { this(BRServiceManager.get().getService(Context.WIFI_SERVICE)); }
    private GuestWifi(IBinder wifi) { super(wifi); this.wifi = wifi; }

    @Override protected Object getWho() {
        return wifi == null ? null : BRIWifiManagerStub.get().asInterface(wifi);
    }

    @Override protected void inject(Object base, Object proxy) {
        replaceSystemService(Context.WIFI_SERVICE);
    }

    @Override public boolean isBadEnv() { return false; }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "getScanResults", "startScan", "getConnectionInfo" ->
                    LocationDiagnostics.observe(LocationDiagnostics.Source.WIFI);
        }
        if (GuestLocation.limitRadioLocation()) {
            switch (method.getName()) {
                case "getScanResults": return Collections.emptyList();
                case "startScan": return false;
                case "getConnectionInfo": return new WifiInfo.Builder().build();
            }
        }
        try { return method.invoke(getBase(), args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }
}
