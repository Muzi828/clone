package com.clonebox.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Run with javac + java; no Android runtime, test framework or network needed. */
public final class ReleaseFeedTest {
    private static int checks;
    private interface Checked { void run() throws Exception; }
    private static void check(boolean success) { checks++; if(!success) throw new AssertionError("Check "+checks+" failed"); }
    private static void rejects(Checked work) throws Exception {
        checks++; try { work.run(); } catch(IOException expected) { return; }
        throw new AssertionError("Unsafe input accepted at check "+checks);
    }
    public static void main(String[] args) throws Exception {
        check(ReleaseFeed.Rules.compareTags("v0.1.0-preview.10","v0.1.0-preview.9")>0);
        check(ReleaseFeed.Rules.compareTags("v0.1.0","v0.1.0-preview.999")>0);
        check(ReleaseFeed.Rules.compareTags("v0.2.0-preview.1","v0.1.99")>0);
        check(ReleaseFeed.Rules.compareTags("v1.0.0","v1.0.0")==0);
        check(ReleaseFeed.Rules.compareTags("v0.1.07","v0.1.0-preview.6")>0);
        check(ReleaseFeed.Rules.compareTags("v0.1.08","v0.1.07")>0);
        check(ReleaseFeed.Rules.compareTags("v0.1.10","v0.1.08")>0);
        check(!ReleaseFeed.Rules.validTag("v0.1.007"));
        ReleaseFeed.Rules.validateBuild("v0.1.10","0.1.10","Muzi828/clone","refs/tags/v0.1.10",10);
        for(String bad:new String[]{"v01.1.0","0.1.0","v0.1.0-preview.01","v0.1.0-beta.1","v0.1.0/../x","v0.1.0-preview.9999999999","v0.1.0\n"})
            check(!ReleaseFeed.Rules.validTag(bad));
        String tag="v0.1.0-preview.2", base="https://github.com/Muzi828/clone/releases/download/"+tag+"/";
        ReleaseFeed.Rules.assetUrl(tag,"CloneBox-preview.apk",base+"CloneBox-preview.apk"); check(true);
        for(String bad:new String[]{base+"CloneBox-preview.apk?other=1",base.replace("https:","http:")+"CloneBox-preview.apk",
                base.replace("github.com","github.com.evil.example")+"CloneBox-preview.apk",base.replace("Muzi828/clone","evil/clone")+"CloneBox-preview.apk",
                base.replace(tag,"v0.1.0-preview.1")+"CloneBox-preview.apk",base+"./CloneBox-preview.apk"})
            rejects(()->ReleaseFeed.Rules.assetUrl(tag,"CloneBox-preview.apk",bad));
        ReleaseFeed.Rules.redirectUrl("https://release-assets.githubusercontent.com/github-production-release-asset/1/file?token=abc"); check(true);
        for(String bad:new String[]{"http://release-assets.githubusercontent.com/x","https://release-assets.githubusercontent.com.evil.example/x",
                "https://user@release-assets.githubusercontent.com/x","https://release-assets.githubusercontent.com:8443/x","https://api.github.com/x",
                "https://objects.githubusercontent.com/x#fragment"}) rejects(()->ReleaseFeed.Rules.redirectUrl(bad));
        String hash=ReleaseFeed.Rules.sha256("abc".getBytes(StandardCharsets.UTF_8));
        check(hash.equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        check(ReleaseFeed.Rules.digest("sha256:"+hash.toUpperCase()).equals(hash));
        check(ReleaseFeed.Rules.digest("").isEmpty());
        rejects(()->ReleaseFeed.Rules.digest("sha1:"+hash));
        rejects(()->ReleaseFeed.Rules.digest("sha256:123"));
        check(ReleaseFeed.Rules.apkChecksum(hash+"  CloneBox-preview.apk\r\n"+hash+"  CloneBox-probe.apk\r\n").equals(hash));
        check(ReleaseFeed.Rules.apkChecksum(hash+" *CloneBox-preview.apk\n").equals(hash));
        rejects(()->ReleaseFeed.Rules.apkChecksum(hash+"  ./CloneBox-preview.apk\n"));
        rejects(()->ReleaseFeed.Rules.apkChecksum(hash+"  CloneBox-preview.apk\n"+hash+"  CloneBox-preview.apk\n"));
        rejects(()->ReleaseFeed.Rules.apkChecksum(hash+"  CloneBox-preview.apk.evil\n"));
        check(ReleaseFeed.Rules.versionCode(Integer.valueOf(2))==2);
        check(ReleaseFeed.Rules.versionCode(Long.valueOf(2147483647))==2147483647L);
        for(Object bad:new Object[]{null,"2",2.0,0,-1,2147483648L}) rejects(()->ReleaseFeed.Rules.versionCode(bad));
        ReleaseFeed.Rules.validateBuild(tag,"0.1.0-preview.2","Muzi828/clone","refs/tags/"+tag,2); check(true);
        rejects(()->ReleaseFeed.Rules.validateBuild(tag,"0.1.0-preview.1","Muzi828/clone","refs/tags/"+tag,2));
        rejects(()->ReleaseFeed.Rules.validateBuild(tag,"0.1.0-preview.2","evil/clone","refs/tags/"+tag,2));
        rejects(()->ReleaseFeed.Rules.validateBuild(tag,"0.1.0-preview.2","Muzi828/clone","refs/heads/main",2));
        String feed="<feed xmlns='http://www.w3.org/2005/Atom'><entry><link rel='alternate' href='https://github.com/Muzi828/clone/releases/tag/"+tag+"'/></entry>"
                +"<entry><link rel='alternate' href='https://github.com/evil/clone/releases/tag/v9.0.0'/></entry>"
                +"<entry><link rel='alternate' href='https://github.com/Muzi828/clone/releases/tag/v9.0.0?bad=1'/></entry></feed>";
        List<String> tags=ReleaseFeed.Rules.atomTags(feed); check(tags.size()==1 && tags.get(0).equals(tag));
        rejects(()->ReleaseFeed.Rules.atomTags("<!DOCTYPE feed [<!ENTITY ext SYSTEM 'file:///etc/passwd'>]>"+feed));
        rejects(()->ReleaseFeed.Rules.atomTags("<feed>broken"));
        check(ReleaseFeed.Rules.atomTags("<feed xmlns='https://evil.example'><entry><link rel='alternate' href='https://github.com/Muzi828/clone/releases/tag/v9.0.0'/></entry></feed>").isEmpty());
        System.out.println("ReleaseFeedTest: "+checks+" version, origin, digest, metadata and Atom checks passed");
        // Optional integration check: requires a test-only org.json implementation on the JVM classpath.
        // The Android app uses the platform org.json; no application dependency is needed.
        if(args.length==1 && ("--live".equals(args[0]) || "--live-atom".equals(args[0]))) {
            if("--live-atom".equals(args[0])) {
                java.lang.reflect.Field backoff=ReleaseFeed.class.getDeclaredField("apiRetryAt");
                backoff.setAccessible(true); backoff.setLong(null,Long.MAX_VALUE);
            }
            ReleaseFeed.Release release=ReleaseFeed.latest();
            System.out.println("Official GitHub release: "+release.versionName+"; versionCode="+release.versionCode
                    +"; size="+release.size+"; SHA-256="+release.sha256);
        }
    }
}
