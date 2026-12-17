# Backend API (Spring Boot)

## 1. Структура

```
src/main/java/ua/diploma/survivors/backend/
├── BackendApplication.java
├── auth/            # AuthController, AuthService, RefreshTokenService, User(Repository)
├── lobby/           # LobbyController, LobbyService (in-memory), Lobby
├── match/           # MatchController, MatchService, MatchReportValidator, ConnectTokenIssuer,
│                    # InternalMatchController (тільки для game server), сутності
├── shop/            # ShopController, ShopService: золото, покупки, спорядження
├── hero/            # HeroController, HeroService: досвід кожного героя і дерево прокачки
├── player/          # ProfileController, ProfileService, StatsController, StatsService, LevelCurve
└── common/          # SecurityConfig, ServiceSecretFilter, AuthRateLimitFilter, BackendProperties,
                     # ApiException, GlobalExceptionHandler, PageResponse, UuidV7
```

Шари: Controller (DTO, валідація `jakarta.validation`) → Service (транзакції, бізнес-правила) → Repository (Spring Data JPA). Сутності JPA не виходять за межі сервісів.

## 2. Автентифікація

| Механізм | Деталі |
|---|---|
| Паролі | BCrypt, cost 12 (вбудовано в Spring Security, без зайвих залежностей); довжина від 8 символів до 72 байтів (більше BCrypt не враховує) |
| Access token | JWT HS256, 15 хв, `sub = userId`, перевіряється Spring Security (OAuth2 resource server) |
| Refresh token | 32 випадкові байти (Base64url), у БД — лише SHA-256; ротація при кожному використанні; повторне використання відкликаного → відкликати всі токени користувача |
| Connect token | Ed25519, 30 с, формат у NETWORK_PROTOCOL.md §3.2; приватний ключ — лише в backend |
| Service-to-service | `/internal/**` (без префікса `/api/v1`) приймає лише заголовок `Authorization: Bearer <GAME_SERVER_SECRET>` + (у Docker) доступний тільки у внутрішній мережі |
| Rate limiting | на `/auth/**` — простий in-memory token bucket за IP, 30 запитів на хвилину (`AUTH_RATE_LIMIT_PER_MINUTE`), далі 429 |

Усі секрети — зі змінних середовища (`JWT_SECRET`, `GAME_SERVER_SECRET`, `DB_PASSWORD`), а приватний ключ квитків — з файлу (`CONNECT_TOKEN_PRIVATE_KEY_FILE`). Без них backend не стартує. У репозиторії — тільки `.env.example`.

## 3. Ендпоінти (`/api/v1`)

| Метод | Шлях | Auth | Опис |
|---|---|---|---|
| POST | `/auth/register` | — | `{username, email, password, displayName}` → 201 `{userId}`; `displayName` — до 32 байтів UTF-8 (межа connect token-а, кирилицею 16 літер) |
| POST | `/auth/login` | — | `{login, password}` → `{accessToken, refreshToken, expiresIn}` |
| POST | `/auth/refresh` | — | `{refreshToken}` → нова пара |
| POST | `/auth/logout` | — | `{refreshToken}` → відкликати; access token не потрібен, бо міг уже протермінуватись |
| GET | `/profiles/me` | user | профіль + розблокування |
| PATCH | `/profiles/me` | user | змінити `displayName` |
| GET | `/shop` | user | `{gold, items[code, hero, price, owned], loadouts[hero, weapon, amulet]}`; `hero = null` — амулет |
| POST | `/shop/items/{code}/buy` | user | купити; ціну знає лише сервер. 409 `NOT_ENOUGH_GOLD` або `ALREADY_OWNED` |
| POST | `/shop/loadouts/{hero}` | user | `{weapon, amulet}`, порожньо — зняти. 409 `NOT_OWNED`, 400 `WRONG_SLOT`. Діє з наступного матчу |
| GET | `/heroes` | user | `{maxLevel, heroes[hero, level, experience, levelExperience, nextLevelExperience, points, spent, talents]}`; `nextLevelExperience = null` — рівень найвищий |
| POST | `/heroes/{hero}/talents` | user | `{talents}` — уся маска дерева одразу, `0` — скинути безкоштовно. 422 `INVALID_TALENTS`: бракує очок або не взято попередній вузол. Діє з наступного матчу |
| GET | `/players/{userId}/stats` | user | агрегована статистика |
| GET | `/players/{userId}/matches?page&size` | user | історія матчів: `matchId, outcome, finishedAt, durationMs, wavesReached, hero, kills, damageDealt, experienceGained, survivalTimeMs, goldGained, finalStatus` |
| GET | `/matches/{matchId}` | учасник | деталі матчу, учасники, результат; чужому — 404 |
| POST | `/lobbies` | user | створити → `{lobbyCode}` (6 символів) |
| POST | `/lobbies/{code}/join` | user | приєднатися (макс. 4) |
| POST | `/lobbies/{code}/leave` | user | вийти (host передається наступному) |
| POST | `/lobbies/{code}/hero` | user | `{hero: KNIGHT\|ARCHER\|MAGE\|DWARF}`; однакові дозволені, під час матчу — 409 |
| POST | `/lobbies/{code}/ready` | user | `{ready: bool}` |
| GET | `/lobbies/{code}` | user | стан лобі; якщо матч стартував — `matchTicket` |
| POST | `/lobbies/{code}/start` | host | усі ready → створити матч, видати тикети |
| POST | `/internal/matches/{matchId}/started` | service | game server: перший гравець увійшов |
| POST | `/internal/matches/{matchId}/result` | service | звіт про результат |
| GET | `/actuator/health` | — | health check для Docker |

