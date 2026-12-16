package com.clonebox.app;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.IntConsumer;

/** The only destination is the host's own Android installer session. */
final class UpdatePackage {
    private UpdatePackage() {}
    private static final String APK="clonebox-update.apk";
    static final String PREFS="update_install";
    private static final PackageManager.PackageInfoFlags SIGNATURES=
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES);

    static PackageInfo current(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(c.getPackageName(), SIGNATURES);
    }
    static File cached(Context c) { return new File(c.getCacheDir(),APK); }

    private static HttpURLConnection open(ReleaseFeed.Release release) throws IOException {
        UpdateChecks.source(release.versionName,release.apkUrl);
        URL url=new URL(release.apkUrl);
        for (int hop=0;hop<=3;hop++) {
            HttpURLConnection connection=(HttpURLConnection)url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000); connection.setReadTimeout(25000);
            connection.setRequestProperty("User-Agent","CloneBox-Android (+https://github.com/Muzi828/clone)");
            connection.setRequestProperty("Accept","application/octet-stream");
            connection.setRequestProperty("Accept-Encoding","identity");
            try {
                int status=connection.getResponseCode();
                if (status==200) return connection;
                String next=connection.getHeaderField("Location");
                if (next==null || !(status==301 || status==302 || status==303 || status==307 || status==308))
                    throw new IOException("下载服务暂不可用（HTTP "+status+"）");
                url=new URL(url,next); UpdateChecks.redirect(url);
            } catch (IOException | RuntimeException ex) { connection.disconnect(); throw ex; }
            connection.disconnect();
        }
        throw new IOException("更新下载跳转次数过多");
    }

    static void download(Context c,ReleaseFeed.Release r,IntConsumer progress) throws Exception {
        File target=cached(c);
        File tmp=File.createTempFile("incoming-", ".apk", c.getCacheDir());
        try {
            HttpURLConnection conn=open(r);
            try {
                long reported=conn.getContentLengthLong();
                if (reported>UpdateChecks.MAX_BYTES || (r.size>0 && reported>0 && r.size!=reported))
                    throw new IOException("下载文件大小与发布记录不一致");
                long expected=r.size>0?r.size:reported;
                if (expected>0 && c.getCacheDir().getUsableSpace()<expected*2)
                    throw new IOException("可用存储空间不足，清理后请重试");
                try (InputStream in=conn.getInputStream(); FileOutputStream out=new FileOutputStream(tmp)) {
                    transfer(in,out,r,expected,progress);
                    out.getFD().sync();
                }
            } finally { conn.disconnect(); }
            verifyPackage(c,tmp,r);
            if (!tmp.renameTo(target)) throw new IOException("无法保存已校验的安装包");
        } finally { if (tmp.exists()) tmp.delete(); }
    }

    private static void transfer(InputStream in,OutputStream out,ReleaseFeed.Release r,long total,IntConsumer progress)
            throws Exception {
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        byte[] block=new byte[65536]; int n,last=-1; long length=0;
        while ((n=in.read(block))!=-1) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
            length+=n;
            if(length>UpdateChecks.MAX_BYTES || (total>0 && length>total)) throw new IOException("安装包超出预期大小");
            hash.update(block,0,n);
            if(out!=null) out.write(block,0,n);
            if(progress!=null && total>0) {
                int percent=(int)(100*length/total);
                if(percent!=last) { progress.accept(percent); last=percent; }
            }
        }
        UpdateChecks.file(hash.digest(),length,total,r.sha256);
    }

    static boolean validCache(Context c,ReleaseFeed.Release r) {
        File file=cached(c);
        if(!file.isFile()) return false;
        try(InputStream in=new FileInputStream(file)){
            transfer(in,null,r,r.size,null);
            verifyPackage(c,file,r);
            return true;
        } catch (Exception invalid) { file.delete(); return false; }
    }

    private static void verifyPackage(Context c,File apk,ReleaseFeed.Release release) throws Exception {
        PackageInfo installed=current(c);
        PackageInfo candidate=c.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(),SIGNATURES);
        if (candidate==null) throw new IOException("系统无法识别更新安装包");
        UpdateChecks.version(candidate.packageName,c.getPackageName(),installed.getLongVersionCode(),
                candidate.getLongVersionCode(),release.versionCode,candidate.versionName,release.versionName);
        if(installed.signingInfo==null || candidate.signingInfo==null)
            throw new IOException("无法读取安装包签名，已停止更新");
        Signature[] actual=candidate.signingInfo.getApkContentsSigners();
        Signature[] expected=installed.signingInfo.getApkContentsSigners();
        if(expected==null || expected.length==0 || !Arrays.equals(actual,expected))
            throw new IOException("安装包签名与当前应用不同，已停止更新");
    }

    static void install(Context c,ReleaseFeed.Release r,String token) throws Exception {
        File file=cached(c);
        if(!file.isFile()) throw new IOException("安装包已被系统清理，请重新下载");
        verifyPackage(c,file,r);
        PackageInstaller installer=c.getPackageManager().getPackageInstaller();
        SharedPreferences prefs=c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        params.setSize(file.length());
        int id=installer.createSession(params);
        boolean submitted=false;
        try(PackageInstaller.Session session=installer.openSession(id)) {
            try(InputStream in=new FileInputStream(file); OutputStream out=session.openWrite("base.apk",0,file.length())){
                // Verify exactly the bytes handed to Android, even after returning from Settings.
                transfer(in,out,r,r.size,null);
                session.fsync(out);
            }
            Intent callback=new Intent(c,InstallResultReceiver.class).setAction(c.getPackageName()+".UPDATE."+token);
            PendingIntent result=PendingIntent.getBroadcast(c,id,callback,
                    PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_MUTABLE);
            if (!prefs.edit().putInt("session",id).putString("token",token).putLong("target",r.versionCode).commit())
                throw new IOException("无法保存安装进度");
            session.commit(result.getIntentSender());
            submitted=true;
        } finally {
            if(!submitted) {
                try { installer.abandonSession(id); } catch (RuntimeException ignored) {}
                if(id==prefs.getInt("session",-1)) prefs.edit().clear().apply();
            }
        }
    }
}
