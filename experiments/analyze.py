"""Таблиці й графіки для диплома з сирих результатів experiments/results (docs/EXPERIMENTS.md, §4).

Жодних ручних правок чисел: усе, що є в experiments/report, повторно виходить з CSV командою
    python experiments/analyze.py [папка-з-результатами]

Що рахується для кожного прогону (лише вікно вимірювання, без прогріву):
  * сервер: вихідний трафік на одного гравця, розмір снапшота, час тіку (середній і p95);
  * точність картинки (боти 2-4 проти еталонного бота 1 без затримок):
      - похибка інтерполяції — наскільки показане положення товариша відрізняється від того,
        де він справді був у той самий момент серверного часу (лише через втрати й джитер);
      - відставання — наскільки показаний стан старший за справжній «зараз», мс;
      - похибка «зараз» — відстань між показаним і справжнім поточним положенням (що бачить гравець);
      - частка кадрів без наступного снапшота (underrun), коли картинка завмирає.
По повторах: середнє і 95 % довірчий інтервал (t-розподіл).
"""
import json
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

ROOT = Path(__file__).parent
RESULTS = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "results"
REPORT = ROOT / "report"

# Палітра: категоріальні кольори в сталому порядку, перевірені на розрізнення при дальтонізмі.
SERIES = ["#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#008a17"]
INK, INK2, GRID, AXIS = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
BLUES = ["#cce3fd", "#9dc8f7", "#6aabf1", "#338ced", "#2370cd", "#1757ac", "#0e3d7e"]
MODES = {
    "1-full": "full (float32)",
    "2-quant": "+ квантування",
    "3-delta": "+ delta",
    "4-events": "+ снаряди подіями",
    "5-interest": "+ interest management",
    "6-priority": "+ пріоритети",
}
# t-квантилі 0,975 для df = 1..30 (щоб не тягнути scipy).
T975 = [12.706, 4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228, 2.201, 2.179, 2.160, 2.145,
        2.131, 2.120, 2.110, 2.101, 2.093, 2.086, 2.080, 2.074, 2.069, 2.064, 2.060, 2.056, 2.052, 2.048,
        2.045, 2.042]


def style():
    plt.rcParams.update({
        "figure.dpi": 150, "savefig.dpi": 200, "font.size": 10, "axes.edgecolor": AXIS,
        "axes.labelcolor": INK2, "xtick.color": INK2, "ytick.color": INK2, "text.color": INK,
        "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.6, "axes.spines.top": False,
        "axes.spines.right": False, "legend.frameon": False, "lines.linewidth": 2,
    })


def ci(values):
    """Середнє і півширина 95 % довірчого інтервалу."""
    v = np.asarray([x for x in values if pd.notna(x)], dtype=float)
    if len(v) == 0:
        return np.nan, np.nan
    if len(v) == 1:
        return v[0], 0.0
    t = T975[min(len(v) - 1, len(T975)) - 1]
    return v.mean(), t * v.std(ddof=1) / np.sqrt(len(v))


# ---------------------------------------------------------------------------------------
# Один прогін
# ---------------------------------------------------------------------------------------

def server_metrics(run_dir, run):
    df = pd.read_csv(run_dir / "server.csv")
    wide = df.pivot_table(index="t_s", columns="metric", values="value").sort_index()
    full = wide[wide["clients"] >= run["bots"]]  # секунди, коли в матчі всі боти
    if full.empty:
        return {}
    start = full.index[0] + run["warmupSeconds"]
    window = full[(full.index >= start) & (full.index < start + run["measureSeconds"])]
    if window.empty:
        return {}
    return {
        "kbps_per_client": window["bytes_out"].mean() / run["bots"] / 1024,
        "snapshot_bytes": window.get("snapshot_bytes_mean", pd.Series(dtype=float)).mean(),
        "snapshot_packets": window.get("snapshot_packets_mean", pd.Series(dtype=float)).mean(),
        "tick_mean_ms": window["tick_mean_us"].mean() / 1000,
        "tick_p95_ms": window["tick_p95_us"].mean() / 1000,
        "tick_max_ms": window["tick_max_us"].max() / 1000,
        "ticks_dropped": window["ticks_dropped"].sum(),
        "seconds": len(window),
    }


