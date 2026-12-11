package ua.diploma.survivors.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.concurrent.CountDownLatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.protocol.token.Ed25519Keys;
import ua.diploma.survivors.server.config.ConfigException;
import ua.diploma.survivors.server.config.ConfigLoader;
import ua.diploma.survivors.server.config.ServerConfig;

public final class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Path configFile = parseConfigArg(args);
        ServerConfig config;
        PublicKey tokenKey;
        try {
            config = ConfigLoader.load(configFile, System.getenv());
            tokenKey = loadTokenKey(Path.of(config.auth().publicKeyFile()));
        } catch (ConfigException e) {
            // Зрозуміле повідомлення замість стек-трейсу: це помилка налаштування, а не коду.
            log.error("Invalid configuration: {}", e.getMessage());
            System.exit(2);
            return;
        }

        GameServer server = new GameServer(config, tokenKey);
        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().name("shutdown").unstarted(() -> {
            try {
                server.close();
            } catch (Exception e) {
                log.warn("Error during shutdown", e);
            } finally {
                stopped.countDown();
            }
        }));
        server.start();
        stopped.await();
    }

    private static PublicKey loadTokenKey(Path file) {
        if (!Files.exists(file)) {
            throw new ConfigException("Connect token public key not found: " + file.toAbsolutePath()
                    + ". For local development generate keys with: gradlew :load-testing:run --args=\"gen-keys\"");
        }
        try {
            return Ed25519Keys.readPublic(file);
        } catch (IOException | IllegalArgumentException e) {
            throw new ConfigException("Cannot read connect token public key " + file + ": " + e.getMessage(), e);
        }
    }

    private static Path parseConfigArg(String[] args) {
        for (int i = 0; i < args.length; i++) {
            if ("--config".equals(args[i]) && i + 1 < args.length) {
                return Path.of(args[i + 1]);
            }
        }
        String fromEnv = System.getenv("SURVIVORS_CONFIG");
        return fromEnv == null || fromEnv.isBlank() ? null : Path.of(fromEnv);
    }
}
