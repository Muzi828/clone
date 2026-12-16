package com.clonebox.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Viewport-only raster cache. No prefetch, no global HTTP cache, no background map downloads. */
public final class TileStore implements AutoCloseable {
    public static final String DEFAULT_TEMPLATE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
    public static final String USER_AGENT = "CloneBox/0.1.0 (+https://github.com/Muzi828/clone)";
    private static final String PREFS = "map_provider";
    private static final long FALLBACK_TTL = TimeUnit.DAYS.toMillis(7);
    private static final long DISK_LIMIT = 64L * 1024 * 1024;
    private static final int RESPONSE_LIMIT = 2 * 1024 * 1024;
    private static final Object DISK_LOCK = new Object();

    /** Set before creating the next map View. Provider must permit interactive raster use. */
    public static void configureProvider(Context context, String template, String attribution, String copyrightUrl) {
        validateTemplate(template);
        if (attribution == null || attribution.trim().isEmpty() || attribution.length() > 140)
            throw new IllegalArgumentException("地图来源署名不能为空，且不能超过 140 字符");
        validateHttps(copyrightUrl);
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("template", template).putString("attribution", attribution)
                .putString("copyright", copyrightUrl).commit()) throw new IllegalStateException("无法保存地图来源");
    }
    private static void validateTemplate(String template) {
        if (template == null || !template.contains("{z}") || !template.contains("{x}") || !template.contains("{y}"))
            throw new IllegalArgumentException("地图地址必须包含 {z}、{x}、{y}");
        validateHttps(template.replace("{z}", "0").replace("{x}", "0").replace("{y}", "0"));
    }
    private static void validateHttps(String value) {
        try {
            URL url = new URL(value);
            if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null)
                throw new IllegalArgumentException("地图服务必须使用无内嵌账号的 HTTPS 地址");
        } catch (IOException | NullPointerException error) { throw new IllegalArgumentException("无效的 HTTPS 地图地址", error); }
    }

    static final class Key {
        final int z, x, y;
        Key(int z, int x, int y) { this.z=z; this.x=x; this.y=y; }
        String filename() { return z + "_" + x + "_" + y; }
        @Override public int hashCode() { return 31 * (31 * z + x) + y; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key k=(Key)other; return z==k.z && x==k.x && y==k.y;
        }
    }
    private static final class Entry {
        Bitmap bitmap; long expires, lifetime=FALLBACK_TTL; String etag="", modified="";
        boolean mustValidate, noStore, noCache;
    }
    private static final class Failure {
        final long until; final String message;
        Failure(long until, String message) { this.until=until; this.message=message; }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(48), runnable -> { Thread thread=new Thread(runnable,"CloneBox-map"); thread.setDaemon(true); return thread; });
    private final LruCache<Key,Entry> memory = new LruCache<Key,Entry>(16*1024*1024) {
        @Override protected int sizeOf(Key key, Entry entry) { return entry.bitmap.getAllocationByteCount(); }
    };
    private final Set<Key> pending=ConcurrentHashMap.newKeySet();
    private final Set<Key> validated=ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<Key,Failure> failures=new ConcurrentHashMap<>();
    private final Set<HttpURLConnection> connections=ConcurrentHashMap.newKeySet();
    private volatile Set<Key> visible=new HashSet<>();
    private volatile boolean closed;
    private volatile long serverRetryAt;
    private final File directory;
    private final SharedPreferences preferences;
    private final String backoffKey;
    private final String template, attribution, copyrightUrl;
    private final Runnable changed;
    private final Runnable notification;
    private int diskWrites;

    TileStore(Context context, Runnable changed) {
        this.changed=changed;
        notification=() -> { if(!closed) this.changed.run(); };
        SharedPreferences prefs=context.getApplicationContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        preferences=prefs;
        String configured=prefs.getString("template",DEFAULT_TEMPLATE);
        try { validateTemplate(configured); } catch (IllegalArgumentException invalid) { configured=DEFAULT_TEMPLATE; }
        template=configured;
        backoffKey="backoff-"+digest(template);
        serverRetryAt=prefs.getLong(backoffKey,0);
        attribution=prefs.getString("attribution","© OpenStreetMap contributors");
        copyrightUrl=prefs.getString("copyright","https://www.openstreetmap.org/copyright");
        directory=new File(context.getCacheDir(),"map-tiles/"+digest(template));
        workers.allowCoreThreadTimeOut(true);
    }
    String attribution() { return attribution; }
    String copyrightUrl() { return copyrightUrl; }
    Bitmap peek(Key key) {
        Entry entry=memory.get(key);
        if(entry==null || (entry.mustValidate && entry.expires<System.currentTimeMillis() && !validated.contains(key))) return null;
        return entry.bitmap;
    }
    void setVisible(List<Key> keys) {
        if(closed) return;
        Set<Key> next=new HashSet<>(keys);
        boolean viewportChanged=!visible.equals(next);
        for(Key previous:visible) {
            Entry entry=memory.get(previous);
            if(entry!=null && entry.noStore && !next.contains(previous)) memory.remove(previous);
        }
        visible=next;
        validated.retainAll(next);
        if(failures.size()>256) failures.keySet().removeIf(key -> !next.contains(key));
        if(viewportChanged) dispatch();
        for(Key key:keys) {
            Entry cached=memory.get(key);
            long now=System.currentTimeMillis();
            if(cached!=null && (cached.noStore || cached.expires>now || validated.contains(key))) continue;
            Failure failure=failures.get(key);
            if((failure!=null && failure.until>now) || pending.contains(key)) continue;
            if(!pending.add(key)) continue;
            try { workers.execute(() -> load(key)); }
            catch(RejectedExecutionException busy) { pending.remove(key); }
        }
    }
    String status() {
        boolean cached=false;
        for(Key key:visible) {
            if(failures.containsKey(key)) {
                cached=peek(key)!=null;
                if(serverRetryAt>System.currentTimeMillis()) return "地图服务暂不可用，稍后再试；仍可输入坐标";
                return cached ? "网络不可用，正在显示缓存；点击重试" : "部分地图未加载，点击重试；仍可输入坐标";
            }
        }
        return "";
    }
    void retry() {
        // A manual retry never bypasses a server Retry-After / policy backoff.
        if(serverRetryAt<=System.currentTimeMillis()) for(Key key:visible) { failures.remove(key); validated.remove(key); }
        dispatch();
    }
    private void load(Key key) {
        try {
            if(closed || !visible.contains(key)) return;
            Entry entry=memory.get(key);
            if(entry==null) {
                entry=readDisk(key);
                if(entry!=null) { memory.put(key,entry); dispatch(); }
            }
            if(entry!=null && entry.expires>System.currentTimeMillis()) { failures.remove(key); return; }
            if(serverRetryAt>System.currentTimeMillis()) throw new IOException("服务请求暂缓");
            if(closed || !visible.contains(key)) return;
            fetch(key,entry);
            validated.add(key);
            failures.remove(key);
        } catch(Exception unavailable) {
            if(!closed) failures.put(key,new Failure(Math.max(System.currentTimeMillis()+30_000,serverRetryAt),"地图网络不可用"));
        } finally { pending.remove(key); dispatch(); }
    }
    private void fetch(Key key, Entry existing) throws IOException {
        String address=template.replace("{z}",String.valueOf(key.z)).replace("{x}",String.valueOf(key.x)).replace("{y}",String.valueOf(key.y));
        HttpURLConnection connection=(HttpURLConnection)new URL(address).openConnection();
        connections.add(connection);
        try {
            connection.setConnectTimeout(7000); connection.setReadTimeout(9000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent",USER_AGENT);
            connection.setRequestProperty("Accept","image/png,image/jpeg,image/webp");
            // Do not set useCaches(false), Cache-Control:no-cache, or Pragma:no-cache.
            if(existing!=null) {
                if(!existing.etag.isEmpty()) connection.setRequestProperty("If-None-Match",existing.etag);
                if(!existing.modified.isEmpty()) connection.setRequestProperty("If-Modified-Since",existing.modified);
            }
            int code=connection.getResponseCode();
            if(code==429 || code==503 || code==403 || code==418) {
                long delay=code==403 || code==418 ? 300_000 : 60_000;
                String retry=connection.getHeaderField("Retry-After");
                if(retry!=null) {
                    try { delay=Math.max(delay,Math.min(TimeUnit.DAYS.toMillis(1),Long.parseLong(retry)*1000L)); }
                    catch(NumberFormatException date) { delay=Math.max(delay,connection.getHeaderFieldDate("Retry-After",0)-System.currentTimeMillis()); }
                }
                serverRetryAt=Math.max(serverRetryAt,System.currentTimeMillis()+delay);
                preferences.edit().putLong(backoffKey,serverRetryAt).apply();
                throw new IOException("Tile service HTTP "+code);
            }
            if(code==304 && existing!=null) {
                applyCacheHeaders(existing,connection);
                if(existing.noStore) deleteDisk(key); else writeMetadata(key,existing);
                memory.put(key,existing); return;
            }
            if(code!=200) throw new IOException("Tile HTTP "+code);
            byte[] bytes;
            try(InputStream input=connection.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192]; int count;
                while((count=input.read(buffer))!=-1) {
                    if(closed || output.size()+count>RESPONSE_LIMIT) throw new IOException("Tile response aborted");
                    output.write(buffer,0,count);
                }
                bytes=output.toByteArray();
            }
            BitmapFactory.Options bounds=new BitmapFactory.Options(); bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            if(bounds.outWidth<=0 || bounds.outHeight<=0 || bounds.outWidth>1024 || bounds.outHeight>1024)
                throw new IOException("Invalid tile image");
            BitmapFactory.Options options=new BitmapFactory.Options(); options.inPreferredConfig=Bitmap.Config.RGB_565;
            Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
            if(bitmap==null) throw new IOException("Cannot decode tile");
            Entry entry=new Entry(); entry.bitmap=bitmap; applyCacheHeaders(entry,connection);
            memory.put(key,entry);
            if(entry.noStore) deleteDisk(key); else writeDisk(key,bytes,entry);
        } finally { connections.remove(connection); connection.disconnect(); }
    }
    private static void applyCacheHeaders(Entry entry,HttpURLConnection connection) {
        long now=System.currentTimeMillis(), ttl=entry.lifetime;
        String cache=connection.getHeaderField("Cache-Control");
        boolean maxAge=false;
        if(cache!=null) {
            entry.noStore=false; entry.mustValidate=false; entry.noCache=false; ttl=FALLBACK_TTL;
            for(String directive:cache.toLowerCase(Locale.ROOT).split(",")) {
                String item=directive.trim();
                if(item.equals("no-store")) entry.noStore=true;
                if(item.equals("no-cache") || item.startsWith("no-cache=")) { entry.mustValidate=true; entry.noCache=true; }
                if(item.equals("must-revalidate")) entry.mustValidate=true;
                if(item.startsWith("max-age=")) {
                    try { ttl=Math.max(0,Math.min(TimeUnit.DAYS.toMillis(365),Long.parseLong(item.substring(8).replace("\"",""))*1000L)); maxAge=true; }
                    catch(NumberFormatException ignored) { }
                }
            }
        }
        if(!maxAge && connection.getHeaderField("Expires")!=null)
            ttl=Math.max(0,connection.getHeaderFieldDate("Expires",now)-connection.getHeaderFieldDate("Date",now));
        if(entry.noCache) ttl=0;
        entry.lifetime=ttl;
        long age=0;
        try { age=Math.max(0,Long.parseLong(connection.getHeaderField("Age")))*1000L; } catch(Exception ignored) { }
        long apparentAge=Math.max(0,now-connection.getHeaderFieldDate("Date",now));
        entry.expires=now+Math.max(0,ttl-Math.max(age,apparentAge));
        String etag=connection.getHeaderField("ETag"), modified=connection.getHeaderField("Last-Modified");
        if(etag!=null) entry.etag=etag;
        if(modified!=null) entry.modified=modified;
    }
    private Entry readDisk(Key key) {
        synchronized(DISK_LOCK) {
            File image=new File(directory,key.filename()+".tile"), metadata=new File(directory,key.filename()+".meta");
            if(!image.isFile() || !metadata.isFile()) return null;
            try(FileInputStream input=new AtomicFile(metadata).openRead()) {
                Properties properties=new Properties(); properties.load(input);
                BitmapFactory.Options options=new BitmapFactory.Options(); options.inPreferredConfig=Bitmap.Config.RGB_565;
                Bitmap bitmap=BitmapFactory.decodeFile(image.getAbsolutePath(),options);
                if(bitmap==null) { deleteDisk(key); return null; }
                Entry entry=new Entry(); entry.bitmap=bitmap;
                entry.expires=Long.parseLong(properties.getProperty("expires","0"));
                entry.lifetime=Long.parseLong(properties.getProperty("lifetime",String.valueOf(FALLBACK_TTL)));
                entry.etag=properties.getProperty("etag",""); entry.modified=properties.getProperty("modified","");
                entry.mustValidate=Boolean.parseBoolean(properties.getProperty("mustValidate","false"));
                entry.noCache=Boolean.parseBoolean(properties.getProperty("noCache","false"));
                image.setLastModified(System.currentTimeMillis());
                return entry;
            } catch(Exception corrupt) { deleteDisk(key); return null; }
        }
    }
    private void writeDisk(Key key,byte[] bytes,Entry entry) {
        synchronized(DISK_LOCK) {
            if(closed) return;
            try {
                if(!directory.isDirectory() && !directory.mkdirs()) return;
                writeAtomic(new File(directory,key.filename()+".tile"),bytes);
                writeMetadata(key,entry);
                if(++diskWrites%12==0) trimDisk();
            } catch(IOException ignored) { /* Memory tiles still work if the cache is full. */ }
        }
    }
    private void writeMetadata(Key key,Entry entry) {
        synchronized(DISK_LOCK) {
            try {
                Properties properties=new Properties(); properties.setProperty("expires",String.valueOf(entry.expires));
                properties.setProperty("lifetime",String.valueOf(entry.lifetime));
                properties.setProperty("etag",entry.etag); properties.setProperty("modified",entry.modified);
                properties.setProperty("mustValidate",String.valueOf(entry.mustValidate));
                properties.setProperty("noCache",String.valueOf(entry.noCache));
                ByteArrayOutputStream bytes=new ByteArrayOutputStream(); properties.store(bytes,null);
                writeAtomic(new File(directory,key.filename()+".meta"),bytes.toByteArray());
            } catch(IOException ignored) { }
        }
    }
    private static void writeAtomic(File file,byte[] bytes) throws IOException {
        AtomicFile atomic=new AtomicFile(file); FileOutputStream output=atomic.startWrite();
        try { output.write(bytes); atomic.finishWrite(output); }
        catch(IOException failure) { atomic.failWrite(output); throw failure; }
    }
    private void deleteDisk(Key key) {
        synchronized(DISK_LOCK) {
            new AtomicFile(new File(directory,key.filename()+".tile")).delete();
            new AtomicFile(new File(directory,key.filename()+".meta")).delete();
        }
    }
    private void trimDisk() {
        File[] files=directory.listFiles((dir,name)->name.endsWith(".tile"));
        if(files==null) return;
        long total=0; for(File file:files) total+=file.length();
        if(total<=DISK_LIMIT) return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        for(File file:files) {
            if(total<=DISK_LIMIT*3/4) break;
            long length=file.length();
            if(file.delete()) { total-=length; new AtomicFile(new File(directory,file.getName().replace(".tile",".meta"))).delete(); }
        }
    }
    private static String digest(String value) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out=new StringBuilder(); for(int i=0;i<12;i++) out.append(String.format(Locale.ROOT,"%02x",bytes[i]&255));
            return out.toString();
        } catch(Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private void dispatch() { if(!closed) { main.removeCallbacks(notification); main.post(notification); } }
    @Override public void close() {
        closed=true; main.removeCallbacks(notification); workers.shutdownNow();
        for(HttpURLConnection connection:connections) connection.disconnect();
        pending.clear(); failures.clear(); validated.clear(); memory.evictAll();
    }
}
