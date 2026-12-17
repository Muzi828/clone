package com.clonebox.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.SAXParserFactory;

/** Read-only release discovery. Call latest() on a worker thread; it never downloads an APK. */
final class ReleaseFeed {
    private static final String API = "https://api.github.com/repos/Muzi828/clone/releases?per_page=20";
    private static final String ATOM = "https://github.com/Muzi828/clone/releases.atom";
    private static final String REPOSITORY = "Muzi828/clone";
    private static final String DOWNLOAD = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final String RELEASE_PAGE = "https://github.com/" + REPOSITORY + "/releases/tag/";
    private static final String APK = "CloneBox-preview.apk", INFO = "build-info.json", SUMS = "SHA256SUMS.txt";
    private static final int LIST_LIMIT = 2 * 1024 * 1024, META_LIMIT = 64 * 1024;
    private static final long APK_LIMIT = 512L * 1024 * 1024;
    private static volatile long apiRetryAt;

    static final class Release {
        final String versionName, apkUrl, sha256, notes;
        final long versionCode, size;
        Release(String name, long code, String url, String hash, long size, String notes) {
            this.versionName=name; this.versionCode=code; this.apkUrl=url;
            this.sha256=hash; this.size=size; this.notes=notes;
        }
    }
    private static final class Asset {
        final String url, hash; final long size;
        Asset(String url, String hash, long size) { this.url=url; this.hash=hash; this.size=size; }
    }
    private static final class Candidate {
        final String tag, notes; final Asset apk, info, sums;
        Candidate(String tag, String notes, Asset apk, Asset info, Asset sums) {
            this.tag=tag; this.notes=notes; this.apk=apk; this.info=info; this.sums=sums;
        }
    }
    private static final class RateLimited extends IOException {
        RateLimited() { super("GitHub 查询次数暂时受限，请稍后重试"); }
    }

    static Release latest() throws IOException {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        try {
            List<Candidate> releases;
            try {
                if(System.currentTimeMillis()<apiRetryAt) throw new RateLimited();
                releases=parseApi(text(fetch(API,LIST_LIMIT,deadline,false)));
            } catch(RateLimited limited) {
                try { releases=parseAtom(text(fetch(ATOM,LIST_LIMIT,deadline,false))); }
                catch(IOException failed) { throw new IOException("GitHub 查询暂时受限，发布订阅也未能加载，请稍后重试",failed); }
            }
            if(releases.isEmpty()) throw new IOException("暂未找到可安装的 CloneBox 已发布版本，请稍后重试");
            Collections.sort(releases,(a,b)->Rules.compareTags(b.tag,a.tag));
            // Tags determine the newest published version; versionCode determines whether Android can update it.
            Candidate release=releases.get(0);
            byte[] infoBytes=fetchAsset(release.info,META_LIMIT,deadline);
            JSONObject info;
            try { info=new JSONObject(text(infoBytes)); }
            catch(JSONException malformed) { throw new IOException("发布版本信息格式不正确，请稍后重试",malformed); }
            String version=info.optString("versionName","");
            long code=Rules.versionCode(info.opt("versionCode"));
            Rules.validateBuild(release.tag,version,info.optString("repository",""),info.optString("ref",""),code);
            byte[] sumsBytes=fetchAsset(release.sums,META_LIMIT,deadline);
            String hash=Rules.apkChecksum(text(sumsBytes));
            if(!release.apk.hash.isEmpty() && !release.apk.hash.equals(hash))
                throw new IOException("安装包校验信息不一致，已停止检查更新");
            return new Release(version,code,release.apk.url,hash,release.apk.size,release.notes);
        } catch(SocketTimeoutException timeout) {
            throw new IOException("检查更新超时，请检查网络后重试",timeout);
        } catch(UnknownHostException offline) {
            throw new IOException("无法连接 GitHub，请检查网络后重试",offline);
        } catch(javax.net.ssl.SSLException tls) {
            throw new IOException("无法建立安全的更新连接，请检查网络或手机时间",tls);
        } catch(IOException failed) {
            String message=failed.getMessage();
            if(message!=null && message.matches("(?s).*[\\u4e00-\\u9fff].*")) throw failed;
            throw new IOException("无法读取更新信息，请检查网络后重试",failed);
        }
    }

