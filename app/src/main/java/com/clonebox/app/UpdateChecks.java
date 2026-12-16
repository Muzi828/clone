package com.clonebox.app;

import java.io.IOException;
import java.net.URL;
import java.security.MessageDigest;

/** Invariants shared by the downloader, private cache and PackageInstaller session. */
public final class UpdateChecks {
    static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final String PREFIX="https://github.com/Muzi828/clone/releases/download/v";
    private UpdateChecks() {}

    public static void source(String version, String address) throws IOException {
        if (version==null || !version.matches("[0-9][0-9A-Za-z.+-]{0,90}") ||
                !(PREFIX+version+"/CloneBox-preview.apk").equals(address))
            throw new IOException("更新文件地址不属于本项目");
    }

    public static void redirect(URL url) throws IOException {
        String host=url.getHost();
        if (!"https".equals(url.getProtocol()) || url.getUserInfo()!=null || url.getRef()!=null ||
                (url.getPort()!=-1 && url.getPort()!=443) ||
                !("release-assets.githubusercontent.com".equalsIgnoreCase(host) ||
                  "objects.githubusercontent.com".equalsIgnoreCase(host)))
            throw new IOException("更新文件跳转到了未授权的地址");
    }

    public static void version(String packageName,String expectedPackage,long oldCode,long code,long expectedCode,
                               String name,String expectedName) throws IOException {
        if (!expectedPackage.equals(packageName) || code!=expectedCode || code<=oldCode || !expectedName.equals(name))
            throw new IOException("安装包名称或版本不匹配，请重新检查更新");
    }

    public static void file(byte[] digest,long length,long expectedLength,String expectedHash) throws IOException {
        if (length<1 || length>MAX_BYTES || (expectedLength>0 && length!=expectedLength))
            throw new IOException("文件大小不符，请重新下载");
        if (expectedHash==null || !expectedHash.matches("[a-fA-F0-9]{64}"))
            throw new IOException("版本缺少有效的 SHA-256 校验值");
        byte[] expected=new byte[32];
        for(int i=0;i<expected.length;i++) expected[i]=(byte)Integer.parseInt(expectedHash.substring(i*2,i*2+2),16);
        if (!MessageDigest.isEqual(digest,expected)) throw new IOException("文件校验失败，请重新下载");
    }
}
