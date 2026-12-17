package com.clonebox.app;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Binder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import com.lody.virtual.client.core.VirtualCore;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** One launch request; Binder callbacks only update memory, and the host worker performs observation. */
final class LaunchMonitor extends VirtualCore.UiCallback {
    private static final String PREFS="launch_observation_v1";
    private static final AtomicLong REQUESTS=new AtomicLong();
    private static final Object RECORD_LOCK=new Object();
    private static volatile Record lastRecord;
    private static long latestRequest;
    // Identifiers are used only for in-memory callback matching, never in diagnostics or logs.
    private final String target;
    private final int user;
    private final long started=System.currentTimeMillis(), startedElapsed=SystemClock.elapsedRealtime(), request=REQUESTS.incrementAndGet();
    private final LaunchObservation observation=new LaunchObservation();
    private final CountDownLatch outcome=new CountDownLatch(1);
    private final AtomicBoolean awaiting=new AtomicBoolean();

    LaunchMonitor(CloneRecord record) { target=record.packageName; user=record.userId; }
    private boolean matches(String name,int userId) {
        return user==userId && target.equals(name) && Binder.getCallingUid()==Process.myUid()
                && Binder.getCallingPid()>0 && Binder.getCallingPid()!=Process.myPid();
    }
    @Override public void onAppStarting(String name,int userId) {
        if(matches(name,userId)) observation.starting(Binder.getCallingPid());
    }
    @Override public void onAppOpened(String name,int userId) {
        if(matches(name,userId) && observation.resumed(Binder.getCallingPid(),SystemClock.elapsedRealtime())) outcome.countDown();
    }
    @Override public void onOpenFailed(String name,int userId) {
        if(matches(name,userId) && observation.failed(Binder.getCallingPid())) outcome.countDown();
    }

