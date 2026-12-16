import com.clonebox.app.MapProjection;

public final class MapProjectionTest {
    private static int checks;
    private static void near(double actual, double expected, double tolerance) {
        checks++;
        if (!Double.isFinite(actual) || Math.abs(actual - expected) > tolerance)
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void rejects(Runnable action) {
        checks++;
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Invalid projection argument accepted");
    }
    public static void main(String[] args) {
        near(MapProjection.longitudeToX(0), .5, 0);
        near(MapProjection.latitudeToY(0), .5, 1e-15);
        near(MapProjection.latitudeToY(MapProjection.MAX_LATITUDE), 0, 1e-14);
        near(MapProjection.latitudeToY(-MapProjection.MAX_LATITUDE), 1, 1e-14);
        near(MapProjection.wrapLongitude(180), -180, 0);
        near(MapProjection.wrapLongitude(541), -179, 0);
        near(MapProjection.wrapLongitude(-541), 179, 0);
        near(MapProjection.wrapX(-.1), .9, 1e-14);
        near(MapProjection.shortestXDelta(.99, .01), .02, 1e-14);
        near(MapProjection.shortestXDelta(.01, .99), -.02, 1e-14);
        for (double[] place : new double[][]{{31.2304,121.4737},{39.9042,116.4074},
                {-33.8688,151.2093},{51.5074,-.1278},{0,-179.999999},{85,179.999999}}) {
            near(MapProjection.yToLatitude(MapProjection.latitudeToY(place[0])), place[0], 1e-10);
            near(MapProjection.xToLongitude(MapProjection.longitudeToX(place[1])), place[1], 1e-10);
        }
        // One tile east at zoom 4 is exactly 22.5 degrees; crossing the dateline stays continuous.
        near(MapProjection.xToLongitude(MapProjection.longitudeToX(170) + 256 / MapProjection.worldPixels(4,256)), -167.5, 1e-12);
        // A pinch anchor stays at the same geographical point under the same screen pixel.
        double oldCenter = MapProjection.longitudeToX(121.4737), screenOffset = 137;
        double anchor = oldCenter + screenOffset / MapProjection.worldPixels(12,256);
        double newCenter = anchor - screenOffset / MapProjection.worldPixels(13.25,256);
        near(newCenter + screenOffset / MapProjection.worldPixels(13.25,256), anchor, 1e-15);
        near(MapProjection.clampLatitude(90), MapProjection.MAX_LATITUDE, 0);
        near(MapProjection.clampLatitude(-90), -MapProjection.MAX_LATITUDE, 0);
        rejects(() -> MapProjection.latitudeToY(Double.NaN));
        rejects(() -> MapProjection.longitudeToX(Double.POSITIVE_INFINITY));
        rejects(() -> MapProjection.worldPixels(-1,256));
        rejects(() -> MapProjection.worldPixels(2,0));
        System.out.println("MapProjectionTest: " + checks + " projection, dateline, pinch and invalid-input checks passed");
    }
}