Шляхи `/internal/**` — від кореня, без `/api/v1`.

**Правила лобі.** Гравець — лише в одному лобі: створення або приєднання до іншого виводить з попереднього. Хто не звертався до лобі 30 с, вважається відсутнім і прибирається (під час матчу — ні). Стартувати можна й самому. Коли game server прислав результат, лобі знову `OPEN`, а позначки «готовий» скинуті.

**Match ticket** (у відповіді `GET /lobbies/{code}` для кожного учасника окремо):

```json
{
  "matchId": "0193f0b2-...",
  "serverHost": "127.0.0.1",
  "serverPort": 7777,
  "connectToken": "base64...",
  "expiresAt": "2026-12-10T14:00:30Z",
  "protocolVersion": 4
}
```

Квиток виписується заново на кожен запит `GET /lobbies/{code}`, тому гравець, у якого обірвався зв'язок посеред матчу, просто бере новий.

Помилки — у форматі RFC 9457 (`application/problem+json`), який Spring Boot підтримує нативно, з додатковим полем `code` (`NOT_ALL_READY`, `LOBBY_FULL`, `USERNAME_TAKEN`…) — за ним клієнт обирає текст повідомлення.

## 4. Lobby flow

```mermaid
sequenceDiagram
    participant H as Host client
    participant P as Other client
    participant B as Backend
    participant DB as PostgreSQL

    H->>B: POST /lobbies
    B-->>H: {lobbyCode: "K7Q2ZD"}
    P->>B: POST /lobbies/K7Q2ZD/join
    loop кожну 1 с
        H->>B: GET /lobbies/K7Q2ZD
        P->>B: GET /lobbies/K7Q2ZD
    end
    H->>B: POST /lobbies/K7Q2ZD/ready
    P->>B: POST /lobbies/K7Q2ZD/ready
    H->>B: POST /lobbies/K7Q2ZD/start
    B->>DB: INSERT matches(ALLOCATED) + match_participants(roster)
    B-->>H: 202
    H->>B: GET /lobbies/K7Q2ZD → matchTicket
    P->>B: GET /lobbies/K7Q2ZD → matchTicket
```

## 5. Валідація результату матчу

Звіт game server-а відхиляється (`422`, матч → `REJECTED`, запис у лог), якщо:

- учасник звіту не входить у roster матчу або дублюється;
- `duration_ms` = 0 (дозволено лише для `ABORTED`) або більша за реальний час від `created_at` (+ допуск 10 с);
- `kills` гравців у сумі > `total_enemies_killed`, `total_enemies_killed` > `total_enemies_spawned`;
- значення перевищують фізично можливі межі (напр. `damage_dealt / survival_time` > `survivors.match.max-damage-per-second`);
- `survival_time_ms` > `duration_ms`;
- золота із сундуків більше ніж 1000 за кожну пройдену хвилю.

Неіснуючий матч → `404`. Повторний звіт з тим самим вмістом → `200` (ідемпотентність, бо game server повторює при збоях мережі), інший звіт для вже закритого матчу → `409`.

`ABORTED` потрапляє в історію, але не дає ні досвіду, ні золота і не змінює статистику. Матч, про який немає звіту 2 години, backend сам переводить в `ABORTED`.

## 6. Тестування

- Unit: валідація звіту, обмежувач запитів, крива рівнів, UUIDv7.
- Інтеграційні: `@SpringBootTest` + Testcontainers PostgreSQL + MockMvc для всіх ендпоінтів, включно з негативними кейсами безпеки (без токена, чужий матч, прострочений refresh).
- Контрактний тест: квиток, підписаний backend-ом, перевіряється кодом game server-а (`ConnectTokens.verify`).
- Наскрізна перевірка в Docker: `gradlew bots --args="--backend …"` (README, «Як перевірити, що сервер працює»).
