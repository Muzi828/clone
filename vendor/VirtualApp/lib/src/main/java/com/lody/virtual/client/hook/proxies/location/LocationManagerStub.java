// CloneBox modification notice: this file differs from the pinned upstream; see THIRD_PARTY.md and repository history.
package com.lody.virtual.client.hook.proxies.location;

import android.content.Context;
import android.os.Build;

import com.lody.virtual.client.hook.base.BinderInvocationProxy;
import com.lody.virtual.client.hook.base.Inject;
import com.lody.virtual.client.hook.base.ReplaceLastPkgMethodProxy;
import com.lody.virtual.client.hook.base.StaticMethodProxy;

import java.lang.reflect.Method;

import mirror.android.location.ILocationManager;

/**
 * @author Lody
 * @see android.location.LocationManager
 */
@Inject(MethodProxies.class)
public class LocationManagerStub extends BinderInvocationProxy {
    public LocationManagerStub() {
        super(ILocationManager.Stub.asInterface, Context.LOCATION_SERVICE);
    }

    @Override
    public void inject() throws Throwable {
        super.inject();
        if (Build.VERSION.SDK_INT >= 31) {
            Object manager = getContext().getSystemService(Context.LOCATION_SERVICE);
            java.lang.reflect.Field service = android.location.LocationManager.class.getDeclaredField("mService");
            service.setAccessible(true);
            service.set(manager, getInvocationStub().getProxyInterface());
        }
    }

    @Override
    protected void onBindMethods() {
        // Only guest processes install this stub. Cover the platform's actual interface
        // so an unsupported operation cannot silently use the host's location grant.
        for (Method method : ILocationManager.TYPE.getMethods()) {
            String name = method.getName();
            if ("asBinder".equals(name) || getInvocationStub().getMethodProxy(name) != null) continue;
            if (name.contains("TestProvider") || name.startsWith("inject") || name.startsWith("set")) {
                addMethodProxy(new StaticMethodProxy(name) {
                    @Override public Object call(Object who, Method method, Object... args) {
                        throw new SecurityException("A clone cannot change system location settings or providers");
                    }
                });
            } else if (Build.VERSION.SDK_INT >= 31) {
                addMethodProxy(new ModernLocationBridge(name));
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            return;
        }
        super.onBindMethods();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("addGpsMeasurementsListener", true));
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("addGpsNavigationMessageListener", true));
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("removeGpsMeasurementListener", 0));
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("removeGpsNavigationMessageListener", 0));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("requestGeofence", 0));
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("removeGeofence", 0));
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.JELLY_BEAN) {
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("addProximityAlert", 0));
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("addNmeaListener", 0));
            addMethodProxy(new FakeReplaceLastPkgMethodProxy("removeNmeaListener", 0));
        }
    }

    private static class FakeReplaceLastPkgMethodProxy extends ReplaceLastPkgMethodProxy {
        private Object mDefValue;

        private FakeReplaceLastPkgMethodProxy(String name, Object def) {
            super(name);
            mDefValue = def;
        }

        @Override
        public Object call(Object who, Method method, Object... args) throws Throwable {
            if (isFakeLocationEnable()) {
                return mDefValue;
            }
            if (isAppProcess()) return MethodProxies.emptyResult(method);
            return super.call(who, method, args);
        }
    }
}
