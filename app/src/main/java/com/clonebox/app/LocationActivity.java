package com.clonebox.app;

import android.app.*;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.clonebox.app.Ui.*;

public final class LocationActivity extends Activity {
    private Ui u;
    private final PhoneLocation phone=new PhoneLocation();
    private Places places;
    private String amapKey;
    private PlaceMapView map;
    private TextView address, coordinateHint;
    private CoordinateView coordinate;
    private ImageView gps;
    private ProgressBar locating;
    private PlaceSearchView search;
    private List<CloneRecord> records;
    private CloneRecord chosen;
    private MapViewportState history;
    private boolean browsed;
    private Coordinates point;
    private String title="";
    private boolean waitingForSettings;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.privateWindow(this); getWindow().setStatusBarColor(Color.WHITE);
        setResult(RESULT_CANCELED);
        try { records=new CloneStore(this).read(); }
        catch(Exception e) { toast("无法读取分身列表"); finish(); return; }
        int id=state!=null?state.getInt("user",-1):getIntent().getIntExtra("user",-1);
        for(CloneRecord c:records) if(c.userId==id) chosen=c;
        if(id>=0 && chosen==null) { toast("分身不存在，请返回首页刷新"); finish(); return; }
        if(records.size()==1) chosen=records.get(0);
        history=new MapViewportState(this,records);
        amapKey=new MapSettings(this).key();
        u=new Ui(this); places=new Places(this,amapKey);
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean wide=config.screenWidthDp>config.screenHeightDp && config.screenWidthDp>=540 && config.screenHeightDp<500;
        LinearLayout body=u.stack(!wide); body.setBackgroundColor(Color.WHITE);
        if (wide) {
            LinearLayout controls=u.stack(true);
            header(controls); footer(controls);
            ScrollView scroll=new ScrollView(this); scroll.addView(controls); scroll.setFillViewport(true);
            body.addView(scroll,u.dp(300),MATCH_PARENT);
            LinearLayout viewport=u.stack(true); body.addView(viewport,u.weight());
            buildMap(viewport);
        } else {
            header(body); buildMap(body); footer(body);
        }
        FrameLayout root=new FrameLayout(this);
        root.addView(body,MATCH_PARENT,MATCH_PARENT);
        if(search!=null) search.attachResults(root);
        setContentView(root);
        if(state!=null && search!=null) search.restore(state.getString("query",""));
        loadLocation();
        render();
    }
    private void header(LinearLayout body) {
        LinearLayout bar=u.stack(false);
        ImageView back=u.icon(R.drawable.ui_back,INK,"返回"); u.pad(back,13,13); u.press(back,0,25,this::finish);
        bar.addView(back,u.dp(50),MATCH_PARENT);
        bar.addView(u.label("位置保护",18,INK,true),u.weight());
        bar.addView(new View(this),u.dp(50),1);
        body.addView(bar,MATCH_PARENT,u.dp(50));
        if (!amapKey.isEmpty()) {
            search=new PlaceSearchView(this,amapKey,()->{
                phone.cancel();
                locating(false);
            },hit->select(hit.point,hit.title,17));
            body.addView(search,MATCH_PARENT,WRAP_CONTENT);
        }
    }
    private void buildMap(LinearLayout body) {
        FrameLayout area=new FrameLayout(this);
        map=new PlaceMapView(this,amapKey); area.addView(map,MATCH_PARENT,MATCH_PARENT);
        map.setOnChangeListener(()->{
            browsed=true;
            if(point!=null && Math.abs(point.latitude-map.latitude())<1e-8 && Math.abs(point.longitude-map.longitude())<1e-8) return;
            select(new Coordinates(map.latitude(),map.longitude()),"",0);
        });
        LinearLayout controls=u.stack(true);
        controls.setClipToPadding(false);
        FrameLayout locate=new FrameLayout(this);
        locate.setElevation(u.dp(3));
        gps=u.icon(R.drawable.ui_cross,BLUE,"我的位置");
        u.pad(gps,12,12);
        u.press(gps,Color.WHITE,14,this::locate);
        locate.addView(gps,MATCH_PARENT,MATCH_PARENT);
        locating=new ProgressBar(this);
        locating.setContentDescription("正在定位");
        locating.setVisibility(View.GONE);
        locate.addView(locating,new FrameLayout.LayoutParams(u.dp(23),u.dp(23),Gravity.CENTER));
        controls.addView(locate,u.dp(48),u.dp(48));
        LinearLayout zoom=u.stack(true); zoom.setElevation(u.dp(3)); zoom.setBackground(u.bg(Color.WHITE,14));
        for(int delta:new int[]{1,-1}){
            TextView key=u.label(delta==1?"＋":"−",22,INK,false);
            key.setContentDescription(delta==1?"放大地图":"缩小地图");
            u.press(key,0,14,()->map.zoomBy(delta)); zoom.addView(key,u.dp(48),u.dp(48));
        }
        LinearLayout.LayoutParams group=new LinearLayout.LayoutParams(u.dp(48),WRAP_CONTENT);
        group.topMargin=u.dp(10); controls.addView(zoom,group);
        if (amapKey.isEmpty()) zoom.setVisibility(View.GONE);
        u.pad(controls,5,5);
        FrameLayout.LayoutParams right=new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.END|Gravity.BOTTOM);
        right.setMargins(0,0,u.dp(9),u.dp(41)); area.addView(controls,right);
        body.addView(area,u.fill());
    }
    private void footer(LinearLayout body) {
        LinearLayout sheet=u.stack(true); u.pad(sheet,18,12);
        address=u.label("",16,INK,true); address.setSingleLine(); address.setEllipsize(TextUtils.TruncateAt.END);
        address.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        sheet.addView(address,MATCH_PARENT,WRAP_CONTENT);
        coordinateHint=u.label("",13,MUTED,false);
        coordinateHint.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        coordinateHint.setPadding(0,u.dp(3),0,u.dp(14));
        sheet.addView(coordinateHint,MATCH_PARENT,WRAP_CONTENT);
        coordinate=new CoordinateView(u);
        sheet.addView(coordinate,MATCH_PARENT,WRAP_CONTENT);
        TextView apply=u.label("应用地址",16,Color.WHITE,true); u.press(apply,BLUE,24,this::save);
        sheet.addView(apply,MATCH_PARENT,u.dp(49));
        body.addView(sheet,MATCH_PARENT,WRAP_CONTENT);
    }
    private void render() {
        boolean offline=amapKey.isEmpty();
        address.setText(point==null?(offline?"尚未选定地址":"请在地图上选点"):title.isEmpty()?"已选位置":title);
        coordinateHint.setVisibility(point==null?View.VISIBLE:View.GONE);
        coordinateHint.setText(offline?"点右侧定位图标获取位置":"也可以搜索或使用手机定位");
        coordinate.show(point);
    }
    private void loadLocation() {
        MapViewportState.Viewport last=history.restore(chosen);
        if(last!=null) {
            point=last.point; title=last.address;
            map.moveTo(point.latitude,point.longitude,last.zoom);
        } else if(chosen!=null && chosen.latitude!=null){
            point=new Coordinates(chosen.latitude,chosen.longitude); title=chosen.address;
            map.moveTo(point.latitude,point.longitude,16);
        } else { map.moveTo(35,105,4); point=null; title=""; }
    }
    private void select(Coordinates p,String label,int zoom) {
        cancelPending();
        browsed=true; point=p; title=label;
        if(zoom>0) map.moveTo(p.latitude,p.longitude,zoom);
        render();
        if(label.isEmpty()) places.reverse(p,name->{ if(!isFinishing() && !name.isEmpty()){ title=name; render(); }});
    }
    private void save() {
        if(point==null) { toast(amapKey.isEmpty()?"请先获取手机定位":"请先点选位置或搜索地址"); return; }
        cancelPending();
        Intent result=new Intent().putExtra("hasPoint",true).putExtra("lat",point.latitude)
                .putExtra("lon",point.longitude).putExtra("address",title);
        if(chosen!=null || records.isEmpty()) {
            applyAddress(result,chosen==null?-1:chosen.userId);
            return;
        }
        AddressDialogs.choose(this,records,title.isEmpty()?coordinate.summary():title,
                id->applyAddress(result,id));
    }
    private void applyAddress(Intent result,int userId) {
        history.attach(result,userId,map.zoom());
        setResult(RESULT_OK,result.putExtra("user",userId));
        finish();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (search!=null && event.getActionMasked()==MotionEvent.ACTION_DOWN)
            search.dismissOutside(event);
        return super.dispatchTouchEvent(event);
    }
    @Override public void onBackPressed() {
        if (search==null || !search.dismiss()) super.onBackPressed();
    }
    private void locate() {
        cancelPending();
        if(!PhoneLocation.allowed(this)){PhoneLocation.ask(this); return;}
        if(!PhoneLocation.enabled(this)){
            new AlertDialog.Builder(this).setTitle("手机定位服务已关闭").setMessage("请打开系统定位，返回后会再次尝试。")
                .setNegativeButton("取消",null).setPositiveButton("去开启",(d,w)->{
                    waitingForSettings=true; PhoneLocation.settings(this,false);
                }).show();
            return;
        }
        locating(true);
        phone.once(this,fix->{
            locating(false);
            if(fix==null){toast("暂未取得手机位置，请到开阔处重试或手动选点"); return;}
            boolean coarse=!PhoneLocation.fine(this);
            select(new Coordinates(fix.getLatitude(),fix.getLongitude()),"",coarse?13:17);
            toast((coarse?"大致位置":"已获取手机位置")+(fix.hasAccuracy()?"，精度约 "+Math.round(fix.getAccuracy())+" 米":""));
        });
    }
    @Override public void onRequestPermissionsResult(int id,String[] perms,int[] grants) {
        super.onRequestPermissionsResult(id,perms,grants);
        if(id==PhoneLocation.REQUEST) {
            if(PhoneLocation.allowed(this)) locate(); else PhoneLocation.denied(this);
        }
    }
    private void locating(boolean busy) {
        gps.setEnabled(!busy);
        gps.setImageAlpha(busy?0:255);
        gps.setImportantForAccessibility(busy?View.IMPORTANT_FOR_ACCESSIBILITY_NO:View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        locating.setVisibility(busy?View.VISIBLE:View.GONE);
    }
    private void cancelPending() {
        phone.cancel(); places.cancel();
        locating(false);
        if(search!=null) search.dismiss();
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    @Override protected void onResume(){
        super.onResume();
        if(waitingForSettings) {
            waitingForSettings=false;
            if(PhoneLocation.enabled(this)) locate();
        }
    }
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        if(map==null)return;
        b.putInt("user",chosen==null?-1:chosen.userId);
        if(search!=null) b.putString("query",search.text());
    }
    @Override protected void onPause() {
        // A general map opened without edits must keep the original card as owner.
        if(map!=null && point!=null && (chosen!=null || browsed))
            history.remember(chosen,point,title,map.zoom());
        super.onPause();
    }
    @Override protected void onStop(){ if(places!=null)cancelPending(); super.onStop(); }
    @Override protected void onDestroy(){
        if(search!=null) search.close();
        if(places!=null) places.close();
        super.onDestroy();
    }
}
