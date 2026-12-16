package com.clonebox.app;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class CloneStore {
    private static final Object LOCK = new Object();
    private final AtomicFile file;
    CloneStore(Context context) { file = new AtomicFile(new File(context.getFilesDir(), "clones.json")); }
    List<CloneRecord> read() throws Exception { synchronized (LOCK) { return readLocked(); } }
    private List<CloneRecord> readLocked() throws Exception {
        List<CloneRecord> result = new ArrayList<>();
        if (!file.getBaseFile().exists()) return result;
        JSONArray items = new JSONArray(new String(file.readFully(), StandardCharsets.UTF_8));
        for (int i = 0; i < items.length(); i++) result.add(CloneRecord.from(items.getJSONObject(i)));
        return result;
    }
    CloneRecord require(int userId) throws Exception {
        synchronized (LOCK) { return find(readLocked(), userId); }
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
        FileOutputStream output = file.startWrite();
        try { output.write(array.toString(2).getBytes(StandardCharsets.UTF_8)); file.finishWrite(output); }
        catch (Exception error) { file.failWrite(output); throw error; }
    }
}
