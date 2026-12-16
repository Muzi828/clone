package com.clonebox.app;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.UUID;
import java.util.concurrent.*;

/** One in-process job across screen rotations. No polling, background installs or automatic downloads. */
final class AppUpdate {
    enum State { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, SUBMITTING, CONFIRM, INSTALLING, RETRY, INSTALLED }
    private static final AppUpdate INSTANCE=new AppUpdate();
    static AppUpdate get(){return INSTANCE;}
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private Context app;
    private Runnable observer;
    private int job;
    private Future<?> running;
    private Intent confirm;
    private String currentToken;
    State state=State.IDLE;
    ReleaseFeed.Release release;
    int percent=-1;
    String message="";
    private AppUpdate(){}

    static String versionName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName; }
        catch (PackageManager.NameNotFoundException e) { return "未知"; }
    }
    void attach(Activity screen,Runnable onChange) {
        app=screen.getApplicationContext(); observer=onChange;
        if (state==State.IDLE) check(); else notifyChange();
    }
    void detach(Runnable onChange) { if(observer==onChange) observer=null; }
    private void notifyChange() { if(observer!=null) observer.run(); }
    private void show(State next,String info) { state=next; message=info; notifyChange(); }
    private void post(int id, Runnable update) { main.post(()->{ if(job==id) update.run(); }); }

    void check() {
        if(state==State.DOWNLOADING || state==State.CHECKING || state==State.SUBMITTING) return;
        int id=++job;
        release=null; percent=-1;
        show(State.CHECKING,"正在查询发布版本，请稍候。");
        running=io.submit(()->{
            try {
                PackageInfo local=UpdatePackage.current(app);
                SharedPreferences prefs=app.getSharedPreferences(UpdatePackage.PREFS,Context.MODE_PRIVATE);
                long target=prefs.getLong("target",0);
                if(target>0 && local.getLongVersionCode()>=target) {
                    prefs.edit().clear().apply(); UpdatePackage.cached(app).delete();
                }
                ReleaseFeed.Release remote=ReleaseFeed.latest();
                UpdateChecks.source(remote.versionName,remote.apkUrl);
                if(remote.versionCode<=local.getLongVersionCode()){
                    UpdatePackage.cached(app).delete();
                    post(id,()->show(State.CURRENT,"当前设备已安装最新可用版本。")); return;
                }
                if(remote.size>UpdateChecks.MAX_BYTES) throw new IOException("安装包超过下载大小限制");
                boolean ready=UpdatePackage.validCache(app,remote);
                post(id,()->{ release=remote;
                    if(ready) show(State.READY,"安装包已下载并通过校验。");
                    else show(State.AVAILABLE,"可在本机下载新版，安装前会再次核验签名。");
                });
            } catch(Exception e) { post(id,()->show(State.RETRY,failure(e))); }
        });
    }
    void download() {
        if(state!=State.AVAILABLE || release==null) return;
        int id=++job; ReleaseFeed.Release r=release; percent=-1;
        show(State.DOWNLOADING,"正在下载，请保持网络连接。");
        running=io.submit(()->{
            try {
                UpdatePackage.download(app,r,value->post(id,()->{ percent=value; notifyChange(); }));
                post(id,()->show(State.READY,"文件完整，签名与当前应用一致。安装时应用会关闭，请先保存工作。"));
            } catch(Exception e) { post(id,()->show(State.AVAILABLE,failure(e))); }
        });
    }
    void cancel() {
        if (state!=State.DOWNLOADING && state!=State.CHECKING) return;
        ++job; if(running!=null) running.cancel(true);
        show(release==null?State.RETRY:State.AVAILABLE,"已取消，可随时重试。");
    }
    void leave() {
        if(state==State.CHECKING || state==State.DOWNLOADING) cancel();
        if(state!=State.SUBMITTING && state!=State.CONFIRM && state!=State.INSTALLING) state=State.IDLE;
    }
    void install() {
        if(state!=State.READY || release==null) return;
        int id=++job; ReleaseFeed.Release r=release;
        String token=UUID.randomUUID().toString();
        currentToken=token;
        show(State.SUBMITTING,"正在校验安装文件并准备系统安装界面。");
        running=io.submit(()->{
            try {
                UpdatePackage.install(app,r,token);
                main.postDelayed(()->{
                    if (id==job && state==State.SUBMITTING) retry("系统安装界面未响应，请重试。");
                },30000);
            } catch (Exception error) {
                post(id,()->{
                    if (UpdatePackage.cached(app).isFile()) retry("安装准备失败。请检查安装权限和存储空间，或重新检查更新。");
                    else show(State.RETRY,"安装包已失效，请重新检查更新。");
                });
            }
        });
    }
    void retry(String info) { confirm=null; show(release==null?State.IDLE:State.READY,info); }
    Intent takeConfirmation() {
        if(state!=State.CONFIRM || confirm==null) return null;
        Intent prompt=confirm; confirm=null;
        show(State.INSTALLING,"请在系统界面确认更新。若未出现安装界面，可重新尝试。");
        return prompt;
    }
    void result(Context context,String token,int status,Intent prompt) {
        if(!token.equals(currentToken)) return;
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION && prompt!=null) {
            confirm=prompt; show(State.CONFIRM,"等待确认安装。"); return;
        }
        if (status==PackageInstaller.STATUS_SUCCESS) {
            UpdatePackage.cached(context).delete();
            show(State.INSTALLED,"请重新打开应用以使用新版本。");
        } else if(status==PackageInstaller.STATUS_FAILURE_ABORTED) retry("已取消安装，下载的安装包已保留。");
        else if(status==PackageInstaller.STATUS_FAILURE_STORAGE) retry("存储空间不足，请清理后重试。");
        else if(status==PackageInstaller.STATUS_FAILURE_BLOCKED) retry("系统阻止了安装，请检查本应用的安装权限。");
        else retry("系统未能完成安装（"+status+"），可以重新检查更新。");
    }
    private static String failure(Exception e) {
        if(e instanceof SocketTimeoutException) return "连接超时，请检查网络后重试。";
        if(e instanceof UnknownHostException || e instanceof ConnectException) return "无法连接更新服务，请检查网络或稍后重试。";
        String message=e.getMessage();
        if(e instanceof IOException && message!=null && message.length()<125 && !message.contains("://")
                && message.matches(".*[\\u4e00-\\u9fff].*")) return message;
        return "暂时无法获取更新，请检查网络或稍后重试。";
    }
}
