package com.clonebox.app;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local, bounded startup diagnostics. Never reads exception messages or system trace/description data. */
final class StartupDiagnostics {
    private static final String PREFS="startup_diagnostics_v1";
    private static final Object LOCK=new Object();
    private static final AtomicBoolean HANDLING=new AtomicBoolean();
    private static volatile SharedPreferences preferences;
    private static volatile Context application;
    private static volatile boolean begun, complete, recover, checking, unavailable;
    private static volatile String stage="application_create", lastReport="";
    private static volatile long session, versionCode=-1;
    private static volatile int processId;

    private StartupDiagnostics() { }

    /** Call from Application.onCreate; repeated calls and calls from child processes are harmless. */
    static void begin(Context context) {
        if(context==null || !mainProcess(context)) return;
        synchronized(LOCK) {
            if(begun) return;
            begun=true;
            application=context.getApplicationContext();
            if(application==null) application=context;
            session=System.currentTimeMillis();
            processId=Process.myPid();
            installHandler();
            try {
                try { versionCode=application.getPackageManager().getPackageInfo(application.getPackageName(),0).getLongVersionCode(); }
                catch(Throwable ignored) { versionCode=-1; }
                // Only this small private preference file is read here; system history is read off the UI thread.
                SharedPreferences prefs=application.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
                preferences=prefs;
                Previous previous=new Previous(prefs);
                lastReport=readReport(prefs);
                recover=previous.pending && prefs.getBoolean("failure_startup",false)
                        && versionCode>0 && previous.versionCode==versionCode && prefs.getLong("failure_version",-1)==versionCode
                        && prefs.getLong("failure_session",0)==previous.session
                        && prefs.getInt("failure_pid",0)==previous.pid
                        && "java".equals(prefs.getString("failure_kind",""));
                prefs.edit().putLong("session",session).putInt("pid",processId).putLong("session_version",versionCode)
                        .putBoolean("pending",true).putString("stage",stage).apply();
                checking=true;
                Thread reader=new Thread(()->readHistory(previous),"CloneBox-startup-diagnostics");
                reader.setDaemon(true);
                reader.start();
            } catch(Throwable ignored) { unavailable=true; checking=false; }
        }
    }

    /** A positive result requires a recorded crash/ANR, never just an unfinished startup marker. */
    static boolean shouldRecover(Context context) {
        try { if(!begun) begin(context); return recover; }
        catch(Throwable ignored) { return false; }
    }

    /** Use one of the fixed stage codes below; arbitrary text is deliberately not persisted. */
    static void phase(String value) {
        if(!begun || complete) return;
        try {
            String safe=stageCode(value);
            if(stage.equals(safe)) return;
            stage=safe;
            SharedPreferences prefs=preferences;
            if(prefs!=null) prefs.edit().putString("stage",safe).apply();
        } catch(Throwable ignored) { }
    }

    /** Call after the first usable frame. Keeps the last failure for the diagnostics/export screen. */
    static void healthy(Context context) {
        if(!begun || complete) return;
        try {
            if(!mainProcess(context)) return;
            complete=true;
            stage="healthy";
            SharedPreferences prefs=preferences;
            if(prefs!=null) prefs.edit().putBoolean("pending",false).putString("stage","healthy").apply();
        } catch(Throwable ignored) { }
    }

    /** Bounded plain text suitable for an explicit user-initiated export. Nothing is uploaded. */
    static String summary(Context context) {
        try {
            if(!begun) begin(context);
            String report=lastReport;
            if(!report.isEmpty()) return report+"\n\n诊断仅保存在本机，不含异常消息、账号或位置。";
            if(checking) return "尚未记录到启动异常，正在后台检查系统退出记录。";
            if(unavailable) return "暂时无法读取本机启动诊断；这不代表应用没有发生异常。";
            return "尚未记录到启动异常。正常划掉应用或系统回收不会被判定为启动崩溃。";
        } catch(Throwable ignored) { return "启动诊断暂不可用。"; }
    }

    private static boolean mainProcess(Context context) {
        if(context==null) return false;
        try {
            String expected=context.getApplicationInfo().processName;
            if(expected==null || expected.isEmpty()) expected=context.getPackageName();
            return expected.equals(Application.getProcessName());
        } catch(Throwable ignored) { return false; }
    }

    private static final class Previous {
        final long session, checkedExit, versionCode; final int pid; final boolean pending; final String stage;
        Previous(SharedPreferences prefs) {
            session=prefs.getLong("session",0); pid=prefs.getInt("pid",0);
            pending=prefs.getBoolean("pending",false);
            stage=stageCode(prefs.getString("stage","unknown"));
            checkedExit=prefs.getLong("checked_exit",0);
            versionCode=prefs.getLong("session_version",-1);
        }
    }

