package ua.diploma.survivors.protocol.message;

/**
 * Одна команда гравця на один тік: «куди йду, куди дивлюсь, що натиснуто».
 *
 * <p>Клієнт ніколи не каже серверу «я тепер у точці (x, y)» — лише що натиснув.
 * Де гравець опинився, вирішує сервер. Саме тому підробити позицію не вийде.
 *
 * @param moveX          напрям руху по X, −127..127 (стік/клавіші, вже нормовані клієнтом)
 * @param moveY          напрям руху по Y, −127..127
 * @param aimAngle       кут прицілу, 0..4095 відповідає 0..2π
 * @param buttons        бітова маска {@link #FIRE}, {@link #ABILITY}, {@link #DASH}, {@link #INTERACT}
 * @param viewTickOffset наскільки тіків раніше за «найновіший» клієнт бачив світ для цієї команди
 *                       (потрібно для lag compensation, 0..63)
 */
public record InputCommand(int moveX, int moveY, int aimAngle, int buttons, int viewTickOffset) {

    public static final int FIRE = 1;
    public static final int ABILITY = 1 << 1;
    public static final int DASH = 1 << 2;
    public static final int INTERACT = 1 << 3;

    public static final int AIM_BITS = 12;
    public static final int AIM_STEPS = 1 << AIM_BITS;

    /** «Нічого не натиснуто» — використовується, поки від гравця ще не прийшло жодної команди. */
    public static final InputCommand IDLE = new InputCommand(0, 0, 0, 0, 0);

    public InputCommand {
        if (moveX < -128 || moveX > 127 || moveY < -128 || moveY > 127) {
            throw new IllegalArgumentException("move out of range");
        }
        if (aimAngle < 0 || aimAngle >= AIM_STEPS || buttons < 0 || buttons > 0xF
                || viewTickOffset < 0 || viewTickOffset > 63) {
            throw new IllegalArgumentException("input field out of range");
        }
    }

    public boolean pressed(int button) {
        return (buttons & button) != 0;
    }

    /** Та сама команда, але без кнопок: так «доїжджаємо» рух, коли свіжа команда загубилась. */
    public InputCommand withoutButtons() {
        return buttons == 0 ? this : new InputCommand(moveX, moveY, aimAngle, 0, viewTickOffset);
    }

    public static float aimToRadians(int aimAngle) {
        return (float) (aimAngle * (2 * Math.PI / AIM_STEPS));
    }
}
