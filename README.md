# Networked Cooperative Survivors Arena

Кооперативна top-down survivors-like гра на 2–4 гравці з **авторитетним Java-сервером** і Unity-клієнтом. Головна мета проєкту — не стільки сама гра, скільки **дослідження та порівняння методів синхронізації ігрового стану**: client-side prediction, reconciliation, interpolation, lag compensation, delta compression, quantization, interest management.

> **Статус:** проєкт завершено. Авторитетний game server з повною кооперативною грою і техніками оптимізації реплікації, backend з акаунтами, лобі, магазином, прокачкою героїв та історією матчів, Unity-клієнт (герої, карта зі стінами й сундуками, магазин, дерево прокачки, звук, гра по локальній мережі). Експерименти для дипломної проводяться одним запуском, результати — в [experiments/report](experiments/report/RESULTS.md). Див. [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md), а що де лежить — [docs/PROJECT_STRUCTURE.md](docs/PROJECT_STRUCTURE.md).

## Компоненти

| Компонент | Технологія | Роль |
|---|---|---|
| [networked-survivors-client](https://github.com/vladyslavppfk2/networked-survivors-client) (окремий репозиторій) | Unity 6, C# | Рендеринг, ввід, prediction, interpolation, UI |
| `game` | Java 25, NIO UDP | Авторитетна симуляція матчу |
| `protocol` | Java | Реалізація протоколу, спільна для сервера, backend і ботів |
| `backend` | Spring Boot, JPA, Flyway | Акаунти, лобі, історія матчів, статистика |
| `bots` | Java | Headless-боти для перевірок і експериментів |
| PostgreSQL | 17 | Постійні дані (не ігровий тік!) |
| `shared-protocol/` | JSON | Версія протоколу та еталонні вектори для C# і Java |
| `experiments/` | YAML, Python (pandas, matplotlib) | Сценарії експериментів, обробка CSV, графіки для дипломної |

Увесь Java-код — в одному модулі, у пакетах `game`, `protocol`, `backend`, `bots` папки `src/main/java/ua/diploma/survivors/`.

## Документація

| Документ | Зміст |
|---|---|
| [PROJECT_STRUCTURE.md](docs/PROJECT_STRUCTURE.md) | Путівник по репозиторію: що де лежить і за що відповідає |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | Загальна архітектура, потоки даних, структура репозиторію, ризики |
| [ADR.md](docs/ADR.md) | Architecture Decision Records — обґрунтування ключових рішень |
| [NETWORK_PROTOCOL.md](docs/NETWORK_PROTOCOL.md) | Бінарний UDP-протокол, формати пакетів, надійність |
| [NETWORK_SYNCHRONIZATION.md](docs/NETWORK_SYNCHRONIZATION.md) | Prediction, reconciliation, interpolation, lag compensation + sequence-діаграми |
| [GAME_SERVER.md](docs/GAME_SERVER.md) | Модулі сервера, потоки, ігровий цикл, пам'ять |
| [UNITY_CLIENT.md](docs/UNITY_CLIENT.md) | Архітектура клієнта |
| [GAME_DESIGN.md](docs/GAME_DESIGN.md) | Герої, карта, магазин, прокачка: рішення і план |
| [ART.md](docs/ART.md) | Графіка: який спрайт для чого, ліцензія |
| [BACKEND_API.md](docs/BACKEND_API.md) | REST API, автентифікація, лобі, інтеграція з game server |
| [DATABASE.md](docs/DATABASE.md) | Схема PostgreSQL, міграції, що і коли зберігається |
| [PERFORMANCE.md](docs/PERFORMANCE.md) | Стратегії оптимізації реплікації, оцінки трафіку, метрики |
| [EXPERIMENTS.md](docs/EXPERIMENTS.md) | Методика експериментів для дипломної |
| [DEVELOPMENT_ROADMAP.md](docs/DEVELOPMENT_ROADMAP.md) | Фази, критерії завершення, тестова стратегія |
| [PROJECT_STATUS.md](docs/PROJECT_STATUS.md) | Що зроблено / що далі / відкриті питання |

## Вимоги

- JDK 25 (Gradle завантажується автоматично через wrapper)
- Docker Desktop
- Unity 6 (6000.x) — для клієнта, пізніші фази

> ⚠️ **Шлях до проєкту має бути лише з латинських символів.** Java-лаунчер на Windows з кодовою сторінкою 1252 не може відкрити `gradle-wrapper.jar` за шляхом на кшталт `E:\Дипломний проект`. Або перейменуйте папку, або тимчасово змонтуйте її як диск: `subst W: "E:\Дипломний проект"` і працюйте з `W:\`.

## Збірка і тести

```powershell
.\gradlew.bat build
```

Запускає всі тести. Тести backend піднімають PostgreSQL через Testcontainers (потрібен запущений Docker; без нього вони пропускаються).

## Dev-ключі для connect token-ів

Сервер пускає гравця лише з токеном, підписаним Ed25519-ключем (ADR-007). Токени видає backend при старті лобі, а для запусків без backend їх підписують самі боти тим самим ключем. Один раз після клонування:

```powershell
.\gradlew.bat genKeys
```

Ключі з'являться в `dev-keys/` (папка в `.gitignore`). Приватний ключ потрібен backend-у, публічний — game server-у; без них сервіси не стартують.

## Запуск через Docker Compose

```powershell
Copy-Item .env.example .env   # і задайте POSTGRES_PASSWORD, JWT_SECRET, GAME_SERVER_SECRET
docker compose up -d --build
docker compose ps             # усі сервіси мають бути (healthy)
```

| Сервіс | Адреса | Перевірка |
|---|---|---|
| Game server (UDP) | `127.0.0.1:7777/udp` | — |
| Game server (admin) | http://127.0.0.1:8081/health | `{"status":"UP",...}` |
| Backend API | http://127.0.0.1:8080 | http://127.0.0.1:8080/actuator/health |
| PostgreSQL | `127.0.0.1:5432` | `docker compose exec postgres pg_isready` |

### Гра по локальній мережі

Друзі в тій самій мережі можуть грати з вашим сервером. Backend за замовчуванням слухає лише `127.0.0.1`; щоб відкрити його для мережі, задайте IP цього комп'ютера:

```powershell
$env:BACKEND_BIND = '0.0.0.0'
$env:GAME_SERVER_PUBLIC_HOST = '192.168.0.15'   # IP цього комп'ютера в локальній мережі
docker compose up -d
```

У грі на екрані входу друзі вписують у поле «Сервер» `192.168.0.15` (порт 8080 і `http://` клієнт допише сам). Брандмауер Windows має пропускати TCP 8080 і UDP 7777, мережа — «Приватна». У збірці для гравців те саме робить `5-Start-Server-For-Network.bat`.

## Запуск game server локально (без Docker)

```powershell
.\gradlew.bat runGame
```

Сервер стартує з кореня репозиторію з конфігом `config/server.yaml`. CSV з метриками пишуться в `metrics/`.

## Боти (перевірка сервера без Unity)

```powershell
.\gradlew.bat bots --args="--count 3 --seconds 30 --latency 50 --jitter 5 --loss 3"
```

Боти підключаються до `127.0.0.1:7777` (`--server host:port`), ходять по колу, підбирають кристали досвіду поблизу, стріляють у найближчого ворога, на кожному рівні обирають апгрейд і щосекунди друкують стан: кількість снапшотів, RTT, отримані байти, скільки гравців і ворогів бачать, скільки вбили, рівень. Якщо матч встигає закінчитися, наприкінці друкується `MATCH_END`. `--latency/--jitter/--loss` вмикають емуляцію поганої мережі на боці ботів.

Матч за замовчуванням триває 10 хвилин після 3-секундного відліку, хвиля — 60 с. Для швидкої перевірки цілого матчу можна вкоротити: `SURVIVORS_MATCH_DURATION_SECONDS=60`, `SURVIVORS_SPAWNING_WAVE_SECONDS=15`. Для експериментів із мережею зручний режим зі сталою кількістю ворогів і невразливими гравцями: `SURVIVORS_SPAWNING_MODE=frozen`, `SURVIVORS_SPAWNING_FROZEN_ENEMIES=400`, `SURVIVORS_MATCH_INVULNERABLE_PLAYERS=true`.

Будь-який параметр конфігурації можна перевизначити змінною середовища `SURVIVORS_<СЕКЦІЯ>_<КЛЮЧ>`, напр. `SURVIVORS_SIMULATION_TICK_RATE=60`, `SURVIVORS_REPLICATION_MODE=delta`. Повний перелік — [server-defaults.yaml](src/main/resources/server-defaults.yaml).

## Експерименти для дипломної

```powershell
python experiments/make_scenarios.py      # сценарії в experiments/scenarios (вже згенеровано)
.\gradlew.bat experiment                  # усі сценарії по 5 повторів, ~3 години
python experiments/analyze.py             # таблиці й графіки в experiments/report
```

Для кожного повтору запускається окремий game server (порти 7790/8090, тож можна не зупиняти Docker) і 4 боти: бот 1 — еталон без затримок, решта — з емуляцією мережі сценарію. Сирі CSV лягають у `experiments/results/<сценарій>/<повтор>/` (у git не потрапляють). Перерваний пакет можна просто запустити знову: готові повтори пропускаються. Швидка перевірка: `.\gradlew.bat experiment --args="--only a-rtt100 --repeats 1 --warmup 3 --measure 6"`. Методика — [EXPERIMENTS.md](docs/EXPERIMENTS.md).

## Як перевірити, що сервер працює

Кириличний шлях заважає Gradle, тому спершу (один раз після перезавантаження) — віртуальний диск і перехід на нього:

```powershell
subst W: "E:\Дипломний проект"
```

```powershell
Set-Location W:\
```

**1. Автоматичні тести** — найповніша перевірка: протокол, правила гри, реплікація, а також справжній сервер із ботами через UDP при 50 мс затримки і 5 % втрат (зокрема повний матч від відліку до `MATCH_END` і всі техніки Phase 6 разом). Потрібен запущений Docker (тести backend використовують Testcontainers). Займає 2–3 хвилини; має закінчитися `BUILD SUCCESSFUL`.

```powershell
.\gradlew.bat build
```

**2. Сервер у Docker + боти.** Ключі генеруються один раз; далі піднімаємо сервіси, перевіряємо здоров'я і запускаємо ботів:

```powershell
.\gradlew.bat genKeys
```

```powershell
docker compose up -d --build
```

```powershell
docker compose ps
```

```powershell
Invoke-RestMethod http://127.0.0.1:8081/health
```

```powershell
.\gradlew.bat bots --args="--count 3 --seconds 60 --latency 50 --jitter 5 --loss 3"
```

Боти грають лучницею; інших героїв задає `--heroes knight,archer,mage,dwarf`.

Що має бути у звіті ботів: усі `CONNECTED`; `snaps` росте приблизно на 15 за секунду; `rtt` ≈ 2 × latency + кілька мс; `enemies` > 0 після відліку; `kills` і `lvl` ростуть. Журнал сервера — `docker compose logs game-server` (фази матчу, хвилі, підсумок); метрики — CSV у `metrics/`.

**3. Уся система разом: backend + game server + база.** Ті самі боти, але з параметром `--backend` проходять шлях справжнього гравця: реєструються, входять, збираються в лобі, отримують квитки, грають, а наприкінці звіряють результат із бази. Щоб не чекати 10 хвилин, матч скорочуємо до 20 секунд:

```powershell
$env:MATCH_DURATION_SECONDS="20"; docker compose up -d --build --wait
```

```powershell
.\gradlew.bat bots --args="--backend http://127.0.0.1:8080 --count 3 --seconds 32 --latency 40 --loss 3"
```

Для кожного бота має з'явитися рядок `saved match {... "outcome":"VICTORY" ...}` і `stats`. Якщо результату в базі немає, команда завершується з помилкою. Повернути звичайну тривалість: `Remove-Item Env:MATCH_DURATION_SECONDS` і знову `docker compose up -d`.

**4. Режими реплікації (Phase 6).** Сервер локально з потрібними прапорцями (змінні середовища підхоплює `gradlew runGame`), а в другому терміналі — ті самі боти:

```powershell
$env:SURVIVORS_REPLICATION_MODE="delta"; $env:SURVIVORS_REPLICATION_QUANTIZATION="true"; $env:SURVIVORS_REPLICATION_INTEREST="grid"; $env:SURVIVORS_REPLICATION_PRIORITY="accumulator"; $env:SURVIVORS_REPLICATION_PROJECTILES="events"; $env:SURVIVORS_REPLICATION_LAG_COMPENSATION="true"; .\gradlew.bat runGame
```

Якщо контейнер game-server теж запущений, спершу зупиніть його (`docker compose stop game-server`), бо обидва слухають порт 7777. Порівнюйте поле `in=` у звіті ботів: з усіма техніками трафік у кілька разів менший, ніж у режимі `full`.

## Паритет руху з клієнтом

Рух гравця мусить бути однаковим на сервері та в Unity (prediction). Еталонні траєкторії лежать у `shared-protocol/movement-vectors/player-movement.json`, тест `MovementVectorsTest` стежить, щоб вони відповідали серверному коду. Якщо рух змінено навмисно:

```powershell
.\gradlew.bat generateMovementVectors
```
