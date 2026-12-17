package com.clonebox.app;

/** Deterministic launch-evidence tests: no Android runtime, clock sleeps, device or network. */
public final class LaunchObservationTest {
    private static int checks;
    private static final long START=100_000L;
    private static final int PID=2468;

    private static void check(boolean condition,String description) {
        checks++;
        if(!condition) throw new AssertionError(description);
    }
    private static LaunchObservation waiting() {
        LaunchObservation observation=new LaunchObservation();
        observation.beginWait(START);
        return observation;
    }
    private static LaunchObservation resumed(long when) {
        LaunchObservation observation=waiting();
        check(observation.starting(PID),"The first valid process must be accepted");
        check(observation.resumed(PID,when),"The matching resume callback must be accepted");
        return observation;
    }
    private static LaunchObservation.Decision inspect(LaunchObservation observation,long now,
                                                       boolean history,boolean live,int expected) {
        LaunchObservation.Decision decision=observation.inspect(now,history,live,-1,0);
        check(decision.code==expected,"At "+now+" expected state "+expected+", got "+decision.code);
        return decision;
    }

    private static void minimumObservationWindow() {
        long resume=START+700;
        LaunchObservation observation=resumed(resume);
        inspect(observation,resume,true,true,LaunchObservation.OBSERVING);
        inspect(observation,resume+1000,true,true,LaunchObservation.OBSERVING);
        inspect(observation,resume+2399,true,true,LaunchObservation.OBSERVING);
        LaunchObservation.Decision result=inspect(observation,resume+2400,true,true,LaunchObservation.OBSERVED);
        check(result.terminal(),"Only a completed observation may become terminal");
        check(result.reason==-1 && result.signal==0,"A live result must not invent an exit reason");

        // A resume close to the launch deadline still requires its own complete observation window.
        LaunchObservation late=waiting();
        check(late.resumed(PID,START+11999),"A callback before the wait deadline is valid");
        inspect(late,START+12000,true,true,LaunchObservation.OBSERVING);
        inspect(late,START+14398,true,true,LaunchObservation.OBSERVING);
        inspect(late,START+14399,true,true,LaunchObservation.OBSERVED);

        // Resume may arrive while the host is still inside the launch IPC. Observation must
        // then run for the full 2400 ms after the host can actually start checking the child.
        LaunchObservation slowIpc=new LaunchObservation();
        check(slowIpc.resumed(PID,100),"An early resume callback may precede the host wait loop");
        slowIpc.beginWait(5000);
        inspect(slowIpc,5000,true,true,LaunchObservation.OBSERVING);
        slowIpc.beginWait(6000);
        inspect(slowIpc,7399,true,true,LaunchObservation.OBSERVING);
        inspect(slowIpc,7400,true,true,LaunchObservation.OBSERVED);
    }

    private static void exitsAndFailures() {
        long resume=START+200;
        LaunchObservation observation=resumed(resume);
        LaunchObservation.Decision killed=observation.inspect(resume+1000,true,false,2,9);
        check(killed.code==LaunchObservation.EXIT_AFTER_RESUME,"SIGKILL one second after resume is an observed exit");
        check(killed.reason==2 && killed.signal==9,"The system reason and signal must survive unchanged");
        check(killed.terminal(),"A confirmed process exit is terminal");
        check(observation.inspect(resume+2400,true,true,-1,0)==killed,"Later live evidence must not erase an observed exit");

        LaunchObservation early=waiting();
        check(early.starting(PID),"Startup can precede any activity callback");
        LaunchObservation.Decision exit=early.inspect(START+500,true,false,5,11);
        check(exit.code==LaunchObservation.EXIT_BEFORE_RESUME,"Native exit before resume must remain distinct");
        check(exit.reason==5 && exit.signal==11,"Native reason and signal must be retained");
        check(!early.resumed(PID,START+600),"A late resume cannot revive an exited launch");

        LaunchObservation callback=resumed(resume);
        check(callback.failed(PID),"A failure callback after resume must still be accepted");
        LaunchObservation.Decision failure=inspect(callback,resume+1000,true,true,LaunchObservation.CALLBACK_FAILED);
        check(failure.terminal(),"A matching failure callback is terminal when inspected");
        String description=LaunchObservation.summary(failure.code,1,failure.reason,failure.signal,1000);
        check(description.contains("界面恢复后"),"A post-resume failure must not be described as a successful open");
        check(!callback.resumed(PID,resume+1100),"A callback cannot undo a terminal failure");

        LaunchObservation both=resumed(resume);
        check(both.failed(PID),"The callback failure is accepted before checking system history");
        check(both.inspect(resume+1100,true,false,4,0).code==LaunchObservation.EXIT_AFTER_RESUME,
                "A matching system exit should supply the more specific failure evidence");
    }

