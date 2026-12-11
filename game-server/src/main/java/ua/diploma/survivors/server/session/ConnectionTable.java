package ua.diploma.survivors.server.session;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;
import ua.diploma.survivors.server.match.Match;

/**
 * Яка адреса до якого матчу належить.
 *
 * <p>Це єдина структура, яку ділять потік net-io (читає: куди переслати пакет) і потоки матчів
 * (пишуть: гравець підключився/відключився), тому вона на {@link ConcurrentHashMap}.
 * Усе інше в матчі належить лише його потоку.
 */
public final class ConnectionTable {

    private final ConcurrentHashMap<InetSocketAddress, Match> byAddress = new ConcurrentHashMap<>();

    public Match get(InetSocketAddress address) {
        return byAddress.get(address);
    }

    public void put(InetSocketAddress address, Match match) {
        byAddress.put(address, match);
    }

    /** Видаляє запис, лише якщо адреса досі належить саме цьому матчу. */
    public void remove(InetSocketAddress address, Match match) {
        byAddress.remove(address, match);
    }

    public int size() {
        return byAddress.size();
    }
}
