package com.clonebox.app;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static android.view.ViewGroup.LayoutParams.*;
import static com.clonebox.app.Ui.*;

/** User-initiated checks only. PackageInstaller always requires the system confirmation. */
public final class UpdateActivity extends Activity {
    private Ui ui;
    private final AppUpdate updates=AppUpdate.get();
    private final Runnable listener=this::render;
    private TextView headline,details,version,action,secondary,notes,permission;
    private ProgressBar progress;
    private boolean awaitingGrant, expandedNotes;
    private long selectedCode;
    private String selectedHash;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state); Ui.privateWindow(this);
        getWindow().setStatusBarColor(0xfff3f7fc);
        ui=new Ui(this);
        if(state!=null) {
            awaitingGrant=state.getBoolean("grant");
            expandedNotes=state.getBoolean("notes");
            selectedCode=state.getLong("code"); selectedHash=state.getString("hash");
        }
        LinearLayout page=ui.stack(true); page.setBackgroundColor(0xfff3f7fc);
        LinearLayout bar=ui.stack(false);
        ImageView back=ui.icon(R.drawable.ui_back,INK,"返回"); ui.pad(back,13,13);
        ui.press(back,0,24,this::finish); bar.addView(back,ui.dp(50),MATCH_PARENT);
        bar.addView(ui.label("版本更新",18,INK,true),ui.weight());
        bar.addView(new View(this),ui.dp(50),1); page.addView(bar,MATCH_PARENT,ui.dp(54));
        ScrollView scroll=new ScrollView(this); page.addView(scroll,ui.fill());
        LinearLayout body=ui.stack(true); ui.pad(body,20,20); scroll.addView(body);
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_launcher);
        body.addView(logo,ui.dp(74),ui.dp(74));
        body.addView(ui.label("分身空间",20,INK,true),MATCH_PARENT,ui.dp(42));
        body.addView(ui.label("当前版本  "+AppUpdate.versionName(this),14,MUTED,false));
        body.addView(new View(this),1,ui.dp(25));
        LinearLayout card=ui.stack(true); card.setBackground(ui.bg(Color.WHITE,22)); ui.pad(card,20,21);
        body.addView(card,MATCH_PARENT,WRAP_CONTENT);
        headline=ui.label("正在检查更新",20,INK,true); card.addView(headline,MATCH_PARENT,WRAP_CONTENT);
        version=ui.label("",15,BLUE,true); ui.pad(version,0,6); card.addView(version,MATCH_PARENT,WRAP_CONTENT);
        details=ui.label("",14,MUTED,false); details.setLineSpacing(ui.dp(3),1);
        ui.pad(details,0,12); card.addView(details,MATCH_PARENT,WRAP_CONTENT);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); progress.setProgressTintList(ColorStateList.valueOf(BLUE));
        card.addView(progress,MATCH_PARENT,ui.dp(16));
        action=ui.label("",16,Color.WHITE,true); ui.press(action,BLUE,24,this::primary);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(MATCH_PARENT,ui.dp(49));lp.topMargin=ui.dp(12);
        card.addView(action,lp);
        secondary=ui.label("",14,BLUE,false); ui.press(secondary,0,14,()->{
            if (updates.state==AppUpdate.State.DOWNLOADING) updates.cancel(); else updates.check();
        });
        card.addView(secondary,MATCH_PARENT,ui.dp(46));
        permission=ui.label("请按系统提示确认安装。",13,MUTED,false);
        ui.pad(permission,4,14); body.addView(permission,MATCH_PARENT,WRAP_CONTENT);
        notes=ui.label("",14,INK,false); notes.setGravity(Gravity.START);
        notes.setLineSpacing(ui.dp(4),1); notes.setBackground(ui.bg(Color.WHITE,18)); ui.pad(notes,18,16);
        notes.setEllipsize(android.text.TextUtils.TruncateAt.END);
        notes.setOnClickListener(v->{ expandedNotes=!expandedNotes; render(); });
        body.addView(notes,MATCH_PARENT,WRAP_CONTENT);
        setContentView(page);
    }
    @Override protected void onResume(){ super.onResume(); updates.attach(this,listener); }
    @Override protected void onPause(){ updates.detach(listener); super.onPause(); }
    @Override protected void onDestroy(){
        if(isFinishing()) updates.leave();
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        state.putBoolean("grant",awaitingGrant); state.putBoolean("notes",expandedNotes);
        state.putLong("code",selectedCode); state.putString("hash",selectedHash);
    }
    private void primary(){
        switch(updates.state){
            case AVAILABLE: updates.download(); break;
            case READY: askInstall(); break;
            case INSTALLED: finish(); break;
            case INSTALLING: updates.retry("如未完成安装，请再次点安装更新。"); break;
            case CURRENT: case RETRY: updates.check(); break;
            default: break;
        }
    }
    private void askInstall(){
        try {
            if(getPackageManager().canRequestPackageInstalls()) { updates.install(); return; }
            selectedCode=updates.release.versionCode;
            selectedHash=updates.release.sha256;
            awaitingGrant=true;
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())));
        } catch (RuntimeException unavailable) {
            awaitingGrant=false; updates.retry("请在系统设置中找到分身空间，允许安装未知应用后重试。");
        }
    }
    private void render() {
        AppUpdate.State state=updates.state;
        ReleaseFeed.Release r=updates.release;
        if(awaitingGrant && state!=AppUpdate.State.CHECKING) {
            awaitingGrant=false;
            if(state==AppUpdate.State.READY && r!=null && selectedCode==r.versionCode && r.sha256.equals(selectedHash)){
                try { if(getPackageManager().canRequestPackageInstalls()) { updates.install(); return; } }
                catch(RuntimeException ignored) {}
                updates.retry("未获系统安装授权，安装包已保留。可再次点击安装更新。"); return;
            }
        }
        if(state==AppUpdate.State.CONFIRM) {
            Intent prompt=updates.takeConfirmation();
            if(prompt!=null) {
                try { startActivity(prompt); }
                catch(RuntimeException ex) { updates.retry("系统安装器未能打开，请检查设备安装限制。"); }
            }
            return;
        }
        String title,button=null,other=null;
        boolean busy=false;
        switch(state) {
            case CURRENT: title="已是最新版本"; button="重新检查"; break;
            case AVAILABLE: title="发现新版本"; button="下载更新"; break;
            case DOWNLOADING:
                title=updates.percent==100?"正在校验安装包":"正在下载"+(updates.percent<0?"":"  "+updates.percent+"%");
                busy=true; other="取消下载"; break;
            case READY: title="安装包已就绪"; button="安装更新"; other="重新检查"; break;
            case SUBMITTING: title="正在准备安装"; busy=true; break;
            case INSTALLING: title="等待系统确认"; button="重试安装"; break;
            case INSTALLED: title="更新完成"; button="返回"; break;
            case RETRY: title="检查更新失败"; button="重新检查"; break;
            default: title="正在检查更新"; busy=true;
        }
        headline.setText(title);
        details.setText(updates.message);
        details.setVisibility(updates.message==null || updates.message.trim().isEmpty() || title.equals(updates.message.trim())?View.GONE:View.VISIBLE);
        version.setVisibility(r==null?View.GONE:View.VISIBLE);
        if(r!=null) version.setText(r.versionName+(r.size>0?String.format(Locale.CHINA,"  ·  %.1f MB",r.size/1048576d):""));
        progress.setVisibility(busy?View.VISIBLE:View.GONE);
        progress.setIndeterminate(state!=AppUpdate.State.DOWNLOADING || updates.percent<0);
        if(state==AppUpdate.State.DOWNLOADING && updates.percent>=0) progress.setProgress(updates.percent);
        action.setVisibility(button==null?View.GONE:View.VISIBLE); action.setText(button);
        secondary.setVisibility(other==null?View.GONE:View.VISIBLE); secondary.setText(other);
        permission.setVisibility(state==AppUpdate.State.READY?View.VISIBLE:View.GONE);
        notes.setVisibility(r==null || r.notes==null || r.notes.trim().isEmpty()?View.GONE:View.VISIBLE);
        if(notes.getVisibility()==View.VISIBLE) {
            String summary=r.notes.split("构建提交",2)[0].trim().replace("`","");
            String header="CloneBox "+r.versionName+" 兼容性测试版";
            if(summary.startsWith(header)) summary=summary.substring(header.length()).trim();
            notes.setText((expandedNotes?"更新说明  ▴":"更新说明  ▾")+"\n\n"+summary);
            notes.setMaxLines(expandedNotes?Integer.MAX_VALUE:4);
            notes.setContentDescription(expandedNotes?"收起更新说明":"展开更新说明");
        }
    }
}
