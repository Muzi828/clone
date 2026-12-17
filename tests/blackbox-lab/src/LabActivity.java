package top.niunaijun.blackbox;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import static top.niunaijun.blackbox.LabApplication.*;

public final class LabActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String test = getIntent().getStringExtra("test");
        if (!ID.equals(getPackageName()) || !("target".equals(test) || "probe".equals(test) || "B".equals(test) || "web".equals(test))) {
            finish();
            return;
        }
        mark("test=" + test);
        new Thread(() -> {
            String pkg = "target".equals(test) ? TARGET : "web".equals(test) ? WEB_PROBE : PROBE;
            int user = "B".equals(test) ? 1 : 0;
            try {
                BlackBoxCore core = BlackBoxCore.get();
                // Check the guest database even on a cold start. A package on the phone
                // does not imply that a matching clone exists in the virtual user.
                var pm = BlackBoxCore.getBPackageManager().getServiceWithFallback();
                if (pm == null) throw new IllegalStateException("Guest package manager unavailable");
                if (!pm.isInstalled(pkg, user)) {
                    mark("install");
                    InstallResult result = TARGET.equals(pkg)
                            ? core.installPackageAsUser(pkg, user) : installProbe(core, user, pkg);
                    if (result == null || !result.success || !pm.isInstalled(pkg, user)) {
                        mark("install-failed");
                        runOnUiThread(this::finish);
                        return;
                    }
                }
                mark("installed");
                GuestLocation.save(getApplicationContext(), pkg, user,
                        user == 0 ? 31.2304 : 39.9042, user == 0 ? 121.4737 : 116.4074);
                runOnUiThread(() -> {
                    try {
                        mark(core.launchApk(pkg, user) ? "dispatched" : "no-launch-intent");
                    } finally {
                        finish();
                    }
                });
            } catch (Exception e) {
                mark("error " + e.getClass().getSimpleName());
                Log.e("CloneBoxBBR", "guest could not be installed", e);
                runOnUiThread(this::finish);
            }
        }, "bbr-test").start();
    }

    private InstallResult installProbe(BlackBoxCore core, int user, String pkg) throws Exception {
        File apk = File.createTempFile("test-probe-", ".apk", getCacheDir());
        try {
            try (InputStream input = getAssets().open(WEB_PROBE.equals(pkg) ? "webview-probe.apk" : "location-probe.apk");
                 FileOutputStream output = new FileOutputStream(apk)) {
                input.transferTo(output);
            }
            if (!pkg.equals(getPackageManager().getPackageArchiveInfo(apk.getPath(), 0).packageName)) {
                throw new SecurityException();
            }
            return core.installPackageAsUser(apk, user);
        } finally {
            apk.delete();
        }
    }
}
