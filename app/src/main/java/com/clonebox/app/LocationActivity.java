package com.clonebox.app;

import android.app.*;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.clonebox.app.Ui.*;

public final class LocationActivity extends Activity {
    private Ui u;
    private final PhoneLocation phone=new PhoneLocation();
    private Places places;
    private PlaceMapView map;
    private TextView address, coordinate, target, apply, search, gps;
    private EditText query;
    private List<CloneRecord> records;
    private CloneRecord chosen;
    private Coordinates point;
    private String title="";
    private boolean edited, waitingForSettings;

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
        u=new Ui(this); places=new Places(this);
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean wide=config.screenWidthDp>config.screenHeightDp && config.screenWidthDp>=650 && config.screenHeightDp<500;
        LinearLayout body=u.stack(!wide); body.setBackgroundColor(Color.WHITE);
        if (wide) {
            LinearLayout controls=u.stack(true);
            header(controls); footer(controls);
            ScrollView scroll=new ScrollView(this); scroll.addView(controls); scroll.setFillViewport(true);
            body.addView(scroll,u.dp(320),MATCH_PARENT);
            LinearLayout viewport=u.stack(true); body.addView(viewport,u.weight());
            buildMap(viewport);
        } else {
            header(body); buildMap(body); footer(body);
        }
        setContentView(body);
        if(state!=null){
            edited=state.getBoolean("edited");
            query.setText(state.getString("query",""));
            if(state.containsKey("lat")) {
                point=new Coordinates(state.getDouble("lat"),state.getDouble("lon"));
                title=state.getString("address","");
                map.moveTo(point.latitude,point.longitude,state.getInt("zoom",16));
            } else map.moveTo(35,105,4);
        } else loadLocation();
        render();
    }
    private void header(LinearLayout body) {
        LinearLayout bar=u.stack(false);
        ImageView back=u.icon(R.drawable.ui_back,INK,"返回"); u.pad(back,13,13); u.press(back,0,25,this::finish);
        bar.addView(back,u.dp(50),MATCH_PARENT);
        bar.addView(u.label("位置保护",18,INK,true),u.weight());
        TextView help=u.label("说明",14,BLUE,false); u.press(help,0,18,()->new AlertDialog.Builder(this)
            .setTitle("地图与位置隐私")
            .setMessage("拖动地图或点按选点，中心图钉为准。坐标为 GPS / WGS84。应用位置会停止所选分身，重新打开后使用固定坐标，手机系统定位保持原样。\n\n地图区域由 OpenStreetMap 在线加载。系统地理编码服务可能联网解析坐标和地址，地址搜索失败时会尝试 Photon。网络不可用时仍可手动输入坐标。\n\n「我的位置」仅读取一次。分身与本应用共享系统权限，如需保护真实位置，建议拒绝定位并手动选点。")
            .setPositiveButton("知道了",null).show());
        bar.addView(help,u.dp(50),MATCH_PARENT);
        body.addView(bar,MATCH_PARENT,u.dp(50));
        LinearLayout row=u.stack(false); u.pad(row,14,6);
        query=new EditText(this); query.setSingleLine(); query.setHint("搜索地点或地址");
        query.setTextSize(15); query.setTextColor(INK);
        query.setBackground(u.bg(0xfff1f5fa,14)); u.pad(query,14,0);
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v,action,event)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH) return false;
            find(); return true;
        });
        row.addView(query,u.weight());
        search=u.label("搜索",15,BLUE,true); u.press(search,0,15,this::find);
        row.addView(search,u.dp(58),MATCH_PARENT);
        body.addView(row,MATCH_PARENT,u.dp(56));
    }
    private void buildMap(LinearLayout body) {
        FrameLayout area=new FrameLayout(this);
        map=new PlaceMapView(this); area.addView(map,MATCH_PARENT,MATCH_PARENT);
        map.setOnChangeListener(()->{
            if(point!=null && Math.abs(point.latitude-map.latitude())<1e-8 && Math.abs(point.longitude-map.longitude())<1e-8) return;
            select(new Coordinates(map.latitude(),map.longitude()),"",0);
        });
        LinearLayout zoom=u.stack(true); zoom.setElevation(u.dp(3)); zoom.setBackground(u.bg(Color.WHITE,14));
        for(int delta:new int[]{1,-1}){
            TextView key=u.label(delta==1?"＋":"−",22,INK,false);
            key.setContentDescription(delta==1?"放大地图":"缩小地图");
            u.press(key,0,14,()->map.zoomBy(delta)); zoom.addView(key,u.dp(44),u.dp(44));
        }
        FrameLayout.LayoutParams right=new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.END|Gravity.BOTTOM);
        right.setMargins(0,0,u.dp(14),u.dp(46)); area.addView(zoom,right);
        LinearLayout locate=u.stack(false); locate.setElevation(u.dp(3));
        locate.addView(u.icon(R.drawable.ui_cross,BLUE,null),u.dp(20),u.dp(20));
        gps=u.label("我的位置",14,BLUE,true); gps.setPadding(u.dp(6),0,0,0); locate.addView(gps);
        u.pad(locate,12,0); u.press(locate,Color.WHITE,22,this::locate);
        FrameLayout.LayoutParams left=new FrameLayout.LayoutParams(WRAP_CONTENT,u.dp(44),Gravity.START|Gravity.BOTTOM);
        left.setMargins(u.dp(14),0,0,u.dp(46)); area.addView(locate,left);
        body.addView(area,u.fill());
    }
    private void footer(LinearLayout body) {
        LinearLayout sheet=u.stack(true); u.pad(sheet,18,12);
        LinearLayout row=u.stack(false);
        LinearLayout pointInfo=u.stack(true);
        address=u.label("",16,INK,true); address.setSingleLine(); address.setEllipsize(TextUtils.TruncateAt.END);
        address.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        coordinate=u.label("",13,MUTED,false); coordinate.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        pointInfo.addView(address,MATCH_PARENT,WRAP_CONTENT); pointInfo.addView(coordinate,MATCH_PARENT,WRAP_CONTENT);
        row.addView(pointInfo,u.weight());
        TextView edit=u.label("手动输入",14,BLUE,false); u.press(edit,0,14,this::manual);
        row.addView(edit,u.dp(76),MATCH_PARENT);
        sheet.addView(row,MATCH_PARENT,u.dp(54));
        target=u.label("",15,INK,false); target.setSingleLine(); target.setEllipsize(TextUtils.TruncateAt.END);
        target.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        if(!records.isEmpty()) u.press(target,0,10,this::choose);
        sheet.addView(target,MATCH_PARENT,u.dp(46));
        apply=u.label("",16,INK,true); u.press(apply,YELLOW,24,this::save);
        sheet.addView(apply,MATCH_PARENT,u.dp(49));
        body.addView(sheet,MATCH_PARENT,WRAP_CONTENT);
    }
    private void render() {
        address.setText(point==null?"请在地图上选点":title.isEmpty()?"自定义位置":title);
        coordinate.setText(point==null?"也可以搜索或使用手机定位":String.format(Locale.US,"%.6f,  %.6f",point.latitude,point.longitude));
        target.setText(records.isEmpty()?"可以先选点，再添加分身":chosen==null?"应用到  ·  选择分身  ›":"应用到  ·  "+chosen.name+"  #"+chosen.userId+"  ›");
        apply.setText(records.isEmpty()?"添加分身":chosen==null?"选择分身":"应用到此分身");
    }
    private void choose() {
        String[] names=new String[records.size()];
        for(int i=0;i<names.length;i++) names[i]=records.get(i).name+"   #"+records.get(i).userId;
        new AlertDialog.Builder(this).setTitle("选择分身").setItems(names,(d,idx)->{
            chosen=records.get(idx);
            if(!edited) loadLocation();
            render();
        }).setNegativeButton("取消",null).show();
    }
    private void loadLocation() {
        if(chosen!=null && chosen.latitude!=null){
            point=new Coordinates(chosen.latitude,chosen.longitude); title=chosen.address;
            map.moveTo(point.latitude,point.longitude,16);
        } else { map.moveTo(35,105,4); point=null; title=""; }
    }
    private void select(Coordinates p,String label,int zoom) {
        cancelPending();
        point=p; title=label; edited=true;
        if(zoom>0) map.moveTo(p.latitude,p.longitude,zoom);
        render();
        if(label.isEmpty()) places.reverse(p,name->{ if(!isFinishing() && !name.isEmpty()){ title=name; render(); }});
    }
    private void save() {
        if(chosen==null && !records.isEmpty()) { choose(); return; }
        if(point==null && chosen!=null) { toast("请先点选位置、搜索地址或手动输入"); return; }
        Intent result=new Intent().putExtra("user",chosen==null?-1:chosen.userId).putExtra("hasPoint",point!=null);
        if(point!=null) result.putExtra("lat",point.latitude).putExtra("lon",point.longitude).putExtra("address",title);
        setResult(RESULT_OK,result); finish();
    }
    private EditText field(LinearLayout box,String hint,String value,boolean numeric){
        EditText edit=new EditText(this); edit.setSingleLine(); edit.setTextSize(16);
        edit.setHint(hint); edit.setContentDescription(hint);
        if(numeric) edit.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED);
        else edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        edit.setText(value); box.addView(edit,MATCH_PARENT,u.dp(54)); return edit;
    }
    private void manual() {
        cancelPending();
        LinearLayout box=u.stack(true); u.pad(box,20,4);
        EditText lat=field(box,"纬度",point==null?"":Double.toString(point.latitude),true);
        EditText lon=field(box,"经度",point==null?"":Double.toString(point.longitude),true);
        EditText label=field(box,"地点名称（可选）",title,false);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("手动输入 · WGS84").setView(box)
            .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        dialog.setOnShowListener(x->dialog.getButton(-1).setOnClickListener(v->{
            try {
                Coordinates next=Coordinates.parse(lat.getText().toString(),lon.getText().toString());
                String name=label.getText().toString().trim();
                if(point!=null && (next.latitude!=point.latitude || next.longitude!=point.longitude) && title.equals(name)) name="";
                select(next,name,16); dialog.dismiss();
            } catch(IllegalArgumentException e){lat.setError(e.getMessage()); lat.requestFocus();}
        }));
        dialog.show();
    }
    private void find() {
        String q=query.getText().toString().trim();
        if(q.isEmpty()){ query.setError("请输入地点名称或地址"); return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(),0);
        query.clearFocus();
        cancelPending();
        search.setText("查找中"); search.setEnabled(false);
        places.find(q,results->{
            search.setText("搜索"); search.setEnabled(true);
            if(isFinishing() || isDestroyed()) return;
            if(results.isEmpty()){toast("未找到地点或服务暂不可用，可直接点选地图或手动输入"); return;}
            String[] choices=new String[results.size()];
            for(int i=0;i<choices.length;i++) {
                Places.Result result=results.get(i);
                choices[i]=result.title+String.format(Locale.US,"\n%.5f, %.5f",result.point.latitude,result.point.longitude);
            }
            new AlertDialog.Builder(this).setTitle("选择地点").setItems(choices,(d,idx)->{
                Places.Result hit=results.get(idx); select(hit.point,hit.title,16);
            }).setNegativeButton("取消",null).show();
        });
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
        gps.setText("定位中…");
        phone.once(this,fix->{
            gps.setText("我的位置");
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
    private void cancelPending() {
        phone.cancel(); places.cancel();
        gps.setText("我的位置"); search.setText("搜索"); search.setEnabled(true);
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
        b.putInt("user",chosen==null?-1:chosen.userId); b.putBoolean("edited",edited);
        b.putString("query",query.getText().toString()); b.putInt("zoom",map.zoom());
        if(point!=null) { b.putDouble("lat",point.latitude); b.putDouble("lon",point.longitude); b.putString("address",title); }
    }
    @Override protected void onStop(){ if(places!=null)cancelPending(); super.onStop(); }
    @Override protected void onDestroy(){ if(places!=null)places.close(); super.onDestroy(); }
}
