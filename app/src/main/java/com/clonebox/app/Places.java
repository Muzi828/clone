package com.clonebox.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Address search and reverse lookup are opt-in through the configured AMap key. */
final class Places implements AutoCloseable {
    static final class Result {
        // Suggestions can carry only a name. Explicit searches always resolve a point.
        final Coordinates point;
        final String title, subtitle;
        Result(Coordinates p,String title) { this(p,title,""); }
        Result(Coordinates p,String title,String subtitle) { point=p; this.title=title; this.subtitle=subtitle; }
    }
    private final AmapService amap;
    private final Handler ui = new Handler(Looper.getMainLooper());
    // A cancelled socket may take time to unblock. Keep a second slot for the latest text.
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private int version;
    private Future<?> network;
    private String pendingText, cachedText;
    private Consumer<List<Result>> onResults;
    private Consumer<String> onFailure;
    private List<Result> cachedTips;
    private long cachedAt;

    Places(Context c, String amapKey) {
        amap = new AmapService(amapKey);
    }

    void cancel() {
        version++;
        ui.removeCallbacksAndMessages(null);
        pendingText=null; onResults=null; onFailure=null;
        if (network != null) { network.cancel(true); network=null; amap.cancel(); }
    }
    @Override public void close() { cancel(); worker.shutdownNow(); amap.close(); }

    void reverse(Coordinates p, Consumer<String> update) {
        cancel();
        if (!amap.configured()) return;
        int id=version;
        ui.postDelayed(()->{
            if (id!=version) return;
            network=worker.submit(()->{
                try {
                    String result=amap.reverse(p);
                    ui.post(()->{ if(id==version) update.accept(result); });
                } catch(AmapService.Unavailable ignored) { /* Keep the selected point. */ }
            });
        },850);
    }

    void find(String q, Consumer<List<Result>> reply, Consumer<String> failure) {
        lookup(q,false,reply,failure);
    }
    void suggest(String q, Consumer<List<Result>> reply, Consumer<String> failure) {
        lookup(q,true,reply,failure);
    }
    private void lookup(String q, boolean tips, Consumer<List<Result>> reply, Consumer<String> failure) {
        String text=q==null ? "" : q.trim();
        if (tips && text.equals(pendingText)) {
            onResults=reply; onFailure=failure;
            return;
        }
        cancel();
        if (text.isEmpty()) { reply.accept(Collections.emptyList()); return; }
        if (!amap.configured()) {
            failure.accept(AmapService.NOT_CONFIGURED);
            return;
        }
        if (tips && text.equals(cachedText) && SystemClock.elapsedRealtime()-cachedAt<15_000L) {
            reply.accept(cachedTips);
            return;
        }
        if (tips) pendingText=text;
        onResults=reply; onFailure=failure;
        int id=version;
        network=worker.submit(()->{
            try {
                List<Result> hits=tips ? amap.suggest(text) : amap.search(text);
                ui.post(()->{
                    if(id!=version) return;
                    if(tips) {
                        cachedText=text; cachedTips=Collections.unmodifiableList(hits);
                        cachedAt=SystemClock.elapsedRealtime();
                    }
                    Consumer<List<Result>> done=onResults;
                    network=null; cancel();
                    done.accept(tips ? cachedTips : hits);
                });
            } catch(AmapService.Unavailable error) {
                ui.post(()->{
                    if(id!=version) return;
                    Consumer<String> failed=onFailure;
                    network=null; cancel();
                    failed.accept(error.getMessage());
                });
            }
        });
    }
}
