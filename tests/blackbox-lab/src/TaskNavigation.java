package top.niunaijun.blackbox.core.system.am;

import android.content.ComponentName;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.List;
import top.niunaijun.blackbox.BlackBoxCore;

/** Plan navigation within one guest task. Called under the per-user stack lock. */
final class TaskNavigation {
    private final List<ActivityRecord> close = new ArrayList<>();
    private ActivityRecord reuse;

    // A tap on a launcher card should foreground its existing task. Never
    // reuse another guest, a dead process, or a task from a different UID.
    static boolean resumeLauncher(ActivityManager manager, TaskRecord task, int user, Intent intent) {
        if (task.userId != user || !Intent.ACTION_MAIN.equals(intent.getAction())
                || !(intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_INFO))
                || intent.getComponent() == null || task.rootIntent == null
                || !intent.getComponent().equals(task.rootIntent.getComponent())) return false;
        ActivityRecord top = task.getTopActivityRecord();
        if (top == null || top.userId != user || top.task != task || top.processRecord == null
                || top.processRecord.userId != user || top.processRecord.bActivityThread == null
                || !top.processRecord.bActivityThread.asBinder().isBinderAlive()
                || !intent.getComponent().getPackageName().equals(top.processRecord.getPackageName())) return false;
        try {
            for (ActivityManager.AppTask app : manager.getAppTasks()) {
                ActivityManager.RecentTaskInfo info = app.getTaskInfo();
                if (info == null || info.taskId != task.id || info.numActivities <= 0
                        || info.baseActivity == null || !BlackBoxCore.getHostPkg()
                        .equals(info.baseActivity.getPackageName())) continue;
                app.moveToFront();
                return true;
            }
        } catch (RuntimeException unavailable) {
            // Recent tasks can disappear as Android reclaims background apps.
        }
        return false;
    }

    TaskNavigation(TaskRecord task, int user, ActivityInfo info, boolean clearTask,
                   boolean clearTop, boolean singleTop) {
        if (task.userId != user) throw new IllegalArgumentException("Wrong task owner");
        ComponentName target = new ComponentName(info.packageName, info.name);
        boolean singleTask = info.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK
                || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE
                || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK;
        if (!(clearTask || clearTop || singleTask || singleTop)) return;
        for (int i = task.activities.size() - 1; i >= 0; i--) {
            ActivityRecord current = task.activities.get(i);
            if (current.finished || current.task != task || current.userId != user
                    || current.token == null || current.processRecord == null
                    || current.processRecord.bActivityThread == null) continue;
            if (!clearTask && target.equals(current.component)) {
                if (singleTask || singleTop) reuse = current;
                else close.add(current); // CLEAR_TOP recreates a standard activity.
                return;
            }
            if (!clearTask && !clearTop && !singleTask) return;
            close.add(current);
        }
        // CLEAR_TOP and singleTask launch normally when no live target exists.
        if (!clearTask) close.clear();
    }

    boolean deliver(Intent intent) {
        if (reuse == null) return false;
        try {
            reuse.processRecord.bActivityThread.handleNewIntent(reuse.token, intent);
            finishPrevious();
            return true;
        } catch (RemoteException dead) {
            reuse.finished = true;
            close.clear();
            return false;
        }
    }

    void finishPrevious() {
        // Remove the intermediate windows first. A caller may also finish
        // itself as soon as startActivity returns.
        for (int i = close.size() - 1; i >= 0; i--) {
            ActivityRecord record = close.get(i);
            if (record.finished) continue;
            try {
                record.processRecord.bActivityThread.finishActivity(record.token);
            } catch (RemoteException dead) {
                // A dead client has no window to return to.
            }
            record.finished = true;
        }
    }
}
