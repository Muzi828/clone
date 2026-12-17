package com.clonebox.app;

import org.json.JSONObject;

final class CloneRecord {
    int userId;
    String packageName, name, address = "";
    String compatId;
    volatile boolean opened;
    boolean legacy = true;
    Double latitude, longitude;
    CloneRecord(int userId, String packageName, String name) {
        this.userId = userId; this.packageName = packageName; this.name = name;
    }
    Coordinates point() {
        if (latitude == null && longitude == null && address.isEmpty()) return null;
        if (latitude == null || longitude == null)
            throw new IllegalStateException("分身位置记录不完整，已停止操作。");
        return new Coordinates(latitude, longitude);
    }
    JSONObject json() throws Exception {
        JSONObject j = new JSONObject();
        j.put("user", userId); j.put("package", packageName); j.put("name", name);
        if (compatId != null) j.put("compatId", compatId);
        j.put("opened", opened);
        if (!legacy) j.put("legacy", false);
        j.put("address", address); j.put("latitude", latitude); j.put("longitude", longitude); return j;
    }
    static CloneRecord from(JSONObject j) throws Exception {
        CloneRecord c = new CloneRecord(j.getInt("user"), j.getString("package"), j.getString("name"));
        if (j.has("compatId")) c.compatId = j.getString("compatId");
        // Prior versions assigned the engine ID on the first launch.
        c.opened = j.optBoolean("opened", c.compatId != null);
        c.legacy = j.optBoolean("legacy", true);
        c.address = j.optString("address", "");
        if (j.has("latitude")) c.latitude = j.getDouble("latitude");
        if (j.has("longitude")) c.longitude = j.getDouble("longitude");
        c.point(); // Missing half a point must never grant access to the phone's location.
        return c;
    }
}
