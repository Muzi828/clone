package com.clonebox.app;

import android.content.Context;
import android.location.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;

/** System Geocoder first. Only an explicit text search can fall back to Photon. */
final class Places implements AutoCloseable {
    static final class Result {
        final Coordinates point;
        final String title;
        Result(Coordinates p,String title) { point=p; this.title=title; }
    }
    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int version;
    private Future<?> network;
    private long lastSearch;
    Places(Context c) { context = c.getApplicationContext(); }
    void cancel() {
        version++;
        ui.removeCallbacksAndMessages(null);
        if (network != null) { network.cancel(true); network=null; }
    }
    @Override public void close() { cancel(); worker.shutdownNow(); }

    void reverse(Coordinates p, Consumer<String> update) {
        cancel(); int id=version;
        ui.postDelayed(()->{
            if (id!=version) return;
            try {
                if (!Geocoder.isPresent()) return;
                new Geocoder(context,Locale.SIMPLIFIED_CHINESE).getFromLocation(p.latitude,p.longitude,1,items->{
                    if (!items.isEmpty()) ui.post(()->{
                        if (id==version) update.accept(name(items.get(0)));
                    });
                });
            } catch (RuntimeException unavailable) { /* The coordinates remain editable. */ }
        },850);
    }
    private static String name(Address a) {
        String line = a.getAddressLine(0);
        if (line==null || line.trim().isEmpty()) line=a.getFeatureName();
        if (line==null) return "";
        return line.trim().replaceFirst("^中国[,， ]*","");
    }
    void find(String q, Consumer<List<Result>> reply) {
        cancel(); int id=version;
        Runnable fallback=()->{
            if (id!=version || network!=null) return;
            if (lastSearch>0 && SystemClock.elapsedRealtime()-lastSearch<3000) {
                cancel(); reply.accept(Collections.emptyList()); return;
            }
            lastSearch=SystemClock.elapsedRealtime();
            network=worker.submit(()->{
                List<Result> hits=new ArrayList<>();
                try { photon(q,hits); } catch (Exception ignored) {}
                ui.post(()->{ if(id==version) { cancel(); reply.accept(hits); }});
            });
        };
        try {
            if (!Geocoder.isPresent()) { fallback.run(); return; }
            ui.postDelayed(fallback,4500);
            new Geocoder(context,Locale.SIMPLIFIED_CHINESE).getFromLocationName(q,6,new Geocoder.GeocodeListener() {
                @Override public void onError(String error) { ui.post(fallback); }
                @Override public void onGeocode(List<Address> addresses) {
                    List<Result> hits=new ArrayList<>();
                    for (Address a:addresses) if (a.hasLatitude() && a.hasLongitude()) {
                        try {
                            String label=name(a);
                            hits.add(new Result(new Coordinates(a.getLatitude(),a.getLongitude()),label.isEmpty()?q:label));
                        } catch (IllegalArgumentException invalid) { /* Skip unusable results. */ }
                    }
                    ui.post(()-> {
                        if(id!=version) return;
                        if(hits.isEmpty()) fallback.run();
                        else { cancel(); reply.accept(hits); }
                    });
                }
            });
        } catch (RuntimeException failed) { fallback.run(); }
    }
    private static void photon(String query,List<Result> hits) throws Exception {
        URL url=new URL("https://photon.komoot.io/api/?limit=6&q="+Uri.encode(query));
        HttpURLConnection conn=(HttpURLConnection)url.openConnection();
        conn.setConnectTimeout(4500); conn.setReadTimeout(5500);
        conn.setRequestProperty("User-Agent",TileStore.USER_AGENT);
        conn.setRequestProperty("Accept-Language","zh-CN,zh;q=0.9,en;q=0.5");
        conn.setInstanceFollowRedirects(false);
        try {
            if(conn.getResponseCode()!=200) return;
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try (InputStream in=conn.getInputStream()) {
                byte[] buf=new byte[4096]; int n;
                while((n=in.read(buf))!=-1) {
                    if(bytes.size()+n>512*1024 || Thread.currentThread().isInterrupted()) return;
                    bytes.write(buf,0,n);
                }
            }
            JSONArray items=new JSONObject(bytes.toString("UTF-8")).getJSONArray("features");
            for(int i=0;i<items.length();i++){
                JSONObject item=items.getJSONObject(i), props=item.getJSONObject("properties");
                JSONArray pos=item.getJSONObject("geometry").getJSONArray("coordinates");
                Set<String> parts=new LinkedHashSet<>();
                for(String key:new String[]{"name","district","city","state","country"}){
                    String part=props.optString(key,"").trim();
                    if (!part.isEmpty()) parts.add(part);
                }
                if (!parts.isEmpty()) {
                    String name=String.join(" · ",parts);
                    if (query.matches(".*[\u4e00-\u9fff].*") && !name.matches(".*[\u4e00-\u9fff].*"))
                        name=query+" · "+name;
                    hits.add(new Result(new Coordinates(pos.getDouble(1),pos.getDouble(0)),name));
                }
            }
        } finally { conn.disconnect(); }
    }
}
