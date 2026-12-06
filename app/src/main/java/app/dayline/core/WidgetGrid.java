package app.dayline.core;

/** Choose a row-major layout for the space the launcher actually allocated (dp). */
public final class WidgetGrid {
    private WidgetGrid() {}

    public static int columns(int count, float width, float height) {
        int best = 1;
        float bestFit = -1;
        for (int columns = 1; columns <= count; columns++) {
            int rows = (count + columns - 1) / columns;
            // Prefer wider rows when 80 × 48 dp controls fit. In a smaller host,
            // maximize the tighter dimension so every selected button stays reachable.
            float fit = Math.min(1, Math.min(width / columns / 80, height / rows / 48));
            if (fit >= bestFit) {
                best = columns;
                bestFit = fit;
            }
        }
        return best;
    }
}