    private static List<Candidate> parseApi(String body) throws IOException {
        try {
            JSONArray list=new JSONArray(body);
            List<Candidate> found=new ArrayList<>();
            for(int i=0;i<Math.min(20,list.length());i++) {
                JSONObject item=list.optJSONObject(i);
                if(item==null || !Boolean.FALSE.equals(item.opt("draft")) || item.optString("published_at","").isEmpty()) continue;
                String tag=item.optString("tag_name","");
                if(!Rules.validTag(tag)) continue;
                JSONArray assets=item.optJSONArray("assets");
                if(assets==null) continue;
                Asset apk=asset(assets,tag,APK,APK_LIMIT), info=asset(assets,tag,INFO,META_LIMIT), sums=asset(assets,tag,SUMS,META_LIMIT);
                // A release being assembled is not installable until all three assets have been uploaded.
                if(apk==null || info==null || sums==null) continue;
                String notes=item.optString("body","");
                if(notes.length()>8000) notes=notes.substring(0,8000)+"\n…完整说明见 GitHub 发布页面。";
                found.add(new Candidate(tag,notes,apk,info,sums));
            }
            return found;
        } catch(JSONException malformed) { throw new IOException("GitHub 返回的版本列表格式不正确，请稍后重试",malformed); }
    }
    private static Asset asset(JSONArray items,String tag,String name,long limit) throws IOException {
        Asset result=null;
        for(int i=0;i<items.length();i++) {
            JSONObject item=items.optJSONObject(i);
            if(item==null || !name.equals(item.optString("name",""))) continue;
            if(result!=null) throw new IOException("发布文件名称重复，已停止检查更新");
            if(!"uploaded".equals(item.optString("state",""))) continue;
            String url=item.optString("browser_download_url","");
            Rules.assetUrl(tag,name,url);
            long size=Rules.positiveInteger(item.opt("size"),limit,"发布文件大小不正确");
            Object digest=item.opt("digest");
            String hash=digest==null || digest==JSONObject.NULL ? "" : Rules.digest(String.valueOf(digest));
            result=new Asset(url,hash,size);
        }
        return result;
    }
    private static List<Candidate> parseAtom(String xml) throws IOException {
        List<Candidate> result=new ArrayList<>();
        for(String tag:Rules.atomTags(xml)) result.add(new Candidate(tag,"完整更新说明："+RELEASE_PAGE+tag,
                new Asset(DOWNLOAD+tag+"/"+APK,"",-1),new Asset(DOWNLOAD+tag+"/"+INFO,"",-1),
                new Asset(DOWNLOAD+tag+"/"+SUMS,"",-1)));
        return result;
    }
    private static byte[] fetchAsset(Asset asset,int limit,long deadline) throws IOException {
        byte[] bytes=fetch(asset.url,limit,deadline,true);
        if(asset.size>0 && asset.size!=bytes.length) throw new IOException("发布文件下载不完整，请重试");
        if(!asset.hash.isEmpty() && !asset.hash.equals(Rules.sha256(bytes)))
            throw new IOException("发布文件 SHA-256 校验失败，已停止检查更新");
        return bytes;
    }

