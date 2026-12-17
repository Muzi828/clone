package com.clonebox.runtimeprobe;

import android.app.Activity;
import android.content.*;
import android.os.*;
import android.util.Log;
import android.widget.TextView;

public final class RuntimeActivity extends Activity {
    private static final int DETAIL=23;
    TextView result;
    boolean bound,responded,receivedResult,validResult;
    private void report(String value) {
        result.append(value+"\n");
        Log.i(RuntimeApp.TAG,value);
    }
    final ServiceConnection link=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name,IBinder binder) {
            Message request=Message.obtain(null,1);
            request.replyTo=new Messenger(new Handler(getMainLooper(),answer->{
                if (answer.what!=2 || isDestroyed() || isFinishing() || responded) return false;
                responded=true;
                boolean separate=answer.arg1>0 && answer.arg1!=android.os.Process.myPid();
                report("独立服务进程 "+separate+" · 内存页 "+answer.arg2);
                report("收到启动请求 "+answer.getData().getBoolean("started"));
                openDetail();
                return true;
            }));
            try { new Messenger(binder).send(request); }
            catch (RemoteException e) { report("服务不可达"); }
        }
        @Override public void onServiceDisconnected(ComponentName name) { report("服务已断开"); }
    };
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        result=new TextView(this);
        result.setTextSize(18);
        result.setPadding(64,148,64,64);
        setContentView(result);
        RuntimeApp app=(RuntimeApp)getApplication();
        report("主进程 · 类加载 "+app.correctLoader+" · 内存页 "+app.page);
        try {
            report("启动服务 "+(startService(new Intent(this,WorkerService.class))!=null));
            bound=bindService(new Intent(this,WorkerService.class),link,BIND_AUTO_CREATE);
            report("请求服务 "+bound);
        } catch(RuntimeException e) {
            report("无法绑定 "+e.getClass().getSimpleName());
            Log.e(RuntimeApp.TAG,"local sample service exception",e);
        }
        result.postDelayed(()->{if (!isDestroyed() && !responded) report("服务超时");},4500);
    }
    private void openDetail() {
        try {
            startActivityForResult(new Intent(this,DetailActivity.class).putExtra("sourceTask",getTaskId()),DETAIL);
            result.postDelayed(()->{
                if (!isDestroyed() && !receivedResult) report("navigation timeout");
            },5000);
        } catch (RuntimeException error) {
            report("navigation failed "+error.getClass().getSimpleName());
        }
    }
    @Override protected void onActivityResult(int request,int code,Intent data) {
        super.onActivityResult(request,code,data);
        if (request!=DETAIL) return;
        receivedResult=true;
        validResult=code==RESULT_OK && data!=null && getTaskId()>=0
                && data.getIntExtra("detailTask",-1)==getTaskId();
        report("navigation result="+validResult);
    }
    @Override protected void onResume() {
        super.onResume();
        if (receivedResult) report("navigation returned="+validResult);
    }
    @Override protected void onDestroy() {
        if (bound) unbindService(link);
        stopService(new Intent(this,WorkerService.class));
        super.onDestroy();
    }
}
