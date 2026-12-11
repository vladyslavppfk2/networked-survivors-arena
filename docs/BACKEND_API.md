# Backend API (Spring Boot)

## 1. Структура

```
backend/src/main/java/ua/diploma/survivors/backend/
├── BackendApplication.java
├── config/          # SecurityConfig, JwtConfig, ConnectTokenSigner (Ed25519), properties
├── auth/            # AuthController, AuthService, RefreshTokenService, PasswordPolicy
├── profile/         # ProfileController, ProfileService, PlayerProfile(Entity), Repository
├── stats/           # StatsController, StatsService
├── lobby/           # LobbyController, LobbyService (in-memory), Lobby, LobbyCode
├── match/           # MatchController, MatchService, MatchEntity, ParticipantEntity, ResultEntity
├── internal/        # InternalMatchResultController (тільки для game server)
└── common/          # ApiError, GlobalExceptionHandler, Pagination
```

Шари: Controller (DTO, валідація `jakarta.validation`) → Service (транзакції, бізнес-правила) → Repository (Spring Data JPA). Сутності JPA не виходять за межі сервісів.

## 2. Автентифікація

| Механізм | Деталі |
|---|---|
| Паролі | BCrypt, cost 12 (вбудовано в Spring Security, без зайвих залежностей); мін. довжина 8 |
| Access token | JWT HS256, 15 хв, `sub = userId`, перевіряється `spring-boot-starter-oauth2-resource-server` |
| Refresh token | 32 випадкові байти (Base64url), у БД — лише SHA-256; ротація при кожному використанні; повторне використання відкликаного → відкликати всі токени користувача |
| Connect token | Ed25519, 30 с, формат у NETWORK_PROTOCOL.md §3.2; приватний ключ — лише в backend |
| Service-to-service | `/internal/**` приймає лише заголовок `Authorization: Bearer <GAME_SERVER_SECRET>` + (у Docker) доступний тільки у внутрішній мережі |
| Rate limiting | на `/auth/**` — простий in-memory token bucket за IP |

Усі секрети — зі змінних середовища (`JWT_SECRET`, `CONNECT_TOKEN_PRIVATE_KEY`, `GAME_SERVER_SECRET`, `DB_PASSWORD`). У репозиторії — тільки `.env.example`.

## 3. Ендпоінти (`/api/v1`)

| Метод | Шлях | Auth | Опис |
|---|---|---|---|
| POST | `/auth/register` | — | `{username, email, password, displayName}` → 201 |
| POST | `/auth/login` | — | `{login, password}` → `{accessToken, refreshToken, expiresIn}` |
| POST | `/auth/refresh` | — | `{refreshToken}` → нова пара |
| POST | `/auth/logout` | user | відкликати refresh token |
| GET | `/profiles/me` | user | профіль + розблокування |
| PATCH | `/profiles/me` | user | змінити `displayName` |
| GET | `/players/{userId}/stats` | user | агрегована статистика |
| GET | `/players/{userId}/matches?page&size` | user | історія матчів |
| GET | `/matches/{matchId}` | user | деталі матчу, учасники, результат |
| POST | `/lobbies` | user | створити → `{lobbyCode}` (6 символів) |
| POST | `/lobbies/{code}/join` | user | приєднатися (макс. 4) |
| POST | `/lobbies/{code}/leave` | user | вийти (host передається наступному) |
| POST | `/lobbies/{code}/ready` | user | `{ready: bool}` |
| GET | `/lobbies/{code}` | user | стан лобі; якщо матч стартував — `matchTicket` |
| POST | `/lobbies/{code}/start` | host | усі ready → створити матч, видати тикети |
| POST | `/internal/matches/{matchId}/started` | service | game server: перший гравець увійшов |
| POST | `/internal/matches/{matchId}/result` | service | звіт про результат |
| GET | `/actuator/health` | — | health check для Docker |

**Match ticket** (у відповіді `GET /lobbies/{code}` для кожного учасника окремо):

```json
{
  "matchId": "0193f0b2-...",
  "serverHost": "127.0.0.1",
  "serverPort": 7777,
  "connectToken": "base64...",
  "expiresAt": "2026-12-10T14:00:30Z",
  "protocolVersion": 1
}
```

Помилки — у форматі RFC 9457 (`application/problem+json`), який Spring Boot підтримує нативно.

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

- матч не існує або не в статусі `ALLOCATED`/`RUNNING`;
- учасник звіту не входить у roster матчу або дублюється;
- `duration_ms` ≤ 0 або більша за реальний час від `created_at` (+ допуск 10 с);
- `kills` гравців у сумі > `total_enemies_killed`, `total_enemies_killed` > `total_enemies_spawned`;
- значення перевищують фізично можливі межі (напр. `damage_dealt / survival_time` > конфігурованого максимуму DPS);
- `survival_time_ms` > `duration_ms`.

Повторний звіт з тим самим вмістом для вже `FINISHED` матчу → `200` (ідемпотентність, бо game server повторює при збоях мережі).

## 6. Тестування

- Unit: сервіси з мок-репозиторіями (валідація результатів, ротація refresh-токенів, лобі).
- Інтеграційні: `@SpringBootTest` + Testcontainers PostgreSQL + MockMvc для всіх ендпоінтів, включно з негативними кейсами безпеки (без токена, чужий матч, прострочений refresh).
- Контрактний тест: Java game server перевіряє connect token, підписаний backend-ом (спільний тестовий ключ).
