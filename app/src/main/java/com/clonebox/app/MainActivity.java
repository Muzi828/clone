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
    private String query = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        active = new WeakReference<>(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        store = new CloneStore(this); engine = new CloneEngine(this);
        if (state != null) importingUser = state.getInt("importingUser", -1);
        try { records = store.read(); }
        catch (Exception e) { lastError = "分身记录读取失败：" + e; loadFailed = true; }
        home();
        if (!loadFailed && !WORKING.get()) recoverSpaces();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putInt("importingUser", importingUser);
    }
    @Override protected void onResume() { super.onResume(); active = new WeakReference<>(this); }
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
        job("检查并恢复空间记录", () -> store.recover(engine.recoverable()), count -> {
            if (count > 0) Toast.makeText(this, "已恢复 " + count + " 个未列出的空间，请核对配置", Toast.LENGTH_LONG).show();
            home();
        });
    }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private void begin(String subtitle, String title) {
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
        parent.addView(b, new LinearLayout.LayoutParams(-1, dp(50))); b.setOnClickListener(v -> {
            if (!WORKING.get()) action.run();
            else Toast.makeText(this, "上一项操作仍在执行，请稍候", Toast.LENGTH_SHORT).show();
        }); return b;
    }
    private EditText input(LinearLayout parent, String hint, String value, int inputType) {
        EditText t = new EditText(this); t.setSingleLine(); t.setTextSize(16); t.setHint(hint); t.setInputType(inputType); t.setText(value);
        parent.addView(t, new LinearLayout.LayoutParams(-1, dp(54))); return t;
    }
    private void home() {
        begin("CLONEBOX  /  本地分身空间", "我的分身");
        LinearLayout intro = card(page);
        text(intro, records.size() + " 个独立空间", 22, INK);
        text(intro, "独立账号数据 · 每个分身单独坐标 · 指定图片", 13, MUTED);
        gap(intro, 10);
        text(intro, "兼容性测试版 · 跨越运力尚未完成真机验证", 12, 0xffa46619);
        button(page, "＋  从已安装应用创建分身", this::chooseApp).setEnabled(!loadFailed);
        button(page, "设备诊断与使用说明", this::diagnostics);
        if (loadFailed) text(page, lastError + "\n为保护原记录，已禁止新增和覆盖。", 14, Color.RED);
        if (records.isEmpty()) {
            LinearLayout empty = card(page); text(empty, "让每个账号拥有自己的空间", 19, INK);
            gap(empty, 8); text(empty, "1  在手机上安装跨越运力\n2  选择应用并创建分身\n3  设置坐标、导入允许访问的图片\n4  启动并进行兼容性验证", 15, MUTED);
        }
        for (CloneRecord c : records) {
            LinearLayout item = card(page);
            text(item, c.name, 21, INK).setTypeface(null, Typeface.BOLD);
            text(item, c.packageName + "  ·  空间 " + c.userId, 11, MUTED);
            gap(item, 8);
            text(item, c.latitude == null ? "尚未配置定位" : String.format(Locale.US, "坐标  %.6f, %.6f", c.latitude, c.longitude), 14, BLUE);
            text(item, "专属图片 " + photoFiles(c).length + " 张", 13, MUTED);
            button(item, "管理与启动 →", () -> details(c));
        }
    }
    private void chooseApp() {
        job("读取已安装应用", () -> {
            List<ApplicationInfo> apps = new ArrayList<>();
            for (ApplicationInfo a : getPackageManager().getInstalledApplications(0)) {
                if (!a.packageName.equals(getPackageName()) && getPackageManager().getLaunchIntentForPackage(a.packageName) != null
                        && (a.flags & ApplicationInfo.FLAG_SYSTEM) == 0) apps.add(a);
            }
            apps.sort(Comparator.comparing(a -> a.loadLabel(getPackageManager()).toString(), String.CASE_INSENSITIVE_ORDER));
            return apps;
        }, apps -> {
            begin("新建空间", "选择应用");
            text(page, "跨越运力会优先显示。每次创建使用新的空间编号，不复制原应用的登录数据。", 14, MUTED);
            EditText search = input(page, "搜索应用名称或包名", query, 1);
            LinearLayout list = column(); page.addView(list);
            Runnable render = () -> {
                list.removeAllViews(); String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                List<ApplicationInfo> ordered = new ArrayList<>(apps);
                ordered.sort(Comparator.comparingInt(a -> a.loadLabel(getPackageManager()).toString().contains("跨越") ? 0 : 1));
                for (ApplicationInfo a : ordered) {
                    String name = a.loadLabel(getPackageManager()).toString();
                    if (!(name + a.packageName).toLowerCase(Locale.ROOT).contains(q)) continue;
                    button(list, name + "\n" + a.packageName, () -> createDialog(a, name));
                }
            };
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) { query = s.toString(); render.run(); }
                public void afterTextChanged(Editable e) {}
            }); render.run(); button(page, "返回", this::home);
        });
    }
    private void createDialog(ApplicationInfo app, String name) {
        LinearLayout form = column(); form.setPadding(dp(20), 0, dp(20), 0);
        EditText edit = input(form, "分身名称", name + " · " + (records.size() + 1), 1);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("创建独立分身").setView(form)
                .setNegativeButton("取消", null).setPositiveButton("创建", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            String label = edit.getText().toString().trim();
            if (label.isEmpty() || label.length() > 60) { edit.setError("请输入 1～60 个字符"); return; }
            dialog.dismiss();
            job("安装应用到独立空间", () -> {
                CloneRecord c = engine.create(app, label);
                try { store.add(c); }
                catch (Exception failure) {
                    try { engine.delete(c); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
                return c;
            }, this::details);
        })); dialog.show();
    }
    private void details(CloneRecord c) {
        begin("空间 " + c.userId + "  /  独立配置", c.name);
        LinearLayout location = card(page);
        text(location, "自定义位置", 20, INK);
        text(location, "输入 WGS84 / GPS 坐标。高德、腾讯地图坐标需先转换。保存会停止此分身，下次启动使用新坐标。", 13, MUTED);
        int numeric = 2 | 4096 | 8192;
        EditText lat = input(location, "纬度，例如 31.230400", c.latitude == null ? "" : c.latitude.toString(), numeric);
        EditText lon = input(location, "经度，例如 121.473700", c.longitude == null ? "" : c.longitude.toString(), numeric);
        button(location, "保存该分身的位置", () -> {
            Coordinates point;
            try { point = Coordinates.parse(lat.getText().toString(), lon.getText().toString()); }
            catch (Exception e) { error(e); return; }
            job("保存并校验定位", () -> {
                // Persist desired state first: a failed disk write never changes the engine.
                CloneRecord saved = store.location(c.userId, point);
                try { engine.location(saved, point); }
                catch (Exception failure) { throw new IllegalStateException("坐标已保存，但引擎尚未应用。下次启动将重试；当前错误：" + failure.getMessage(), failure); }
                return saved;
            }, saved -> {
                Toast.makeText(this, "坐标已保存，应用内结果仍需验证", Toast.LENGTH_LONG).show(); details(saved);
            });
        });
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
        button(page, "启动分身", () -> job("请求启动分身", () -> engine.launch(store.require(c.userId)), result -> {
            if (result < 0) error(new IllegalStateException("系统未接受启动，返回码 " + result));
            else Toast.makeText(this, "启动请求已提交；请检查应用是否正常打开", Toast.LENGTH_LONG).show();
        }));
        button(page, "停止分身", () -> job("停止分身", () -> { engine.stop(c); return true; }, x -> details(c)));
        button(page, "重命名", () -> rename(c));
        button(page, "删除这个分身", () -> new AlertDialog.Builder(this).setTitle("删除「" + c.name + "」？")
                .setMessage("此空间的登录数据和导入图片会被删除，无法恢复。手机中的原应用不受影响。")
                .setNegativeButton("取消", null).setPositiveButton("删除", (d, w) -> job("删除独立空间", () -> {
                    engine.delete(store.require(c.userId)); store.remove(c.userId); return true;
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
        File[] f = engine.photos(c).listFiles(file -> file.isFile() && !file.getName().startsWith("."));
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
                    .setNegativeButton("取消", null).setPositiveButton("移除", (d,w) -> job("移除图片", () -> { engine.stop(c);
                        if (!f.delete()) throw new IOException("无法移除图片"); return true; }, x -> photos(c))).show());
        }
        button(page, "返回", () -> details(c));
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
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
            engine.ready(); engine.stop(target); engine.configureStorage(target);
            List<File> imported = new ArrayList<>();
            try {
                for (Uri uri : uris) {
                    File temp = new File(engine.photos(target), ".import-" + UUID.randomUUID());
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
                        File dest = new File(engine.photos(target), UUID.randomUUID()+ext);
                        if (!temp.renameTo(dest)) throw new IOException("无法保存图片"); imported.add(dest);
                    } finally { if (temp.exists()) temp.delete(); }
                }
            } catch (Exception failure) { for(File f:imported) f.delete(); throw failure; }
            return imported.size();
        }, count -> { Toast.makeText(this, "已复制 " + count + " 张图片", Toast.LENGTH_LONG).show(); details(target); });
    }
    private String report() {
        StringBuilder s = new StringBuilder("CloneBox 0.1.0-preview.1\n");
        s.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\nAndroid ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT);
        s.append("\nROM: ").append(Build.DISPLAY).append("\nABI: ").append(Arrays.toString(Build.SUPPORTED_ABIS));
        s.append("\n引擎: ").append(CloneApplication.engineError==null ? "初始化未报告异常；功能仍需实测" : CloneApplication.engineError);
        s.append("\n分身数量: ").append(records.size()).append("\n最近错误: ").append(lastError);
        s.append("\n定位、登录、相册隔离、后台通知：尚无此设备的验收结果\n");
        for (CloneRecord c : records) {
            s.append("\n包: ").append(c.packageName).append(" / 空间 ").append(c.userId);
            try { PackageInfo p = getPackageManager().getPackageInfo(c.packageName,0); s.append(" / 手机原版版本 ").append(p.versionName); } catch (Exception ignored) {}
        }
        return s.toString();
    }
    private void diagnostics() {
        begin("兼容性与帮助", "设备诊断"); LinearLayout box = card(page);
        text(box, report(), 13, INK).setTextIsSelectable(true);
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
    private <T> void job(String title, Work<T> work, Done<T> done) {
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
                if (current != this) {
                    current.home();
                    if (failure != null) current.error(failure);
                    else Toast.makeText(current, title + "已完成", Toast.LENGTH_SHORT).show();
                } else if (failure != null) {
                    // Show the newly persisted desired state even if the engine step failed.
                    home(); error(failure);
                } else done.accept(value);
            });
        });
    }
    private void error(Throwable error) {
        lastError = android.util.Log.getStackTraceString(error);
        new AlertDialog.Builder(this).setTitle("操作未完成").setMessage(error.getMessage()==null?error.toString():error.getMessage()).setPositiveButton("知道了", null).show();
    }
}
