package com.clonebox.app;

import static java.lang.Math.*;

/** WGS84 is the sole stored format. The domestic map works in GCJ-02.
 * Approximation for mainland China, not intended for surveying or navigation.
 * A service area rectangle cannot identify every border or offshore location. */
final class MapCoordinates {
    private static final double AXIS = 6378245.0, E2 = 0.006693421622965943;
    private MapCoordinates() {}

    private static boolean inRegion(Coordinates p) {
        return p.longitude >= 72.004 && p.longitude <= 137.8347
                && p.latitude >= 0.8293 && p.latitude <= 55.8271;
    }
    private static double wave(double a, double b, double freq) {
        return (a * sin(freq) + b * sin(freq / 3)) * (2.0 / 3.0);
    }
    static Coordinates toMap(Coordinates gps) {
        if (!inRegion(gps)) return gps;
        double x = gps.longitude - 105, y = gps.latitude - 35;
        double common = .1 * x * y + wave(20, 20, 6 * PI * x);
        double north = common - 100 + 2*x + 3*y + .2*y*y + .2*sqrt(abs(x))
                + wave(20, 40, PI*y) + (160*sin(PI*y/12) + 320*sin(PI*y/30)) * 2/3;
        double east = common + 300 + x + 2*y + .1*x*x + .1*sqrt(abs(x))
                + wave(20, 40, PI*x) + (150*sin(PI*x/12) + 300*sin(PI*x/30)) * 2/3;
        double rad = toRadians(gps.latitude), s = sin(rad);
        double k = 1 - E2*s*s, n = AXIS / sqrt(k);
        return new Coordinates(gps.latitude + toDegrees(north*k/(n*(1-E2))),
                gps.longitude + toDegrees(east/(n*cos(rad))));
    }
    static Coordinates toGps(Coordinates map) {
        if (!inRegion(map)) return map;
        Coordinates estimate = map;
        for (int i=0; i<6; i++) {
            Coordinates projected = toMap(estimate);
            double dy = map.latitude-projected.latitude, dx = map.longitude-projected.longitude;
            if (abs(dx)+abs(dy)<1e-9) break;
            estimate = new Coordinates(estimate.latitude+dy,estimate.longitude+dx);
        }
        return estimate;
    }
}
