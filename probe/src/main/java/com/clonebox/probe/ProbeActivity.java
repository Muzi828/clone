package com.clonebox.probe;

import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationManager;
import android.database.Cursor;
import android.provider.MediaStore;
import android.widget.*;
import java.util.UUID;

public final class ProbeActivity extends Activity {
    private TextView report;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this); layout.setPadding(32,40,32,24); layout.setOrientation(1);
        ScrollView scroll = new ScrollView(this); scroll.addView(layout); setContentView(scroll);
        report = new TextView(this); report.setTextSize(16); report.setTextIsSelectable(true); layout.addView(report);
        Button refresh = new Button(this); refresh.setText("重新读取验收数据"); layout.addView(refresh); refresh.setOnClickListener(v -> check());
        Button picker = new Button(this); picker.setText("测试图库入口（应只显示已导入图片）"); layout.addView(picker);
        picker.setOnClickListener(v -> { try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 7); } catch(Exception e){ report.append("\n图库失败: "+e); } });
        Button mediaPicker = new Button(this); mediaPicker.setText("测试系统 Photo Picker 入口"); layout.addView(mediaPicker);
        mediaPicker.setOnClickListener(v -> { try { startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), 7); } catch(Exception e){report.append("\nPhoto Picker 失败: "+e);} });
        check();
    }
    private void check() {
        SharedPreferences p = getSharedPreferences("probe",0);
        if (!p.contains("id")) p.edit().putString("id",UUID.randomUUID().toString()).commit();
        StringBuilder s = new StringBuilder("分身验收探针\n\n此页不自动判定通过，请对照两个分身的配置。\n\n空间标识（两个分身应不同，重开后不变）:\n").append(p.getString("id", ""));
        s.append("\n\n应用私有目录:\n").append(getFilesDir());
        try {
            LocationManager manager = getSystemService(LocationManager.class);
            Location l = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            s.append("\n\nGPS: ").append(l==null ? "未获得位置" : l.getLatitude()+", "+l.getLongitude()+"\nmock="+l.isMock());
        } catch(Exception e) { s.append("\n\nGPS 错误: ").append(e); }
        try(Cursor cursor = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,new String[]{"_id","_display_name"},null,null,null)) {
            s.append("\n\n图库条目数: ").append(cursor==null ? "null" : cursor.getCount());
            if(cursor!=null) while(cursor.moveToNext()) s.append("\n").append(cursor.getString(1));
        } catch(Exception e) { s.append("\n\n图库被阻止: ").append(e.getClass().getSimpleName()); }
        s.append("\n\n验收要求：A/B 标识不同；位置分别等于设置值；图库中没有未授权照片。原版探针不应得到分身坐标。\n");
        report.setText(s);
        try {
            getSystemService(LocationManager.class).getCurrentLocation(LocationManager.GPS_PROVIDER, null, getMainExecutor(),
                    l -> report.append("\n当前定位回调: " + (l==null ? "null" : l.getLatitude()+", "+l.getLongitude()+" mock="+l.isMock())));
        } catch(Exception e) { report.append("\n当前定位 API 失败: "+e); }
    }
    @Override protected void onActivityResult(int req,int result,Intent data) {
        super.onActivityResult(req,result,data);
        if(req==7 && result==RESULT_OK && data!=null) {
            try(java.io.InputStream in=getContentResolver().openInputStream(data.getData())) {
                report.append("\n图片读取: "+(in!=null && in.read()!=-1 ? "成功" : "空文件"));
            } catch(Exception e) { report.append("\n图片读取失败: "+e); }
        }
    }
}
