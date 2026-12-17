package com.clonebox.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Personal API keys stay out of the APK, crash reports, URLs in logs and backup files. */
final class MapSettings {
    private static final String NAME="personal_map", ALIAS="CloneBox.personalMap.v1";
    private static final String MODE="AES/GCM/NoPadding";
    private final SharedPreferences prefs;
    MapSettings(Context c) { prefs=c.getSharedPreferences(NAME,Context.MODE_PRIVATE); }
    boolean configured() { return prefs.contains("secret") && prefs.contains("iv"); }
    private static synchronized SecretKey secret(boolean create) throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if(store.containsAlias(ALIAS)) return (SecretKey)store.getKey(ALIAS,null);
        if(!create) throw new IllegalStateException("请重新输入高德 Key");
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    void save(String key) throws Exception {
        if(!key.matches("[A-Fa-f0-9]{32}")) throw new IllegalArgumentException("请输入 32 位高德 Web 服务 Key");
        Cipher cipher=Cipher.getInstance(MODE);
        cipher.init(Cipher.ENCRYPT_MODE,secret(true));
        byte[] encrypted=cipher.doFinal(key.getBytes(StandardCharsets.US_ASCII));
        if (!prefs.edit().putString("secret",Base64.encodeToString(encrypted,Base64.NO_WRAP))
                .putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP))
                .remove("amap").commit()) {
            throw new java.io.IOException("高德设置保存失败，请重试");
        }
        AmapViewport.clearPreview();
    }
    String key() {
        if(!configured()) return "";
        try {
            Cipher cipher=Cipher.getInstance(MODE);
            cipher.init(Cipher.DECRYPT_MODE,secret(false),new GCMParameterSpec(128,
                    Base64.decode(prefs.getString("iv",""),Base64.NO_WRAP)));
            byte[] plain=cipher.doFinal(Base64.decode(prefs.getString("secret",""),Base64.NO_WRAP));
            String result=new String(plain, StandardCharsets.US_ASCII);
            Arrays.fill(plain,(byte)0);
            return result.matches("[A-Fa-f0-9]{32}")?result:"";
        } catch(Exception invalid) { return ""; }
    }
    void clear() { prefs.edit().clear().apply(); AmapViewport.clearPreview(); }
}
