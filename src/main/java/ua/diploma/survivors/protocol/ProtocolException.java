package ua.diploma.survivors.protocol;

/**
 * Пакет зламаний або не відповідає специфікації: коротший, ніж треба, неправильна CRC,
 * невідомий тип, значення поза діапазоном тощо.
 *
 * <p>Такий пакет просто відкидаємо — відповідати на сміття не можна (див. NETWORK_PROTOCOL.md §8).
 * Стек-трейс навмисно не заповнюється: хтось може засипати сервер некоректними пакетами,
 * і тоді збирання стеку на кожен з них стало б помітним навантаженням на CPU.
 */
public final class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message, null, false, false);
    }
}
