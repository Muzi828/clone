package com.clonebox.app;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class CloneStore {
    private static final Object LOCK = new Object();
    private final AtomicFile file;
    CloneStore(Context context) { file = new AtomicFile(new File(context.getFilesDir(), "clones.json")); }
    List<CloneRecord> read() throws Exception { synchronized (LOCK) { return readLocked(); } }
    private List<CloneRecord> readLocked() throws Exception {
        List<CloneRecord> result = new ArrayList<>();
        if (!file.getBaseFile().exists()) return result;
        JSONArray items = new JSONArray(new String(file.readFully(), StandardCharsets.UTF_8));
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            CloneRecord c = CloneRecord.from(items.getJSONObject(i));
            if (c.compatId != null) {
                UUID id = UUID.fromString(c.compatId);
                if (id.version() != 4 || !id.toString().equals(c.compatId) || !ids.add(c.compatId))
                    throw new IllegalStateException("分身标识无效或重复，已保留原记录。");
            }
            result.add(c);
        }
        return result;
    }
    CloneRecord require(int userId) throws Exception {
        synchronized (LOCK) { return find(readLocked(), userId); }
    }
    // Bind the new engine to the card, never to a reusable virtual user number.
    CloneRecord bindCard(CloneRecord requested) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked();
            CloneRecord c = find(records, requested.userId);
            if (!c.packageName.equals(requested.packageName)
                    || (requested.compatId != null && !requested.compatId.equals(c.compatId))
                    || (requested.latitude != null && c.latitude == null))
                throw new IllegalStateException("分身记录已改变，请返回列表刷新后重试。");
            if (c.compatId == null) {
                c.compatId = UUID.randomUUID().toString();
                writeLocked(records);
            }
            requested.compatId = c.compatId;
            return c;
        }
    }
    void markOpened(CloneRecord launched) throws Exception {
        synchronized (LOCK) {
            if (launched.compatId == null) return;
            List<CloneRecord> records = readLocked();
            for (CloneRecord record : records) {
                if (record.userId != launched.userId || !record.packageName.equals(launched.packageName)
                        || !launched.compatId.equals(record.compatId)) continue;
                if (!record.opened) {
                    record.opened = true;
                    writeLocked(records);
                }
                launched.opened = true;
                return;
            }
        }
    }
    void add(CloneRecord record) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked();
            for (CloneRecord c : records) if (c.userId == record.userId)
                throw new IllegalStateException("空间编号已存在，请刷新列表后重试。");
            records.add(record); writeLocked(records);
        }
    }
    CloneRecord rename(int userId, String name) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked(); CloneRecord c = find(records, userId);
            c.name = name; writeLocked(records); return c;
        }
    }
    CloneRecord location(int userId, Coordinates point, String address) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked(); CloneRecord c = find(records, userId);
            c.address = address; c.latitude = point.latitude; c.longitude = point.longitude;
            writeLocked(records); return c;
        }
    }
    CloneRecord followSystem(CloneRecord expected) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked();
            CloneRecord c = find(records, expected.userId);
            if (c.latitude == null || !c.packageName.equals(expected.packageName)
                    || !Objects.equals(c.compatId, expected.compatId)
                    || !c.latitude.equals(expected.latitude) || !c.longitude.equals(expected.longitude)
                    || !c.address.equals(expected.address))
                throw new IllegalStateException("分身位置已改变，请重新确认。");
            c.address = "";
            c.latitude = c.longitude = null;
            writeLocked(records);
            return c;
        }
    }
    void remove(int userId) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked();
            records.removeIf(c -> c.userId == userId); writeLocked(records);
        }
    }
    int recover(List<CloneRecord> candidates) throws Exception {
        synchronized (LOCK) {
            List<CloneRecord> records = readLocked(); int recovered = 0;
            for (CloneRecord candidate : candidates) {
                boolean exists = false;
                for (CloneRecord c : records) if (c.userId == candidate.userId) { exists = true; break; }
                if (!exists) { records.add(candidate); recovered++; }
            }
            if (recovered > 0) writeLocked(records);
            return recovered;
        }
    }
    private CloneRecord find(List<CloneRecord> records, int userId) {
        for (CloneRecord c : records) if (c.userId == userId) return c;
        throw new IllegalStateException("分身记录已改变，请返回列表刷新后重试。");
    }
    private void writeLocked(List<CloneRecord> records) throws Exception {
        JSONArray array = new JSONArray(); for (CloneRecord c : records) array.put(c.json());
        byte[] data = array.toString(2).getBytes(StandardCharsets.UTF_8);
        FileOutputStream output = file.startWrite();
        try { output.write(data); file.finishWrite(output); }
        catch (Exception error) { file.failWrite(output); throw error; }
        // AtomicFile can report a failed rename only in logcat. Never send an
        // uncommitted ID or acknowledge a location that wasn't actually saved.
        if (!Arrays.equals(data, file.readFully()))
            throw new IllegalStateException("未能保存分身信息，请检查存储空间后重试。");
    }
}
