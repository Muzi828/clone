import com.clonebox.app.UpdateChecks;
import java.io.IOException;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

public final class UpdateChecksTest {
    private static int checks;
    interface Test { void run() throws Exception; }
    private static void reject(Test action) throws Exception {
        try { action.run(); throw new AssertionError("Unexpectedly accepted an invalid update"); }
        catch(IOException expected){checks++;}
    }
    public static void main(String[] args) throws Exception {
        String v="0.1.0-preview.3", app="com.clonebox.app";
        String url="https://github.com/Muzi828/clone/releases/download/v"+v+"/CloneBox-preview.apk";
        UpdateChecks.source(v,url); checks++;
        reject(()->UpdateChecks.source(v,url.replace("github.com/","github.com.invalid/")));
        reject(()->UpdateChecks.source(v,url.replace("preview.apk","probe.apk")));
        reject(()->UpdateChecks.source(v,url.replace("Muzi828","someone")));
        reject(()->UpdateChecks.source(v,url.replace("https://","http://")));
        reject(()->UpdateChecks.source(v,url+"?suffix"));
        UpdateChecks.redirect(new URL("https://release-assets.githubusercontent.com/file")); checks++;
        reject(()->UpdateChecks.redirect(new URL("http://release-assets.githubusercontent.com/file")));
        reject(()->UpdateChecks.redirect(new URL("https://release-assets.githubusercontent.com.invalid/")));
        reject(()->UpdateChecks.redirect(new URL("https://other@objects.githubusercontent.com/file")));
        reject(()->UpdateChecks.redirect(new URL("https://objects.githubusercontent.com:4433/file")));
        UpdateChecks.version(app,app,2,3,3,v,v); checks++;
        reject(()->UpdateChecks.version(app,app,3,3,3,v,v));
        reject(()->UpdateChecks.version(app,app,4,3,3,v,v));
        reject(()->UpdateChecks.version(app,app,1,3,2,v,v));
        reject(()->UpdateChecks.version(app+".probe",app,2,3,3,v,v));
        reject(()->UpdateChecks.version(app,app,2,3,3,v+"x",v));
        byte[] bytes=new byte[]{1,2,3};
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);
        String hash="039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81";
        UpdateChecks.file(digest,3,3,hash); checks++;
        UpdateChecks.file(digest,3,-1,hash.toUpperCase(Locale.ROOT)); checks++;
        reject(()->UpdateChecks.file(digest,3,4,hash));
        reject(()->UpdateChecks.file(digest,0,0,hash));
        reject(()->UpdateChecks.file(digest,268435457,-1,hash));
        reject(()->UpdateChecks.file(digest,3,3,""));
        digest[0]^=1;
        reject(()->UpdateChecks.file(digest,3,3,hash));
        System.out.println("UpdateChecksTest: "+checks+" checks passed");
    }
}
