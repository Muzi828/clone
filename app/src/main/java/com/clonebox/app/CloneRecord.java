package com.clonebox.app;

import org.json.JSONObject;

final class CloneRecord {
    int userId;
    String packageName, name, address = "";
    Double latitude, longitude;
    CloneRecord(int userId, String packageName, String name) {
        this.userId = userId; this.packageName = packageName; this.name = name;
    }
    JSONObject json() throws Exception {
        JSONObject j = new JSONObject();
        j.put("user", userId); j.put("package", packageName); j.put("name", name);
        j.put("address", address); j.put("latitude", latitude); j.put("longitude", longitude); return j;
    }
    static CloneRecord from(JSONObject j) throws Exception {
        CloneRecord c = new CloneRecord(j.getInt("user"), j.getString("package"), j.getString("name"));
        if (j.has("latitude") && j.has("longitude")) {
            Coordinates p = new Coordinates(j.getDouble("latitude"), j.getDouble("longitude"));
            c.address = j.optString("address", "");
            c.latitude = p.latitude; c.longitude = p.longitude;
        }
        return c;
    }
}
