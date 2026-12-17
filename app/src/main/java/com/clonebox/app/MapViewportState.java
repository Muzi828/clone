package com.clonebox.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Browsing history belongs to the host UI. It never sets a guest's location. */
final class MapViewportState {
    private static final String LAST = "last", VERSION = "mapVersion", ZOOM = "mapZoom";
    private static final int GENERAL = -1, NONE = -2;
    private final SharedPreferences prefs;
    private final Map<Integer, String> versions = new HashMap<>();

    static final class Viewport {
        final Coordinates point;
        final String address;
        final int zoom;

        Viewport(JSONObject value) throws JSONException {
            point = new Coordinates(value.getDouble("lat"), value.getDouble("lon"));
            address = value.getString("address");
            zoom = value.getInt("zoom");
        }
    }

    MapViewportState(Context context, List<CloneRecord> cards) {
        prefs = preferences(context);
        for (CloneRecord card : cards) versions.put(card.userId, version(prefs, card));
        versions.put(GENERAL, "");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("map_viewports", Context.MODE_PRIVATE);
    }

    // A card may have no compatId until its first launch. The generation changes
    // when its numeric ID is reused, while renaming or launching keeps the draft.
    private static String version(SharedPreferences prefs, CloneRecord card) {
        String value = prefs.getString("generation:" + card.userId, "") + ":" + card.userId
                + ":" + card.packageName + ":" + card.legacy + ":" + card.latitude
                + ":" + card.longitude + ":" + card.address;
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static void forget(Context context, int user) {
        SharedPreferences prefs = preferences(context);
        SharedPreferences.Editor edit = prefs.edit().remove("view:" + user)
                .putString("generation:" + user, UUID.randomUUID().toString());
        if (prefs.getInt(LAST, NONE) == user) edit.remove(LAST);
        edit.apply();
    }

    Viewport restore(CloneRecord chosen) {
        int owner = chosen == null ? prefs.getInt(LAST, NONE) : chosen.userId;
        String expected = versions.get(owner);
        String saved = prefs.getString("view:" + owner, null);
        if (expected == null || saved == null) return null;
        try {
            JSONObject value = new JSONObject(saved);
            if (!expected.equals(value.getString(VERSION))) return null;
            return new Viewport(value);
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    void remember(CloneRecord chosen, Coordinates point, String address, int zoom) {
        int owner = chosen == null ? GENERAL : chosen.userId;
        if (chosen != null && !version(prefs, chosen).equals(versions.get(owner))) return;
        write(prefs, owner, versions.get(owner), point, address, zoom);
    }

    private static void write(SharedPreferences prefs, int owner, String version,
                              Coordinates point, String address, int zoom) {
        try {
            JSONObject value = new JSONObject().put(VERSION, version).put("zoom", zoom)
                    .put("lat", point.latitude).put("lon", point.longitude).put("address", address);
            prefs.edit().putString("view:" + owner, value.toString()).putInt(LAST, owner).apply();
        } catch (JSONException invalid) {
            // A bad cache entry must never prevent leaving the map.
        }
    }

    void attach(Intent result, int user, int zoom) {
        result.putExtra(VERSION, versions.get(user)).putExtra(ZOOM, zoom);
    }

    static boolean canApply(Context context, Intent result, CloneRecord current) {
        return version(preferences(context), current).equals(result.getStringExtra(VERSION));
    }

    // Rebind only after the host has successfully committed this point to the card.
    static void applied(Context context, CloneRecord saved, Intent result) {
        SharedPreferences prefs = preferences(context);
        write(prefs, saved.userId, version(prefs, saved),
                new Coordinates(saved.latitude, saved.longitude), saved.address, result.getIntExtra(ZOOM, 16));
    }
}
