// CloneBox: use the installed app's read-only code only for byte-identical base APKs.
package com.lody.virtual.helper.compat;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import com.lody.virtual.client.core.VirtualCore;
import java.io.File;
import java.io.FileInputStream;
import java.util.Arrays;

public final class PlatformLoad {
    private PlatformLoad() {}
    private static boolean sameCode(File a, File b) throws Exception {
        if (!a.isFile() || a.length()==0 || a.length()!=b.length()) return false;
        if (a.getCanonicalFile().equals(b.getCanonicalFile())) return true;
        try (FileInputStream left=new FileInputStream(a); FileInputStream right=new FileInputStream(b)) {
            byte[] first=new byte[65536], second=new byte[first.length];
            int n;
            while((n=left.read(first))!=-1) {
                int read=0;
                while(read<n) {
                    int count=right.read(second,read,n-read);
                    if(count<0) return false;
                    read+=count;
                }
                if(!Arrays.equals(first,second)) return false;
            }
            return right.read()==-1;
        }
    }
    public static PackageInfo readArchive(File archive, String name) {
        // Use the framework's archive parser, including its handling of key rotation.
        // Do not rely on private SigningDetails fields or synthetic certificates.
        int flags=PackageManager.GET_SIGNATURES;
        if (android.os.Build.VERSION.SDK_INT>=28) flags|=PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo pkg=VirtualCore.get().getUnHookPackageManager()
                .getPackageArchiveInfo(archive.getAbsolutePath(),flags);
        if (pkg==null || !name.equals(pkg.packageName) || pkg.signatures==null || pkg.signatures.length==0
                || (android.os.Build.VERSION.SDK_INT>=28 && pkg.signingInfo==null)) return null;
        return pkg;
    }
    public static PackageInfo apply(ApplicationInfo guest, String name) {
        try {
            if (guest==null || !name.equals(guest.packageName) || guest.sourceDir==null
                    || (guest.splitSourceDirs!=null && guest.splitSourceDirs.length!=0)) return null;
            PackageManager pm=VirtualCore.get().getUnHookPackageManager();
            ApplicationInfo installed=pm.getApplicationInfo(name,PackageManager.GET_SHARED_LIBRARY_FILES);
            if(installed==null || installed.sourceDir==null || installed.publicSourceDir==null
                    || !installed.sourceDir.startsWith("/data/app/") || !installed.sourceDir.equals(installed.publicSourceDir)
                    || (installed.splitSourceDirs!=null && installed.splitSourceDirs.length>0)) return null;
            File original=new File(installed.sourceDir);
            if (original.canWrite() || !sameCode(new File(guest.sourceDir),original)) return null;
            // Look up the archive directly. During startup a lookup by package name
            // can recurse into a partially populated virtual package manager.
            PackageInfo pkg=readArchive(original,name);
            if (pkg==null) return null;
            if (!installed.sourceDir.equals(pm.getApplicationInfo(name,0).sourceDir)) return null;
            // Keep the independent UID mapping and all per-user data/storage paths intact.
            guest.sourceDir=installed.sourceDir;
            guest.publicSourceDir=installed.publicSourceDir;
            guest.nativeLibraryDir=installed.nativeLibraryDir;
            guest.flags=(guest.flags&~ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS)
                    | (installed.flags&ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS);
            guest.sharedLibraryFiles=installed.sharedLibraryFiles==null ? null : installed.sharedLibraryFiles.clone();
            return pkg;
        } catch(Exception ignored) { return null; }
    }
}
