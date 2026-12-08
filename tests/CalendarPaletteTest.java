package app.dayline;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;

public final class CalendarPaletteTest {
    private static void expect(Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(actual + " != " + expected);
    }

    public static void main(String[] args) {
        String[] older = {"a4bdfc", "7ae7bf", "dbadff", "ff887c", "fbd75b", "ffb878", "46d6db",
                "e1e1e1", "5484ed", "51b749", "dc2127"};
        Map<String, Integer> provider = new LinkedHashMap<>();
        for (int i = 0; i < older.length; i++) {
            // Provider keys belong to the account and do not have to match REST indices.
            provider.put("local-" + (i + 15), 0xff000000 | Integer.parseInt(older[i], 16));
        }
        for (int i = 0; i < older.length; i++) {
            expect(CalendarPalette.providerKey(CalendarPalette.values()[i].rgb, provider), "local-" + (i + 15));
        }
        expect(CalendarPalette.providerKey(0xff8e24aa, Map.of("purple", 0xffbdadff, "blue", 0xff5484ed)), "purple");
        expect(CalendarPalette.providerKey(0xff616161, Map.of("8", 0xff46d6db, "7", 0xffe1e1e1)), "7");
        expect(CalendarPalette.providerKey(0xffb39ddb, Map.of("custom", 0xffb39ddb, "old", 0xffdbadff)), "custom");
        expect(CalendarPalette.providerKey(0xff039be5, Map.of("", 0xff039be5)), null);
        expect(CalendarPalette.providerKey(0xff039be5, Map.of()), null);
        expect(CalendarPalette.forCategory(" УЧЁБА "), CalendarPalette.PEACOCK);
        expect(CalendarPalette.forCategory("Людское"), CalendarPalette.LAVENDER);
        expect(CalendarPalette.forCategory("Неизвестная категория"), null);
        HashSet<Integer> unique = new HashSet<>();
        for (var option : CalendarPalette.values()) unique.add(option.rgb);
        expect(unique.size(), 24);
        System.out.println("PASS: category colors and Android event palette keys");
    }
}