    private static void processIdentity() {
        LaunchObservation observation=waiting();
        check(!observation.starting(0) && !observation.starting(-1),"Invalid process identifiers must be rejected");
        check(!observation.resumed(0,START+100) && !observation.failed(-1),"Invalid callbacks must not supply evidence");
        check(observation.pid()==0 && !observation.hasResumed(),"Rejected callbacks cannot pin a process or mark resume");
        check(observation.starting(PID),"A valid starting callback pins the process");
        check(!observation.starting(PID+1),"A different starting process cannot replace the pinned process");
        check(!observation.resumed(PID+1,START+500),"Another process cannot satisfy the resume condition");
        check(!observation.failed(PID+1),"Another process cannot report this launch as failed");
        check(observation.pid()==PID && !observation.hasResumed(),"The process identity must remain stable");
        inspect(observation,START+1000,true,true,LaunchObservation.WAITING);
        check(observation.resumed(PID,START+1100),"The pinned process may still resume after unrelated callbacks");
        inspect(observation,START+3500,true,true,LaunchObservation.OBSERVED);
    }

    private static void missingEvidenceAndExitSettling() {
        for(boolean[] evidence:new boolean[][]{{false,true},{true,false},{false,false}}) {
            long resume=START+100;
            LaunchObservation observation=resumed(resume);
            inspect(observation,resume+2399,evidence[0],evidence[1],LaunchObservation.OBSERVING);
            inspect(observation,resume+2400,evidence[0],evidence[1],LaunchObservation.OBSERVING);
            inspect(observation,resume+3599,evidence[0],evidence[1],LaunchObservation.OBSERVING);
            LaunchObservation.Decision result=inspect(observation,resume+3600,evidence[0],evidence[1],LaunchObservation.UNVERIFIED);
            check(result.terminal(),"Missing evidence must settle to an explicit unverified result");
            check(observation.inspect(resume+4200,true,true,-1,0)==result,"Late evidence must not rewrite an already reported result");
        }
        long resume=START+100;
        LaunchObservation delayedExit=resumed(resume);
        inspect(delayedExit,resume+2400,true,false,LaunchObservation.OBSERVING);
        LaunchObservation.Decision settled=delayedExit.inspect(resume+3599,true,false,2,9);
        check(settled.code==LaunchObservation.EXIT_AFTER_RESUME && settled.signal==9,
                "An exit record arriving during the 1200 ms grace period must be reported");

        LaunchObservation recovered=resumed(resume);
        inspect(recovered,resume+2400,false,true,LaunchObservation.OBSERVING);
        inspect(recovered,resume+3000,true,true,LaunchObservation.OBSERVED);
    }

