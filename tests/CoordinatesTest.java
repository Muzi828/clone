import com.clonebox.app.Coordinates;

public final class CoordinatesTest {
    public static void main(String[] args) {
        Coordinates origin = Coordinates.parse(" 0 ", "0");
        if (origin.latitude != 0 || origin.longitude != 0) throw new AssertionError();
        new Coordinates(-90, -180); new Coordinates(90, 180);
        for (String[] bad : new String[][]{{"NaN","1"},{"1","Infinity"},{"91","0"},{"0","-181"},{"","0"},{"31,2","121"}}) {
            boolean rejected = false;
            try { Coordinates.parse(bad[0], bad[1]); } catch (IllegalArgumentException expected) { rejected = true; }
            if (!rejected) throw new AssertionError("Accepted invalid coordinate");
        }
        System.out.println("CoordinatesTest: 9 boundary/invalid-input cases passed");
    }
}
