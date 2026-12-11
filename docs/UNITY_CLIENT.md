# Unity Client — архітектура

## 1. Принципи

- Ігрова логіка **не** звертається до сокетів. Ланцюжок: `Transport` → `NetSession` (ack, reliable, RTT) → `Replication` (декодування снапшотів у світ клієнта) → `Synchronization` (prediction / interpolation) → `Views` (MonoBehaviour-и, що лише відображають).
- Клієнт ніколи не змінює авторитетні значення (HP ворогів, смерть тощо) — лише відображає.
- Рух власного гравця — простий кінематичний код у чистому C# (`PlayerMovement`), без `Rigidbody`, ідентичний Java-версії і перевірений спільними `movement-vectors`.
- Сотні ворогів і снарядів рендеряться без `GameObject` на кожну сутність там, де можливо: пул об'єктів на старті, далі — `Graphics.RenderMeshInstanced` (GPU instancing) як оптимізація Phase 9.

## 2. Структура скриптів

```
Assets/Scripts/
├── Core/                 # GameBootstrap, ServiceLocator (мінімальний), AppStateMachine
├── Configuration/        # NetConfig (ScriptableObject), CommandLineArgs
├── Networking/
│   ├── Transport/        # IUdpTransport, UdpSocketTransport (фоновий потік), NetworkConditioner
│   ├── Protocol/         # PacketHeader, PacketTypes, messages, Crc32
│   ├── Serialization/    # BitWriter, BitReader, Quantizer, FieldSchema
│   ├── Session/          # NetSession, Handshake, AckTracker, ReliableChannel, RttEstimator, ServerClock
│   └── Backend/          # BackendApiClient (UnityWebRequest), AuthStore
├── Replication/          # ClientWorld, ViewRing, SnapshotDecoder, EntityRegistry (slot+generation), EventDispatcher
├── Synchronization/
│   ├── Prediction/       # InputSampler, InputHistory, LocalPlayerPredictor
│   ├── Reconciliation/   # Reconciler, ErrorSmoother
│   └── Interpolation/    # SnapshotBuffer, EntityInterpolator, ProjectileExtrapolator
├── Gameplay/
│   ├── Player/           # PlayerMovement (паритет з Java), PlayerView
│   ├── Enemy/            # EnemyView, EnemyPool
│   ├── Projectile/       # ProjectileSimulator (режим events), ProjectileView
│   ├── Combat/           # HitEffects, DamageNumbers (косметика)
│   ├── Abilities/        # UpgradeCatalog (лише відображення)
│   └── Waves/            # WaveBanner
├── UI/
│   ├── MainMenu/  Lobby/  HUD/  Results/
├── Debug/                # NetDiagnosticsOverlay, NetGraph, ExperimentRecorder
└── Audio/
Assets/Tests/
├── EditMode/             # протокол (test vectors), квантизація, movement parity, interpolation
└── PlayMode/             # підключення до локального сервера (опційно, з тегом)
```

Збірки розділені `asmdef`-ами: `Networking` і `Replication` не залежать від `UnityEngine` там, де можливо (чистий C#) — їх можна тестувати в EditMode і теоретично вивести в окрему бібліотеку.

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

## 5. Режими синхронізації (для експериментів напряму A)

Перемикаються в `NetConfig` / командним рядком без перекомпіляції:

| Режим | Власний гравець | Інші сутності |
|---|---|---|
| `NoPrediction` | позиція = останній снапшот | останній снапшот без інтерполяції |
| `Prediction` | локальне передбачення, корекція «жорстким» snap-ом | без інтерполяції |
| `PredictionReconciliation` | передбачення + replay непідтверджених команд | без інтерполяції |
| `Full` | передбачення + reconciliation + згладжування помилки | інтерполяція з буфером |

## 6. Діагностичний оверлей (F3)

Показує: RTT (середній / джитер), втрати in/out %, вхідний/вихідний трафік (КБ/с), tick rate і snapshot rate сервера, вік останнього снапшота, розмір буфера інтерполяції, кількість корекцій reconciliation за секунду і середню величину корекції, кількість реплікованих сутностей за типами, кількість відкинутих снапшотів (відсутній baseline / незібрані фрагменти). Плюс міні-графік (NetGraph) байтів на снапшот.

## 7. Інструменти для експериментів

- `ExperimentRecorder` — пише CSV: `localTime, serverTickEstimate, predictedPos, renderedPos(remote players), correctionMagnitude, rtt, bytesIn`.
- **Відтворення вводу**: `--input-script path.json` замінює `InputSampler` на детермінований скрипт (рух по колу, зигзаг, постріли) — однакові умови в усіх прогонах.
- Запуск кількох інстансів: `--name`, `--server`, `--auto-join <lobbyCode>`, `--net-latency`, `--net-loss`, `--net-seed`.

## 8. Що неможливо перевірити з CLI

Збірку Unity та PlayMode-тести в цьому середовищі запустити не вийде без встановленого Unity Editor і ліцензії. Для кожної фази, що зачіпає клієнт, буде інструкція з ручної перевірки, а логіка протоколу/синхронізації виноситься в чистий C#, який можна тестувати також через `dotnet test` (окремий тестовий проєкт, що посилається на ті ж `.cs` файли) — це варто вирішити в Phase 2.
