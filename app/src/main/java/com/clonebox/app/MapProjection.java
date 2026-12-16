package com.clonebox.app;

/** WGS84 coordinates projected into normalized Web Mercator tile space. No Android dependencies. */
public final class MapProjection {
    public static final double MAX_LATITUDE = 85.0511287798066;
    private MapProjection() { }

    public static double wrapLongitude(double longitude) {
        finite(longitude);
        double wrapped = longitude % 360.0;
        if (wrapped < -180.0) wrapped += 360.0;
        if (wrapped >= 180.0) wrapped -= 360.0;
        return wrapped == 0 ? 0 : wrapped;
    }

    public static double clampLatitude(double latitude) {
        finite(latitude);
        return Math.max(-MAX_LATITUDE, Math.min(MAX_LATITUDE, latitude));
    }

    public static double longitudeToX(double longitude) { return (wrapLongitude(longitude) + 180.0) / 360.0; }
    public static double latitudeToY(double latitude) {
        double rad = Math.toRadians(clampLatitude(latitude));
        double y = (1.0 - Math.log(Math.tan(Math.PI / 4.0 + rad / 2.0)) / Math.PI) / 2.0;
        return clampY(y);
    }
    public static double xToLongitude(double x) { return wrapX(x) * 360.0 - 180.0; }
    public static double yToLatitude(double y) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * clampY(y)))));
    }
    public static double wrapX(double x) { finite(x); return x - Math.floor(x); }
    public static double clampY(double y) { finite(y); return Math.max(0.0, Math.min(1.0, y)); }
    public static double worldPixels(double zoom, double tilePixels) {
        finite(zoom); finite(tilePixels);
        if (zoom < 0 || zoom > 30 || tilePixels <= 0) throw new IllegalArgumentException("Invalid map scale");
        return tilePixels * Math.pow(2.0, zoom);
    }
    /** Signed shortest wrapped displacement between two normalized x positions. */
    public static double shortestXDelta(double from, double to) {
        double delta = wrapX(to) - wrapX(from);
        if (delta > .5) delta -= 1;
        if (delta < -.5) delta += 1;
        return delta;
    }
    private static void finite(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Map coordinate must be finite");
    }
}
