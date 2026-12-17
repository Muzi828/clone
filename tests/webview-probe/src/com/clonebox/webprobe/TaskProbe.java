package com.clonebox.webprobe;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.widget.TextView;

/** One main-thread singleTask check. The WebView timer and this watchdog are independent. */
public final class TaskProbe {
    static final String RETURN = "com.clonebox.webprobe.RETURN";
    private static final Handler timer = new Handler(Looper.getMainLooper());
    private static int serial;
    private static TaskProbe current;
    private final int original;
    private int intents, resumes, middleResumes;
    private boolean returning, middleDestroyed, unexpectedMiddle, duplicate, done;

    private TaskProbe(int original) { this.original = original; }
    static int nextInstance() { return ++serial; }
    private static void log(String msg) { Log.i("CloneBoxTaskProbe", msg); }

    static boolean rootCreated(int id, Intent intent, Bundle state) {
        boolean repeated = intent.getBooleanExtra(RETURN, false)
                || (state != null && state.getBoolean(RETURN))
                || (current != null && !current.done);
        log("root onCreate instance=" + id + " duplicate=" + repeated);
        if (repeated && current != null && !current.done) {
            current.duplicate = true;
            current.settle();
        }
        return repeated; // Never run the web pages again on a mistaken second launch.
    }

    static void start(Activity root, int id) {
        if (current != null && !current.done) return;
        TaskProbe run = current = new TaskProbe(id);
        log("start original=" + id);
        timer.postDelayed(() -> run.finishCheck(true), 8000);
        root.startActivity(new Intent(root, Middle.class));
    }

    static void rootIntent(int id, Intent intent) {
        TaskProbe run = current;
        if (run == null || run.done || !run.returning) return;
        if (id == run.original) run.intents++;
        log("root onNewIntent instance=" + id + " count=" + run.intents
                + " marker=" + intent.getBooleanExtra(RETURN, false));
        run.settle();
    }

    static void rootResumed(int id) {
        TaskProbe run = current;
        if (run == null || run.done || !run.returning) return;
        if (id == run.original) run.resumes++;
        log("root onResume instance=" + id + " count=" + run.resumes);
        run.settle();
    }

    private void settle() {
        if (done) return;
        if (duplicate || unexpectedMiddle || (intents > 0 && resumes > 0 && middleDestroyed))
            timer.postDelayed(() -> finishCheck(false), 600);
    }

    private void finishCheck(boolean timeout) {
        if (done) return;
        done = true;
        timer.removeCallbacksAndMessages(null);
        boolean pass = !timeout && !duplicate && !unexpectedMiddle && middleDestroyed
                && middleResumes == 1 && intents == 1 && resumes == 1;
        log("result=" + (pass ? "PASS" : "FAIL") + " original=" + original
                + " newIntent=" + intents + " resume=" + resumes + " middleResume=" + middleResumes
                + " middleDestroyed=" + middleDestroyed + " unexpectedMiddle=" + unexpectedMiddle
                + " duplicate=" + duplicate + " timeout=" + timeout);
    }

    private static void label(Activity activity, String text) {
        TextView view = new TextView(activity);
        view.setGravity(Gravity.CENTER);
        view.setText(text);
        activity.setContentView(view);
    }

    public static final class Middle extends Activity {
        private TaskProbe run;
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            run = current;
            label(this, "任务栈测试 · 中间页");
        }
        @Override protected void onResume() {
            super.onResume();
            if (run == null || run.done) return;
            log("middle onResume count=" + (++run.middleResumes));
            if (run.middleResumes > 1 || run.returning) {
                run.unexpectedMiddle = true;
                log("middle unexpectedResume");
                run.settle();
                return;
            }
            timer.postDelayed(() -> {
                if (!run.done && !isFinishing() && !isDestroyed())
                    startActivity(new Intent(this, Last.class));
            }, 350);
        }
        @Override protected void onDestroy() {
            if (run != null && !run.done) {
                run.middleDestroyed = run.returning && isFinishing();
                log("middle onDestroy finishedAfterReturn=" + run.middleDestroyed);
                run.settle();
            }
            super.onDestroy();
        }
    }

    public static final class Last extends Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            label(this, "任务栈测试 · 末页");
            TaskProbe run = current;
            if (run == null || run.done || run.returning) return;
            timer.postDelayed(() -> {
                if (run.done || run.returning || isFinishing() || isDestroyed()) return;
                run.returning = true;
                Intent back = new Intent(this, WebProbeActivity.class).putExtra(RETURN, true);
                log("last return flags=" + back.getFlags());
                startActivity(back);
                finish();
            }, 350);
        }
    }
}
