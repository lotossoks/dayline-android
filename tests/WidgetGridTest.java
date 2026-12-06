import app.dayline.core.WidgetGrid;

public final class WidgetGridTest {
    private static void columns(int count, int width, int height, int expected) {
        int actual = WidgetGrid.columns(count, width, height);
        if (actual != expected) throw new AssertionError(count + " buttons in " + width + "×" + height
                + " dp: expected " + expected + " columns, got " + actual);
    }

    public static void main(String[] args) {
        columns(1, 40, 40, 1);
        columns(6, 520, 48, 6);
        columns(6, 260, 100, 3);
        columns(6, 175, 152, 2);
        columns(6, 85, 300, 1);
        columns(5, 175, 152, 2);
        columns(6, 72, 72, 2);
        columns(2, 85, 104, 1);
        columns(2, 85, 32, 2);
        System.out.println("PASS: 9 compact widget layouts");
    }
}
