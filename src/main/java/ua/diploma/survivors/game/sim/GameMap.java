package ua.diploma.survivors.game.sim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Карта матчу: сітка клітинок по 1 м, де є стіни, і місця для сундуків.
 *
 * <p>Карту малюють в Unity, а сюди вона потрапляє текстовим файлом {@code maps/<назва>.txt}:
 * {@code #} — стіна, {@code .} — підлога, {@code C} — місце для сундука; перший рядок — північ.
 * Той самий файл має клієнт, тому під час підключення звіряється лише {@link #hash()}.
 *
 * <p><b>Увага: {@link #move} мусить збігатися з C#-класом {@code GameMap} до біта</b> — від нього
 * залежить prediction. Тому тут лише float і найпростіші дії, а паритет перевіряють еталонні
 * траєкторії (див. {@link MovementVectors}).
 *
 * <p>Об'єкт незмінний, його можна спільно читати з різних матчів.
 */
public final class GameMap {

    /** Стільки місць для сундуків вміщує бітова маска в повідомленні CHESTS. */
    public static final int MAX_CHEST_SPOTS = 32;
    /** Скільки клітинок навколо центру мають бути вільні: там з'являються гравці. */
    private static final int START_CLEARANCE = 4;

    /** Довший рух ріжемо на частини, щоб центр тіла не опинився всередині стіни. */
    private static final float MAX_STEP = 0.25f;
    private static final int MAX_PUSHES = 4;
    /** Запас на похибку float: інакше дотик до стіни щоразу вважався б перетином. */
    private static final float SKIN = 1e-4f;

    public final String name;
    /** Клітинок уздовж сторони. */
    public final int size;
    public final float halfSize;
    /** Центри клітинок, де може стояти сундук. */
    public final float[] chestX;
    public final float[] chestY;

    private final boolean[] walls;
    private final boolean hasWalls;
    private final int hash;

    private GameMap(String name, int size, float halfSize, boolean[] walls, List<int[]> chests, int hash) {
        this.name = name;
        this.size = size;
        this.halfSize = halfSize;
        this.walls = walls;
        this.hash = hash;
        this.chestX = new float[chests.size()];
        this.chestY = new float[chests.size()];
        for (int i = 0; i < chests.size(); i++) {
            chestX[i] = chests.get(i)[0] + 0.5f - halfSize;
            chestY[i] = chests.get(i)[1] + 0.5f - halfSize;
        }
        boolean any = false;
        for (boolean wall : walls) {
            any |= wall;
        }
        this.hasWalls = any;
    }

    /** Порожня арена: жодних перешкод. Саме на ній ідуть експерименти. */
    public static GameMap open(float halfSize) {
        int size = 2 * (int) Math.ceil(halfSize);
        return new GameMap("", size, halfSize, new boolean[size * size], List.of(), 0);
    }

    /** Карта з ресурсів сервера. */
    public static GameMap load(String name) {
        String resource = "/maps/" + name + ".txt";
        try (InputStream in = GameMap.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("Unknown map '" + name + "': no resource " + resource);
            }
            return parse(name, new String(in.readAllBytes(), StandardCharsets.US_ASCII).lines().toList());
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read map " + resource, e);
        }
    }

    public static GameMap parse(String name, List<String> rows) {
        int size = rows.size();
        if (size == 0 || size % 2 != 0) {
            throw new IllegalArgumentException("Map " + name + ": need an even number of rows, got " + size);
        }
        boolean[] walls = new boolean[size * size];
        List<int[]> chests = new ArrayList<>();
        CRC32 crc = new CRC32();
        for (int line = 0; line < size; line++) {
            String text = rows.get(line);
            if (text.length() != size) {
                throw new IllegalArgumentException("Map " + name + ": line " + (line + 1) + " has " + text.length()
                        + " cells instead of " + size);
            }
            int row = size - 1 - line; // у файлі північ зверху, а вісь y росте вгору
            for (int col = 0; col < size; col++) {
                switch (text.charAt(col)) {
                    case '#' -> walls[row * size + col] = true;
                    case 'C' -> chests.add(new int[]{col, row});
                    case '.' -> {
                    }
                    default -> throw new IllegalArgumentException("Map " + name + ": unknown cell '"
                            + text.charAt(col) + "' at line " + (line + 1));
                }
            }
            crc.update((text + "\n").getBytes(StandardCharsets.US_ASCII));
        }
        GameMap map = new GameMap(name, size, size / 2f, walls, chests, (int) crc.getValue());
        map.validate();
        return map;
    }

    /** CRC32 рядків карти. Різний хеш у клієнта й сервера означав би невидимі стіни. 0 — карти немає. */
    public int hash() {
        return hash;
    }

    public boolean hasWalls() {
        return hasWalls;
    }

    public boolean isWall(int col, int row) {
        return col >= 0 && row >= 0 && col < size && row < size && walls[row * size + col];
    }

    /**
     * Чи вільні всі чотири клітинки навколо вершини сітки. Через такі вершини проходить навіть
     * найбільший ворог, тому саме ними прокладає шлях {@link FlowField}.
     */
    boolean isOpenVertex(int vx, int vy) {
        return vx > 0 && vy > 0 && vx < size && vy < size
                && !walls[(vy - 1) * size + vx - 1] && !walls[(vy - 1) * size + vx]
                && !walls[vy * size + vx - 1] && !walls[vy * size + vx];
    }

    // ------------------------------------------------------------------------------------
    // Зіткнення
    // ------------------------------------------------------------------------------------

    /**
     * Рухає коло до (x1, y1) і не пускає його у стіни: де воно зайшло на стіну, виштовхує назад
     * по нормалі. Тому вздовж стіни тіло ковзає, а за ріг не чіпляється.
     *
     * @param out сюди пишеться нова позиція
     */
    public void move(float x0, float y0, float x1, float y1, float radius, float[] out) {
        out[0] = clamp(x1);
        out[1] = clamp(y1);
        if (!hasWalls || !wallInBox(Math.min(x0, x1) - radius, Math.min(y0, y1) - radius,
                Math.max(x0, x1) + radius, Math.max(y0, y1) + radius)) {
            return;
        }
        float dx = x1 - x0;
        float dy = y1 - y0;
        int steps = (int) (Math.max(Math.abs(dx), Math.abs(dy)) / MAX_STEP) + 1;
        dx /= steps;
        dy /= steps;
        float x = x0;
        float y = y0;
        for (int i = 0; i < steps; i++) {
            out[0] = clamp(x + dx);
            out[1] = clamp(y + dy);
            if (!pushOut(out, radius)) {
                out[0] = x; // затиснуло так, що місця немає, — лишаємось, де стояли
                out[1] = y;
                return;
            }
            x = out[0];
            y = out[1];
        }
    }

    /**
     * Виштовхує коло зі стін, щоразу з найближчої. {@code false} — місця немає: центр усередині
     * стіни або тіло завелике для щілини, і його кидає від одного краю до іншого.
     */
    private boolean pushOut(float[] position, float radius) {
        for (int push = 0; ; push++) {
            float x = position[0];
            float y = position[1];
            float nearest = radius * radius - SKIN;
            float fromX = 0;
            float fromY = 0;
            boolean touches = false;
            int minCol = cell(x - radius);
            int maxCol = cell(x + radius);
            int minRow = cell(y - radius);
            int maxRow = cell(y + radius);
            for (int row = minRow; row <= maxRow; row++) {
                for (int col = minCol; col <= maxCol; col++) {
                    if (!walls[row * size + col]) {
                        continue;
                    }
                    // Найближча до центру точка клітинки.
                    float left = col - halfSize;
                    float bottom = row - halfSize;
                    float px = Math.max(left, Math.min(left + 1, x));
                    float py = Math.max(bottom, Math.min(bottom + 1, y));
                    float dx = x - px;
                    float dy = y - py;
                    float d2 = dx * dx + dy * dy;
                    if (d2 < nearest) {
                        nearest = d2;
                        fromX = px;
                        fromY = py;
                        touches = true;
                    }
                }
            }
            if (!touches) {
                return true;
            }
            if (nearest <= 0 || push == MAX_PUSHES) {
                return false;
            }
            float distance = (float) Math.sqrt(nearest);
            position[0] = fromX + (x - fromX) / distance * radius;
            position[1] = fromY + (y - fromY) / distance * radius;
        }
    }

    /** Чи вміщається тут коло, не торкаючись стін. */
    public boolean fits(float x, float y, float radius) {
        if (Math.abs(x) > halfSize || Math.abs(y) > halfSize) {
            return false;
        }
        float[] position = {x, y};
        return !hasWalls || pushOut(position, radius) && position[0] == x && position[1] == y;
    }

    private boolean wallInBox(float minX, float minY, float maxX, float maxY) {
        int maxCol = cell(maxX);
        int maxRow = cell(maxY);
        for (int row = cell(minY); row <= maxRow; row++) {
            for (int col = cell(minX); col <= maxCol; col++) {
                if (walls[row * size + col]) {
                    return true;
                }
            }
        }
        return false;
    }

    private int cell(float coordinate) {
        return Math.max(0, Math.min(size - 1, (int) (coordinate + halfSize)));
    }

    private float clamp(float value) {
        return Math.max(-halfSize, Math.min(halfSize, value));
    }

    // ------------------------------------------------------------------------------------
    // Видимість
    // ------------------------------------------------------------------------------------

    /**
     * Відстань до першої стіни вздовж променя, але не більше {@code max}. Крокуємо від межі до межі
     * клітинок (алгоритм Аманатідеса — Ву), тож жодної не пропускаємо.
     */
    public float raycast(float x, float y, float dirX, float dirY, float max) {
        if (!hasWalls) {
            return max;
        }
        int col = (int) Math.floor(x + halfSize);
        int row = (int) Math.floor(y + halfSize);
        if (isWall(col, row)) {
            return 0;
        }
        int stepX = dirX > 0 ? 1 : -1;
        int stepY = dirY > 0 ? 1 : -1;
        float nextX = dirX == 0 ? Float.MAX_VALUE : ((dirX > 0 ? col + 1 : col) - halfSize - x) / dirX;
        float nextY = dirY == 0 ? Float.MAX_VALUE : ((dirY > 0 ? row + 1 : row) - halfSize - y) / dirY;
        float perCellX = dirX == 0 ? Float.MAX_VALUE : Math.abs(1 / dirX);
        float perCellY = dirY == 0 ? Float.MAX_VALUE : Math.abs(1 / dirY);
        while (true) {
            float distance;
            if (nextX < nextY) {
                distance = nextX;
                nextX += perCellX;
                col += stepX;
            } else {
                distance = nextY;
                nextY += perCellY;
                row += stepY;
            }
            // Саме «не менше», а не «>=»: з напрямком NaN (0/0) цикл інакше не скінчився б і матч завис би.
            if (!(distance < max)) {
                return max;
            }
            if (isWall(col, row)) {
                return Math.max(0, distance);
            }
        }
    }

    /** Чи пройде коло по прямій від точки до точки. Перевіряємо обидва краї «коридору» руху. */
    public boolean clearPath(float x0, float y0, float x1, float y1, float radius) {
        if (!hasWalls) {
            return true;
        }
        float dx = x1 - x0;
        float dy = y1 - y0;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        if (distance < 1e-3f) {
            return true;
        }
        dx /= distance;
        dy /= distance;
        float side = radius * 0.95f; // впритул до стіни йти можна
        return raycast(x0 - dy * side, y0 + dx * side, dx, dy, distance) >= distance
                && raycast(x0 + dy * side, y0 - dx * side, dx, dy, distance) >= distance;
    }

    // ------------------------------------------------------------------------------------
    // Перевірка карти
    // ------------------------------------------------------------------------------------

    /**
     * Карта має бути прохідною для всіх: кожна вільна клітинка лежить у вільному квадраті 2×2
     * (туди влізе й найбільший ворог), і з будь-якого місця можна дійти до будь-якого. Клієнт
     * перевіряє те саме під час експорту, а тут — щоб зіпсований файл не запустив матч.
     */
    private void validate() {
        if (chestX.length > MAX_CHEST_SPOTS) {
            throw new IllegalArgumentException("Map " + name + ": " + chestX.length + " chest spots, max "
                    + MAX_CHEST_SPOTS);
        }
        for (int row = 0; row < size; row++) {
            for (int col = 0; col < size; col++) {
                if (isWall(col, row)) {
                    if (Math.abs(col + 0.5f - halfSize) < START_CLEARANCE
                            && Math.abs(row + 0.5f - halfSize) < START_CLEARANCE) {
                        throw new IllegalArgumentException("Map " + name + ": wall at the start area, " + at(col, row));
                    }
                } else if (!isOpenVertex(col, row) && !isOpenVertex(col + 1, row)
                        && !isOpenVertex(col, row + 1) && !isOpenVertex(col + 1, row + 1)) {
                    throw new IllegalArgumentException("Map " + name + ": passage narrower than 2 cells, " + at(col, row));
                }
            }
        }
        requireConnected();
    }

    private void requireConnected() {
        boolean[] seen = new boolean[(size + 1) * (size + 1)];
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        queue.add(new int[]{size / 2, size / 2});
        seen[size / 2 * (size + 1) + size / 2] = true;
        while (!queue.isEmpty()) {
            int[] v = queue.poll();
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int x = v[0] + d[0];
                int y = v[1] + d[1];
                if (isOpenVertex(x, y) && !seen[y * (size + 1) + x]) {
                    seen[y * (size + 1) + x] = true;
                    queue.add(new int[]{x, y});
                }
            }
        }
        for (int y = 1; y < size; y++) {
            for (int x = 1; x < size; x++) {
                if (isOpenVertex(x, y) && !seen[y * (size + 1) + x]) {
                    throw new IllegalArgumentException("Map " + name + ": area is cut off from the center, " + at(x, y));
                }
            }
        }
    }

    private String at(int col, int row) {
        return "cell x=" + (col - size / 2) + " y=" + (row - size / 2);
    }
}
