package ua.diploma.survivors.game.sim;

import java.util.Arrays;

/**
 * Поле напрямків: для кожного місця карти знає, куди йти до найближчого гравця в обхід стін.
 *
 * <p>Шукати шлях окремо для кожного з 400 ворогів надто дорого. Натомість кілька разів на секунду
 * рахуємо відстань від гравців до всіх вершин сітки одним обходом, а ворог просто дивиться, яка
 * сусідня вершина ближча до мети.
 *
 * <p>Йдемо саме вершинами, а не центрами клітинок: найбільший ворог має діаметр 1,4 м і центром
 * клітинки біля стіни не пройде, а вершиною, навколо якої вільно, проходить будь-хто.
 */
final class FlowField {

    private static final int STRAIGHT = 5;
    private static final int DIAGONAL = 7;
    private static final int UNREACHED = Integer.MAX_VALUE;
    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DY = {0, 0, 1, -1, 1, -1, 1, -1};

    private final GameMap map;
    private final int width;
    private final int[] distance;
    /** Наступна вершина на шляху; −1 — гравець уже поруч, далі йдемо просто до нього. */
    private final int[] next;
    private final int[] queue;
    private final boolean[] queued;
    private int head;
    private int size;

    FlowField(GameMap map) {
        this.map = map;
        this.width = map.size + 1;
        distance = new int[width * width];
        next = new int[width * width];
        queue = new int[width * width];
        queued = new boolean[width * width];
    }

    void rebuild(PlayerEntity[] players) {
        Arrays.fill(distance, UNREACHED);
        for (PlayerEntity player : players) {
            if (player == null || !player.isAlive()) {
                continue;
            }
            int col = cell(player.posX);
            int row = cell(player.posY);
            for (int corner = 0; corner < 4; corner++) {
                int vx = col + (corner & 1);
                int vy = row + (corner >> 1);
                if (map.isOpenVertex(vx, vy)) {
                    offer(vy * width + vx, Math.round(STRAIGHT * length(player.posX, player.posY, vx, vy)), -1);
                }
            }
        }
        // Вершина може потрапити в чергу ще раз, якщо до неї знайшовся коротший шлях. На сітці
        // таких повторів мало, і це простіше за купу з пріоритетами.
        while (size > 0) {
            int v = queue[head];
            head = (head + 1) % queue.length;
            size--;
            queued[v] = false;
            int vx = v % width;
            int vy = v / width;
            for (int d = 0; d < 8; d++) {
                int nx = vx + DX[d];
                int ny = vy + DY[d];
                if (!map.isOpenVertex(nx, ny)) {
                    continue;
                }
                // По діагоналі — лише якщо вільні обидві сусідні вершини, інакше зачепимо ріг.
                if (d >= 4 && (!map.isOpenVertex(nx, vy) || !map.isOpenVertex(vx, ny))) {
                    continue;
                }
                offer(ny * width + nx, distance[v] + (d < 4 ? STRAIGHT : DIAGONAL), v);
            }
        }
    }

    private void offer(int vertex, int cost, int from) {
        if (cost >= distance[vertex]) {
            return;
        }
        distance[vertex] = cost;
        next[vertex] = from;
        if (!queued[vertex]) {
            queued[vertex] = true;
            queue[(head + size) % queue.length] = vertex;
            size++;
        }
    }

    /**
     * Точка, до якої зараз іти тому, хто стоїть в (x, y).
     *
     * @return {@code false} — обходити нічого: гравець поруч або його немає
     */
    boolean target(float x, float y, float[] out) {
        int col = cell(x);
        int row = cell(y);
        int best = -1;
        float bestCost = Float.MAX_VALUE;
        for (int corner = 0; corner < 4; corner++) {
            int vx = col + (corner & 1);
            int vy = row + (corner >> 1);
            int v = vy * width + vx;
            if (!map.isOpenVertex(vx, vy) || distance[v] == UNREACHED) {
                continue;
            }
            float cost = distance[v] + STRAIGHT * length(x, y, vx, vy);
            if (cost < bestCost) {
                bestCost = cost;
                best = v;
            }
        }
        if (best >= 0 && length(x, y, best % width, best / width) < 0.35f) {
            best = next[best]; // до цієї вершини вже дійшли
        }
        if (best < 0) {
            return false;
        }
        out[0] = best % width - map.halfSize;
        out[1] = best / width - map.halfSize;
        return true;
    }

    private float length(float x, float y, int vx, int vy) {
        float dx = vx - map.halfSize - x;
        float dy = vy - map.halfSize - y;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private int cell(float coordinate) {
        return Math.max(0, Math.min(map.size - 1, (int) (coordinate + map.halfSize)));
    }
}