def picture_metrics(run_dir, run):
    """Порівняння «кадрів» ботів 2-4 з еталоном (бот 1). Рядки — по одному на затримку інтерполяції."""
    ref_path = run_dir / "bot-1-snapshots.csv"
    if not ref_path.exists():
        return []
    ref = pd.read_csv(ref_path)
    rate = run["tickRate"]
    # Еталон: позиція кожного гравця як функція серверного тіку.
    truth = {p: g.drop_duplicates("tick").sort_values("tick") for p, g in ref.groupby("player")}
    # Серверний «зараз» за еталоном: бот 1 отримує снапшоти без затримки.
    clock = ref.drop_duplicates("tick").sort_values("t_ms")
    rows = []
    t_from = run["warmupSeconds"] * 1000
    t_to = t_from + run["measureSeconds"] * 1000
    for frames_path in sorted(run_dir.glob("bot-*-frames.csv")):
        me = int(frames_path.name.split("-")[1]) - 1  # власний гравець бота: клієнт малює його інакше
        f = pd.read_csv(frames_path)
        f = f[(f.t_ms >= t_from) & (f.t_ms < t_to) & (f.player != me)]
        if f.empty:
            continue
        now_tick = np.interp(f.t_ms, clock.t_ms, clock.tick)
        f = f.assign(now_tick=now_tick)
        parts = []
        for p, g in f.groupby("player"):
            if p not in truth:
                continue
            tr = truth[p]
            inside = (g.render_tick >= tr.tick.iloc[0]) & (g.now_tick <= tr.tick.iloc[-1])
            g = g[inside]
            tx = np.interp(g.render_tick, tr.tick, tr.x)
            ty = np.interp(g.render_tick, tr.tick, tr.y)
            nx = np.interp(g.now_tick, tr.tick, tr.x)
            ny = np.interp(g.now_tick, tr.tick, tr.y)
            parts.append(g.assign(err=np.hypot(g.x - tx, g.y - ty), err_now=np.hypot(g.x - nx, g.y - ny)))
        if parts:
            rows.append(pd.concat(parts))
    if not rows:
        return []
    all_frames = pd.concat(rows)
    out = []
    for delay, g in all_frames.groupby("delay"):
        out.append({
            "delay": int(delay),
            "err_mean_cm": g.err.mean() * 100,
            "err_p95_cm": g.err.quantile(0.95) * 100,
            "err_now_mean_cm": g.err_now.mean() * 100,
            "staleness_ms": ((g.now_tick - g.render_tick) / rate * 1000).mean(),
            "underrun_pct": g.underrun.mean() * 100,
        })
    return out


def collect():
    runs, picture = [], []
    for run_json in sorted(RESULTS.glob("*/*/run.json")):
        run = json.loads(run_json.read_text(encoding="utf-8"))
        base = {"id": run["id"], "repeat": run["repeat"], "rtt": 2 * run["network"]["latencyMs"],
                "jitter": run["network"]["jitterMs"], "loss": run["network"]["lossPercent"],
                "tick": run["tickRate"], "enemies": int(run["env"].get("SURVIVORS_SPAWNING_FROZEN_ENEMIES", 0))}
        runs.append({**base, **server_metrics(run_json.parent, run)})
        for row in picture_metrics(run_json.parent, run):
            picture.append({**base, **row})
        print(".", end="", flush=True)
    print()
    return pd.DataFrame(runs), pd.DataFrame(picture)


def summarize(df, keys, metrics):
    rows = []
    for key, g in df.groupby(keys):
        row = dict(zip(keys, key if isinstance(key, tuple) else (key,)))
        row["repeats"] = len(g)
        for m in metrics:
            if m in g:
                row[m], row[m + "_ci"] = ci(g[m])
        rows.append(row)
    return pd.DataFrame(rows)


# ---------------------------------------------------------------------------------------
# Графіки
# ---------------------------------------------------------------------------------------

def save(fig, name):
    fig.tight_layout()
    fig.savefig(REPORT / name, facecolor="white")
    plt.close(fig)


def mode_of(scenario_id):
    return scenario_id.split("-", 2)[2]


