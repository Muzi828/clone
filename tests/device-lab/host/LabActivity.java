package com.clonebox.app;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Controlled by adb shell on a separate, disposable debug installation only. */
public final class LabActivity extends Activity {
    private static final String TAG="CloneBoxTest";
    private TextView status;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!"com.clonebox.devtest".equals(getPackageName())) { finish(); return; }
        status=new TextView(this);
        status.setPadding(64,144,64,64);
        status.setTextSize(18);
        status.setText("分身空间 · 设备验证\n\n正在准备独立测试环境…");
        setContentView(status);
        if (saved!=null) return;
        String test=getIntent().getStringExtra("test");
        if ("platform".equals(test)) {
            try {
                for (java.lang.reflect.Method method:Class.forName("android.app.IServiceConnection").getMethods()) {
                    if (method.getName().equals("connected")) Log.i(TAG,"connection parameters "
                            + java.util.Arrays.toString(method.getParameterTypes()));
                }
                Log.i(TAG,"connection metadata inspected");
            } catch (Exception e) { Log.e(TAG,"unavailable "+e.getClass().getSimpleName()); }
            finish();
            return;
        }
        if ("home".equals(test) || "settings".equals(test) || "permissions".equals(test) || "environment".equals(test)
                || "details".equals(test)) {
            showPage(test);
            return;
        }
        if ("update".equals(test)) {
            startActivity(new Intent(this,UpdateActivity.class));
            return;
        }
        if ("metadata".equals(test)) {
            status.post(()->new Thread(this::metadata,"metadata-test").start());
            return;
        }
        if ("map".equals(test)) {
            File file=new File(getCacheDir(),"test-input");
            try {
                if(file.exists()) {
                    new MapSettings(this).save(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        java.nio.charset.StandardCharsets.US_ASCII).trim());
                }
            } catch(Exception e) { Log.e(TAG,"settings "+e.getClass().getSimpleName()); }
            finally { if(file.exists()) file.delete(); }
            startActivity(new Intent(this, LocationActivity.class).putExtra("user",1));
            return;
        }
        if ("feed".equals(test)) {
            new Thread(()->{
                try {
                    ReleaseFeed.Release current=ReleaseFeed.latest();
                    Log.i(TAG,"verified release feed revision="+current.versionCode);
                } catch(Exception e) { Log.e(TAG,"release query "+e.getClass().getSimpleName()); }
            },"feed-test").start();
            finish();
            return;
        }
        if (!"A".equals(test) && !"B".equals(test) && !"target".equals(test) && !"qq".equals(test)
                && !"fresh".equals(test) && !"runtime".equals(test) && !"prepare".equals(test)) { finish(); return; }
        status.post(()->new Thread(()->runTest(test),"location-test").start());
    }
    private void showPage(String page) {
        getApplication().registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                if (!(activity instanceof MainActivity)) return;
                getApplication().unregisterActivityLifecycleCallbacks(this);
                MainActivity main=(MainActivity)activity;
                main.getWindow().getDecorView().post(()->{
                    if ("settings".equals(page)) main.diagnostics();
                    if ("environment".equals(page)) main.environment();
                    if ("permissions".equals(page)) main.permissions();
                    if ("details".equals(page)) {
                        try { main.details(new CloneStore(main).require(1)); }
                        catch (Exception error) { Log.e(TAG,"No first test space"); }
                    }
                });
            }
            public void onActivityCreated(Activity a,Bundle b) {}
            public void onActivityStarted(Activity a) {}
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a,Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        });
        startActivity(new Intent(this,MainActivity.class));
    }
    private static java.util.Set<String> components(android.content.pm.ComponentInfo[] entries) {
        java.util.Set<String> set=new java.util.TreeSet<>();
        if (entries!=null) for (android.content.pm.ComponentInfo c:entries)
            set.add(c.name+"@"+c.processName);
        return set;
    }
    private static void compare(String type,android.content.pm.ComponentInfo[] system,android.content.pm.ComponentInfo[] guest) {
        java.util.Set<String> a=components(system), b=components(guest);
        int count=a.size();
        a.removeAll(b);
        b.removeAll(components(system));
        Log.i(TAG,type+" platform="+count+" missing="+a.size()+" extra="+b.size());
        if ("activities".equals(type)) for(String entry:b)
            Log.i(TAG,"extra activity class="+entry.split("@")[0]);
    }
    private void metadata() {
        try {
            new CloneEngine(this).ready();
            CloneStore store=new CloneStore(this);
            String name="com.kyepartner.express";
            CloneRecord target=null, firstProbe=null, secondProbe=null;
            for (CloneRecord record:store.read()) {
                if (record.packageName.equals(name)) target=record;
                if (record.packageName.equals("com.clonebox.probe.providers")) {
                    if (firstProbe==null) firstProbe=record; else secondProbe=record;
                }
            }
            if(target==null) throw new IllegalStateException("Missing test space");
            int flags=PackageManager.GET_META_DATA|PackageManager.GET_SHARED_LIBRARY_FILES;
            ApplicationInfo a=getPackageManager().getApplicationInfo(name,flags);
            com.lody.virtual.client.ipc.VPackageManager packages=com.lody.virtual.client.ipc.VPackageManager.get();
            ApplicationInfo b=packages.getApplicationInfo(name,flags,target.userId);
            if (!name.equals(b.packageName)) throw new IllegalStateException();
            int packageFlags=PackageManager.GET_ACTIVITIES | PackageManager.GET_SIGNATURES
                    | PackageManager.GET_SIGNING_CERTIFICATES;
            android.content.pm.PackageInfo installed=getPackageManager().getPackageInfo(name,packageFlags);
            android.content.pm.PackageInfo guest=packages.getPackageInfo(name,packageFlags,target.userId);
            android.os.Parcel parcel=android.os.Parcel.obtain();
            try {
                guest.writeToParcel(parcel,0);
                Log.i(TAG,"packageInfo bytes="+parcel.dataSize()
                        +" activities="+(guest.activities==null?0:guest.activities.length)
                        +" platform="+installed.activities.length
                        +" legacyCertificates="+java.util.Arrays.equals(installed.signatures,guest.signatures)
                        +" signerCertificates="+(guest.signingInfo!=null && java.util.Arrays.equals(
                                installed.signingInfo.getApkContentsSigners(),guest.signingInfo.getApkContentsSigners())));
            } finally { parcel.recycle(); }
            int allComponents=PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.GET_ACTIVITIES
                    | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS;
            installed=getPackageManager().getPackageInfo(name,allComponents);
            guest=packages.getPackageInfo(name,allComponents,target.userId);
            compare("activities",installed.activities,guest.activities);
            compare("services",installed.services,guest.services);
            compare("receivers",installed.receivers,guest.receivers);
            compare("providers",installed.providers,guest.providers);
            Log.i(TAG,"match source="+a.sourceDir.equals(b.sourceDir)
                    +" libs="+java.util.Objects.equals(a.nativeLibraryDir,b.nativeLibraryDir)
                    +" class="+java.util.Objects.equals(a.className,b.className)
                    +" factory="+java.util.Objects.equals(a.appComponentFactory,b.appComponentFactory)
                    +" shared="+java.util.Arrays.equals(a.sharedLibraryFiles,b.sharedLibraryFiles)
                    +" metadata="+((a.metaData==null && b.metaData==null)||(a.metaData!=null && b.metaData!=null
                        && a.metaData.keySet().equals(b.metaData.keySet())))
                    +" min="+(a.minSdkVersion==b.minSdkVersion)+" target="+(a.targetSdkVersion==b.targetSdkVersion)
                    +" flagsDiff="+Integer.toHexString(a.flags^b.flags)
                    +" separateData="+(!a.dataDir.equals(b.dataDir)));
            if (firstProbe!=null && secondProbe!=null) {
                ApplicationInfo first=packages.getApplicationInfo(firstProbe.packageName,0,firstProbe.userId);
                ApplicationInfo second=packages.getApplicationInfo(secondProbe.packageName,0,secondProbe.userId);
                Log.i(TAG,"distinctProbeData="+(!first.dataDir.equals(second.dataDir))
                        +" count="+store.read().size());
            }
            runOnUiThread(()->status.setText("应用配置已核对"));
        } catch(Throwable e) { Log.e(TAG,"metadata unavailable "+e.getClass().getSimpleName()); }
    }
    private void runTest(String test) {
        try {
            boolean qq="qq".equals(test);
            boolean target=qq || "target".equals(test) || "fresh".equals(test) || "prepare".equals(test);
            boolean runtime="runtime".equals(test);
            String pkg=qq?"com.tencent.mobileqq":target?"com.kyepartner.express":runtime?"com.clonebox.runtimeprobe.navigation":"com.clonebox.probe.providers";
            String label=qq?"QQ · 设备验证":target?("fresh".equals(test)?"跨越运力":"跨越运力 · 设备验证")
                    :runtime?"运行验证":"位置验证 "+test;
            CloneEngine engine=new CloneEngine(this);
            CloneStore store=new CloneStore(this);
            if (target) {
                try {
                    ApplicationInfo info=getPackageManager().getApplicationInfo(pkg,0);
                    Log.i(TAG,"installed package source available="+new File(info.sourceDir).canRead());
                } catch(Exception e) { Log.i(TAG,"no installed metadata "+e.getClass().getSimpleName()); }
            }
            CloneRecord record=null;
            for (CloneRecord c:store.read()) if(c.packageName.equals(pkg) && c.name.equals(label)) record=c;
            if (record==null) {
                ApplicationInfo info;
                if (target) info=getPackageManager().getApplicationInfo(pkg,0);
                else {
                    File apk=File.createTempFile("probe-", ".apk",getCacheDir());
                    try (InputStream input=getAssets().open(runtime?"runtime-probe.apk":"location-probe.apk");
                         FileOutputStream out=new FileOutputStream(apk)) {
                        if (!apk.setReadOnly()) throw new IllegalStateException("probe: read-only failed");
                        byte[] buf=new byte[8192]; int n;
                        while ((n=input.read(buf))!=-1) out.write(buf,0,n);
                    }
                    info=new ApplicationInfo(); info.packageName=pkg; info.sourceDir=apk.getAbsolutePath();
                }
                record=engine.create(info,label);
                store.add(record);
            }
            Coordinates point="B".equals(test)?new Coordinates(39.9042,116.4074):new Coordinates(31.2304,121.4737);
            if(record.latitude==null) {
                engine.location(record,point);
                store.location(record.userId,point,"设备验证");
            }
            Log.i(TAG,"request "+test+" space="+record.userId);
            if ("prepare".equals(test)) {
                engine.ready();
                int slot=com.lody.virtual.client.ipc.VActivityManager.get().initProcess(pkg,pkg,record.userId);
                if(slot!=0) throw new IllegalStateException("Test needs slot zero");
                Bundle reply=getContentResolver().call(android.net.Uri.parse("content://com.clonebox.devtest.startup"),
                        "prepare",pkg,null);
                if(reply==null || !reply.getBoolean("ready")) throw new IllegalStateException("No application");
                Log.i(TAG,"application initialized before first screen, lab location checks in process="+reply.getInt("matches")+"/6");
                Thread.sleep(4000);
                if(!com.lody.virtual.client.core.VirtualCore.get().isAppRunning(pkg,record.userId)) {
                    Log.e(TAG,"application exited without launching any activity");
                    runOnUiThread(()->status.setText("应用在启动首个页面前已退出"));
                    return;
                }
            }
            int result=engine.launch(store.require(record.userId));
            Log.i(TAG,"submitted "+test+" code="+result);
            runOnUiThread(()->status.setText(label+"\n\n启动请求已提交，请以实际显示的页面为准。"));
        } catch (Throwable e) {
            if ("prepare".equals(test)) Log.e(TAG,"prepare failed "+e.getClass().getSimpleName());
            else Log.e(TAG,"failure "+e.getClass().getSimpleName()+" "+LaunchMonitor.summary(this)
                    +" at "+(e.getStackTrace().length==0?"unknown":e.getStackTrace()[0]));
            runOnUiThread(()->status.setText("测试未完成 · "+e.getClass().getSimpleName()));
        }
    }
}
