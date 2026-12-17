"""Створює файли сценаріїв experiments/scenarios/*.yaml за планом docs/EXPERIMENTS.md, §2.

Сценарії генеруються, а не пишуться руками: так план видно в одному місці, і жоден
файл не розійдеться з рештою. Запуск: python experiments/make_scenarios.py
"""
from pathlib import Path

OUT = Path(__file__).parent / "scenarios"

# Режими реплікації (напрям Б): кожен наступний додає одну оптимізацію до попереднього.
MODES = {
    "1-full":     dict(mode="full",  quantization="false", projectiles="state",  interest='"off"', priority='"off"'),
    "2-quant":    dict(mode="full",  quantization="true",  projectiles="state",  interest='"off"', priority='"off"'),
    "3-delta":    dict(mode="delta", quantization="true",  projectiles="state",  interest='"off"', priority='"off"'),
    "4-events":   dict(mode="delta", quantization="true",  projectiles="events", interest='"off"', priority='"off"'),
    "5-interest": dict(mode="delta", quantization="true",  projectiles="events", interest="grid",  priority='"off"'),
    "6-priority": dict(mode="delta", quantization="true",  projectiles="events", interest="grid",  priority="accumulator"),
}
# Так грає справжня гра (config/server.yaml).
GAME = dict(mode="delta", quantization="true", projectiles="events", interest='"off"', priority='"off"')


def scenario(id, enemies, replication, latency=50, jitter=0, loss=1.0, tick=30, lag_comp="true",
             warmup=10, measure=30, repeats=5, heroes=("ARCHER", "MAGE", "KNIGHT", "DWARF")):
    r = replication
    text = f"""# Згенеровано experiments/make_scenarios.py — не редагуйте вручну.
id: {id}
seed: 42
repeats: {repeats}
warmupSeconds: {warmup}
measureSeconds: {measure}
bots: 4                      # бот 1 — еталон без затримок, боти 2-4 — з мережею нижче
heroes: [{", ".join(heroes)}]
network:
  latencyMs: {latency}       # в один бік, тобто RTT = {2 * latency} мс
  jitterMs: {jitter}
  lossPercent: {loss}
server:
  simulation:
    tickRate: {tick}
    snapshotInterval: 2
  spawning:
    mode: frozen
    frozenEnemies: {enemies}
  match:
    invulnerablePlayers: true
  replication:
    mode: {r["mode"]}
    quantization: {r["quantization"]}
    interest: {r["interest"]}
    priority: {r["priority"]}
    projectiles: {r["projectiles"]}
    lagCompensation: {lag_comp}
"""
    (OUT / f"{id}.yaml").write_text(text, encoding="utf-8")


def main():
    OUT.mkdir(exist_ok=True)
    for old in OUT.glob("*.yaml"):
        old.unlink()
    # Напрям Б: трафік і CPU залежно від кількості ворогів і режиму реплікації (RTT 100, 1 % втрат).
    for enemies in (100, 250, 500, 1000):
        for name, mode in MODES.items():
            if name == "6-priority" and enemies < 500:
                continue  # бюджет пакета починає обрізати лише на великих кількостях
            scenario(f"b-{enemies:04d}-{name}", enemies, mode)
    # Напрям A: точність картинки залежно від RTT і втрат (250 ворогів, режим гри).
    for latency in (0, 25, 50, 100):
        for loss in (0, 1, 3, 5):
            scenario(f"a-rtt{2 * latency:03d}-loss{loss}", 250, GAME, latency=latency, loss=loss)
    for loss in (0, 3):
        scenario(f"a-rtt100-loss{loss}-jitter10", 250, GAME, latency=50, jitter=10, loss=loss)
    # Частота тіку (найкращий режим, 500 ворогів).
    for tick in (20, 30, 60):
        scenario(f"t-tick{tick:02d}", 500, GAME, tick=tick)
    # Soak: 10 хвилин із 1000 ворогами — чи не росте час тіку й пам'ять.
    scenario("s-soak-1000", 1000, GAME, warmup=10, measure=600, repeats=1)
    print(len(list(OUT.glob("*.yaml"))), "scenarios in experiments/scenarios")


if __name__ == "__main__":
    main()