    private static void unknownExitReasonBackfill() {
        long resume=START+100, firstUnknown=resume+1000;
        check(LaunchObservation.UNKNOWN_REASON_MS>=500 && LaunchObservation.UNKNOWN_REASON_MS<=1000,
                "Unknown exit reasons need a bounded 0.5 to 1 second backfill opportunity");
        LaunchObservation filled=resumed(resume);
        LaunchObservation.Decision pending=filled.inspect(firstUnknown,true,false,0,0);
        check(pending.code==LaunchObservation.EXIT_PENDING && !pending.terminal(),
                "A matched reason zero confirms exit but waits for Android to finish the cause");
        check(filled.waitingForExitReason(),"The worker must know that the next wait is for an exit cause");
        LaunchObservation.Decision killed=filled.inspect(firstUnknown+16,true,false,2,9);
        check(killed.code==LaunchObservation.EXIT_AFTER_RESUME && killed.reason==2 && killed.signal==9,
                "A signal 9 record filled in 16 ms later must replace the provisional reason zero");
        check(killed.terminal() && !filled.waitingForExitReason(),"A completed cause ends backfill waiting");
        check(filled.inspect(firstUnknown+800,true,true,0,0)==killed,
                "A later stale reason zero must not erase a completed signal diagnosis");

        for(int replacement:new int[]{1,3,4,5,6,7,10,11,13}) {
            LaunchObservation updated=resumed(resume);
            updated.inspect(firstUnknown,true,false,0,0);
            LaunchObservation.Decision finalExit=updated.inspect(firstUnknown+200,true,false,replacement,11);
            check(finalExit.code==LaunchObservation.EXIT_AFTER_RESUME && finalExit.reason==replacement,
                    "Any nonzero final system reason should be used during backfill");
        }

        LaunchObservation persistent=resumed(resume);
        persistent.inspect(firstUnknown,true,false,0,0);
        check(persistent.nextWait(firstUnknown)==200,"Backfill polling should remain bounded without busy spinning");
        check(persistent.inspect(firstUnknown+600,true,false,0,0).code==LaunchObservation.EXIT_PENDING,
                "Repeated reason zero must not terminate before its backfill deadline");
        check(persistent.nextWait(firstUnknown+799)==1,"Backfill polling must honor the last millisecond of its deadline");
        check(persistent.inspect(firstUnknown+799,true,false,0,0).code==LaunchObservation.EXIT_PENDING,
                "The original 800 ms deadline remains inclusive until it expires");
        LaunchObservation.Decision unknown=persistent.inspect(firstUnknown+800,true,false,0,0);
        check(unknown.code==LaunchObservation.EXIT_AFTER_RESUME && unknown.reason==0 && unknown.terminal(),
                "A persistent reason zero must finalize as an exited process with no system cause");
        check(LaunchObservation.summary(unknown.code,1,unknown.reason,unknown.signal,1800).contains("系统未给出退出原因"),
                "The user must see that the exit cause was not supplied, not a raw zero reason code");

        for(boolean[] evidence:new boolean[][]{{true,true},{false,true},{true,false},{false,false}}) {
            LaunchObservation vanished=resumed(resume);
            vanished.inspect(firstUnknown,true,false,0,0);
            check(vanished.inspect(firstUnknown+400,evidence[0],evidence[1],-1,0).code==LaunchObservation.EXIT_PENDING,
                    "Missing history or stale liveness cannot undo an already reported exit");
            LaunchObservation.Decision exit=vanished.inspect(firstUnknown+800,evidence[0],evidence[1],-1,0);
            check(exit.code==LaunchObservation.EXIT_AFTER_RESUME && exit.reason==0,
                    "An exit must survive a missing follow-up record even when the process list looks live");
        }

        for(long boundary:new long[]{resume+2400,resume+3600}) {
            LaunchObservation boundaryExit=resumed(resume);
            check(boundaryExit.inspect(boundary,true,true,0,0).code==LaunchObservation.EXIT_PENDING,
                    "A matched unknown exit takes precedence over observation success and the usual settling deadline");
            check(boundaryExit.inspect(boundary+799,true,true,-1,0).code==LaunchObservation.EXIT_PENDING,
                    "A boundary exit still receives its own complete backfill window");
            check(boundaryExit.inspect(boundary+800,true,true,-1,0).code==LaunchObservation.EXIT_AFTER_RESUME,
                    "The boundary case cannot become success after backfill expires");
        }

        LaunchObservation beforeResume=waiting();
        check(beforeResume.starting(PID),"Pre-resume exit tracking still requires a pinned process");
        check(beforeResume.inspect(START+12000,true,false,0,0).code==LaunchObservation.EXIT_PENDING,
                "A confirmed exit at the 12 second deadline takes precedence over a generic timeout");
        check(!beforeResume.resumed(PID,START+12001) && !beforeResume.starting(PID) && !beforeResume.failed(PID),
                "Late callbacks cannot change the observed exit stage or prevent cause backfill");
        LaunchObservation.Decision early=beforeResume.inspect(START+12800,false,true,-1,0);
        check(early.code==LaunchObservation.EXIT_BEFORE_RESUME && early.reason==0,
                "An exited process without any resume stays in the pre-resume stage");

        LaunchObservation failedCallback=resumed(resume);
        check(failedCallback.failed(PID),"The failure callback may precede the first exit query");
        check(failedCallback.inspect(firstUnknown,true,false,0,0).code==LaunchObservation.EXIT_PENDING,
                "A failure callback must not cut short system reason backfill");
        check(failedCallback.inspect(firstUnknown+200,true,false,2,9).signal==9,
                "The final system signal should still be retained after a failure callback");

        LaunchObservation interrupted=resumed(resume);
        interrupted.inspect(firstUnknown,true,false,0,0);
        LaunchObservation.Decision cancelled=interrupted.interrupt();
        check(cancelled.code==LaunchObservation.EXIT_AFTER_RESUME && cancelled.reason==0,
                "Interruption must preserve the known exit even if its cause could not be completed");
        check(interrupted.inspect(firstUnknown+900,true,true,-1,0)==cancelled,
                "No late liveness sample may revise an interrupted known-exit result");
    }

