package com.clonebox.app;

/** Pure Java launch evidence state. No identifiers or application-supplied text are persisted. */
final class LaunchObservation {
    static final long WAIT_MS=12000, OBSERVE_MS=2400, EXIT_SETTLE_MS=1200, UNKNOWN_REASON_MS=800;
    static final int WAITING=1, OBSERVING=2, OBSERVED=3, CALLBACK_FAILED=4,
            EXIT_BEFORE_RESUME=5, EXIT_AFTER_RESUME=6, TIMED_OUT=7, UNVERIFIED=8, INTERRUPTED=9, EXIT_PENDING=10;
    private long deadline=Long.MAX_VALUE, resumedAt=-1, unknownExitAt=-1;
    private int pid;
    private boolean failed, exitAfterResume;
    private Decision terminal;

    static final class Decision {
        final int code, reason, signal;
        Decision(int code,int reason,int signal) { this.code=code; this.reason=reason; this.signal=signal; }
        boolean terminal() { return code!=WAITING && code!=OBSERVING && code!=EXIT_PENDING; }
    }
    synchronized void beginWait(long now) {
        if(deadline!=Long.MAX_VALUE) return;
        deadline=now+WAIT_MS;
        // If launch IPC returned late, still perform a full observation window on the host worker.
        if(resumedAt>=0 && resumedAt<now) resumedAt=now;
    }
    private boolean accept(int callerPid) {
        if(terminal!=null || unknownExitAt>=0 || callerPid<=0) return false;
        if(pid==0) pid=callerPid;
        return pid==callerPid;
    }
    synchronized boolean starting(int callerPid) { return accept(callerPid); }
    synchronized boolean resumed(int callerPid,long now) {
        if(now>deadline || !accept(callerPid)) return false;
        if(resumedAt<0) resumedAt=now;
        return true;
    }
    synchronized boolean failed(int callerPid) {
        if(!accept(callerPid)) return false;
        failed=true; return true;
    }
    synchronized int pid() { return pid; }
    synchronized boolean hasResumed() { return resumedAt>=0; }
    synchronized boolean waitingForExitReason() { return unknownExitAt>=0 && terminal==null; }
    synchronized long nextWait(long now) {
        if(waitingForExitReason()) return Math.max(1,Math.min(200,unknownExitAt+UNKNOWN_REASON_MS-now));
        long end=resumedAt<0?deadline:resumedAt+OBSERVE_MS;
        return Math.max(1,Math.min(600,end>now?end-now:600));
    }
    synchronized Decision inspect(long now,boolean historyReadable,boolean liveConfirmed,int reason,int signal) {
        if(terminal!=null) return terminal;
        Decision decision;
        if(reason>0) decision=new Decision(exitCode(),reason,signal);
        else if(reason==0 || unknownExitAt>=0) {
            // A matching exit record proves the process exited even before Android fills its cause.
            // Keep that fact if a later query is empty, unavailable, or still reports the old process live.
            if(unknownExitAt<0) { unknownExitAt=now; exitAfterResume=hasResumed(); }
            decision=new Decision(now-unknownExitAt>=UNKNOWN_REASON_MS?exitCode():EXIT_PENDING,0,0);
        }
        else if(failed) decision=new Decision(CALLBACK_FAILED,-1,0);
        else if(resumedAt<0) decision=new Decision(now>=deadline?TIMED_OUT:WAITING,-1,0);
        else if(now-resumedAt<OBSERVE_MS) decision=new Decision(OBSERVING,-1,0);
        else if(pid>0 && historyReadable && liveConfirmed) decision=new Decision(OBSERVED,-1,0);
        else decision=new Decision(now-resumedAt>=OBSERVE_MS+EXIT_SETTLE_MS?UNVERIFIED:OBSERVING,-1,0);
        if(decision.terminal()) terminal=decision;
        return decision;
    }
    synchronized Decision interrupt() {
        if(terminal==null) terminal=unknownExitAt>=0?new Decision(exitCode(),0,0):new Decision(INTERRUPTED,-1,0);
        return terminal;
    }
    private int exitCode() {
        return (unknownExitAt>=0?exitAfterResume:hasResumed())?EXIT_AFTER_RESUME:EXIT_BEFORE_RESUME;
    }
    static boolean exitMatches(int expectedPid,int actualPid,int expectedUid,int actualUid,
                               long started,long now,long exitTime,boolean childProcess) {
        return expectedPid>0 && actualPid==expectedPid && actualUid==expectedUid && childProcess
                && now>=started && exitTime>=started && exitTime<=now;
    }
    static String summary(int code,int phase,int reason,int signal,long elapsed) {
        String text;
        switch(code) {
            case WAITING: text="尚未确认界面恢复。"; break;
            case OBSERVING: text="界面已恢复，2.4 秒观察尚未完成。"; break;
            case OBSERVED: text="界面恢复后观察 2.4 秒，期末进程仍在。后续未监测。"; break;
            case CALLBACK_FAILED: text=(phase==1?"界面恢复后收到失败回调。":"界面恢复前收到失败回调。"); break;
            case EXIT_BEFORE_RESUME: text="界面恢复前退出，"+exitCause(reason,signal)+"。"; break;
            case EXIT_AFTER_RESUME: text="界面恢复后观察期间退出，"+exitCause(reason,signal)+"。"; break;
            case TIMED_OUT: text="等待 12 秒未收到界面恢复回调。"; break;
            case UNVERIFIED: text="界面曾恢复，进程状态未确认。"; break;
            case INTERRUPTED: text="观察已中断，结果未确认。"; break;
            case EXIT_PENDING: text=(phase==1?"界面恢复后":"界面恢复前")+"已退出，等待系统补充原因。"; break;
            default: return "暂无启动观察记录。";
        }
        return text;
    }
    static String exitCause(int reason,int signal) {
        // Android ApplicationExitInfo public reason constants; no Android dependency in this class.
        switch(reason) {
            case 0: return "系统未给出退出原因";
            case 1: return "进程自行结束";
            case 2: return signal>0 && signal<=127?"收到终止信号 "+signal:"收到终止信号";
            case 3: return "系统报告内存不足";
            case 4: return "系统报告应用异常退出";
            case 5: return signal>0 && signal<=127?"系统报告原生崩溃（信号 "+signal+"）":"系统报告原生崩溃";
            case 6: return "系统报告应用未响应";
            case 7: return "系统报告初始化失败";
            case 8: return "系统报告权限变更";
            case 10: return "系统报告用户请求结束";
            case 11: return "系统报告用户停止";
            default: return reason>=0 && reason<=100?"系统退出原因码 "+reason:"系统退出原因未知";
        }
    }
}
