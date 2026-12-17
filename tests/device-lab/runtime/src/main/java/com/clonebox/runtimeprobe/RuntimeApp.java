package com.clonebox.runtimeprobe;

import android.app.Application;
import android.util.Log;

public final class RuntimeApp extends Application {
    static final String TAG="CloneBoxTest";
    static native int pageSize();
    int page;
    boolean correctLoader;
    @Override public void onCreate() {
        super.onCreate();
        ClassLoader loader=getClassLoader();
        try {
            correctLoader=Thread.currentThread().getContextClassLoader()
                    .loadClass(getClass().getName())==getClass() && loader==getClass().getClassLoader();
        } catch (ClassNotFoundException | RuntimeException ignored) { correctLoader=false; }
        try {
            System.loadLibrary("lifecycle_probe");
            page=pageSize();
        } catch (LinkageError error) { Log.e(TAG,"native failure "+error.getClass().getSimpleName()); }
        Log.i(TAG,"application created loader="+correctLoader+" nativePage="+page);
    }
}
