package com.clonebox.runtimeprobe;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/** Verify that an internal activity keeps the launching task and receives the guest extras. */
public final class DetailActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text=new TextView(this);
        text.setPadding(64,148,64,64);
        text.setText("二级页面 · 正在返回首屏");
        setContentView(text);
    }
    @Override protected void onResume() {
        super.onResume();
        int task=getTaskId();
        boolean sameTask=task>=0 && task==getIntent().getIntExtra("sourceTask",-1);
        Log.i(RuntimeApp.TAG,"navigation detail sameTask="+sameTask);
        setResult(sameTask?RESULT_OK:RESULT_CANCELED,new Intent().putExtra("detailTask",task));
        getWindow().getDecorView().postDelayed(this::finish,400);
    }
}
