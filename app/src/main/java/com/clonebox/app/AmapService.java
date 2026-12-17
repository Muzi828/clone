package com.clonebox.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Official Web Service endpoints. The personal key is sent to this HTTPS origin only. */
final class AmapService implements AutoCloseable {
    static final String NOT_CONFIGURED = "高德地图未配置";
    static final class Unavailable extends IOException {
        final boolean unsupported;
        Unavailable(String message) { this(message,false); }
        Unavailable(String message,boolean unsupported) { super(message); this.unsupported=unsupported; }
    }
    private final String key;
    private volatile boolean closed, poiOnly;
    private final Set<HttpsURLConnection> active=ConcurrentHashMap.newKeySet();
    AmapService(String key) { this.key=normalizeKey(key); }
    static String normalizeKey(String key) { return key==null ? "" : key.trim(); }
    boolean configured() { return !key.isEmpty(); }
    private static String lonLat(Coordinates p) {
        return String.format(Locale.US,"%.6f,%.6f",p.longitude,p.latitude);
    }
    private byte[] fetch(String path,String params,int maxBytes) throws Unavailable {
        if(!configured()) throw new Unavailable(NOT_CONFIGURED);
        if(closed || Thread.currentThread().isInterrupted()) throw new Unavailable("已取消");
        HttpsURLConnection conn=null;
        try {
            URL url=new URL("https://restapi.amap.com/"+path+"?"+params+"&key="+Uri.encode(key));
            conn=(HttpsURLConnection)url.openConnection();
            active.add(conn);
            if(closed || Thread.currentThread().isInterrupted()) throw new Unavailable("已取消");
            conn.setConnectTimeout(5000); conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(false); conn.setUseCaches(false);
            int code=conn.getResponseCode();
            if(code==404 || code==405 || code==410 || code==501)
                throw new Unavailable("高德服务接口不可用",true);
            if(code!=200) throw new Unavailable(code==429?"高德请求频繁，请稍后再试":"高德服务暂不可用");
            try(InputStream in=conn.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] b=new byte[8192]; int n;
                while((n=in.read(b))!=-1) {
                    if(closed || Thread.currentThread().isInterrupted() || out.size()+n>maxBytes)
                        throw new Unavailable("地图响应中断");
                    out.write(b,0,n);
                }
                return out.toByteArray();
            }
        } catch(Unavailable e) { throw e; }
        catch(Exception e) { throw new Unavailable("高德连接失败，请检查网络"); }
        finally { if(conn!=null && active.remove(conn)) conn.disconnect(); }
    }
    private static JSONObject parse(byte[] bytes) throws Unavailable {
        try {
            JSONObject data=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
            if("1".equals(data.optString("status"))) return data;
            switch(data.optString("infocode",data.optString("info"))) {
                case "10002": case "10012": case "SERVICE_NOT_AVAILABLE": case "INSUFFICIENT_PRIVILEGES":
                    throw new Unavailable("请检查高德 Web 服务 Key 和权限",true);
                case "10001": case "10005": case "10006":
                case "10007": case "10009": case "10013":
                    throw new Unavailable("请检查高德 Web 服务 Key 和权限");
                case "10003": case "10004": case "10010": case "10014":
                case "10015": case "10019": case "10020": case "10021": case "10029":
                    throw new Unavailable("高德配额或频率受限，请稍后再试");
                default: throw new Unavailable("高德服务暂不可用");
            }
        } catch(org.json.JSONException e) { throw new Unavailable("高德返回格式异常"); }
    }
    Bitmap image(Coordinates center,int zoom,int w,int h) throws Unavailable {
        int scale=zoom<AmapViewport.MAX_ZOOM && Math.max(w,h)<=640?2:1;
        byte[] bytes=fetch("v3/staticmap","location="+lonLat(center)+"&size="+w+"*"+h
                +"&zoom="+zoom+"&scale="+scale,4*1024*1024);
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
        if(options.outWidth<=0 && bytes.length<65536) parse(bytes);
        if(options.outWidth!=w*scale || options.outHeight!=h*scale) throw new Unavailable("高德底图尺寸异常");
        Bitmap result=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        if(result==null) throw new Unavailable("高德底图加载失败");
        return result;
    }
    List<Places.Result> suggest(String text) throws Unavailable {
        String q=Uri.encode(text);
        if(!poiOnly) {
            try {
                JSONObject data=parse(fetch("v3/assistant/inputtips",
                        "keywords="+q+"&datatype=poi&output=JSON",512*1024));
                return results(data.optJSONArray("tips"),true,null);
            } catch(Unavailable error) {
                // Only a missing endpoint or a denied service changes the route.
                // Quotas, network errors and an empty suggestion list never retry.
                if(!error.unsupported || closed || Thread.currentThread().isInterrupted()) throw error;
                poiOnly=true;
            }
        }
        return pois(q);
    }
    private List<Places.Result> pois(String q) throws Unavailable {
        JSONObject data=parse(fetch("v5/place/text","keywords="+q+"&page_size=8&page_num=1",512*1024));
        return results(data.optJSONArray("pois"),false,null);
    }
    List<Places.Result> search(String text) throws Unavailable {
        String q=Uri.encode(text);
        List<Places.Result> items=pois(q);
        if(items.isEmpty() && !Thread.currentThread().isInterrupted()) {
            JSONObject addresses=parse(fetch("v3/geocode/geo","address="+q,512*1024));
            return results(addresses.optJSONArray("geocodes"),false,text);
        }
        return items;
    }
    private static List<Places.Result> results(JSONArray a,boolean tips,String geocodeTitle) {
        List<Places.Result> out=new ArrayList<>();
        if(a==null) return out;
        for(int i=0;i<a.length() && out.size()<8;i++) {
            JSONObject item=a.optJSONObject(i);
            if(item==null) continue;
            String title=geocodeTitle==null ? value(item,"name") : geocodeTitle;
            if(title.isEmpty()) continue;
            Coordinates point=point(value(item,"location"));
            if(!tips && point==null) continue;
            String subtitle;
            if(geocodeTitle!=null) subtitle=value(item,"formatted_address");
            else {
                String district=tips ? value(item,"district") :
                        join(join(value(item,"pname"),value(item,"cityname")),value(item,"adname"));
                subtitle=join(district,value(item,"address"));
            }
            if(title.equals(subtitle)) subtitle="";
            Places.Result result=new Places.Result(point,title,subtitle);
            int index=0;
            for(; index<out.size(); index++) {
                Places.Result prior=out.get(index);
                if(!prior.title.equals(title)) continue;
                if(prior.subtitle.equals(subtitle) || (point!=null && prior.point!=null
                        && prior.point.latitude==point.latitude && prior.point.longitude==point.longitude)) {
                    if(prior.point==null && point!=null) out.set(index,result);
                    break;
                }
            }
            if(index==out.size()) out.add(result);
        }
        return out;
    }
    private static Coordinates point(String location) {
        String[] pos=location.split(",",-1);
        if(pos.length!=2) return null;
        try {
            Coordinates gcj=Coordinates.parse(pos[1],pos[0]);
            if(gcj.latitude==0 && gcj.longitude==0) return null;
            return MapCoordinates.toGps(gcj);
        } catch(IllegalArgumentException invalid) { return null; }
    }
    private static String join(String area,String detail) {
        if(area.isEmpty() || detail.startsWith(area)) return detail;
        if(detail.isEmpty() || area.endsWith(detail)) return area;
        for(int i=Math.min(Math.min(area.length(),detail.length()),32);i>=2;i--) {
            if(area.regionMatches(area.length()-i,detail,0,i)) return area+detail.substring(i);
        }
        return area+detail;
    }
    private static String value(JSONObject item,String key) {
        Object obj=item.opt(key);
        if(!(obj instanceof String)) return "";
        String text=((String)obj).trim();
        return "[]".equals(text) || "null".equalsIgnoreCase(text) ? "" : text;
    }
    String reverse(Coordinates point) throws Unavailable {
        JSONObject data=parse(fetch("v3/geocode/regeo","extensions=base&radius=250&location="
                +lonLat(MapCoordinates.toMap(point)),256*1024));
        JSONObject value=data.optJSONObject("regeocode");
        return value==null?"":value(value,"formatted_address");
    }
    void cancel() {
        for(HttpsURLConnection conn:active) if(active.remove(conn)) conn.disconnect();
    }
    @Override public void close() { closed=true; cancel(); }
}
