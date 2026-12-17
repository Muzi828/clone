package com.clonebox.runtimeprobe;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.util.Log;

/** Private service. Send only a process identifier and self-test status. */
public final class WorkerService extends Service {
    private boolean started;
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        started=startId>0;
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) {
        RuntimeApp app=(RuntimeApp)getApplication();
        Log.i(RuntimeApp.TAG,"test service bound");
        return new Messenger(new Handler(getMainLooper(),msg->{
            if (msg.what!=1 || msg.replyTo==null) return false;
            Message answer=Message.obtain(null,2,android.os.Process.myPid(),app.page);
            answer.getData().putBoolean("started",started);
            try { msg.replyTo.send(answer); }
            catch(RemoteException ignored) { Log.w(RuntimeApp.TAG,"test activity closed"); }
            return true;
        })).getBinder();
    }
}