def plot_direction_b(b):
    if b.empty:
        return
    b = b.assign(mode=b.id.map(mode_of))
    for metric, label, name, log in [
        ("kbps_per_client", "вихідний трафік на гравця, КБ/с", "b_traffic.png", True),
        ("tick_p95_ms", "час тіку сервера, p95, мс", "b_tick.png", False),
    ]:
        fig, ax = plt.subplots(figsize=(7, 4.2))
        for i, (mode, title) in enumerate(MODES.items()):
            g = b[b["mode"] == mode].sort_values("enemies")
            if g.empty:
                continue
            ax.errorbar(g.enemies, g[metric], yerr=g[metric + "_ci"], color=SERIES[i], marker="o", markersize=5,
                        capsize=3, label=title)
        ax.set_xlabel("ворогів на арені")
        ax.set_ylabel(label)
        ax.set_xscale("log")
        ax.set_xticks([100, 250, 500, 1000], ["100", "250", "500", "1000"])
        if log:
            ax.set_yscale("log")
        ax.legend(fontsize=8)
        save(fig, name)

    # Внесок кожної оптимізації при 1000 ворогах.
    g = b[b.enemies == b.enemies.max()].set_index("mode").reindex(list(MODES)).dropna(subset=["kbps_per_client"])
    if not g.empty:
        fig, ax = plt.subplots(figsize=(7, 3.8))
        values = g.kbps_per_client.values
        ax.barh(range(len(g)), values, xerr=g.kbps_per_client_ci.values, color=SERIES[0], height=0.6,
                capsize=3, edgecolor="white", linewidth=2)
        ax.set_yticks(range(len(g)), [MODES[m] for m in g.index])
        ax.invert_yaxis()
        for k, v in enumerate(values):
            ax.text(v, k, f"  {v:.1f} КБ/с  (×{values[0] / v:.1f} менше)" if k else f"  {v:.1f} КБ/с",
                    va="center", fontsize=8, color=INK)
        ax.set_xlim(0, values.max() * 1.6)
        ax.set_xlabel(f"вихідний трафік на гравця при {int(b.enemies.max())} ворогах, КБ/с")
        ax.grid(axis="y", visible=False)
        save(fig, "b_contribution.png")


def plot_direction_a(pic):
    if pic.empty:
        return
    a = pic[pic.id.str.startswith("a-") & (pic.jitter == 0)]
    if a.empty:
        return
    # Теплокарта похибки «зараз» і underrun при затримці гри (2 інтервали).
    for metric, label, name in [("err_p95_cm", "похибка інтерполяції p95, см", "a_error_heatmap.png"),
                                ("underrun_pct", "кадрів без наступного снапшота, %", "a_underrun_heatmap.png")]:
        d = a[a.delay == 2].pivot_table(index="loss", columns="rtt", values=metric)
        fig, ax = plt.subplots(figsize=(5.6, 3.8))
        cmap = matplotlib.colors.LinearSegmentedColormap.from_list("blues", BLUES)
        im = ax.imshow(d.values, cmap=cmap, aspect="auto", origin="lower")
        ax.set_xticks(range(len(d.columns)), [f"{int(c)}" for c in d.columns])
        ax.set_yticks(range(len(d.index)), [f"{v:g}" for v in d.index])
        ax.set_xlabel("RTT, мс")
        ax.set_ylabel("втрати пакетів, %")
        ax.grid(False)
        top = np.nanmax(d.values)
        for (r, c), v in np.ndenumerate(d.values):
            ax.text(c, r, f"{v:.1f}", ha="center", va="center", fontsize=9,
                    color="white" if v > top * 0.55 else INK)
        fig.colorbar(im, ax=ax, label=label)
        ax.set_title("затримка інтерполяції 2 інтервали (як у грі)", fontsize=9, color=INK2)
        save(fig, name)

    # Вибір затримки інтерполяції: похибка і застиглі кадри проти затримки, при RTT 100.
    d = a[a.rtt == 100]
    if not d.empty:
        fig, axes = plt.subplots(1, 2, figsize=(9, 3.8))
        for i, (loss, g) in enumerate(d.groupby("loss")):
            g = g.sort_values("delay")
            axes[0].errorbar(g.delay, g.err_p95_cm, yerr=g.err_p95_cm_ci, color=SERIES[i], marker="o", capsize=3,
                             label=f"втрати {loss:g} %")
            axes[1].errorbar(g.delay, g.underrun_pct, yerr=g.underrun_pct_ci, color=SERIES[i], marker="o", capsize=3,
                             label=f"втрати {loss:g} %")
        axes[0].set_ylabel("похибка інтерполяції p95, см")
        axes[1].set_ylabel("кадрів без наступного снапшота, %")
        for ax in axes:
            ax.set_xlabel("затримка інтерполяції, інтервалів снапшота")
            ax.set_xticks([1, 2, 3, 4])
        axes[1].legend(fontsize=8)
        fig.suptitle("RTT 100 мс", fontsize=9, color=INK2)
        save(fig, "a_delay.png")

    # Ціна затримки: наскільки картинка відстає від «зараз».
    d = a[a.loss == 0]
    if not d.empty:
        fig, ax = plt.subplots(figsize=(6, 3.8))
        for i, (delay, g) in enumerate(d.groupby("delay")):
            g = g.sort_values("rtt")
            ax.errorbar(g.rtt, g.staleness_ms, yerr=g.staleness_ms_ci, color=SERIES[i], marker="o", capsize=3,
                        label=f"затримка {delay}")
        ax.set_xlabel("RTT, мс")
        ax.set_ylabel("відставання картинки, мс")
        ax.legend(fontsize=8)
        save(fig, "a_staleness.png")


