package ua.diploma.survivors.bots;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.diploma.survivors.protocol.Hero;

/**
 * Проводить ботів тим самим шляхом, яким піде справжній гравець: реєстрація → вхід → лобі →
 * «готовий» → старт → квиток. На відміну від {@link DevTokens}, перевіряє всю систему разом,
 * а результат матчу опиняється в базі.
 */
final class BackendClient implements AutoCloseable {

    /** Гравець, який увійшов у систему. */
    record Account(String userId, String username, String accessToken) {
    }

    record Ticket(InetSocketAddress server, byte[] connectToken) {
    }

    private final URI api;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    BackendClient(String baseUrl) {
        this.api = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/").resolve("api/v1/");
    }

    /** Щоразу нові акаунти: запуск не залежить від того, що лишилося в базі з минулого разу. */
    List<Account> registerAccounts(int count) throws IOException, InterruptedException {
        SecureRandom random = new SecureRandom();
        String run = Long.toString(random.nextLong(1L << 40), 36);
        byte[] secret = new byte[18];
        random.nextBytes(secret);
        String password = Base64.getUrlEncoder().encodeToString(secret);

        List<Account> accounts = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            String username = "bot_" + run + "_" + i;
            String userId = post("auth/register", null, Map.of("username", username,
                    "email", username + "@example.com", "password", password, "displayName", "bot-" + i))
                    .get("userId").asString();
            JsonNode tokens = post("auth/login", null, Map.of("login", username, "password", password));
            accounts.add(new Account(userId, username, tokens.get("accessToken").asString()));
        }
        return accounts;
    }

    /** Збирає всіх в одне лобі, стартує матч і повертає квитки в тому самому порядку. */
    List<Ticket> startMatch(List<Account> accounts, List<Hero> heroes) throws IOException, InterruptedException {
        Account host = accounts.getFirst();
        String lobby = "lobbies/" + post("lobbies", host, Map.of()).get("lobbyCode").asString();
        for (int i = 0; i < accounts.size(); i++) {
            Account account = accounts.get(i);
            if (account != host) {
                post(lobby + "/join", account, Map.of());
            }
            post(lobby + "/hero", account, Map.of("hero", heroes.get(i % heroes.size()).name()));
            post(lobby + "/ready", account, Map.of("ready", true));
        }
        post(lobby + "/start", host, Map.of());

        List<Ticket> tickets = new ArrayList<>(accounts.size());
        for (Account account : accounts) {
            JsonNode ticket = get(lobby, account).get("matchTicket");
            tickets.add(new Ticket(
                    new InetSocketAddress(ticket.get("serverHost").asString(), ticket.get("serverPort").asInt()),
                    Base64.getDecoder().decode(ticket.get("connectToken").asString())));
        }
        return tickets;
    }

    /** Чекає, доки матч з'явиться в історії гравця; {@code null}, якщо за відведений час його там немає. */
    JsonNode awaitLastMatch(Account account, Duration timeout) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            JsonNode items = get("players/" + account.userId() + "/matches", account).get("items");
            if (!items.isEmpty()) {
                return items.get(0);
            }
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        return null;
    }

    JsonNode get(String path, Account as) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(api.resolve(path)).GET(), as);
    }

    private JsonNode post(String path, Account as, Map<String, ?> body) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(api.resolve(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))), as);
    }

    private JsonNode send(HttpRequest.Builder builder, Account as) throws IOException, InterruptedException {
        if (as != null) {
            builder.header("Authorization", "Bearer " + as.accessToken());
        }
        HttpRequest request = builder.timeout(Duration.ofSeconds(10)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IOException(request.method() + " " + request.uri() + " -> " + response.statusCode()
                    + " " + response.body());
        }
        return response.body().isEmpty() ? json.createObjectNode() : json.readTree(response.body());
    }

    @Override
    public void close() {
        http.close();
    }
}
