package com.clonebox.app;

import android.content.*;
import android.content.pm.PackageInstaller;

/** Private explicit callback. Only a resumed UpdateActivity may present the OS confirmation. */
public final class InstallResultReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent intent) {
        SharedPreferences prefs=c.getSharedPreferences(UpdatePackage.PREFS,Context.MODE_PRIVATE);
        int session=prefs.getInt("session",-1);
        String token=prefs.getString("token",null);
        if (session<0 || token==null || intent==null || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)
                || session!=intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1)
                || !(c.getPackageName()+".UPDATE."+token).equals(intent.getAction())) return;
        int status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        Intent prompt=status==PackageInstaller.STATUS_PENDING_USER_ACTION
                ?intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class):null;
        if (status!=PackageInstaller.STATUS_PENDING_USER_ACTION) {
            prefs.edit().remove("session").remove("token").apply();
        }
        AppUpdate.get().result(c,token,status,prompt);
    }
}