    private static void readHistory(Previous previous) {
        try {
            Context context=application;
            ActivityManager manager=context.getSystemService(ActivityManager.class);
            if(manager==null) { unavailable=true; return; }
            String main=context.getApplicationInfo().processName;
            if(main==null || main.isEmpty()) main=context.getPackageName();
            List<ApplicationExitInfo> exits=manager.getHistoricalProcessExitReasons(context.getPackageName(),0,24);
            ApplicationExitInfo newest=null, failure=null;
            if(exits!=null) for(ApplicationExitInfo exit:exits) {
                if(exit==null || !main.equals(exit.getProcessName()) || exit.getRealUid()!=Process.myUid()) continue;
                long time=exit.getTimestamp();
                if(time>session || time<=previous.checkedExit) continue;
                if(newest==null || time>newest.getTimestamp()) newest=exit;
                if(crashExit(exit.getReason(),exit.getStatus()) && (failure==null || time>failure.getTimestamp())) failure=exit;
            }
            if(newest==null) return;
            SharedPreferences prefs=preferences;
            if(prefs==null) return;
            prefs.edit().putLong("checked_exit",newest.getTimestamp()).apply();
            if(failure==null) return;
            int reason=failure.getReason();
            boolean same=previous.session>0 && failure.getPid()==previous.pid
                    && failure.getTimestamp()>=previous.session-2000;
            boolean startup=same && previous.pending;
            // The previous version may have crashed before onCreate could install these diagnostics.
            boolean beforeBegin=previous.session==0 && session-failure.getTimestamp()<=10*60*1000L;
            // An upgrade always gets a normal first launch; old-version crashes are diagnostic evidence only.
            if(startup && failure==newest && versionCode>0 && previous.versionCode==versionCode) recover=true;
            long failureTime=prefs.getLong("failure_time",0);
            // Preserve the richer Java frames captured for the same crash, or any newer failure.
            if(failureTime>=failure.getTimestamp() || (same && "java".equals(prefs.getString("failure_kind",""))
                    && prefs.getLong("failure_session",0)==previous.session)) return;
            String failedStage=same?previous.stage:beforeBegin?"before_application":"unknown";
            String kind=reason==ApplicationExitInfo.REASON_ANR?"anr":reason==ApplicationExitInfo.REASON_CRASH?"java_system":
                    reason==ApplicationExitInfo.REASON_INITIALIZATION_FAILURE?"initialization":"native";
            saveFailure(prefs,same?previous.session:0,failure.getPid(),failure.getTimestamp(),startup||beforeBegin,
                    failedStage,kind,"",false);
        } catch(Throwable ignored) { unavailable=true; }
        finally { checking=false; }
    }

    private static boolean crashExit(int reason,int status) {
        if(reason==ApplicationExitInfo.REASON_CRASH || reason==ApplicationExitInfo.REASON_CRASH_NATIVE
                || reason==ApplicationExitInfo.REASON_ANR || reason==ApplicationExitInfo.REASON_INITIALIZATION_FAILURE) return true;
        // SIGKILL/SIGTERM can be ordinary task removal, force-stop or memory pressure; do not infer a crash.
        return reason==ApplicationExitInfo.REASON_SIGNALED && (status==4 || status==6 || status==7 || status==8 || status==11);
    }

