package ua.diploma.survivors.game.sim;

import ua.diploma.survivors.protocol.message.InputCommand;

/**
 * Рух гравця за одну команду.
 *
 * <p><b>Увага: цей код має бути ідентичним у Unity-клієнті</b> (там працює client-side
 * prediction — клієнт рахує свій рух сам, не чекаючи сервера). Якщо формули розійдуться,
 * гравця постійно «смикатиме» корекціями. Тому:
 * <ul>
 *   <li>тільки проста кінематика, ніякої фізики рушія;</li>
 *   <li>float, а не double — так само, як у C#;</li>
 *   <li>з ворогами гравець не стикається (лише отримує шкоду) — інакше клієнту довелося б
 *       передбачати ще й ворогів (NETWORK_SYNCHRONIZATION.md §2).</li>
 * </ul>
 * Стіни теж однакові в обох: їх рахує {@link GameMap#move}, копія якого є в C#.
 * Паритет C#/Java перевіряють спільні еталонні траєкторії з shared-protocol/movement-vectors.
 */
public final class PlayerMovement {

    /** Базова швидкість, м/с (без апгрейдів). */
    public static final float SPEED = 6f;
    private static final float AXIS_MAX = 127f;

    private PlayerMovement() {
    }

    public static void step(PlayerEntity player, InputCommand command, float dt, GameMap map) {
        // −128 теоретично можливий у знаковому байті, але «вліво» має бути не швидше, ніж «вправо».
        float x = Math.max(-AXIS_MAX, command.moveX()) / AXIS_MAX;
        float y = Math.max(-AXIS_MAX, command.moveY()) / AXIS_MAX;

        // Клієнт мав би нормалізувати сам, але довіряти не можна: без цього рух по діагоналі
        // (1, 1) був би в √2 разів швидшим — класичний «чит» старих ігор.
        float lengthSquared = x * x + y * y;
        if (lengthSquared > 1f) {
            float length = (float) Math.sqrt(lengthSquared);
            x /= length;
            y /= length;
        }

        // Швидкість — з апгрейдів гравця (MOVE_SPEED). Клієнт знає свої апгрейди з UPGRADE_APPLIED
        // і рахує ту саму формулу (PlayerEntity.moveSpeed), тож prediction не ламається.
        float speed = player.moveSpeed();
        player.velX = x * speed;
        player.velY = y * speed;
        float[] position = new float[2];
        map.move(player.posX, player.posY, player.posX + player.velX * dt, player.posY + player.velY * dt,
                PlayerEntity.RADIUS, position);
        player.posX = position[0];
        player.posY = position[1];
        player.aimAngle = command.aimAngle();
    }
}
