package ua.diploma.survivors.game.sim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import ua.diploma.survivors.protocol.message.InputCommand;

/**
 * Генерує еталонні траєкторії руху гравця: {@code shared-protocol/movement-vectors/}:
 * рух порожньою ареною (player-movement.json) і серед стін (player-movement-walls.json).
 *
 * <p>Навіщо: Unity-клієнт передбачає свій рух сам (client-side prediction) і мусить рахувати
 * <i>точно</i> так само, як сервер. C#-тест прожене ті самі команди через свою реалізацію
 * {@code PlayerMovement} і порівняє позиції з цим файлом. Java-тест
 * ({@code MovementVectorsTest}) стежить, щоб файл відповідав поточному серверному коду.
 *
 * <p>Числа пишуться через {@link Float#toString}: це найкоротший запис, з якого float
 * відновлюється біт-у-біт, і C# {@code float.Parse} прочитає його так само.
 *
 * <p>Якщо рух навмисно змінився — перегенерувати:
 * {@code gradlew generateMovementVectors}
 */
public final class MovementVectors {

    public static final Path FILE = Path.of("shared-protocol", "movement-vectors", "player-movement.json");
    private static final int TICK_RATE = 30;
    private static final float ARENA_HALF_SIZE = 50f;
    public static final Path WALLS_FILE = FILE.resolveSibling("player-movement-walls.json");
    /** Маленька карта з усім, на чому спотикаються зіткнення: кути, ніша, самотня колона, діагональ. */
    private static final List<String> WALLS = List.of(
            "................",
            "................",
            "..####....##....",
            "..#.......##....",
            "..#.............",
            "..#.............",
            "................",
            "................",
            "................",
            "................",
            "................",
            "................",
            "....##...#......",
            "....##....#.....",
            "................",
            "................");

    private MovementVectors() {
    }

    public static void main(String[] args) throws IOException {
        Path root = args.length > 0 ? Path.of(args[0]) : Path.of("");
        Path file = root.resolve(FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, generate(), StandardCharsets.UTF_8);
        Files.writeString(root.resolve(WALLS_FILE), generateWalls(), StandardCharsets.UTF_8);
        System.out.println("Written " + file.getParent().toAbsolutePath());
    }

