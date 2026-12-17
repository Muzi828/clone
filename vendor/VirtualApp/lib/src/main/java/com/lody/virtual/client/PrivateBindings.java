// CloneBox: ordinary in-app bindings, never a platform service or a foreground service.
package com.lody.virtual.client;

import android.app.AppComponentFactory;
import android.app.Application;
import android.app.Service;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.util.Log;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.utils.ComponentUtils;
import java.util.HashMap;
import java.util.Map;
import mirror.android.app.LoadedApk;

/** Run unprivileged same-application components on the assigned process's main looper. */
public final class PrivateBindings {
    public static final int BIND=1, REBIND=2, UNBIND=3, DESTROY=4, START=5;
    private final Map<IBinder, Service> services=new HashMap<>();

    public static boolean supported(ServiceInfo info) {
        return android.os.Build.VERSION.SDK_INT >= 36 && info != null && info.enabled
                && info.permission == null
                && (info.flags & (ServiceInfo.FLAG_ISOLATED_PROCESS | ServiceInfo.FLAG_EXTERNAL_SERVICE)) == 0
                && info.getForegroundServiceType() == 0;
    }

    void schedule(VClientImpl client, int command, IBinder token, ServiceInfo info, Intent request, int startId) {
        if (!supported(info) || token == null || (request == null && command != DESTROY)) {
            throw new IllegalArgumentException("Unsupported binding");
        }
        VirtualRuntime.getUIHandler().post(() -> dispatch(client, command, token, info, request, startId));
    }

    private void dispatch(VClientImpl client, int command, IBinder token, ServiceInfo info, Intent request, int startId) {
        try {
            if (!info.packageName.equals(client.getCurrentPackage())) {
                throw new SecurityException("Service belongs to another space");
            }
            Service service=services.get(token);
            if (command==DESTROY) {
                if (services.remove(token)!=null) service.onDestroy();
                return;
            }
            if (!ComponentUtils.toComponentName(info).equals(request.getComponent())) {
                throw new SecurityException("Service and request do not match");
            }
            if (!client.isBound()) {
                if (command!=BIND && command!=START) return;
                client.bindApplication(info.packageName,ComponentUtils.getProcessName(info));
            }
            Application app=client.getCurrentApplication();
            if (app==null || !ComponentUtils.getProcessName(info).equals(VirtualRuntime.getProcessName())) {
                throw new IllegalStateException("Incorrect service process");
            }
            request.setExtrasClassLoader(app.getClassLoader());
            if (command==BIND || command==START) {
                if (service==null) {
                    service=create(client,token,info,request,app);
                    services.put(token,service);
                }
                if (command==START) {
                    service.onStartCommand(request,0,startId);
                } else {
                    IBinder endpoint=service.onBind(request);
                    VActivityManager.get().publishService(token,request,endpoint);
                }
            } else if (command==REBIND && service!=null) {
                service.onRebind(request);
            } else if (command==UNBIND && service!=null) {
                VActivityManager.get().unbindFinished(token,request,service.onUnbind(request));
            }
        } catch (Exception | LinkageError error) {
            if (com.lody.virtual.BuildConfig.DEBUG) {
                Log.e("CloneBoxTest","private binding "+command+" "+error.getClass().getSimpleName());
            }
            if (command==BIND) {
                try { VActivityManager.get().publishService(token,request,null); }
                catch (RuntimeException ignored) { /* The connection may already be closed. */ }
            }
        }
    }

    private static Service create(VClientImpl client, IBinder token, ServiceInfo info, Intent request,
                                  Application app) throws Exception {
        Object factory=LoadedApk.mAppComponentFactory.get(client.getLoadedApk());
        AppComponentFactory creator=factory instanceof AppComponentFactory
                ? (AppComponentFactory)factory : new AppComponentFactory();
        Service instance=creator.instantiateService(app.getClassLoader(),info.name,request);
        // The component lives entirely in the clone. It has no OS service token
        // or system activity manager. Fail the binding if attach isn't available.
        Service.class.getMethod("attach",Context.class,Class.forName("android.app.ActivityThread"),
                String.class,IBinder.class,Application.class,Object.class).invoke(instance,
                new ContextWrapper(app),VirtualCore.mainThread(),info.name,token,app,null);
        instance.onCreate();
        return instance;
    }
}
