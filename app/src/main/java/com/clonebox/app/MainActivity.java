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
    private static final int INK = 0xff18233e, BLUE = 0xff4263eb, MUTED = 0xff68748b;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean WORKING = new AtomicBoolean();
    private static WeakReference<MainActivity> active = new WeakReference<>(null);
    private CloneStore store; private CloneEngine engine;
    private List<CloneRecord> records = new ArrayList<>();
    private LinearLayout page; private boolean loadFailed;
    private ProgressDialog progress;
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
        text(simple,"上次未能正常打开。分身记录保留在手机上，可尝试重新进入首页或检查更新。",16,INK);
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
        if (recoveryVisible) { finish(); return; }
        if (dashboard == null) home();
        else if (!dashboard.closeSearch()) super.onBackPressed();
    }
    @Override protected void onDestroy() {
        if (progress != null) { progress.dismiss(); progress = null; }
        if (active.get() == this) active.clear();
        super.onDestroy();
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
    private void begin(String subtitle, String title) {
        dashboard=null; showingAccess=false; getWindow().setStatusBarColor(0xfff4f6fa);
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.setBackgroundColor(0xfff4f6fa);
        page = column(); page.setPadding(dp(22), dp(24), dp(22), dp(32)); scroll.addView(page); setContentView(scroll);
        text(page, subtitle, 12, BLUE); TextView heading = text(page, title, 30, INK); heading.setTypeface(null, Typeface.BOLD);
        gap(page, 18);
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
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); b.setTextColor(BLUE);
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48)); lp.bottomMargin = dp(7);
        parent.addView(b, lp); new Ui(this).press(b, 0xffeaf1ff, 14, () -> {
            if (!WORKING.get()) action.run();
            else Toast.makeText(this, "上一项操作仍在执行，请稍候", Toast.LENGTH_SHORT).show();
        }); return b;
    }
    private EditText input(LinearLayout parent, String hint, String value, int inputType) {
        EditText t = new EditText(this); t.setSingleLine(); t.setTextSize(16); t.setHint(hint); t.setInputType(inputType); t.setText(value);
        parent.addView(t, new LinearLayout.LayoutParams(-1, dp(54))); return t;
    }
    private void home() {
        showingAccess=false;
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
        if (c.latitude==null) { map(c); return; }
        job("请求启动分身", () -> engine().launch(store.require(c.userId)), result -> {
            if (result < 0) error(new IllegalStateException("系统未接受启动，返回码 " + result));
        });
    }
    void guide() {
        begin("分身空间", "使用教程");
        String[][] sections = {
            {"01   添加分身","点首页的加号，开启应用列表，选择手机上已安装的应用。填写分身名称后点「创建」。每个分身需单独登录。"},
            {"02   位置保护","在地图中搜索地址、点选或拖动，也可用「我的位置」获取一次手机定位。核对分身和坐标后点「应用到此分身」。修改会停止所选分身，重新打开后使用固定位置。"},
            {"03   图片保护","点底部「相册」选择分身，从系统选图器导入允许访问的图片。不同分身各有自己的导入目录。"},
            {"04   管理分身","点应用图标启动，点下方地址修改位置。点齿轮或长按卡片可以重命名、停止、管理图片或删除。"},
            {"兼容性提示","仅用于授权测试。虚拟应用共享宿主系统权限。请先用验收探针验证，跨越运力 5.6.3 尚未完成小米真机验收。"}
        };
        for (String[] section:sections) {
            LinearLayout box = card(page); text(box,section[0],17,INK); gap(box,8); text(box,section[1],14,MUTED);
        }
        button(page,"返回首页",this::home);
    }
    void albums() {
        begin("图片保护","专属相册");
        text(page,records.isEmpty()?"请先创建分身，再为它选择可见的图片。":"选择需要管理图片的分身。",14,MUTED);
        gap(page,18);
        for (CloneRecord c:records) button(page,c.name+"   ·   "+photoFiles(c).length+" 张",()->details(c));
        if (records.isEmpty()) button(page,"添加分身",this::chooseApp);
        button(page,"返回首页",this::home);
    }
    void permissions() {
        begin("分身空间","权限设置"); showingAccess=true;
        LinearLayout apps=card(page);
        Switch toggle = new Switch(this); toggle.setText("应用列表"); toggle.setTextColor(INK); toggle.setTextSize(18);
        toggle.setChecked(AppAccess.isEnabled(this));
        toggle.setOnCheckedChangeListener((v,on)->AppAccess.setEnabled(this,on));
        apps.addView(toggle,new LinearLayout.LayoutParams(-1,dp(48)));
        text(apps,"开启后，添加分身时在本机读取可启动应用。小米系统如另有「读取应用列表」开关，请在系统权限设置中允许。",14,MUTED);
        LinearLayout loc=card(page); boolean allowed=PhoneLocation.allowed(this);
        text(loc,"手机定位  ·  "+(PhoneLocation.fine(this)?"精确位置":allowed?"大致位置":"未授权"),18,INK);
        gap(loc,8);
        text(loc,"仅在地图点「我的位置」时获取一次。分身与宿主共享系统权限，建议选择「仅这一次」。手动选点无需授权。",14,MUTED);
        gap(loc,12);
        button(loc,allowed?"管理手机定位权限":"开启手机定位权限",()->{
            if (allowed) PhoneLocation.settings(this,true); else PhoneLocation.ask(this);
        });
        button(loc,"系统定位服务  ·  "+(PhoneLocation.enabled(this)?"已开启":"已关闭"),()->PhoneLocation.settings(this,false));
        button(page,"系统应用权限设置",()->PhoneLocation.settings(this,true));
        button(page,"返回首页",this::home);
    }
    @Override public void onRequestPermissionsResult(int request,String[] perms,int[] grants) {
        super.onRequestPermissionsResult(request,perms,grants);
        if (request==PhoneLocation.REQUEST && showingAccess) {
            permissions();
            if (!PhoneLocation.allowed(this)) PhoneLocation.denied(this);
        }
    }
    private void createDialog(ApplicationInfo app, String name) {
        LinearLayout form = column(); form.setPadding(dp(20), 0, dp(20), 0);
        EditText edit = input(form, "分身名称", name + " · " + (records.size() + 1), 1);
        Intent selected = draft; draft = null;
        if (selected != null) text(form,"创建后将应用地图中选好的位置。",14,MUTED);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("创建独立分身").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("创建", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            String label = edit.getText().toString().trim();
            if (label.isEmpty() || label.length() > 60) { edit.setError("请输入 1～60 个字符"); return; }
            dialog.dismiss();
            job("安装应用到独立空间", () -> {
                CloneRecord c = engine().create(app, label);
                Coordinates at = null;
                try {
                    if (selected != null) {
                        at = new Coordinates(selected.getDoubleExtra("lat",Double.NaN),selected.getDoubleExtra("lon",Double.NaN));
                        c.latitude=at.latitude; c.longitude=at.longitude;
                        String address=selected.getStringExtra("address"); c.address=address==null?"":address;
                    }
                    store.add(c);
                } catch (Exception failure) {
                    try { engine().delete(c); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
                if (at != null) installPoint(c,at);
                return c;
            }, (host,c) -> {
                host.home();
                if (c.latitude==null) host.map(c);
                else Toast.makeText(host,"已创建分身并应用位置",Toast.LENGTH_LONG).show();
            });
        })); dialog.show();
    }
    void details(CloneRecord c) {
        begin("空间 " + c.userId + "  /  独立配置", c.name);
        LinearLayout location = card(page);
        text(location,"位置保护",20,INK);
        if (!c.address.isEmpty()) text(location,c.address,16,BLUE);
        text(location,c.latitude==null ? "未设置位置" : String.format(Locale.US,"%.6f, %.6f",c.latitude,c.longitude),14,MUTED);
        gap(location,10); button(location,"打开地图设置位置",()->map(c));
        LinearLayout media = card(page); text(media, "专属相册", 20, INK);
        text(media, "仅复制你选择的图片到此空间。没有真实相册的批量读取权限。", 13, MUTED);
        text(media, photoFiles(c).length + " 张已导入", 15, BLUE);
        button(media, "选择允许访问的图片", () -> {
            importingUser = c.userId;
            Intent pick = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");
            pick.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, Math.min(20, MediaStore.getPickImagesMaxLimit()));
            try { startActivityForResult(pick, 81); } catch (Exception e) { error(e); }
        });
        button(media, "管理已导入图片", () -> photos(c));
        button(page, "启动分身", () -> launch(c));
        button(page, "停止分身", () -> job("停止分身", () -> { engine().stop(c); return true; }, x -> details(c)));
        button(page, "重命名", () -> rename(c));
        button(page, "删除这个分身", () -> new AlertDialog.Builder(this).setTitle("删除「" + c.name + "」？")
                .setMessage("此空间的登录数据和导入图片会被删除，无法恢复。手机中的原应用不受影响。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (d, w) -> job("删除独立空间", () -> {
                    engine().delete(store.require(c.userId)); store.remove(c.userId); return true;
                }, x -> home())).show());
        button(page, "返回我的分身", this::home);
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
        begin("空间 " + c.userId, "已授权的图片");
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
        button(page, "返回", () -> details(c));
    }
    private void installPoint(CloneRecord saved, Coordinates point) {
        try { engine().location(saved,point); }
        catch (Exception e) { throw new IllegalStateException("位置已保存，引擎未能应用。下次启动将重试。"+e.getMessage(),e); }
    }
    private void applyPoint(int id, Intent data) {
        job("应用分身位置", () -> {
            Coordinates point=new Coordinates(data.getDoubleExtra("lat",Double.NaN),data.getDoubleExtra("lon",Double.NaN));
            String label=data.getStringExtra("address");
            CloneRecord saved=store.location(id,point,label==null?"":label);
            installPoint(saved,point);
            return saved;
        },saved->{
            home(); Toast.makeText(this,"已为「"+saved.name+"」设置位置，点图标启动",Toast.LENGTH_LONG).show();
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
                if (pkg.equals(getPackageName()) || !a.enabled || pm.getLaunchIntentForPackage(pkg)==null ||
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
        s.append("\n分身引擎  ").append(CloneApplication.engineError!=null?CloneApplication.engineError:
                CloneApplication.engineReady?"已按需初始化":"使用分身时启动");
        s.append("\n分身数量: ").append(records.size()).append("\n最近错误: ").append(lastError);
        s.append("\n定位、登录、相册隔离、后台通知：尚无此设备的验收结果\n");
        for (CloneRecord c : records) {
            s.append("\n包: ").append(c.packageName).append(" / 空间 ").append(c.userId);
            try { PackageInfo p = getPackageManager().getPackageInfo(c.packageName,0); s.append(" / 手机原版版本 ").append(p.versionName); } catch (Exception ignored) {}
        }
        return s.toString();
    }
    void diagnostics() {
        begin("分身空间", "我的");
        LinearLayout version = card(page);
        LinearLayout head = new Ui(this).stack(false);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher); head.addView(logo,dp(50),dp(50));
        LinearLayout info = column(); info.setPadding(dp(14),0,0,0);
        text(info,"分身空间",19,INK).setTypeface(null,Typeface.BOLD);
        text(info,"当前版本  "+AppUpdate.versionName(this),13,MUTED);
        head.addView(info,new LinearLayout.LayoutParams(0,-2,1)); version.addView(head);
        gap(version,18);
        Button update=button(version,"检查更新",()->startActivity(new Intent(this,UpdateActivity.class)));
        update.setBackground(new Ui(this).bg(Ui.YELLOW,24)); update.setTextColor(INK);
        LinearLayout box = card(page);
        text(box,"设备诊断",18,INK); gap(box,8);
        text(box, report(), 13, INK).setTextIsSelectable(true);
        button(page, "权限设置", this::permissions);
        button(page, "导出诊断文本", () -> { Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE, "clonebox-diagnostics.txt"); startActivityForResult(i, 82); });
        button(page, "检查并恢复未列出的空间", this::recoverSpaces).setEnabled(!loadFailed);
        LinearLayout note = card(page);
        text(note, "使用边界", 20, INK);
        text(note, "• 不需要 Root 或全机模拟定位授权。\n• 数量不设产品配额，同时运行仍受引擎进程池和手机内存限制。\n• 真实相册默认不可读取；请从分身管理页导入允许访问的图片。\n• 克隆应用共享宿主系统 UID，虚拟隔离不等同于系统级安全隔离。\n• 不保证跨越运力的定位 SDK、登录风控或后台服务兼容。\n• 保留原应用；更新原应用后需重新测试分身。\n• 定位会标识为模拟数据，不隐藏或绕过应用的检测。\n• 本版本未在你的小米真机上验收，不宜依赖它处理正式运单。", 14, MUTED);
        button(page, "返回", this::home);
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
        progress = new ProgressDialog(this); progress.setMessage(title+"…"); progress.setCancelable(false); progress.show();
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
