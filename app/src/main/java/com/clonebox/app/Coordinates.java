package com.clonebox.app;

public final class Coordinates {
    public final double latitude, longitude;
    public Coordinates(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180)
            throw new IllegalArgumentException("纬度须在 -90～90，经度须在 -180～180");
        this.latitude = latitude; this.longitude = longitude;
    }
    public static Coordinates parse(String latitude, String longitude) {
        try { return new Coordinates(Double.parseDouble(latitude.trim()), Double.parseDouble(longitude.trim())); }
        catch (NumberFormatException error) { throw new IllegalArgumentException("请输入有效的十进制坐标"); }
    }
}
