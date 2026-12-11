package ua.diploma.survivors.server.sim;

/**
 * Рівномірна сітка над ареною для пошуку «хто поруч» (GAME_SERVER.md §5).
 *
 * <p>Без неї кожна куля перевіряла б кожного ворога: 50 куль × 1000 ворогів × 30 тіків —
 * півтора мільйона перевірок на секунду лише на кулі. Із сіткою перевіряємо тільки ворогів
 * у сусідніх клітинках.
 *
 * <p>Сітка перебудовується з нуля щотіку сортуванням підрахунком (counting sort) — це O(n)
 * і без жодної алокації: масиви виділені один раз у конструкторі. Оновлювати її інкрементно
 * (переносити ворога між клітинками при русі) складніше і при тисячі рухомих ворогів
 * не швидше.
 */
public final class SpatialGrid {

    private final float minCoord;
    private final float cellSize;
    private final int columns;
    private final int[] cellStart;
    private final int[] cellOfItem;
    private final int[] items;

    /**
     * @param halfSize половина сторони арени: координати від −halfSize до +halfSize
     * @param capacity скільки максимум об'єктів кластимемо в сітку
     */
    public SpatialGrid(float halfSize, float cellSize, int capacity) {
        this.minCoord = -halfSize;
        this.cellSize = cellSize;
        this.columns = (int) Math.ceil(2 * halfSize / cellSize) + 1;
        this.cellStart = new int[columns * columns + 1];
        this.cellOfItem = new int[capacity];
        this.items = new int[capacity];
    }

    /** Розкладає живі об'єкти [0, count) по клітинках. */
    public void rebuild(int count, float[] xs, float[] ys, boolean[] alive) {
        java.util.Arrays.fill(cellStart, 0);
        // 1. Скільки об'єктів у кожній клітинці (зсув на 1, щоб далі отримати початки).
        for (int i = 0; i < count; i++) {
            if (alive[i]) {
                int cell = cell(xs[i], ys[i]);
                cellOfItem[i] = cell;
                cellStart[cell + 1]++;
            }
        }
        // 2. Префіксні суми: cellStart[c] — де в items починається клітинка c.
        for (int c = 1; c < cellStart.length; c++) {
            cellStart[c] += cellStart[c - 1];
        }
        // 3. Розкладаємо. Тимчасово використовуємо cellStart[c] як курсор запису — після
        //    цього циклу він зсунеться на початок наступної клітинки, і ми відкотимо.
        for (int i = 0; i < count; i++) {
            if (alive[i]) {
                items[cellStart[cellOfItem[i]]++] = i;
            }
        }
        for (int c = cellStart.length - 1; c > 0; c--) {
            cellStart[c] = cellStart[c - 1];
        }
        cellStart[0] = 0;
    }

    /**
     * Збирає в {@code out} усі об'єкти з клітинок, які перетинає квадрат навколо (x, y).
     * Це кандидати: точну відстань перевіряє той, хто викликає.
     *
     * @return кількість записаних індексів (не більше {@code out.length})
     */
    public int query(float x, float y, float radius, int[] out) {
        int minCol = clampCell((int) ((x - radius - minCoord) / cellSize));
        int maxCol = clampCell((int) ((x + radius - minCoord) / cellSize));
        int minRow = clampCell((int) ((y - radius - minCoord) / cellSize));
        int maxRow = clampCell((int) ((y + radius - minCoord) / cellSize));
        int n = 0;
        for (int row = minRow; row <= maxRow; row++) {
            for (int col = minCol; col <= maxCol; col++) {
                int cell = row * columns + col;
                for (int k = cellStart[cell]; k < cellStart[cell + 1]; k++) {
                    if (n == out.length) {
                        return n;
                    }
                    out[n++] = items[k];
                }
            }
        }
        return n;
    }

    private int cell(float x, float y) {
        int col = clampCell((int) ((x - minCoord) / cellSize));
        int row = clampCell((int) ((y - minCoord) / cellSize));
        return row * columns + col;
    }

    private int clampCell(int value) {
        return Math.max(0, Math.min(columns - 1, value));
    }
}
