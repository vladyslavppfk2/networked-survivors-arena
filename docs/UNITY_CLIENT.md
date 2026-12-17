# Unity Client — архітектура

## 1. Принципи

- Ігрова логіка **не** звертається до сокетів. Ланцюжок: `Transport` → `NetSession` (ack, reliable, RTT) → `Replication` (декодування снапшотів у світ клієнта) → `Synchronization` (prediction / interpolation) → `Views` (MonoBehaviour-и, що лише відображають).
- Клієнт ніколи не змінює авторитетні значення (HP ворогів, смерть тощо) — лише відображає.
- Рух власного гравця — простий кінематичний код у чистому C# (`PlayerMovement`), без `Rigidbody`, ідентичний Java-версії і перевірений спільними `movement-vectors`.
- Сотні ворогів і снарядів рендеряться без `GameObject` на кожну сутність там, де можливо: пул об'єктів на старті, далі — `Graphics.RenderMeshInstanced` (GPU instancing) як оптимізація Phase 9.

## 2. Структура скриптів

Задуманий на початку поділ на десяток папок і asmdef-ів виявився зайвим для клієнта такого розміру: скриптів близько тридцяти, і їх простіше тримати в чотирьох папках за роллю.

```
Assets/Scripts/
├── App.cs                # вхідна точка: екрани, лобі, магазин, запуск матчу
├── Protocol/             # без залежностей від сцени, тестується в EditMode
│   ├── Bits.cs  Packets.cs  Reliability.cs  Messages.cs  Snapshot.cs   # формат пакетів, ack, надійний канал, снапшоти
│   ├── PlayerMovement.cs # рух і зіткнення — біт у біт як у Java (prediction)
│   └── GameMap.cs        # карта зі стінами (той самий файл, що й на сервері)
├── Net/
│   ├── GameConnection.cs # UDP-з'єднання з game server-ом: handshake, ping, емулятор мережі
│   └── BackendApi.cs     # REST: акаунт, лобі, магазин, герої, історія
├── Game/
│   ├── MatchClient.cs    # матч на клієнті: prediction + reconciliation, буфер інтерполяції, події
│   ├── ArenaView.cs  PlayerView.cs  EnemyView.cs  ProjectileView.cs  ChestView.cs   # показ світу
│   ├── GameInfo.cs       # назви й описи героїв, зброї, амулетів, апгрейдів
│   ├── GearNumbers.cs    # числа з gear-stats.json (копія з сервера) для магазину й прокачки
│   ├── Sound.cs          # звуки й музика: гучність загальна, музики й ефектів; M — вимкнути
│   ├── GameSettings.cs   # налаштування гравця (PlayerPrefs): гучність, вікно, кадри, F3
│   └── AutoPilot.cs      # сценарії для перевірок без людини (-auto …)
└── UI/                   # IMGUI: LoginScreen, Menu (+ стилі Ui), ShopScreen, TalentsScreen,
                          # HistoryScreen, SettingsScreen, Hud (+ пауза на Esc), Minimap,
                          # MenuBackground — відео-фон меню (StreamingAssets/menu-background.mp4)
Assets/Tests/EditMode/    # протокол на тест-векторах з Java, паритет руху, числа магазину й дерева
```

## 3. Потоки

| Потік | Робота |
|---|---|
| `udp-recv` | Блокуючий `Socket.ReceiveFrom` у циклі → буфер із пулу → `ConcurrentQueue` |
| Main thread | У `Update` дренує чергу, обробляє пакети; у фіксованому кроці (`NetTick`, частота = tickRate сервера) семплює ввід, передбачає рух, відправляє `INPUT` |

Відправлення — синхронний `Socket.SendTo` з main thread (неблокуючий для UDP).

## 4. Кадр клієнта

```
Update():
  session.ProcessIncoming()          # ack, reliable, snapshots → SnapshotBuffer / ClientWorld
  serverClock.Update(dt)             # оцінка поточного серверного тіку
  while netAccumulator >= tickDt:
      cmd = inputSampler.Sample()
      inputHistory.Add(cmd)
      predictor.Apply(cmd)           # якщо prediction увімкнено
      session.SendInput(inputHistory.Unacked(4))
  reconciler.OnNewAuthoritativeState()  # якщо прийшов новий снапшот
  renderTick = serverClock.Tick − interpDelayTicks
  interpolator.Render(renderTick)    # інші гравці, вороги, снаряди (state)
  projectileSim.Render(serverClock.Tick)   # снаряди (events)
  views.Sync()
```

## 5. Синхронізація

Клієнт завжди працює в повному режимі: передбачення власного гравця + reconciliation з повтором непідтверджених команд, інші гравці й вороги — інтерполяція із затримкою в 2 інтервали снапшота, снаряди в режимі `events` — локальна симуляція від події появи. Окремих перемикачів режимів у клієнті немає: експерименти напряму A проводяться Java-ботами, які «малюють кадр» за тим самим алгоритмом інтерполяції і порівнюються з еталонним ботом (EXPERIMENTS.md, §3). Режими реплікації вмикає сервер, клієнт розуміє всі.

Меню: на екрані входу — назва гри, панель входу чи реєстрації і кнопки «Налаштування» та «Вийти з гри»; адреса сервера живе в налаштуваннях. Після входу — колонка «Грати / Герої / Прокачка героя / Магазин / Історія матчів / Налаштування / Вийти з гри» і обраний герой праворуч (стрілки перемикають героя). Фон — нарізка з матчу ботів, яку записала сама гра (`-auto host:… -clean -record папка -record-from 270`) і склав ffmpeg. У матчі Esc відкриває паузу: продовжити, налаштування, покинути матч; сама гра при цьому не зупиняється, бо світ спільний.

## 6. Діагностичний оверлей (F3)

Показує FPS, RTT, вхідний трафік (КБ/с), кількість отриманих снапшотів, увімкнені режими реплікації (`delta + quant + events + lagcomp`), найбільшу корекцію reconciliation і кількість помітних корекцій, снапшоти без baseline і кількість ворогів.

## 7. Перевірка без людини

`AutoPilot` виконує ті самі дії, що й кнопки, і знімає скріншоти:

- `-auto login|menu|shop|talents|history|solo|host:<файл>|join:<файл>` — сценарій; `host` записує код лобі у файл, `join` його читає;
- `-hero`, `-gear`, `-name`, `-server`, `-profile`, `-players`, `-shots <папка>`, `-quit-after <с>`.

Поганої мережі клієнт сам не емулює: для перевірок вмикається емулятор на сервері (`SURVIVORS_NETWORK_SIMULATED_LATENCY_MS`, `…_JITTER_MS`, `…_LOSS_PERCENT`).

## 8. Тести

EditMode-тести (`Window → General → Test Runner`) перевіряють кодек протоколу на тест-векторах з Java, паритет руху на еталонних траєкторіях, числа магазину й дерева прокачки, розбір адреси сервера. Їх можна запустити й з командного рядка (`Unity -batchmode -runTests -testPlatform EditMode`).
