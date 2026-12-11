package ua.diploma.survivors.server.network;

import java.net.InetSocketAddress;

/**
 * Отримувач датаграм, що пройшли найпростішу перевірку в потоці {@code net-io}.
 *
 * <p>Масив {@code data} транспорт використовує повторно для наступного пакета, тож
 * реалізація не може його зберігати — якщо дані потрібні пізніше, їх треба скопіювати.
 * І ще: обробник викликається з потоку вводу-виводу, тому блокувати його не можна,
 * інакше сервер перестане читати сокет.
 */
@FunctionalInterface
public interface PacketHandler {

    void onPacket(InetSocketAddress from, byte[] data, int length);
}
