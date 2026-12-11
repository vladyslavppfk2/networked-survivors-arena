package ua.diploma.survivors.server.network;

import java.net.InetSocketAddress;

/**
 * Відправка пакета. Окремий інтерфейс, щоб матч і маршрутизатор не знали, чи під ними
 * справжній сокет, сокет з емуляцією поганої мережі, чи заглушка в тесті.
 *
 * <p>Реалізація має відправити (або скопіювати) дані до повернення з методу — викликач
 * одразу ж перевикористає свій буфер.
 */
@FunctionalInterface
public interface PacketSender {

    void send(byte[] data, int length, InetSocketAddress to);
}
