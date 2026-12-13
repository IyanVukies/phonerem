"""Aturan prioritas untuk server/MCP — padanan persis desktop/ui/priority.js.

Kedua sisi dites dengan kasus yang sama (shared/priority_cases.json) dan konstanta di
RULES dicek sama dengan versi JS, jadi klasifikasi di PC dan di Claude tidak bisa berbeda.
Data asli tetap 3 tingkat; pengelompokan 2 kategori hanya untuk matrix."""

from datetime import date, datetime
from math import floor

RULES = {
    "URGENT_BUFFER_DAYS": 2,   # mendesak kalau sisa hari <= ini + sisa durasi / jam kerja per hari
    "WORK_HOURS_PER_DAY": 4,
    "WIP_LIMIT_DEFAULT": 3,
}
IMPORTANCE = {1: "Tinggi", 2: "Normal", 3: "Rendah"}   # kolom priority
COMPLEXITY = {1: "Ringan", 2: "Sedang", 3: "Berat"}    # tingkat kesulitan, bukan durasi
IC_TITLES = {"quick": "Quick Wins", "major": "Major Work", "fill": "Fill-ins", "low": "Low Value", "unclassified": "Unclassified"}
EIS_TITLES = {"do": "Kerjakan", "schedule": "Jadwalkan", "minimize": "Minimalkan", "review": "Tinjau ulang",
              "nodeadline": "Belum ada deadline"}


def _jsround(x: float) -> int:
    """Sama dengan Math.round di JS (0.5 dibulatkan ke atas), bukan pembulatan bankir Python."""
    return floor(x + 0.5)


def importance(t: dict) -> int:
    return t.get("priority") or 2


def is_important(t: dict) -> bool:
    return importance(t) != 3


def is_complex(t: dict) -> bool | None:
    c = t.get("complexity")
    return None if not c else c >= 2


def days_left(t: dict, now: datetime) -> int | None:
    if not t.get("due"):
        return None
    return (date.fromisoformat(t["due"]) - now.date()).days


def remaining_min(t: dict, blocks: list[dict], now_ms: int) -> float:
    up = [b for b in blocks if b.get("task_id") == t["id"] and b["end_ts"] * 1000 > now_ms]
    if up:
        return sum((b["end_ts"] * 1000 - max(b["start_ts"] * 1000, now_ms)) / 60e3 for b in up)
    return t.get("estimate_min") or 0


def is_urgent(t: dict, blocks: list[dict], now: datetime) -> bool | None:
    dl = days_left(t, now)
    if dl is None:
        return None
    if dl < 0:
        return True
    need = remaining_min(t, blocks, int(now.timestamp() * 1000)) / 60 / RULES["WORK_HOURS_PER_DAY"]
    return dl <= RULES["URGENT_BUFFER_DAYS"] + need


def ic_quadrant(t: dict) -> str:
    c = is_complex(t)
    if c is None:
        return "unclassified"
    return ("major" if c else "quick") if is_important(t) else ("low" if c else "fill")


def eis_quadrant(t: dict, blocks: list[dict], now: datetime) -> str:
    u = is_urgent(t, blocks, now)
    if u is None:
        return "nodeadline"
    return ("do" if u else "schedule") if is_important(t) else ("minimize" if u else "review")


def due_text(t: dict, blocks: list[dict], now: datetime) -> str:
    dl = days_left(t, now)
    if dl is None:
        return ""
    s = (f"lewat {-dl} hari" if dl < -1 else "lewat 1 hari" if dl == -1 else "hari ini" if dl == 0
         else "besok" if dl == 1 else f"{dl} hari")
    rem = remaining_min(t, blocks, int(now.timestamp() * 1000))
    if dl >= 0 and rem >= 60 and is_urgent(t, blocks, now) and dl > RULES["URGENT_BUFFER_DAYS"]:
        s += f" · sisa {_jsround(rem / 60)} j"
    return s


def _due_key(t: dict) -> int:
    return int(t["due"].replace("-", "")) if t.get("due") else 99999999


def by_importance_then_due(t: dict):
    return (importance(t), _due_key(t))


def by_due(t: dict):
    return (_due_key(t), importance(t))


def progress(tasks: list[dict]) -> dict:
    done = sum(1 for t in tasks if t.get("status") == "done")
    total = len(tasks)
    return {"done": done, "total": total, "pct": _jsround(done * 100 / total) if total else 0}