def plot_tick_rate(t):
    if t.empty:
        return
    t = t.sort_values("tick")
    fig, axes = plt.subplots(1, 2, figsize=(9, 3.6))
    axes[0].bar(t.tick.astype(str), t.kbps_per_client, yerr=t.kbps_per_client_ci, color=SERIES[0], width=0.5,
                capsize=3)
    axes[0].set_ylabel("трафік на гравця, КБ/с")
    axes[1].bar(t.tick.astype(str), t.tick_p95_ms, yerr=t.tick_p95_ms_ci, color=SERIES[0], width=0.5, capsize=3)
    axes[1].set_ylabel("час тіку p95, мс")
    for ax in axes:
        ax.set_xlabel("частота тіку, Гц")
        ax.grid(axis="x", visible=False)
    save(fig, "t_tick_rate.png")


def plot_soak():
    run = RESULTS / "s-soak-1000" / "1"
    if not (run / "server.csv").exists():
        return None
    df = pd.read_csv(run / "server.csv")
    wide = df.pivot_table(index="t_s", columns="metric", values="value").sort_index()
    wide = wide[wide["clients"] >= 4]
    if wide.empty:
        return None
    minutes = (wide.index - wide.index[0]) / 60
    p95 = wide.tick_p95_us.rolling(10, min_periods=1).mean() / 1000
    mean = wide.tick_mean_us.rolling(10, min_periods=1).mean() / 1000
    fig, ax = plt.subplots(figsize=(7, 3.6))
    ax.plot(minutes, p95, color=SERIES[0], label="p95")
    ax.plot(minutes, mean, color=SERIES[1], label="середній")
    ax.axhline(1000 / 30, color=AXIS, linewidth=1, linestyle="--")
    ax.text(minutes.max(), 1000 / 30, "бюджет тіку 33 мс ", ha="right", va="bottom", fontsize=8, color=INK2)
    ax.set_xlabel("хвилини")
    ax.set_ylabel("час тіку, мс (ковзне середнє 10 с)")
    ax.legend(fontsize=8)
    save(fig, "s_soak.png")
    first, last = wide.iloc[: len(wide) // 10], wide.iloc[-len(wide) // 10:]
    return {"minutes": round(float(minutes.max()), 1),
            "p95_first_ms": first.tick_p95_us.mean() / 1000, "p95_last_ms": last.tick_p95_us.mean() / 1000,
            "max_ms": wide.tick_max_us.max() / 1000, "ticks_dropped": int(wide.ticks_dropped.sum())}


# ---------------------------------------------------------------------------------------
# Звіт
# ---------------------------------------------------------------------------------------

def fmt(v, c, digits=1):
    return "—" if pd.isna(v) else f"{v:.{digits}f} ± {c:.{digits}f}"


def write_markdown(b, a, t, soak):
    lines = ["# Результати експериментів", "",
             "Згенеровано `experiments/analyze.py` із `experiments/results`. Значення — середнє ± півширина "
             "95 % довірчого інтервалу за повторами. Методика — `docs/EXPERIMENTS.md`.", ""]
    if not b.empty:
        lines += ["## Напрям Б: трафік і навантаження сервера", "",
                  "RTT 100 мс, втрати 1 %, 4 боти, 30 Гц. Трафік — вихідний з сервера на одного гравця.", "",
                  "| Ворогів | Режим | КБ/с на гравця | Снапшот, байт | Пакетів на снапшот | Тік, мс (сер.) | Тік p95, мс |",
                  "|---:|---|---:|---:|---:|---:|---:|"]
        for _, r in b.sort_values(["enemies", "id"]).iterrows():
            lines.append(f"| {r.enemies} | {MODES.get(mode_of(r.id), r.id)} | {fmt(r.kbps_per_client, r.kbps_per_client_ci)} | "
                         f"{fmt(r.snapshot_bytes, r.snapshot_bytes_ci, 0)} | {fmt(r.snapshot_packets, r.snapshot_packets_ci, 2)} | "
                         f"{fmt(r.tick_mean_ms, r.tick_mean_ms_ci, 2)} | {fmt(r.tick_p95_ms, r.tick_p95_ms_ci, 2)} |")
        lines += ["", "![](b_traffic.png)", "", "![](b_contribution.png)", "", "![](b_tick.png)", ""]
    if not a.empty:
        lines += ["## Напрям A: точність картинки в інших гравців", "",
                  "250 ворогів, режим гри (delta + квантування + події + lag compensation). Похибка — положення "
                  "товариша на екрані бота з поганою мережею проти еталонного бота без затримок.", "",
                  "| RTT, мс | Джитер, мс | Втрати, % | Затримка | Похибка сер., см | Похибка p95, см | Відставання, мс | Похибка «зараз», см | Без снапшота, % |",
                  "|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
        for _, r in a.sort_values(["jitter", "rtt", "loss", "delay"]).iterrows():
            lines.append(f"| {r.rtt} | {r.jitter} | {r.loss:g} | {r.delay} | {fmt(r.err_mean_cm, r.err_mean_cm_ci)} | "
                         f"{fmt(r.err_p95_cm, r.err_p95_cm_ci)} | {fmt(r.staleness_ms, r.staleness_ms_ci, 0)} | "
                         f"{fmt(r.err_now_mean_cm, r.err_now_mean_cm_ci)} | {fmt(r.underrun_pct, r.underrun_pct_ci)} |")
        lines += ["", "![](a_error_heatmap.png)", "", "![](a_underrun_heatmap.png)", "", "![](a_delay.png)", "",
                  "![](a_staleness.png)", ""]
    if not t.empty:
        lines += ["## Частота тіку", "", "500 ворогів, режим гри, RTT 100 мс, втрати 1 %.", "",
                  "| Гц | КБ/с на гравця | Тік, мс (сер.) | Тік p95, мс |", "|---:|---:|---:|---:|"]
        for _, r in t.sort_values("tick").iterrows():
            lines.append(f"| {r.tick} | {fmt(r.kbps_per_client, r.kbps_per_client_ci)} | "
                         f"{fmt(r.tick_mean_ms, r.tick_mean_ms_ci, 2)} | {fmt(r.tick_p95_ms, r.tick_p95_ms_ci, 2)} |")
        lines += ["", "![](t_tick_rate.png)", ""]
    if soak:
        lines += ["## Тривалий прогін (soak)", "",
                  f"1000 ворогів, 4 боти, {soak['minutes']} хв. Тік p95 у першу десяту частину часу — "
                  f"{soak['p95_first_ms']:.2f} мс, в останню — {soak['p95_last_ms']:.2f} мс; найдовший тік — "
                  f"{soak['max_ms']:.1f} мс; пропущених тіків — {soak['ticks_dropped']}.", "", "![](s_soak.png)", ""]
    (REPORT / "RESULTS.md").write_text("\n".join(lines), encoding="utf-8")


def main():
    style()
    REPORT.mkdir(exist_ok=True)
    runs, picture = collect()
    if runs.empty:
        sys.exit(f"Немає результатів у {RESULTS}")
    server_cols = ["kbps_per_client", "snapshot_bytes", "snapshot_packets", "tick_mean_ms", "tick_p95_ms"]
    summary = summarize(runs, ["id", "enemies", "rtt", "jitter", "loss", "tick"], server_cols)
    summary.to_csv(REPORT / "summary-server.csv", index=False, float_format="%.4f")
    b = summary[summary.id.str.startswith("b-")]
    t = summary[summary.id.str.startswith("t-")]
    a = pd.DataFrame()
    if not picture.empty:
        a = summarize(picture, ["id", "rtt", "jitter", "loss", "delay"],
                      ["err_mean_cm", "err_p95_cm", "err_now_mean_cm", "staleness_ms", "underrun_pct"])
        a.to_csv(REPORT / "summary-picture.csv", index=False, float_format="%.4f")
    plot_direction_b(b)
    plot_direction_a(a)
    plot_tick_rate(t)
    soak = plot_soak()
    write_markdown(b, a[a.id.str.startswith("a-")] if not a.empty else a, t, soak)
    print("Звіт:", (REPORT / "RESULTS.md").relative_to(ROOT.parent))


if __name__ == "__main__":
    main()