    void await(Context context) {
        if(Looper.myLooper()==Looper.getMainLooper()) throw new IllegalStateException("启动观察必须在后台执行。");
        if(!awaiting.compareAndSet(false,true)) throw new IllegalStateException("该启动请求已经进行过观察。");
        Context app=context.getApplicationContext();
        if(app==null) app=context;
        long began=SystemClock.elapsedRealtime();
        observation.beginWait(began);
        int saved=LaunchObservation.WAITING;
        persist(app,new Record(saved,0,-1,0,0));
        try {
            while(true) {
                long now=SystemClock.elapsedRealtime();
                if(observation.hasResumed() || observation.waitingForExitReason()) Thread.sleep(observation.nextWait(now));
                else outcome.await(observation.nextWait(now),TimeUnit.MILLISECONDS);
                Probe probe=probe(app,observation.pid());
                LaunchObservation.Decision decision=observation.inspect(SystemClock.elapsedRealtime(),probe.historyReadable,
                        probe.liveConfirmed,probe.reason,probe.signal);
                if(decision.code!=saved || decision.terminal()) {
                    saved=decision.code;
                    persist(app,new Record(decision.code,observation.hasResumed()?1:0,decision.reason,decision.signal,
                            SystemClock.elapsedRealtime()-began));
                }
                if(!decision.terminal()) continue;
                if(decision.code==LaunchObservation.OBSERVED) return;
                throw new IllegalStateException(failureText(decision));
            }
        } catch(InterruptedException stop) {
            LaunchObservation.Decision decision=observation.interrupt();
            persist(app,new Record(decision.code,observation.hasResumed()?1:0,decision.reason,decision.signal,SystemClock.elapsedRealtime()-began));
            Thread.currentThread().interrupt();
            throw new IllegalStateException(decision.code==LaunchObservation.INTERRUPTED?"观察已中断，结果未确认。":failureText(decision));
        }
    }
    private static String failureText(LaunchObservation.Decision decision) {
        if(decision.code==LaunchObservation.EXIT_AFTER_RESUME || decision.code==LaunchObservation.EXIT_BEFORE_RESUME)
            return (decision.code==LaunchObservation.EXIT_AFTER_RESUME?"界面恢复后退出，":"界面恢复前退出，")
                    +LaunchObservation.exitCause(decision.reason,decision.signal)+"。已保留分身数据。";
        if(decision.code==LaunchObservation.CALLBACK_FAILED) return "收到启动失败回调。已保留分身数据。";
        if(decision.code==LaunchObservation.TIMED_OUT) return "等待 12 秒未收到界面恢复回调，请查看设备诊断。";
        return "界面曾恢复，进程状态未确认。请查看设备诊断。";
    }
    private static final class Probe {
        boolean historyReadable, liveConfirmed;
        int reason=-1, signal;
    }
    private Probe probe(Context app,int child) {
        Probe probe=new Probe();
        if(child<=0) return probe;
        ActivityManager manager;
        try { manager=app.getSystemService(ActivityManager.class); }
        catch(RuntimeException unavailable) { return probe; }
        if(manager==null) return probe;
        try {
            List<ApplicationExitInfo> rows=manager.getHistoricalProcessExitReasons(app.getPackageName(),child,8);
            if(rows!=null) {
                long latest=-1, now=System.currentTimeMillis();
                // A wall-clock adjustment makes timestamp correlation uncertain; never infer success from it.
                probe.historyReadable=Math.abs((now-started)-(SystemClock.elapsedRealtime()-startedElapsed))<=2000;
                for(ApplicationExitInfo row:rows) {
                    if(row==null || !LaunchObservation.exitMatches(child,row.getPid(),Process.myUid(),row.getRealUid(),
                            started,now,row.getTimestamp(),childProcess(app,row.getProcessName()))) continue;
                    if(row.getTimestamp()>latest || (row.getTimestamp()==latest && probe.reason==0 && row.getReason()>0)) {
                        latest=row.getTimestamp(); probe.reason=row.getReason(); probe.signal=row.getStatus();
                    }
                }
            }
        } catch(RuntimeException unavailable) { probe.historyReadable=false; }
        if(probe.reason>=0) return probe;
        // An empty exit list alone is not proof of survival: require a matching live child as well.
        try {
            List<ActivityManager.RunningAppProcessInfo> rows=manager.getRunningAppProcesses();
            if(rows!=null) for(ActivityManager.RunningAppProcessInfo row:rows) {
                if(row!=null && row.pid==child && row.uid==Process.myUid()
                        && row.importance!=ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE && childProcess(app,row.processName)) {
                    probe.liveConfirmed=true; break;
                }
            }
        } catch(RuntimeException unavailable) { /* No positive liveness evidence. */ }
        return probe;
    }
    private static boolean childProcess(Context app,String name) {
        if(name==null) return false;
        String prefix=app.getPackageName()+":p";
        if(!name.startsWith(prefix) || name.length()==prefix.length()) return false;
        for(int i=prefix.length();i<name.length();i++) if(name.charAt(i)<'0' || name.charAt(i)>'9') return false;
        return true;
    }

    private static final class Record {
        final int code, phase, reason, signal; final long elapsed;
        Record(int code,int phase,int reason,int signal,long elapsed) {
            this.code=code; this.phase=phase==1?1:0;
            this.reason=reason>=0 && reason<=100?reason:-1;
            this.signal=signal>=0 && signal<=127?signal:0;
            this.elapsed=Math.max(0,Math.min(60000,elapsed));
        }
        String text() { return LaunchObservation.summary(code,phase,reason,signal,elapsed); }
    }
    private void persist(Context app,Record record) {
        synchronized(RECORD_LOCK) {
            if(request<latestRequest) return;
            latestRequest=request; lastRecord=record;
            try {
                // Numeric, bounded data only; commit is confined to the existing host worker.
                app.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().clear()
                        .putInt("state",record.code).putInt("phase",record.phase).putInt("reason",record.reason)
                        .putInt("signal",record.signal).putLong("elapsed_ms",record.elapsed).commit();
            } catch(RuntimeException unavailable) { /* Observation remains valid; persistence is best effort. */ }
        }
    }
    static String summary(Context context) {
        Record record=lastRecord;
        if(record!=null) return record.text();
        if(context==null) return "暂无启动观察记录。";
        try {
            Context app=context.getApplicationContext();
            if(app==null) app=context;
            SharedPreferences prefs=app.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
            return new Record(prefs.getInt("state",0),prefs.getInt("phase",0),prefs.getInt("reason",-1),
                    prefs.getInt("signal",0),prefs.getLong("elapsed_ms",0)).text();
        } catch(RuntimeException unavailable) { return "本地启动观察记录暂不可读，结果未确认。"; }
    }
}
