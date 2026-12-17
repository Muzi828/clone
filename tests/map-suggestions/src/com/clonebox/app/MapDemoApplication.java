package com.clonebox.app;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import javax.net.ssl.HttpsURLConnection;

/** Local-only search fixtures. The APK must be an isolated debug build with no Internet permission. */
public final class MapDemoApplication extends Application {
    private static final String KEY = "00000000000000000000000000000000";

    @Override public void onCreate() {
        super.onCreate();
        if (!"com.clonebox.mapdemo".equals(getPackageName())
                || (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0
                || checkSelfPermission(android.Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Map fixture requires an offline debug sandbox");
        }
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                return new LocalConnection(url);
            }
        } : null);
        try {
            new MapSettings(this).save(KEY);
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot initialize demo map settings", failure);
        }
    }

    private static String response(URL url) {
        Uri uri = Uri.parse(url.toString());
        if (!"restapi.amap.com".equals(uri.getHost()) || !KEY.equals(uri.getQueryParameter("key"))) return null;
        String path = uri.getPath();
        if ("/v3/geocode/geo".equals(path)) return "{\"status\":\"1\",\"count\":\"0\",\"geocodes\":[]}";
        boolean tips = "/v3/assistant/inputtips".equals(path);
        if (!tips && !"/v5/place/text".equals(path)) return null;
        String q = uri.getQueryParameter("keywords");
        boolean empty = q == null || q.isEmpty() || "xxx".equals(q);
        String first = "abcd".equals(q) ? "上海图书馆东馆" : "上海图书馆";
        String rows = empty ? "" :
                "{\"id\":\"demo1\",\"name\":\"" + first + "\",\"district\":\"上海市徐汇区\","
                + "\"cityname\":\"上海市\",\"adname\":\"徐汇区\",\"address\":\"淮海中路1555号\","
                + "\"adcode\":\"310104\",\"location\":\"121.444140,31.207470\"},"
                + "{\"id\":[],\"name\":\"中山公园\",\"district\":\"上海市长宁区\","
                + "\"address\":\"长宁路780号\",\"adcode\":\"310105\",\"location\":[]},"
                + "{\"id\":\"demo3\",\"name\":\"上海博物馆\",\"district\":\"上海市黄浦区\","
                + "\"cityname\":\"上海市\",\"adname\":\"黄浦区\",\"address\":\"人民大道201号\","
                + "\"adcode\":\"310101\",\"location\":\"121.475160,31.227160\"}";
        return "{\"status\":\"1\",\"info\":\"OK\",\"infocode\":\"10000\",\"count\":\""
                + (empty ? "0" : "3") + "\",\"" + (tips ? "tips" : "pois") + "\":[" + rows + "]}";
    }

    private static final class LocalConnection extends HttpsURLConnection {
        private final String json;
        LocalConnection(URL url) { super(url); json = response(url); }
        @Override public int getResponseCode() { return json == null ? HTTP_UNAVAILABLE : HTTP_OK; }
        @Override public InputStream getInputStream() throws IOException {
            if (json == null) throw new IOException("No offline response");
            return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        }
        @Override public void connect() { connected = true; }
        @Override public void disconnect() { connected = false; }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return "OFFLINE"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }
}