    private static byte[] fetch(String address,int limit,long deadline,boolean asset) throws IOException {
        URL current=new URL(address);
        for(int redirects=0;redirects<=3;redirects++) {
            checkDeadline(deadline);
            HttpURLConnection connection=(HttpURLConnection)current.openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeout(deadline,8000));
                connection.setReadTimeout(timeout(deadline,10000));
                connection.setRequestProperty("User-Agent","CloneBox/0.1.0 (+https://github.com/Muzi828/clone)");
                connection.setRequestProperty("Accept",API.equals(address)?"application/vnd.github+json":asset?"application/octet-stream":"application/atom+xml");
                if(API.equals(address)) connection.setRequestProperty("X-GitHub-Api-Version","2022-11-28");
                int code=connection.getResponseCode();
                if(code==429 || (code==403 && ("0".equals(connection.getHeaderField("X-RateLimit-Remaining")) || connection.getHeaderField("Retry-After")!=null))) {
                    if(API.equals(address)) { apiRetryAt=retryAt(connection); throw new RateLimited(); }
                    throw new IOException("GitHub 下载请求暂时受限，请稍后重试");
                }
                if(code==301 || code==302 || code==303 || code==307 || code==308) {
                    String location=connection.getHeaderField("Location");
                    if(!asset || location==null || redirects==3) throw new IOException("更新服务返回了不受支持的跳转");
                    URL next=new URL(current,location);
                    Rules.redirectUrl(next.toExternalForm());
                    current=next; continue;
                }
                if(code==404) throw new IOException("该版本的发布文件尚未准备好，请稍后重试");
                if(code!=200) throw new IOException("GitHub 暂时无法提供更新信息（HTTP "+code+"），请稍后重试");
                long length=connection.getContentLengthLong();
                if(length>limit) throw new IOException("更新信息过大，已停止读取");
                try(InputStream input=connection.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                    byte[] buffer=new byte[8192]; int count;
                    while((count=input.read(buffer))!=-1) {
                        checkDeadline(deadline);
                        if(count>limit-output.size()) throw new IOException("更新信息过大，已停止读取");
                        output.write(buffer,0,count);
                    }
                    if(length>=0 && length!=output.size()) throw new IOException("更新信息下载不完整，请重试");
                    return output.toByteArray();
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("更新服务跳转次数过多");
    }
    private static int timeout(long deadline,int maximum) throws IOException {
        checkDeadline(deadline);
        return (int)Math.max(1,Math.min(maximum,TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime())));
    }
    private static void checkDeadline(long deadline) throws IOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消检查更新");
        if(System.nanoTime()>=deadline) throw new SocketTimeoutException("更新查询超时");
    }
    private static long retryAt(HttpURLConnection connection) {
        long now=System.currentTimeMillis(), delay=TimeUnit.MINUTES.toMillis(5);
        try { delay=Math.max(1000,Math.min(TimeUnit.DAYS.toMillis(1),Long.parseLong(connection.getHeaderField("Retry-After"))*1000)); }
        catch(NumberFormatException ignored) {
            try { delay=Math.max(1000,Math.min(TimeUnit.DAYS.toMillis(1),Long.parseLong(connection.getHeaderField("X-RateLimit-Reset"))*1000-now)); }
            catch(NumberFormatException absent) { }
        }
        return now+delay;
    }
    private static String text(byte[] bytes) throws IOException {
        try {
            String decoded=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            return decoded.startsWith("\uFEFF")?decoded.substring(1):decoded;
        } catch(CharacterCodingException invalid) { throw new IOException("更新信息不是有效的 UTF-8 文本",invalid); }
    }

    /** Pure Java protocol rules, tested without an Android runtime or additional dependencies. */
    static final class Rules {
        private static final Pattern TAG=Pattern.compile("^v(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0[0-9]?|[1-9][0-9]{0,8})(?:-preview\\.(0|[1-9][0-9]{0,8}))?$");
        private static final Pattern HASH=Pattern.compile("^[a-fA-F0-9]{64}$");
        static boolean validTag(String tag) { return tag!=null && TAG.matcher(tag).matches(); }
        static int compareTags(String first,String second) {
            Matcher a=TAG.matcher(first), b=TAG.matcher(second);
            if(!a.matches() || !b.matches()) throw new IllegalArgumentException("Invalid CloneBox version tag");
            for(int i=1;i<=3;i++) { int difference=Integer.compare(Integer.parseInt(a.group(i)),Integer.parseInt(b.group(i))); if(difference!=0) return difference; }
            if(a.group(4)==null) return b.group(4)==null?0:1;
            if(b.group(4)==null) return -1;
            return Integer.compare(Integer.parseInt(a.group(4)),Integer.parseInt(b.group(4)));
        }
        static void assetUrl(String tag,String name,String url) throws IOException {
            if(!validTag(tag) || !(APK.equals(name)||INFO.equals(name)||SUMS.equals(name)) || !(DOWNLOAD+tag+"/"+name).equals(url))
                throw new IOException("发布文件来源不匹配，已停止检查更新");
        }
        static void redirectUrl(String value) throws IOException {
            try {
                URI url=new URI(value);
                String host=url.getHost();
                if(!"https".equals(url.getScheme()) || !("release-assets.githubusercontent.com".equals(host)||"objects.githubusercontent.com".equals(host))
                        || url.getRawUserInfo()!=null || url.getRawFragment()!=null || (url.getPort()!=-1 && url.getPort()!=443))
                    throw new IOException("更新文件跳转到了不受信任的来源");
            } catch(java.net.URISyntaxException bad) { throw new IOException("更新文件地址无效",bad); }
        }
        static String digest(String value) throws IOException {
            if(value==null || value.isEmpty()) return "";
            if(!value.startsWith("sha256:") || !HASH.matcher(value.substring(7)).matches())
                throw new IOException("发布文件校验信息格式不正确");
            return value.substring(7).toLowerCase(Locale.ROOT);
        }
        static String apkChecksum(String contents) throws IOException {
            String found=null;
            for(String line:contents.split("\\r?\\n")) {
                // GNU sha256sum text/binary forms. Require the exact filename, without path aliases.
                if(line.length()<66) continue;
                String hash=line.substring(0,64), separator=line.substring(64,66), name=line.substring(66);
                if(!APK.equals(name)) continue;
                if(!HASH.matcher(hash).matches() || !("  ".equals(separator)||" *".equals(separator)) || found!=null)
                    throw new IOException("安装包 SHA-256 清单格式不正确");
                found=hash.toLowerCase(Locale.ROOT);
            }
            if(found==null) throw new IOException("发布版本缺少安装包 SHA-256 校验值");
            return found;
        }
        static String sha256(byte[] bytes) {
            try {
                byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);
                StringBuilder hex=new StringBuilder(64);
                for(byte b:digest) hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
                return hex.toString();
            } catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        }
        static long positiveInteger(Object value,long maximum,String error) throws IOException {
            // org.json Number coercion would silently accept floating-point and string values.
            if(!(value instanceof Integer) && !(value instanceof Long)) throw new IOException(error);
            long number=((Number)value).longValue();
            if(number<=0 || number>maximum) throw new IOException(error);
            return number;
        }
        static long versionCode(Object value) throws IOException { return positiveInteger(value,Integer.MAX_VALUE,"发布版本号不正确"); }
        static void validateBuild(String tag,String name,String repository,String ref,long code) throws IOException {
            if(!validTag(tag) || !tag.substring(1).equals(name) || !REPOSITORY.equalsIgnoreCase(repository)
                    || !("refs/tags/"+tag).equals(ref) || code<=0 || code>Integer.MAX_VALUE)
                throw new IOException("构建信息与发布版本不匹配，已停止检查更新");
        }
        static List<String> atomTags(String xml) throws IOException {
            if(xml.length()>LIST_LIMIT || xml.toUpperCase(Locale.ROOT).contains("<!DOCTYPE") || xml.toUpperCase(Locale.ROOT).contains("<!ENTITY"))
                throw new IOException("发布订阅格式不安全，已停止读取");
            Set<String> tags=new LinkedHashSet<>();
            try {
                SAXParserFactory factory=SAXParserFactory.newInstance();
                factory.setNamespaceAware(true);
                factory.newSAXParser().parse(new InputSource(new StringReader(xml)),new DefaultHandler() {
                    private int entryDepth, depth;
                    @Override public InputSource resolveEntity(String publicId,String systemId) throws SAXException { throw new SAXException("External entities forbidden"); }
                    @Override public void startElement(String namespace,String local,String qualified,Attributes attrs) {
                        depth++;
                        if(!"http://www.w3.org/2005/Atom".equals(namespace)) return;
                        if("entry".equals(local) && entryDepth==0) entryDepth=depth;
                        if(entryDepth>0 && depth==entryDepth+1 && "link".equals(local) && "alternate".equals(attrs.getValue("rel"))) {
                            String url=attrs.getValue("href");
                            if(url!=null && url.startsWith(RELEASE_PAGE)) {
                                String tag=url.substring(RELEASE_PAGE.length());
                                if(validTag(tag) && tags.size()<20) tags.add(tag);
                            }
                        }
                    }
                    @Override public void endElement(String namespace,String local,String qualified) {
                        if(depth==entryDepth) entryDepth=0;
                        depth--;
                    }
                });
            } catch(Exception malformed) { throw new IOException("GitHub 发布订阅格式不正确，请稍后重试",malformed); }
            return new ArrayList<>(tags);
        }
    }
}