    private static void installHandler() {
        try {
            final Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread,error)-> {
                try {
                    if(HANDLING.compareAndSet(false,true)) {
                        SharedPreferences prefs=preferences;
                        if(prefs==null && application!=null) prefs=application.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
                        if(prefs!=null) saveFailure(prefs,session,processId,System.currentTimeMillis(),!complete,
                                stage,"java",safeStack(error),true);
                    }
                } catch(Throwable ignored) {
                    // Diagnostics must never replace or swallow the original failure, including OOM.
                } finally {
                    if(previous!=null) previous.uncaughtException(thread,error);
                    else {
                        // Android normally has its RuntimeInit handler. Preserve fatal termination if none exists.
                        Process.killProcess(Process.myPid());
                        System.exit(10);
                    }
                }
            });
        } catch(Throwable ignored) { unavailable=true; }
    }

    private static void saveFailure(SharedPreferences prefs,long failedSession,int pid,long time,boolean startup,
                                    String failedStage,String kind,String stack,boolean fatal) {
        synchronized(LOCK) {
            if(prefs.getLong("failure_time",0)>time) return;
            String safeStage=stageCode(failedStage), safeKind=kindCode(kind);
            String safeFrames=sanitizeStoredStack(stack);
            SharedPreferences.Editor editor=prefs.edit().putLong("failure_session",failedSession).putInt("failure_pid",pid)
                    .putLong("failure_time",time).putBoolean("failure_startup",startup).putString("failure_stage",safeStage)
                    .putString("failure_kind",safeKind).putString("failure_stack",safeFrames)
                    .putLong("failure_version",fatal?versionCode:-1);
            if(fatal) editor.putLong("session",failedSession).putInt("pid",pid).putLong("session_version",versionCode)
                    .putBoolean("pending",startup).putString("stage",safeStage);
            lastReport=formatReport(startup,safeStage,safeKind,safeFrames);
            // Only the already-fatal path waits for this tiny local record before handing back to Android.
            if(fatal) editor.commit(); else editor.apply();
        }
    }
    private static String readReport(SharedPreferences prefs) {
        String kind=kindCode(prefs.getString("failure_kind",""));
        if(kind.isEmpty()) return "";
        return formatReport(prefs.getBoolean("failure_startup",false),stageCode(prefs.getString("failure_stage","unknown")),
                kind,sanitizeStoredStack(prefs.getString("failure_stack","")));
    }
    private static String formatReport(boolean startup,String stage,String kind,String stack) {
        String type="java".equals(kind)?"Java 未处理异常":"java_system".equals(kind)?"Java 崩溃（系统记录）":
                "anr".equals(kind)?"应用无响应（系统记录）":"initialization".equals(kind)?"进程初始化失败（系统记录）":"Native 崩溃（系统记录）";
        return (startup?"上次启动未完成":"最近一次异常退出")+"\n阶段："+stageLabel(stage)+"\n类型："+type
                +(stack.isEmpty()?"\n系统未提供可用的 Java 栈帧。":"\n"+stack);
    }
    private static String kindCode(String value) {
        return "java".equals(value)||"java_system".equals(value)||"anr".equals(value)||"initialization".equals(value)||"native".equals(value)?value:"";
    }
    private static String stageCode(String value) {
        if(value==null) return "unknown";
        switch(value) {
            case "application_create": case "engine_startup": case "engine_initialize": case "main_activity_create":
            case "home_create": case "home_ready": case "recovery": case "healthy": case "before_application": return value;
            default: return "unknown";
        }
    }
    private static String stageLabel(String value) {
        switch(stageCode(value)) {
            case "application_create": return "应用创建";
            case "engine_startup": return "分身引擎启动";
            case "engine_initialize": return "分身引擎初始化";
            case "main_activity_create": return "主页创建";
            case "home_create": return "首页布局";
            case "home_ready": return "等待首页首帧";
            case "recovery": return "恢复页面";
            case "healthy": return "首帧显示后";
            case "before_application": return "应用创建前（未捕获启动标记）";
            default: return "未记录";
        }
    }
    private static String safeStack(Throwable failure) {
        StringBuilder result=new StringBuilder(2048);
        Throwable current=failure, previous=null;
        for(int cause=0;current!=null && cause<3 && current!=previous;cause++) {
            if(cause>0) result.append("cause: ");
            result.append(symbol(current.getClass().getName(),180)).append('\n');
            StackTraceElement[] frames=current.getStackTrace();
            for(int i=0;i<Math.min(frames.length,10);i++) {
                StackTraceElement frame=frames[i];
                if(frame==null) continue;
                result.append("  at ").append(symbol(frame.getClassName(),180)).append('.')
                        .append(symbol(frame.getMethodName(),100)).append(':');
                if(frame.isNativeMethod()) result.append("native");
                else if(frame.getLineNumber()>=0) result.append(frame.getLineNumber());
                else result.append("unknown");
                result.append('\n');
            }
            if(result.length()>=4096) break;
            previous=current; current=current.getCause();
        }
        return sanitizeStoredStack(result.toString());
    }
    private static String symbol(String value,int limit) {
        if(value==null) return "unknown";
        StringBuilder safe=new StringBuilder(Math.min(value.length(),limit));
        for(int i=0;i<value.length() && safe.length()<limit;i++) {
            char c=value.charAt(i);
            if((c>='a' && c<='z') || (c>='A' && c<='Z') || (c>='0' && c<='9') || "_.$<>/-".indexOf(c)>=0) safe.append(c);
            else safe.append('_');
        }
        return safe.toString();
    }
    private static String sanitizeStoredStack(String value) {
        if(value==null) return "";
        StringBuilder safe=new StringBuilder(Math.min(value.length(),4096));
        for(int i=0;i<value.length() && safe.length()<4096;i++) {
            char c=value.charAt(i);
            if((c>='a' && c<='z') || (c>='A' && c<='Z') || (c>='0' && c<='9') || "_.$<>/-: \n".indexOf(c)>=0) safe.append(c);
        }
        return safe.toString().trim();
    }
}