    private static void deadlinesAndDuplicates() {
        LaunchObservation observation=waiting();
        check(observation.starting(PID),"Starting alone does not confirm a launch");
        observation.beginWait(START+6000);
        inspect(observation,START+11999,true,true,LaunchObservation.WAITING);
        LaunchObservation.Decision timeout=inspect(observation,START+12000,true,true,LaunchObservation.TIMED_OUT);
        check(timeout.terminal(),"The 12-second wait timeout must be terminal");
        check(!observation.resumed(PID,START+12001) && !observation.starting(PID) && !observation.failed(PID),
                "Late callbacks must not change a timed-out launch");
        observation.beginWait(START+20000);
        check(observation.inspect(START+30000,true,true,-1,0)==timeout,"Repeated begin cannot reset a completed timeout");

        LaunchObservation uninspected=waiting();
        check(!uninspected.resumed(PID,START+12001),"A resume past the deadline is rejected even before timeout inspection");
        check(uninspected.pid()==0,"A late resume must not pin an unrelated process");
        inspect(uninspected,START+12001,true,true,LaunchObservation.TIMED_OUT);

        long resume=START+100;
        LaunchObservation duplicates=resumed(resume);
        check(duplicates.resumed(PID,resume+1000),"A duplicate callback from the same process is harmless");
        check(duplicates.starting(PID),"A duplicate starting callback is harmless");
        duplicates.beginWait(START+6000);
        inspect(duplicates,resume+2399,true,true,LaunchObservation.OBSERVING);
        LaunchObservation.Decision done=inspect(duplicates,resume+2400,true,true,LaunchObservation.OBSERVED);
        check(!duplicates.resumed(PID,resume+2500) && !duplicates.failed(PID),"Terminal observation cannot be reset by late callbacks");
        check(duplicates.inspect(resume+4000,true,false,2,9)==done,"An exit outside the completed window cannot revise its scoped result");
        check(duplicates.interrupt()==done,"Late interruption cannot replace a terminal result");
    }

    private static void interruptionAndPollBounds() {
        LaunchObservation before=waiting();
        LaunchObservation.Decision interrupted=before.interrupt();
        check(interrupted.code==LaunchObservation.INTERRUPTED && interrupted.terminal(),"Interruption is terminal before resume");
        check(!before.starting(PID) && !before.resumed(PID,START+100) && !before.failed(PID),"Interrupted observation rejects callbacks");
        check(before.inspect(START+500,true,true,-1,0)==interrupted,"An interrupted observation must retain its decision");
        check(before.interrupt()==interrupted,"Repeated interruption is idempotent");

        LaunchObservation after=resumed(START+100);
        check(after.interrupt().code==LaunchObservation.INTERRUPTED,"Interruption during observation must not claim success");
        LaunchObservation pending=waiting();
        check(pending.nextWait(START)==600,"Polling should have a bounded idle delay");
        check(pending.nextWait(START+11999)==1,"Polling must reach a near deadline without oversleeping");
        LaunchObservation close=resumed(START+100);
        check(close.nextWait(START+2499)==1,"Polling must respect the post-resume observation boundary");
        check(close.nextWait(START+2500)>0 && close.nextWait(START+2500)<=600,
                "The settling phase must neither busy-spin nor sleep indefinitely");
    }

