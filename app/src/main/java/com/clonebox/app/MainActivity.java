package com.clonebox.app;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.lang.ref.WeakReference;

public final class MainActivity extends Activity {
    private static final int INK = 0xff18233e, BLUE = Ui.BLUE, MUTED = 0xff68748b;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean WORKING = new AtomicBoolean();
    private static WeakReference<MainActivity> active = new WeakReference<>(null);
    private CloneStore store; private CloneEngine engine;
    private List<CloneRecord> records = new ArrayList<>();
    private LinearLayout page; private boolean loadFailed;
    private Dialog progress;
    private LaunchTransitionView launchView;
    private int launchGeneration;
    private Runnable restoreLaunchBars;
    private String lastError = "无"; private int importingUser = -1;
    private HomeView dashboard;
    private boolean showingAccess, recoveryVisible;
    private synchronized CloneEngine engine() {
        if (engine==null) engine=new CloneEngine(getApplicationContext());
        return engine;
    }
    private Intent draft;
    private static final int PICK = 83, MAP = 84;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        active = new WeakReference<>(this);
        StartupDiagnostics.phase("main_activity_create");
        store=new CloneStore(this);
        try {
            Ui.privateWindow(this);
            if (state!=null) {
                importingUser=state.getInt("importingUser",-1);
                draft=state.getParcelable("mapDraft",Intent.class);
            }
            if(StartupDiagnostics.shouldRecover(this)) recovery(null);
            else openHome();
        } catch(RuntimeException | LinkageError problem) { recovery(problem); }
    }
    private void openHome() {
        recoveryVisible=false;
        StartupDiagnostics.phase("home_create");
        reload();
        home();
        dashboard.postOnAnimation(()->{
            if(dashboard!=null && !isFinishing() && !isDestroyed()) {
                StartupDiagnostics.phase("home_ready");
                StartupDiagnostics.healthy(this);
            }
        });
    }
    private void recovery(Throwable problem) {
        recoveryVisible=true; dashboard=null; showingAccess=false;
        StartupDiagnostics.phase("recovery");
        ScrollView scroll=new ScrollView(this);
        LinearLayout simple=column(); simple.setPadding(dp(24),dp(48),dp(24),dp(32)); scroll.addView(simple);
        text(simple,"分身空间",24,INK);
        gap(simple,16);
        text(simple,"上次启动未完成，分身记录已保留。",16,INK);
        gap(simple,16);
        Button retry=new Button(this); retry.setText("重新打开首页");
        retry.setOnClickListener(v->{
            try { openHome(); }
            catch(RuntimeException | LinkageError again){ recovery(again); }
        });
        simple.addView(retry,-1,-2);
        Button update=new Button(this); update.setText("检查更新");
        update.setOnClickListener(v->startActivity(new Intent(this,UpdateActivity.class)));
        simple.addView(update,-1,-2);
        gap(simple,20);
        String info=StartupDiagnostics.summary(this);
        if(problem!=null) {
            StackTraceElement[] stack=problem.getStackTrace();
            info=problem.getClass().getSimpleName()+" "+(stack.length==0?"":stack[0].toString())+"\n"+info;
        }
        text(simple,info,13,MUTED).setTextIsSelectable(true);
        setContentView(scroll);
        scroll.postOnAnimation(()->StartupDiagnostics.healthy(this));
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putInt("importingUser", importingUser); out.putParcelable("mapDraft", draft);
    }
    @Override protected void onResume() { super.onResume(); active = new WeakReference<>(this); if (showingAccess) permissions(); }
    @Override public void onBackPressed() {
        if (launchView != null) {
            closeLaunchView();
            return;
        }
        if (recoveryVisible) { finish(); return; }
        if (dashboard == null && backAction!=null) backAction.run();
        else if (dashboard == null) home();
        else if (!dashboard.closeSearch()) super.onBackPressed();
    }
    @Override protected void onDestroy() {
        closeLaunchView();
        if (progress != null) { progress.dismiss(); progress = null; }
        if (active.get() == this) active.clear();
        super.onDestroy();
    }
    @Override protected void onStop() {
        closeLaunchView();
        super.onStop();
    }
    private void prepareLaunchBars() {
        Window window = getWindow();
        int mask = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION;
        int flags = window.getAttributes().flags & mask;
        int status = window.getStatusBarColor(), navigation = window.getNavigationBarColor();
        int divider = window.getNavigationBarDividerColor();
        boolean statusContrast = window.isStatusBarContrastEnforced();
        boolean navigationContrast = window.isNavigationBarContrastEnforced();
        int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        WindowInsetsController controller = window.getDecorView().getWindowInsetsController();
        int appearance = controller == null ? 0 : controller.getSystemBarsAppearance() & lightBars;
        restoreLaunchBars = () -> {
            window.setFlags(flags, mask);
            window.setStatusBarColor(status);
            window.setNavigationBarColor(navigation);
            window.setNavigationBarDividerColor(divider);
            window.setStatusBarContrastEnforced(statusContrast);
            window.setNavigationBarContrastEnforced(navigationContrast);
            if (controller != null && window.getDecorView().isAttachedToWindow())
                controller.setSystemBarsAppearance(appearance, lightBars);
        };
        // Keep the same white surface in gesture and three-button navigation.
        window.setFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS, mask);
        window.setStatusBarContrastEnforced(false);
        window.setNavigationBarContrastEnforced(false);
        window.setStatusBarColor(LaunchTransitionView.SURFACE);
        window.setNavigationBarColor(LaunchTransitionView.SURFACE);
        window.setNavigationBarDividerColor(Color.TRANSPARENT);
        if (controller != null) controller.setSystemBarsAppearance(lightBars, lightBars);
    }
    private void closeLaunchView() {
        launchGeneration++;
        LaunchTransitionView view = launchView;
        launchView = null;
        if (view != null && view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
        if (restoreLaunchBars != null) {
            restoreLaunchBars.run();
            restoreLaunchBars = null;
        }
    }
    private void reload() {
        try { records = store.read(); loadFailed = false; }
        catch (Exception e) { lastError = "分身记录读取失败：" + e; loadFailed = true; }
    }
    private void recoverSpaces() {
        job("检查并恢复空间记录", () -> store.recover(engine().recoverable()), count -> {
            if (count > 0) Toast.makeText(this, "已恢复 " + count + " 个未列出的空间，请核对配置", Toast.LENGTH_LONG).show();
            home();
        });
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private Runnable backAction;
    private void begin(String title,Runnable back) {
        dashboard=null; showingAccess=false; backAction=back;
        Ui ui=new Ui(this);
        getWindow().setStatusBarColor(0xfff4f6fa);
        LinearLayout root=column(); root.setBackgroundColor(0xfff4f6fa);
        LinearLayout bar=ui.stack(false);
        ImageView arrow=ui.icon(R.drawable.ui_back,INK,"返回");
        ui.pad(arrow,14,14); ui.press(arrow,0,24,back);
        bar.addView(arrow,dp(52),dp(52));
        TextView heading=ui.label(title,18,INK,true);
        heading.setSingleLine(); heading.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(heading,ui.weight()); bar.addView(new View(this),dp(52),1);
        root.addView(bar,-1,dp(56));
        ScrollView scroll=new ScrollView(this); scroll.setClipToPadding(false);
        page=column(); page.setPadding(dp(16),dp(10),dp(16),dp(24));
        scroll.addView(page); root.addView(scroll,ui.fill()); setContentView(root);
    }
    private void row(LinearLayout parent,int icon,String title,String value,Runnable action) {
        Ui ui=new Ui(this);
        LinearLayout line=ui.stack(false);
        if(icon!=0) {
            ImageView symbol=ui.icon(icon,BLUE,null);
            line.addView(symbol,dp(21),dp(21)); line.addView(new View(this),dp(12),1);
        }
        TextView label=ui.label(title,16,INK,false);
        label.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        label.setSingleLine(); label.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(label,ui.weight());
        if(!value.isEmpty()) {
            TextView detail=ui.label(value,13,MUTED,false);
            detail.setSingleLine(); detail.setMaxWidth(dp(132)); detail.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(detail);
        }
        ImageView next=ui.icon(R.drawable.ui_back,0xff9ca6b7,null);
        next.setRotation(180); line.addView(new View(this),dp(6),1);
        line.addView(next,dp(17),dp(17));
        ui.press(line,0,10,action); parent.addView(line,-1,dp(54));
    }
    private TextView text(LinearLayout parent, String content, int size, int color) {
        TextView t = new TextView(this); t.setText(content); t.setTextSize(size); t.setTextColor(color);
        t.setLineSpacing(dp(3), 1); parent.addView(t); return t;
    }
    private void gap(LinearLayout p, int height) { View v = new View(this); p.addView(v, new LinearLayout.LayoutParams(1, dp(height))); }
    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = column(); c.setPadding(dp(18), dp(18), dp(18), dp(18));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(Color.WHITE); bg.setCornerRadius(dp(18)); c.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = dp(12); parent.addView(c, lp); return c;
    }
    private Button button(LinearLayout parent, String label, Runnable action) {
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); b.setTextColor(Ui.BLUE_INK);
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48)); lp.bottomMargin = dp(7);
        parent.addView(b, lp); new Ui(this).press(b, Ui.BLUE_TINT, 14, () -> {
            if (!WORKING.get()) action.run();
            else Toast.makeText(this, "上一项操作仍在执行，请稍候", Toast.LENGTH_SHORT).show();
        }); return b;
    }
    private EditText input(LinearLayout parent, String hint, String value, int inputType) {
        EditText t = new EditText(this); t.setSingleLine(); t.setTextSize(16); t.setHint(hint); t.setInputType(inputType); t.setText(value);
        parent.addView(t, new LinearLayout.LayoutParams(-1, dp(54))); return t;
    }
    private void home() {
        showingAccess=false; backAction=null;
        dashboard=new HomeView(this,records);
        setContentView(dashboard);
        if (loadFailed) error(new IllegalStateException("无法读取已有分身。为保护原记录，已禁止新增和覆盖。"));
    }
    void chooseApp() {
        draft=null; openPicker();
    }
    private void openPicker() {
        if (loadFailed || WORKING.get()) { Toast.makeText(this, "请先检查设备诊断或等待当前操作结束",Toast.LENGTH_LONG).show(); return; }
        startActivityForResult(new Intent(this, AppPickerActivity.class), PICK);
    }
    void map(CloneRecord c) {
        if (loadFailed || WORKING.get()) {
            Toast.makeText(this,"请先检查设备诊断或等待当前操作结束",Toast.LENGTH_LONG).show(); return;
        }
        startActivityForResult(new Intent(this, LocationActivity.class).putExtra("user",c==null?-1:c.userId), MAP);
    }
    void launch(CloneRecord c) {
        if (launchView != null || !WORKING.compareAndSet(false, true)) return;
        final int generation = ++launchGeneration;
        final LaunchTransitionView view = c.opened ? null : firstLaunchView(c);
        long readyAt = SystemClock.uptimeMillis() + (view == null ? 0L : 680L);
        WORKER.execute(() -> {
            try {
                Intent entry = new CompatEngine(getApplicationContext()).prepare(c, view);
                if (view != null) view.stage(.94f, "正在打开应用界面");
                new Handler(Looper.getMainLooper()).postAtTime(() -> {
                    WORKING.set(false);
                    if (generation != launchGeneration || isFinishing() || isDestroyed()) return;
                    try {
                        if (view != null) view.stage(1f, "即将完成");
                        startActivity(entry);
                        if (view != null) view.postDelayed(() -> { if (launchView == view) closeLaunchView(); }, 5000);
                    } catch (RuntimeException problem) {
                        closeLaunchView();
                        error(new IllegalStateException("无法启动分身，请检查兼容组件。"));
                    }
                }, Math.max(readyAt, SystemClock.uptimeMillis()));
            } catch (Exception | LinkageError problem) {
                runOnUiThread(() -> {
                    WORKING.set(false);
                    if (generation != launchGeneration || isDestroyed() || isFinishing()) return;
                    closeLaunchView();
                    error(problem);
                });
            }
        });
    }
    private LaunchTransitionView firstLaunchView(CloneRecord c) {
        android.graphics.drawable.Drawable icon;
        try { icon = getPackageManager().getApplicationIcon(c.packageName); }
        catch (PackageManager.NameNotFoundException missing) { icon = getDrawable(R.drawable.ic_launcher); }
        final LaunchTransitionView view = new LaunchTransitionView(this, c.name, icon);
        launchView = view;
        view.setClickable(true);
        prepareLaunchBars();
        addContentView(view, new ViewGroup.LayoutParams(-1, -1));
        view.stage(.12f, "正在准备分身空间");
        return view;
    }
    void permissions() {
        begin("权限设置",this::diagnostics); showingAccess=true;
        LinearLayout notices=card(page);
        boolean enabled=HostNotices.enabled(this);
        row(notices,R.drawable.ic_host_notice,"分身空间通知",enabled?"已开启":"未开启",()->HostNotices.open(this));
        if(enabled) row(notices,0,"发送测试通知","",()->HostNotices.test(this));
        text(notices,"分身通知在对应卡片的权限设置中管理。",14,MUTED);
        LinearLayout apps=card(page);
        Switch toggle=new Switch(this); toggle.setText("应用列表"); toggle.setTextColor(INK); toggle.setTextSize(17);
        toggle.setChecked(AppAccess.isEnabled(this));
        toggle.setOnCheckedChangeListener((v,on)->AppAccess.setEnabled(this,on));
        apps.addView(toggle,-1,dp(48));
        text(apps,"添加分身时在本机读取应用列表。",14,MUTED);
        LinearLayout guest=card(page);
        CompatEngine compat=new CompatEngine(getApplicationContext());
        row(guest,R.drawable.ui_pin,"分身定位",compat.locationStatus(),()->{
            try { startActivity(compat.locationSettings()); }
            catch (IllegalStateException unavailable) { error(unavailable); }
            catch (RuntimeException unavailable) {
                Toast.makeText(this,"请在系统设置中打开「分身空间 · 兼容引擎」的定位权限",Toast.LENGTH_LONG).show();
            }
        });
        text(guest,"需要后台定位时，点上方进入「分身空间 · 兼容引擎」，在「权限」中打开定位权限，选择「始终允许」。",14,MUTED);
        gap(guest,6);
        text(guest,"再到对应分身卡片的「权限设置」单独开启「后台定位」。跟随系统的分身获准后会使用手机位置。",14,MUTED);
        LinearLayout loc=card(page);
        boolean allowed=PhoneLocation.allowed(this);
        row(loc,R.drawable.ui_pin,"地图定位",PhoneLocation.fine(this)?"精确":allowed?"大致":"未授权",()->{
            if(allowed) PhoneLocation.settings(this,true); else PhoneLocation.ask(this);
        });
        text(loc,"仅点地图定位图标时需要授权，建议选「仅这一次」。",13,MUTED);
        gap(loc,6);
        row(loc,R.drawable.ui_cross,"系统定位",PhoneLocation.enabled(this)?"已开启":"已关闭",()->PhoneLocation.settings(this,false));
        row(card(page),R.drawable.ui_lock,"系统应用权限","",()->PhoneLocation.settings(this,true));
    }
    @Override public void onRequestPermissionsResult(int request,String[] perms,int[] grants) {
        super.onRequestPermissionsResult(request,perms,grants);
        if (HostNotices.result(this,request,grants)) {
            if(showingAccess) permissions();
            return;
        }
        if (request==PhoneLocation.REQUEST && showingAccess) {
            permissions();
            if (!PhoneLocation.allowed(this)) PhoneLocation.denied(this);
        }
    }
    private void createDialog(ApplicationInfo app, String name) {
        LinearLayout form = column(); form.setPadding(dp(20), 0, dp(20), 0);
        EditText edit = input(form, "分身名称", name + " · " + (records.size() + 1), 1);
        Intent selected = draft; draft = null;
        text(form,selected != null?"将保存已选位置":"定位跟随系统，授权后将使用手机位置。",14,MUTED);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("添加分身").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("创建", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            String label = edit.getText().toString().trim();
            if (label.isEmpty() || label.length() > 60) { edit.setError("请输入 1～60 个字符"); return; }
            dialog.dismiss();
            job("创建独立分身", () -> {
                CloneRecord c = engine().create(app, label);
                Coordinates at = null;
                try {
                    if (selected != null) {
                        at = new Coordinates(selected.getDoubleExtra("lat",Double.NaN),selected.getDoubleExtra("lon",Double.NaN));
                        c.latitude=at.latitude; c.longitude=at.longitude;
                        String address=selected.getStringExtra("address"); c.address=address==null?"":address;
                    }
                    MapViewportState.forget(this,c.userId);
                    store.add(c);
                } catch (Exception failure) {
                    try { engine().delete(c); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
                if (at != null) {
                    MapViewportState.applied(this,c,selected);
                    installPoint(c,at);
                }
                return c;
            }, (host,c) -> {
                host.home();
                HostNotices.created(host);
                Toast.makeText(host,c.latitude==null?"已创建分身，定位跟随系统":"已创建分身，地址已保存到卡片",
                        Toast.LENGTH_LONG).show();
            });
        })); dialog.show();
    }
    void details(CloneRecord c) {
        begin(c.name,this::home);
        LinearLayout location=card(page);
        row(location,R.drawable.ui_pin,"位置保护",c.latitude==null?"设置地址":"修改地址",()->map(c));
        if(c.latitude!=null) {
            if(!c.address.isEmpty()) text(location,c.address,15,INK).setTextIsSelectable(true);
            text(location,String.format(Locale.US,"%.3f, %.3f",c.latitude,c.longitude),14,MUTED);
            row(location,R.drawable.ui_cross,"恢复跟随系统","",()->confirmSystemLocation(c));
        } else {
            text(location,"跟随系统，授权后将使用手机位置。",14,MUTED);
        }
        Button start=button(page,"启动分身",()->launch(c));
        start.setTextColor(Color.WHITE); new Ui(this).press(start,Ui.BLUE,24,()->{
            if(!WORKING.get()) launch(c);
        });
        gap(page,10);
        LinearLayout actions=card(page);
        row(actions,R.drawable.ui_lock,"权限设置","位置、通知、应用列表",()->job("读取分身权限",
                ()->new CompatEngine(getApplicationContext()).settings(c), intent->{
                    try { startActivity(intent); }
                    catch (RuntimeException unavailable) { error(new IllegalStateException("请更新分身空间兼容组件后重试。")); }
                }));
        row(actions,0,"重命名","",()->rename(c));
        text(actions,"新引擎使用独立的应用数据，首次打开可能需要重新登录。旧数据和图片已保留，新引擎暂不支持专属相册。",14,MUTED);
        row(actions,0,"停止分身","",()->job("停止分身",()->{engine().stop(store.require(c.userId));return true;},x->details(c)));
        Button remove=button(page,"删除分身",()->new AlertDialog.Builder(this).setTitle("删除「"+c.name+"」？")
            .setMessage("此分身在新旧引擎中的数据和导入的图片将永久删除，原应用不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->job("删除分身",()->{
                engine().delete(store.require(c.userId)); store.remove(c.userId);
                MapViewportState.forget(this,c.userId); return true;
            },x->home())).show());
        remove.setTextColor(0xffc7333a);
    }
    private void rename(CloneRecord c) {
        EditText edit = new EditText(this); edit.setText(c.name); edit.setSingleLine();
        AlertDialog d = new AlertDialog.Builder(this).setTitle("重命名分身").setView(edit).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        d.setOnShowListener(x -> d.getButton(-1).setOnClickListener(v -> {
            String value = edit.getText().toString().trim();
            if (value.isEmpty() || value.length() > 60) { edit.setError("请输入 1～60 个字符"); return; }
            d.dismiss();
            job("保存分身名称", () -> store.rename(c.userId, value), this::details);
        })); d.show();
    }
    private File[] photoFiles(CloneRecord c) {
        File[] f = engine().photos(c).listFiles(file -> file.isFile() && !file.getName().startsWith("."));
        if (f == null) return new File[0]; Arrays.sort(f); return f;
    }
    private void photos(CloneRecord c) {
        begin("专属相册",()->details(c));
        button(page,"添加图片",()->{
            importingUser=c.userId;
            Intent pick=new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");
            pick.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,Math.min(20,MediaStore.getPickImagesMaxLimit()));
            try { startActivityForResult(pick,81); } catch(Exception e) { error(e); }
        });
        for (File f : photoFiles(c)) {
            LinearLayout item = card(page); ImageView image = new ImageView(this);
            BitmapFactory.Options opts = new BitmapFactory.Options(); opts.inJustDecodeBounds = true; BitmapFactory.decodeFile(f.toString(), opts);
            opts.inSampleSize = Math.max(1, Math.max(opts.outWidth, opts.outHeight) / 600); opts.inJustDecodeBounds = false;
            image.setImageBitmap(BitmapFactory.decodeFile(f.toString(), opts)); image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            item.addView(image, new LinearLayout.LayoutParams(-1, dp(180)));
            button(item, "移除授权图片", () -> new AlertDialog.Builder(this).setMessage("移除此图片？分身内部已另存或上传的副本无法同时撤回。")
                    .setNegativeButton("取消", null).setPositiveButton("移除", (d,w) -> job("移除图片", () -> { engine().stop(c);
                        if (!f.delete()) throw new IOException("无法移除图片"); return true; }, x -> photos(c))).show());
        }
    }
    private void confirmSystemLocation(CloneRecord card) {
        new AlertDialog.Builder(this).setTitle("恢复跟随系统？")
                .setMessage("将清除这个分身已设的地址，授权后它将使用手机的实际位置。正在运行的分身会停止。")
                .setNegativeButton("取消",null)
                .setPositiveButton("恢复跟随系统",(dialog,which)->job("正在恢复跟随系统",()->{
                    CloneRecord saved=store.followSystem(card);
                    try {
                        engine().location(saved,null);
                    } catch (RuntimeException failure) {
                        // Even if the reply was lost, return both sides to the previous fixed point.
                        try { store.location(card.userId,card.point(),card.address); }
                        catch (Exception rollback) { failure.addSuppressed(rollback); }
                        try { installPoint(card,card.point()); }
                        catch (RuntimeException retry) { failure.addSuppressed(retry); }
                        throw new IllegalStateException("未能确认定位切换。请先关闭分身定位权限，检查兼容组件并重新设置地址。",failure);
                    }
                    MapViewportState.forget(this,saved.userId);
                    return saved;
                },this::details)).show();
    }
    private void installPoint(CloneRecord saved, Coordinates point) {
        try { engine().location(saved,point); }
        catch (RuntimeException failure) {
            // Keep the new fixed point for the next launch, even with an older companion.
            try { engine().stop(saved); }
            catch (RuntimeException stop) {
                failure.addSuppressed(stop);
                throw new IllegalStateException("地址已保存，但无法确认分身已停止，可能仍在使用手机位置。请先关闭分身定位权限，再检查兼容组件。",failure);
            }
            throw new IllegalStateException("地址已保存，分身已停止。请更新兼容组件并从分身空间重新启动。",failure);
        }
    }
    private void applyPoint(int id, Intent data) {
        job("正在应用地址", () -> {
            Coordinates point=new Coordinates(data.getDoubleExtra("lat",Double.NaN),data.getDoubleExtra("lon",Double.NaN));
            String label=data.getStringExtra("address");
            if (!MapViewportState.canApply(this,data,store.require(id)))
                throw new IllegalStateException("分身位置已改变，请重新打开地图确认。");
            CloneRecord saved=store.location(id,point,label==null?"":label);
            installPoint(saved,point);
            MapViewportState.applied(this,saved,data);
            return saved;
        },saved->{
            home(); AddressDialogs.applied(this,saved);
        });
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == MAP && result == RESULT_OK && data != null) {
            int id=data.getIntExtra("user",-1);
            if (id<0) { draft=data.getBooleanExtra("hasPoint", false)?data:null; openPicker(); }
            else applyPoint(id,data);
            return;
        }
        if (request == PICK) {
            if (result != RESULT_OK || data == null || !AppAccess.isEnabled(this)) { draft=null; return; }
            try {
                String pkg=data.getStringExtra(AppPickerActivity.EXTRA_PACKAGE);
                PackageManager pm=getPackageManager(); ApplicationInfo a=pm.getApplicationInfo(pkg,0);
                if (!CompatEngine.canClone(this,pkg) || !a.enabled || pm.getLaunchIntentForPackage(pkg)==null ||
                        (a.flags & (ApplicationInfo.FLAG_SYSTEM|ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))==ApplicationInfo.FLAG_SYSTEM)
                    throw new IllegalStateException("应用已不可用，请重新选择");
                createDialog(a, a.loadLabel(pm).toString());
            } catch(Exception e) { draft=null; error(e); }
            return;
        }
        if (request == 82 && result == RESULT_OK && data != null && data.getData() != null) {
            Uri destination = data.getData(); String diagnostic = report();
            job("保存诊断文本", () -> {
                try (OutputStream out = getContentResolver().openOutputStream(destination)) {
                    if (out == null) throw new IOException("无法写入所选文件");
                    out.write(diagnostic.getBytes(StandardCharsets.UTF_8));
                }
                return true;
            }, ok -> Toast.makeText(this, "诊断已导出", Toast.LENGTH_LONG).show());
            return;
        }
        if (request != 81 || result != RESULT_OK || data == null) return;
        CloneRecord c = null; for (CloneRecord candidate : records) if (candidate.userId == importingUser) c = candidate;
        if (c == null) { error(new IllegalStateException("找不到待导入的分身")); return; }
        final CloneRecord target = c; List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int i=0;i<data.getClipData().getItemCount();i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        job("复制指定图片", () -> {
            engine().ready(); engine().stop(target); engine().configureStorage(target);
            List<File> imported = new ArrayList<>();
            try {
                for (Uri uri : uris) {
                    File temp = new File(engine().photos(target), ".import-" + UUID.randomUUID());
                    try {
                        try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(temp)) {
                            if (in == null) throw new IOException("无法读取图片");
                            byte[] buffer = new byte[16384]; long total=0; int n;
                            while ((n=in.read(buffer))!=-1) { total+=n; if(total>30L*1024*1024) throw new IOException("单张图片最多 30 MB"); out.write(buffer,0,n); }
                        }
                        BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds=true; BitmapFactory.decodeFile(temp.toString(), options);
                        if (options.outWidth<=0 || options.outHeight<=0) throw new IOException("无效的图片格式");
                        String ext;
                        if ("image/jpeg".equals(options.outMimeType)) ext=".jpg";
                        else if ("image/png".equals(options.outMimeType)) ext=".png";
                        else if ("image/webp".equals(options.outMimeType)) ext=".webp";
                        else throw new IOException("当前支持 JPG、PNG、WebP 图片");
                        File dest = new File(engine().photos(target), UUID.randomUUID()+ext);
                        if (!temp.renameTo(dest)) throw new IOException("无法保存图片"); imported.add(dest);
                    } finally { if (temp.exists()) temp.delete(); }
                }
            } catch (Exception failure) { for(File f:imported) f.delete(); throw failure; }
            return imported.size();
        }, count -> { Toast.makeText(this, "已复制 " + count + " 张图片", Toast.LENGTH_LONG).show(); details(target); });
    }
    private String report() {
        StringBuilder s = new StringBuilder("CloneBox ");
        try { s.append(getPackageManager().getPackageInfo(getPackageName(),0).versionName); }
        catch (PackageManager.NameNotFoundException ignored) { }
        s.append('\n');
        s.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\nAndroid ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT);
        s.append("\nROM: ").append(Build.DISPLAY).append("\nABI: ").append(Arrays.toString(Build.SUPPORTED_ABIS));
        s.append("\n启动诊断  ").append(StartupDiagnostics.summary(this));
        s.append("\n分身引擎  独立兼容组件");
        s.append("\n旧空间管理  ").append(CloneApplication.engineError!=null?CloneApplication.engineError:
                CloneApplication.engineReady?"已按需初始化":"使用分身时启动");
        s.append("\n分身数量: ").append(records.size()).append("\n最近错误: ").append(lastError);
        s.append("\n旧引擎最近启动  ").append(LaunchMonitor.summary(this)).append('\n');
        for (CloneRecord c : records) {
            s.append("\n包: ").append(c.packageName).append(" / 空间 ").append(c.userId);
            try { PackageInfo p = getPackageManager().getPackageInfo(c.packageName,0); s.append(" / 手机原版版本 ").append(p.versionName); } catch (Exception ignored) {}
        }
        return s.toString();
    }
    void environment() {
        begin("运行环境",this::diagnostics);
        LinearLayout device=card(page);
        text(device,"当前设备",14,MUTED);
        gap(device,5);
        text(device,Build.MANUFACTURER+" "+Build.MODEL,20,INK).setTypeface(null,Typeface.BOLD);
        text(device,"Android "+Build.VERSION.RELEASE+"  ·  API "+Build.VERSION.SDK_INT,16,BLUE);
        gap(device,12);
        text(device,"分身与本机共用 Android 系统。修改机型名称无法切换系统版本。",14,MUTED);
        LinearLayout config=card(page);
        text(config,"分身配置",16,INK).setTypeface(null,Typeface.BOLD);
        gap(config,8);
        text(config,"每个分身单独保存应用数据和测试位置。设置的位置带有模拟标记，不修改手机的系统定位。",14,MUTED);
        LinearLayout launch=card(page);
        text(launch,"分身引擎",14,MUTED);
        gap(launch,6);
        text(launch,"未设置地址时，分身获准后跟随手机定位。设置地址后，兼容组件通过 Android 定位接口提供指定位置。只使用网络定位的应用可能无法定位。",15,INK);
    }
    void diagnostics() {
        begin("我的",this::home);
        Ui ui=new Ui(this);
        LinearLayout version=card(page), head=ui.stack(false);
        ImageView logo=new ImageView(this); logo.setImageResource(R.drawable.ic_launcher);
        logo.setBackground(ui.bg(Ui.BLUE,12));
        logo.setClipToOutline(true);
        head.addView(logo,dp(46),dp(46));
        LinearLayout info=column(); info.setPadding(dp(12),0,0,0);
        text(info,"分身空间",18,INK).setTypeface(null,Typeface.BOLD);
        text(info,AppUpdate.versionName(this),13,MUTED);
        head.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        version.addView(head); gap(version,16);
        TextView update=ui.label("检查更新",16,Color.WHITE,true);
        ui.press(update,Ui.BLUE,24,()->startActivity(new Intent(this,UpdateActivity.class)));
        version.addView(update,-1,dp(48));
        LinearLayout menu=card(page);
        MapSettings maps = new MapSettings(this);
        row(menu,R.drawable.ui_key,"密钥管理",maps.key().isEmpty()?"未配置":"高德 · 已启用",this::mapKeys);
        row(menu,R.drawable.ui_lock,"权限设置","",this::permissions);
        row(menu,R.drawable.ui_device,"运行环境","",this::environment);
        row(menu,R.drawable.ui_gear,"设备诊断","",this::diagnosticDetails);
    }
    private void mapKeys() {
        begin("密钥管理",this::diagnostics);
        MapKeyView.bind(this,card(page),this::diagnostics);
    }
    private void diagnosticDetails() {
        begin("设备诊断",this::diagnostics);
        text(card(page),report(),13,INK).setTextIsSelectable(true);
        button(page,"导出诊断",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE,"clonebox-diagnostics.txt"); startActivityForResult(i,82);
        });
        button(page,"恢复未显示的分身",this::recoverSpaces).setEnabled(!loadFailed);
    }
    private interface Work<T> { T run() throws Exception; }
    private interface Done<T> { void accept(T value); }
    private interface ScreenDone<T> { void accept(MainActivity screen,T value); }
    private <T> void job(String title, Work<T> work, Done<T> done) {
        job(title, work, (screen, value) -> {
            if (screen == this) done.accept(value);
            else {
                screen.home();
                Toast.makeText(screen,title + "已完成",Toast.LENGTH_SHORT).show();
            }
        });
    }
    private <T> void job(String title, Work<T> work, ScreenDone<T> done) {
        if (!WORKING.compareAndSet(false, true)) {
            Toast.makeText(this, "上一项操作仍在执行，请稍候", Toast.LENGTH_SHORT).show(); return;
        }
        progress = AddressDialogs.progress(this,title);
        WORKER.execute(() -> {
            T result = null; Throwable fail = null;
            try { result=work.run(); } catch(Throwable error) { fail=error; }
            T value=result; Throwable failure=fail;
            runOnUiThread(() -> {
                WORKING.set(false);
                if (progress != null) { progress.dismiss(); progress = null; }
                MainActivity current = active.get();
                if (current == null || current.isDestroyed() || current.isFinishing()) return;
                current.reload();
                if (failure != null) {
                    current.home(); current.error(failure);
                } else done.accept(current, value);
            });
        });
    }
    private void error(Throwable error) {
        lastError = android.util.Log.getStackTraceString(error);
        new AlertDialog.Builder(this).setTitle("操作未完成").setMessage(error.getMessage()==null?error.toString():error.getMessage()).setPositiveButton("知道了", null).show();
    }
}
