package com.clonebox.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Release-host smoke test. No card creation, location changes, or guest UI interaction. */
public final class LaunchExisting extends Instrumentation {
    private static final String TARGET = "com.kyepartner.express";
    private static final ComponentName ENTRY = new ComponentName(
            "com.clonebox.compat", "top.niunaijun.blackbox.CompatActivity");
    private final CountDownLatch handoff = new CountDownLatch(1);
    private volatile boolean requested;
    private volatile boolean transition;
    private volatile MainActivity home;
    private Bundle arguments;
    private String stage = "arguments";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        arguments = args == null ? Bundle.EMPTY : args;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            String action = arguments.getString("action", "launch");
            if ("suggest".equals(action)) {
                stage = "suggest";
                // Only an explicit test invocation contacts the map provider. Return counts only.
                Context host = getTargetContext();
                if (!"com.clonebox.app".equals(host.getPackageName())) throw new SecurityException();
                try (AmapService amap = new AmapService(new MapSettings(host).key())) {
                    if (!amap.configured()) throw new IllegalStateException();
                    int located = 0, withAddress = 0;
                    java.util.List<Places.Result> hits = amap.suggest("上海虹桥");
                    for (Places.Result hit : hits) {
                        if (hit.point != null) located++;
                        if (!hit.subtitle.isEmpty()) withAddress++;
                    }
                    result.putInt("suggestions", hits.size());
                    result.putInt("withPoint", located);
                    result.putInt("withAddress", withAddress);
                    if (located == 0) throw new IllegalStateException();
                } catch (AmapService.Unavailable error) {
                    result.putString("service", error.getMessage());
                    throw error;
                }
                finish(Activity.RESULT_OK, result);
                return;
            }
            boolean inspect = "inspect".equals(action);
            boolean probe = "access-probe".equals(action);
            String target = probe ? "org.example.accessprobe" : TARGET;
            if (!inspect && !probe && !"launch".equals(action)) throw new IllegalArgumentException();
            Integer user = !inspect && arguments.containsKey("userId")
                    ? Integer.valueOf(arguments.getString("userId")) : null;
            if (user != null && user < 0) throw new IllegalArgumentException();

            stage = "read";
            waitForIdleSync();
            Context context = getTargetContext();
            if (!"com.clonebox.app".equals(context.getPackageName())) throw new SecurityException();
            CloneStore store = new CloneStore(context);
            CloneRecord selected = null;
            int count = 0, configured = 0;
            for (CloneRecord card : store.read()) {
                if (!target.equals(card.packageName)) continue;
                count++;
                if (card.latitude != null && card.longitude != null) configured++;
                else if (!probe) continue;
                if (selected == null && (user == null || card.userId == user)) selected = card;
            }
            if (inspect) {
                result.putInt("count", count);
                result.putInt("configured", configured);
                MapSettings maps = new MapSettings(context);
                result.putBoolean("mapKeyAvailable", !maps.key().isEmpty());
            } else {
                stage = "select";
                if (selected == null) throw new IllegalStateException();
                boolean first = !selected.opened;
                launchAndCheck(context, store, selected);
                result.putBoolean("firstOpen", first);
                result.putBoolean("transition", transition);
                if (transition != first) throw new IllegalStateException("Unexpected launch transition");
                result.putBoolean("dispatched", true);
                result.putBoolean("coordinatesUnchanged", true);
            }
        } catch (Exception | LinkageError failure) {
            result.putString("stage", stage);
            result.putString("error", failure.getClass().getSimpleName());
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        finish(Activity.RESULT_OK, result);
    }

    private void launchAndCheck(Context context, CloneStore store, CloneRecord card) throws Exception {
        Double lat = card.latitude, lon = card.longitude;
        stage = "foreground";
        ActivityMonitor foreground = addMonitor(MainActivity.class.getName(), null, false);
        home = (MainActivity) waitForMonitorWithTimeout(foreground, 18000);
        removeMonitor(foreground);
        if (home == null) throw new IllegalStateException();
        waitForIdleSync();
        ActivityMonitor monitor = new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (ENTRY.equals(intent.getComponent())) requested = true;
                return null; // Observe only. Android performs the actual launch.
            }
        };
        addMonitor(monitor);
        try {
            stage = "launch";
            // Use the same path as the card's launch button. It runs the engine asynchronously.
            runOnMainSync(() -> {
                home.launch(card);
                transition = hasTransition(home.getWindow().getDecorView());
            });
            if (!handoff.await(45, TimeUnit.SECONDS)) throw new IllegalStateException();
            // Finishing instrumentation terminates the host and any unconsumed IPC request.
            // The launcher is now in the background. Waiting on its UI queue
            // can hang if the device suspends the stopped activity.
            Thread.sleep(5000);
        } finally {
            removeMonitor(monitor);
        }

        stage = "verify";
        CloneRecord after = store.require(card.userId);
        if (!card.packageName.equals(after.packageName) || after.compatId == null || !after.opened
                || (card.compatId != null && !card.compatId.equals(after.compatId))
                || !java.util.Objects.equals(lat, after.latitude) || !java.util.Objects.equals(lon, after.longitude)) {
            throw new IllegalStateException();
        }
    }

    private static boolean hasTransition(android.view.View view) {
        if (view instanceof LaunchTransitionView) return true;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (hasTransition(group.getChildAt(i))) return true;
        }
        return false;
    }

    @Override public void callActivityOnPause(Activity activity) {
        super.callActivityOnPause(activity);
        if (requested && activity == home) handoff.countDown();
    }
}