    public static String generate() {
        GameMap map = GameMap.open(ARENA_HALF_SIZE);
        List<Case> cases = new ArrayList<>();
        cases.add(constant(map, "full stick right", 0, 0, 127, 0, 30));
        cases.add(constant(map, "diagonal is normalized", 0, 0, 127, 127, 30));
        cases.add(constant(map, "minus 128 is treated as minus 127", 0, 0, -128, -128, 30));
        cases.add(constant(map, "half stick keeps half speed", 0, 0, 30, -60, 30));
        cases.add(constant(map, "stops at arena wall", 48f, -49.5f, 127, -127, 30));

        SplittableRandom random = new SplittableRandom(1);
        List<int[]> chaos = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            // Інколи — нульовий стік, інколи — крайні значення: саме на них ламаються реалізації.
            int mode = random.nextInt(4);
            int x = mode == 0 ? 0 : mode == 1 ? (random.nextBoolean() ? 127 : -128) : random.nextInt(-128, 128);
            int y = mode == 0 ? 0 : random.nextInt(-128, 128);
            chaos.add(new int[]{x, y});
        }
        cases.add(simulate(map, "random sequence", 3.25f, -7.5f, chaos));
        return json(cases, List.of(), ARENA_HALF_SIZE);
    }

    /** Ті самі правила, але серед стін: клієнт мусить так само ковзати вздовж них і огинати роги. */
    public static String generateWalls() {
        GameMap map = GameMap.parse("walls", WALLS);
        List<Case> cases = new ArrayList<>();
        cases.add(constant(map, "stops at wall", 0, 5.5f, 127, 0, 20));
        cases.add(constant(map, "slides along wall", -3f, 2f, -127, 90, 40));
        cases.add(constant(map, "stuck in a niche", -2.5f, 2.5f, -127, 127, 40));
        cases.add(constant(map, "rounds a corner", -1.7f, -7.5f, -20, 127, 40));
        cases.add(constant(map, "diagonal of blocks has no gap", 0.5f, -7f, 127, 127, 60));
        cases.add(constant(map, "arena edge", 7.5f, 7.5f, 127, 127, 20));
        SplittableRandom random = new SplittableRandom(7);
        for (int run = 0; run < 6; run++) {
            List<int[]> walk = new ArrayList<>();
            while (walk.size() < 240) {
                // Кілька тіків в один бік — щоб гравець справді доходив до стін, а не тремтів на місці.
                int[] command = {random.nextInt(-128, 128), random.nextInt(-128, 128)};
                for (int n = random.nextInt(5, 30); n > 0; n--) {
                    walk.add(command);
                }
            }
            cases.add(simulate(map, "random walk " + run, random.nextInt(-1, 2), random.nextInt(-1, 2), walk));
        }
        return json(cases, WALLS, map.halfSize);
    }

    private static String json(List<Case> cases, List<String> rows, float halfSize) {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"description\": \"Reference player trajectories produced by the Java server PlayerMovement. ")
                .append("Each position is the player position after applying the command with the same index. ")
                .append("Generated by: gradlew generateMovementVectors\",\n");
        json.append("  \"tickRate\": ").append(TICK_RATE).append(",\n");
        json.append("  \"dt\": ").append(1f / TICK_RATE).append(",\n");
        json.append("  \"arenaHalfSize\": ").append(halfSize).append(",\n");
        if (!rows.isEmpty()) {
            json.append("  \"map\": [\n    \"").append(String.join("\",\n    \"", rows)).append("\"\n  ],\n");
        }
        json.append("  \"speed\": ").append(PlayerMovement.SPEED).append(",\n");
        json.append("  \"cases\": [\n");
        for (int c = 0; c < cases.size(); c++) {
            Case k = cases.get(c);
            json.append("    {\n");
            json.append("      \"name\": \"").append(k.name).append("\",\n");
            json.append("      \"start\": [").append(k.startX).append(", ").append(k.startY).append("],\n");
            json.append("      \"commands\": [");
            for (int i = 0; i < k.commands.size(); i++) {
                int[] cmd = k.commands.get(i);
                json.append(i == 0 ? "" : ", ").append('[').append(cmd[0]).append(", ").append(cmd[1]).append(']');
            }
            json.append("],\n");
            json.append("      \"positions\": [");
            for (int i = 0; i < k.positions.size(); i++) {
                float[] p = k.positions.get(i);
                json.append(i == 0 ? "" : ", ").append('[').append(p[0]).append(", ").append(p[1]).append(']');
            }
            json.append("]\n");
            json.append(c == cases.size() - 1 ? "    }\n" : "    },\n");
        }
        json.append("  ]\n}\n");
        return json.toString();
    }

    private static Case constant(GameMap map, String name, float x, float y, int moveX, int moveY, int ticks) {
        List<int[]> commands = new ArrayList<>();
        for (int i = 0; i < ticks; i++) {
            commands.add(new int[]{moveX, moveY});
        }
        return simulate(map, name, x, y, commands);
    }

    private static Case simulate(GameMap map, String name, float x, float y, List<int[]> commands) {
        PlayerEntity player = new PlayerEntity(0, x, y);
        List<float[]> positions = new ArrayList<>();
        float dt = 1f / TICK_RATE;
        for (int[] cmd : commands) {
            PlayerMovement.step(player, new InputCommand(cmd[0], cmd[1], 0, 0, 0), dt, map);
            positions.add(new float[]{player.posX, player.posY});
        }
        return new Case(name, x, y, commands, positions);
    }

    private record Case(String name, float startX, float startY, List<int[]> commands, List<float[]> positions) {
    }
}