    private static void summariesRemainQualified() {
        for(int code:new int[]{LaunchObservation.WAITING,LaunchObservation.OBSERVING,LaunchObservation.TIMED_OUT,
                LaunchObservation.UNVERIFIED,LaunchObservation.INTERRUPTED,LaunchObservation.EXIT_PENDING,0,999}) {
            String text=LaunchObservation.summary(code,0,-1,0,12000);
            check(!text.isEmpty(),"Every unknown or pending state needs a useful summary");
            check(!text.contains("成功") && !text.contains("正常运行") && !text.contains("期末进程仍在"),
                    "Unverified states must not claim successful or continued operation");
            check(!text.contains("；") && !text.contains(";"),"Diagnostics should use short sentences without semicolons");
        }
        String scoped=LaunchObservation.summary(LaunchObservation.OBSERVED,1,-1,0,2400);
        check(scoped.contains("2.4 秒") && scoped.contains("后续未监测"),"Observed wording must state the finite monitoring window");
        check(!scoped.contains("；") && !scoped.contains(";"),"The observed result must also avoid semicolons");
        check(LaunchObservation.exitCause(0,0).equals("系统未给出退出原因"),"Reason zero needs an explicit missing-system-cause explanation");
        for(int code:new int[]{LaunchObservation.EXIT_BEFORE_RESUME,LaunchObservation.EXIT_AFTER_RESUME}) {
            String unknown=LaunchObservation.summary(code,1,0,0,1800);
            check(unknown.contains("退出") && unknown.contains("系统未给出退出原因"),"Unknown-cause summaries must preserve the confirmed exit");
            check(!unknown.contains("；") && !unknown.contains(";"),"Exit diagnostics must avoid semicolons");
        }
        check(!LaunchObservation.exitCause(2,9).contains("内存") && !LaunchObservation.exitCause(2,9).contains("用户"),
                "Signal 9 alone must not invent a reason for process termination");
        check(LaunchObservation.exitCause(2,9).contains("9"),"Signal 9 should be available for diagnosis");
        check(LaunchObservation.exitCause(-1,0).contains("未知"),"An unknown exit code must remain unknown");
        check(!LaunchObservation.summary(LaunchObservation.TIMED_OUT,0,-1,0,-1).contains("-1 毫秒"),"Invalid elapsed time must not be displayed");
    }

    private static void exitRecordIdentityAndTime() {
        int uid=10123;
        long now=START+5000;
        check(LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,START+1000,true),
                "A matching child-process exit in this launch window is relevant evidence");
        check(!LaunchObservation.exitMatches(PID,PID+1,uid,uid,START,now,START+1000,true),
                "An exit belonging to another process must not be attributed to this launch");
        check(!LaunchObservation.exitMatches(PID,PID,uid,uid+1,START,now,START+1000,true),
                "A matching process identifier with a different UID is not this launch");
        check(!LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,START-1,true),
                "An old exit from a reused process identifier must be excluded");
        check(!LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,now+1,true),
                "An exit timestamp in the future must not be accepted");
        check(!LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,START+1000,false),
                "A main/server process exit must not be reported as the observed child exit");
        check(LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,START,true),
                "An exit exactly at the launch timestamp belongs to the inclusive observation window");
        check(LaunchObservation.exitMatches(PID,PID,uid,uid,START,now,now,true),
                "An exit exactly at the current timestamp is valid evidence");
        check(LaunchObservation.exitMatches(PID,PID,uid,uid,START,START,START,true),
                "An immediate exit at the initial timestamp must not be lost");
        check(!LaunchObservation.exitMatches(PID,PID,uid,uid,START,START-1,START,true),
                "A clock window ending before launch cannot establish a matching exit");
        check(!LaunchObservation.exitMatches(0,0,uid,uid,START,now,START+1000,true)
                && !LaunchObservation.exitMatches(-1,-1,uid,uid,START,now,START+1000,true),
                "An unpinned or invalid process identifier must never match history");
    }

    public static void main(String[] args) {
        minimumObservationWindow();
        exitsAndFailures();
        processIdentity();
        missingEvidenceAndExitSettling();
        unknownExitReasonBackfill();
        deadlinesAndDuplicates();
        interruptionAndPollBounds();
        summariesRemainQualified();
        exitRecordIdentityAndTime();
        System.out.println("LaunchObservationTest: "+checks+" deterministic launch, exit, timeout and summary checks passed");
    }
}
