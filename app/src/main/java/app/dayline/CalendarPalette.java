package app.dayline;

import java.util.Locale;
import java.util.Map;

/** Dayline swatches and their representations in Google's older event palette. */
enum CalendarPalette {
    LAVENDER("Лаванда", 0xff7986cb, 0xffa4bdfc),
    SAGE("Шалфей", 0xff33b679, 0xff7ae7bf),
    GRAPE("Виноград", 0xff8e24aa, 0xffdbadff),
    FLAMINGO("Фламинго", 0xffe67c73, 0xffff887c),
    BANANA("Банан", 0xfff6bf26, 0xfffbd75b),
    TANGERINE("Мандарин", 0xfff4511e, 0xffffb878),
    PEACOCK("Павлин", 0xff039be5, 0xff46d6db),
    GRAPHITE("Графит", 0xff616161, 0xffe1e1e1),
    BLUEBERRY("Черника", 0xff3f51b5, 0xff5484ed),
    BASIL("Базилик", 0xff0b8043, 0xff51b749),
    TOMATO("Томат", 0xffd50000, 0xffdc2127),
    RADICCHIO("Радиккьо", 0xffad1457),
    CHERRY("Цветущая вишня", 0xffd81b60),
    PUMPKIN("Тыква", 0xffef6c00),
    MANGO("Манго", 0xfff09300),
    CITRON("Цитрон", 0xffe4c441),
    AVOCADO("Авокадо", 0xffc0ca33),
    PISTACHIO("Фисташка", 0xff7cb342),
    EUCALYPTUS("Эвкалипт", 0xff009688),
    COBALT("Кобальт", 0xff4285f4),
    WISTERIA("Глициния", 0xffb39ddb),
    AMETHYST("Аметист", 0xff9e69af),
    COCOA("Какао", 0xff795548),
    BIRCH("Берёза", 0xffa79b8e);

    final String title;
    final int rgb;
    private final int legacyRgb;
    private static final CalendarPalette[] COLORS = values();

    CalendarPalette(String title, int rgb, int legacyRgb) {
        this.title = title;
        this.rgb = rgb;
        this.legacyRgb = legacyRgb;
    }

    CalendarPalette(String title, int rgb) {
        this(title, rgb, rgb);
    }

    static CalendarPalette forCategory(String name) {
        if (name == null) return null;
        return switch (name.trim().toLowerCase(Locale.ROOT).replace('ё', 'е')) {
            case "людское", "сон" -> LAVENDER;
            case "отдых", "перерыв" -> BANANA;
            case "учеба" -> PEACOCK;
            case "перемещение", "перемещения" -> GRAPHITE;
            case "работа", "в офисе", "офис", "office" -> TOMATO;
            case "свои дела", "самостоятельно" -> SAGE;
            case "хакатон" -> GRAPE;
            case "обязанности", "домашние дела" -> FLAMINGO;
            case "еда", "прием пищи", "приемы пищи" -> TANGERINE;
            case "спорт", "бег" -> BASIL;
            default -> null;
        };
    }

    static int displayRgb(int argb) {
        int opaque = argb | 0xff000000;
        // The Apps Script EventColor reference uses a second pale-purple swatch.
        if (opaque == 0xffbdadff) return GRAPE.rgb;
        for (CalendarPalette color : COLORS) {
            if (opaque == color.legacyRgb) return color.rgb;
        }
        return opaque;
    }

    /** Return the actual event key advertised by this account, including opaque adapter-specific keys. */
    static String providerKey(int rgb, Map<String, Integer> available) {
        int wanted = displayRgb(rgb);
        String best = null;
        int lowest = Integer.MAX_VALUE;
        for (var option : available.entrySet()) {
            String key = option.getKey();
            if (key == null || key.isEmpty() || option.getValue() == null) continue;
            int candidate = option.getValue() | 0xff000000;
            // Keep an exact published RGB ahead of its legacy alias and any approximate shade.
            int distance = candidate == (rgb | 0xff000000) ? 0 : 1 + distanceSquared(wanted, displayRgb(candidate));
            if (distance < lowest || (distance == lowest && key.compareTo(best) < 0)) {
                lowest = distance;
                best = key;
            }
        }
        return best;
    }

    private static int distanceSquared(int a, int b) {
        int red = ((a >>> 16) & 255) - ((b >>> 16) & 255);
        int green = ((a >>> 8) & 255) - ((b >>> 8) & 255);
        int blue = (a & 255) - (b & 255);
        return red * red + green * green + blue * blue;
    }
}
