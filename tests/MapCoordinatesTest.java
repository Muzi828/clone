package com.clonebox.app;

public final class MapCoordinatesTest {
    private static void near(Coordinates a, Coordinates b, double eps) {
        if (Math.abs(a.latitude-b.latitude)>eps || Math.abs(a.longitude-b.longitude)>eps)
            throw new AssertionError("Unexpected map conversion: "+a.latitude+", "+a.longitude);
    }
    public static void main(String[] args) {
        Coordinates shanghai = new Coordinates(31.2304,121.4737);
        // AMap Web Service coordinate conversion for this public point.
        Coordinates projected = new Coordinates(31.228457573785,121.478222927518);
        near(MapCoordinates.toMap(shanghai),projected,.00001);
        near(MapCoordinates.toGps(projected),shanghai,.00001);
        for (double[] xy : new double[][]{{39.9042,116.4074},{22.5431,114.0579},{23.1291,113.2644},
                {30.5728,104.0668},{31.2304,121.4737},{34.3416,108.9398},{43.8256,87.6168}}) {
            Coordinates p=new Coordinates(xy[0],xy[1]);
            near(MapCoordinates.toGps(MapCoordinates.toMap(p)),p,1e-8);
        }
        for (double[] xy : new double[][]{{0,0},{-33.87,151.2},{51.5,-.12},{90,180},{-90,-180}}) {
            Coordinates p=new Coordinates(xy[0],xy[1]);
            near(MapCoordinates.toMap(p),p,0);
            near(MapCoordinates.toGps(p),p,0);
        }
        System.out.println("MapCoordinatesTest: domestic round trips, reference point and global bounds passed");
    }
}
