#!/usr/bin/env python3
"""Tes ujung-ke-ujung PC: server uvicorn asli + UI statis + Playwright (Tauri ditiru).
   python3 desktop/tests/e2e/run.py [nama...]   gambar: desktop/tests/e2e/out/
   Bagian "lama" memakai server 0.8 asli dari riwayat git (OLD)."""
import datetime as D, json, os, re, shutil, socket, sqlite3, subprocess, sys, tempfile, threading, time, traceback, urllib.error, urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent; ROOT = HERE.parents[2]; OUT = HERE / "out"; OLD = "3fa71c1"
V09 = "c7616eb"; API, WEB, API_OLD = (int(os.environ.get(k, d)) for k, d in (("E2E_API", 8133), ("E2E_WEB", 1433), ("E2E_OLD", 8143)))
B, U = f"http://localhost:{API}", f"http://localhost:{WEB}"
USER, PW = "tegar", "rahasia-panjang-123"
OUT.mkdir(exist_ok=True); TMP = Path(tempfile.mkdtemp(prefix="timeloo-e2e-")); PROCS = []; DIR = TMP  # DIR = folder data server bagian yang sedang jalan
FAIL = []; WIB = D.timezone(D.timedelta(hours=7)); NOW = D.datetime.now(WIB).replace(microsecond=0, second=0); TODAY = NOW.date()
day = lambda n: (TODAY + D.timedelta(days=n)).isoformat()
at = lambda n, h, m=0: D.datetime.combine(TODAY + D.timedelta(days=n), D.time(h, m), WIB).isoformat()


def chk(name, ok, extra=""):
    print(("OK    " if ok else "GAGAL ") + name + (f"  [{extra}]" if not ok and extra != "" else ""), flush=True)
    if not ok: FAIL.append(name)


class Api:
    def __init__(s, base): s.base, s.tok = base, None
    def __call__(s, m, p, b=None):
        r = urllib.request.Request(s.base + p, method=m, data=json.dumps(b).encode() if b is not None else None,
                                   headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + s.tok} if s.tok else {})})
        t = urllib.request.urlopen(r, timeout=10).read(); return json.loads(t) if t else None
    def login(s, dev="uji"): s.tok = s("POST", "/v1/auth/login", {"username": USER, "password": PW, "device": dev})["token"]; return s
    def rows(s, tb): return {r["id"]: r for r in s("GET", "/v1/sync")[tb] if not r["deleted"]}
    def one(s, tb, **kw): return next((r for r in s.rows(tb).values() if all(r.get(k) == v for k, v in kw.items())), None)


def server(folder, port, db):
    env = dict(os.environ, PHONEREM_DB=str(DIR / db), PHONEREM_CORS=U)
    subprocess.run([sys.executable, "-c", f"from app import auth;auth.create_user('{USER}','{PW}')"], cwd=folder, env=env, check=True)
    return start_server(folder, port, env)


def start_server(folder, port, env):
    p = subprocess.Popen([sys.executable, "-m", "uvicorn", "app.main:app", "--port", str(port), "--log-level", "warning"], cwd=folder, env=env); PROCS.append(p)
    for _ in range(60):
        try: urllib.request.urlopen(f"http://localhost:{port}/health", timeout=1); break
        except Exception: time.sleep(.25)
    return p, env


STUB = """window.__ev=[];window.__calls=[];window.__TAURI__={core:{invoke:(c,a)=>{window.__calls.push([c,a]);return Promise.resolve(c==='pomo_state'?{active:false,config:{focus_min:25,break_min:5,long_min:15,every:4}}:c==='toki_size'?SCALE:c==='ring_info'?window.__ring||null:c==='pomo_take_logs'?(window.__logs||[]).splice(0):c==='save_export'?'C:\\\\Users\\\\x\\\\Downloads\\\\timeloo.json':null)}},event:{emit:(n,x)=>window.__ev.push(x),listen:(n,f)=>{(window.__on=window.__on||{})[n]=f}}};"""


class App:
    """Satu 'PC': konteks browser sendiri, sudah masuk."""
    def __init__(s, br, api_port=API, size=(1280, 800), state=None, stub=False, clock=None):
        s.errs, s.port = [], api_port
        s.cx = br.new_context(viewport={"width": size[0], "height": size[1]}, timezone_id="Asia/Jakarta", locale="id-ID", permissions=["clipboard-read", "clipboard-write"])
        s.p = s.page(); s.off = False
        if clock: s.p.clock.install(time=clock)
        if stub: s.p.add_init_script(STUB.replace("SCALE", "1"))
        s.p.goto(U + "/index.html")
        s.p.evaluate("(s)=>{localStorage.clear();localStorage.setItem('pengingat',JSON.stringify(s))}", state or {"schema": 6, "server": f"http://localhost:{api_port}", "token": Api(f"http://localhost:{api_port}").login("PC uji").tok, "user": USER})
        s.p.reload(); s.idle()
    def page(s, w=None, hh=None):
        p = s.cx.new_page(); p.on("pageerror", lambda e: s.errs.append(str(e)))
        p.on("console", lambda m: s.errs.append(m.text) if m.type == "error" and "ERR_FAILED" not in m.text and "status of" not in m.text else None)
        if w: p.set_viewport_size({"width": w, "height": hh})
        return p
    def offline(s, on):
        pat = f"http://localhost:{s.port}/**"
        if on and not s.off: s.cx.route(pat, lambda r: r.abort())
        if not on and s.off: s.cx.unroute(pat)
        s.off = on
    def beat(s): s.p.evaluate("beat()"); s.idle()
    def idle(s, ms=350):
        s.p.wait_for_timeout(ms)
        if not s.off: s.p.wait_for_function("Store.next(S)===null", timeout=8000); s.p.wait_for_timeout(250)
    def shot(s, name): s.p.wait_for_timeout(120); s.p.screenshot(path=str(OUT / f"{name}.png"))
    def shots(s, name):
        """1280x800 dan 1000x700, sekaligus cek tidak ada yang meluber ke samping."""
        for w, hh in ((1280, 800), (1000, 700)):
            s.p.set_viewport_size({"width": w, "height": hh}); s.shot(f"{name}-{w}")
            bad = s.p.evaluate("""()=>{const o=[];for(const e of [document.documentElement,...document.querySelectorAll('.main,.side,.side-panel,.modal,.plan-main,.drawer,.body')])if(e.scrollWidth>e.clientWidth+1)o.push((e.className||e.tagName)+':'+e.scrollWidth+'>'+e.clientWidth);
              const top=document.querySelector('.modal,.drawer')||document,n=[...top.querySelectorAll('.btn.primary')].filter(e=>e.offsetParent).length;if(n>1)o.push('tombol oranye:'+n);return o}""")
            chk(f"tata letak {name} {w}", not bad, bad)
        s.p.set_viewport_size({"width": 1280, "height": 800})
    def nav(s, t): s.p.locator(".nav", has_text=t).click(); s.p.wait_for_timeout(150)
    def loop(s, t): s.p.locator(".side .proj", has_text=t).first.click(); s.p.wait_for_timeout(150)
    def undo(s): s.p.locator("#undo button").click(); s.p.wait_for_timeout(100)
    def S(s, js): return s.p.evaluate(f"()=>{{return {js}}}")
    def end(s, name): chk(f"{name}: tanpa error halaman", not s.errs, s.errs[:3]); s.cx.close()


def seed(a):
    """Contoh di gambar rancangan: Lab TPS."""
    L = {n: a("POST", "/v1/projects", {"name": n, "color": c, "position": i})["id"] for i, (n, c) in enumerate((("Kuliah", "#55803A"), ("Lab", "#D97757"), ("OnG", "#6A9BCC"), ("Tesis", "#8B6CC1")))}
    r = a("POST", "/v1/plans", {"loop_id": L["Lab"], "name": "Lab TPS", "target": day(54), "position": 1, "milestones": [
        {"title": "Desain rak", "target": day(-1)}, {"title": "Prototipe RFID", "target": day(23), "estimate_min": 1200}, {"title": "Integrasi Digital TPS", "target": day(37), "estimate_min": 1440},
        {"title": "Uji coba internal", "target": day(47)}, {"title": "On air dan trial TMMIN", "target": day(54)}]})
    pid, ms = r["plan"]["id"], [m["id"] for m in r["milestones"]]; a("PATCH", f"/v1/milestones/{ms[0]}", {"done": True})
    T = lambda title, **k: a("POST", "/v1/tasks", {"title": title, "kind": "work", **k})["id"]
    a("PATCH", "/v1/tasks/" + T("Tes RC522 dengan tag kartu", milestone_id=ms[1], estimate_min=480), {"status": "done"})
    t1 = T("Tes baca tag di rak", milestone_id=ms[1]); a("POST", "/v1/blocks", {"task_id": t1, "start": at(1, 19), "end": at(1, 21)})
    t2 = T("Program update stok", milestone_id=ms[1], estimate_min=120)
    t3 = T("Tag stiker dari tim", milestone_id=ms[1], waiting_for="Tim Lab TPS", waiting_what="tag stiker 20 lembar", waiting_since=day(-2), chase=day(5))
    pt = a("POST", "/v1/plans", {"loop_id": L["Tesis"], "name": "Proposal tesis", "position": 2})["plan"]["id"]
    fs = a("POST", "/v1/plans", {"loop_id": L["OnG"], "name": "FS Kertosono–Boyolali", "position": 3})["plan"]["id"]
    T("Data suplai", plan_id=fs, waiting_for="klien", waiting_what="data suplai", waiting_since=day(-1), chase=day(5))
    k = T("Rapikan laporan tubes PBS", project_id=L["Kuliah"]); T("Siapkan bahan rapat bulanan TMMIN", project_id=L["Lab"]); T("Rapikan meja workstation", project_id=L["Lab"])
    con = sqlite3.connect(DIR / "t.db"); con.execute("UPDATE plans SET created_at = ? WHERE id = ?", (int((time.time() - 9 * 86400 - 60) * 1000), pt)); con.commit(); con.close()  # dibuat 9 hari lalu: Macet
    return dict(L=L, plan=pid, ms=ms, t1=t1, t2=t2, t3=t3, pt=pt, fs=fs, k=k)


# ------------------------------------------------------------------ bagian tes
def layar(br, a, d):
    """Semua layar Project + jejak utamanya."""
    x = App(br, stub=True); p = x.p
    x.nav("Projects"); body = p.inner_text(".main"); x.shots("projects")
    chk("Projects: kesehatan & langkah", all(s in body for s in ("Perlu dicek", "Macet", "Menunggu data suplai dari klien", "Berikutnya: Tes baca tag di rak, besok 19.00", "Belum ada langkah berikutnya")), body)
    x.loop("Lab"); x.shots("loop"); chk("Loop: project di atas, task lepas di bawah", "Lab TPS" in p.inner_text(".main") and p.locator(".lrow").count() == 2)
    p.locator(".lsec-h .tabs button", has_text="Papan").click(); x.shots("loop-papan"); chk("Loop: papan task lepas", p.locator(".board .card").count() == 2)
    p.locator(".lsec-h .tabs button", has_text="Ringkasan").click(); x.shots("loop-ringkasan"); p.locator(".lsec-h .tabs button", has_text="Daftar").click()
    p.locator(".plan-row", has_text="Lab TPS").click(); x.shots("project"); t = p.inner_text(".plan")
    chk("Project: angka sesuai rancangan", all(s in t for s in ("8 dari 20 jam", "sisa 12 jam", "Cicil 12 jam sisanya", "Kurang ", "54 hari lagi", "Menunggu sejak")), t)
    p.locator(".hchip", has_text="Perlu dicek").click(); x.shots("kesehatan"); chk("alasan kesehatan", "Integrasi Digital TPS kurang " in p.inner_text(".side-panel") and "slot kosong sampai" in p.inner_text(".side-panel"))
    p.click("text=Lihat pilihannya"); x.shots("tidakmuat"); t = p.inner_text(".modal"); chk("tiga jalan keluar", all(s in t for s in ("Mulai lebih awal", "Perpanjang sesi jadi 3 jam", "Mundurkan milestone")), t); p.locator(".modal .opt", has_text="Mundurkan milestone").click(); nb = len(a.rows("blocks")); p.click("text=Pakai pilihan ini"); x.idle(); m3 = a.rows("milestones")[d["ms"][2]]; nn = len(a.rows("blocks")) - nb
    chk("pakai pilihan: sesi terpasang & milestone mundur", nn == 12 and m3["target"] > day(37), (nn, m3["target"])); chk("kekurangan hilang", "kurang" not in p.inner_text(".side-panel"), p.inner_text(".side-panel"))
    while p.locator(".modal").count(): p.keyboard.press("Escape")
    x.undo(); x.idle(); chk("urungkan pilihan: sesi & target kembali", len(a.rows("blocks")) == nb and a.rows("milestones")[d["ms"][2]]["target"] == day(37)); x.S("optionsModal('%s','%s')" % (d["plan"], d["ms"][2]))
    p.click("text=Kurangi jamnya"); x.shot("milestone-ubah"); p.keyboard.press("Escape"); p.evaluate("()=>{document.documentElement.classList.add('framed');document.getElementById('titlebar').hidden=false}"); x.shots("bingkai"); p.evaluate("()=>{document.documentElement.classList.remove('framed');document.getElementById('titlebar').hidden=true}")
    p.locator(".ms-row", has_text="Prototipe RFID").click(); p.click("text=Cicil 12 jam sisanya"); x.shots("cicil"); chk("cicil muat", "Pasang 5 sesi" in p.inner_text(".modal") and "sudah terhitung" in p.inner_text(".modal"), p.inner_text(".modal"))
    nt = len(a.rows("tasks")); chk("cicil belum menyimpan apa pun", len(a.rows("blocks")) == 1)
    p.locator(".modal .btn.primary").click(); x.idle(); n = len(a.rows("blocks")); chk("cicil terpasang di server", n == 6, n); x.undo(); x.idle(); chk("cicil diurungkan sekaligus", len(a.rows("blocks")) == 1 and len(a.rows("tasks")) == nt, (len(a.rows("blocks")), len(a.rows("tasks"))))
    p.locator(".ptask-b", has_text="Program update stok").click(); x.shots("task-panel")
    p.locator(".pills .pill", has_text="Menunggu").click(); p.fill("#wait-who", "Pak Budi"); p.fill("#wait-what", "Akses server"); x.shots("menunggu"); p.locator(".wait-foot .btn.primary").click(); x.idle()
    r = a.rows("tasks")[d["t2"]]; exp = p.evaluate("Plan.addWorkdays(today(),3)"); chk("menunggu tersimpan, tagih +3 hari kerja", (r["waiting_for"], r["chase"], r["waiting_since"]) == ("Pak Budi", exp, day(0)), r)
    p.click("text=Sudah ada"); x.shot("kapan"); p.locator(".modal .btn.primary").click(); x.idle(); r = a.rows("tasks")[d["t2"]]; chk("sudah ada: menunggu kosong, lalu terjadwal", r["chase"] is None and any(b["task_id"] == d["t2"] for b in a.rows("blocks").values()))
    # Selesai -> Berikutnya apa?
    for b in [b for b in a.rows("blocks").values() if b["task_id"] == d["t2"]]: a("DELETE", "/v1/blocks/" + b["id"])
    a("POST", "/v1/tasks", {"title": "Pasang pembaca di rak kedua", "kind": "work", "estimate_min": 120, "milestone_id": d["ms"][1]}); x.beat(); p.locator(".side-panel .x").first.click()
    p.locator(".next .btn.primary", has_text="Selesai").click(); p.wait_for_timeout(200); x.shots("berikutnya"); t = p.inner_text(".modal"); chk("berikutnya apa: usulan dari milestone berjalan", "Mantap. Berikutnya apa?" in t and "Program update stok" in t and "Pasang pembaca di rak kedua" in t, t)
    p.locator(".modal .opt", has_text="Pasang pembaca").click(); p.locator(".modal .btn.primary").click(); x.idle(); t = a.one("tasks", title="Pasang pembaca di rak kedua"); chk("langkah dijadwalkan", any(b["task_id"] == t["id"] for b in a.rows("blocks").values()) and "Pasang pembaca" in p.inner_text(".next"))
    # papan & catatan
    p.locator(".head .tabs button", has_text="Papan").click(); x.shots("project-papan"); p.locator(".card", has_text="Program update").click(); x.shot("drawer"); p.keyboard.press("Escape")
    p.locator(".head .tabs button", has_text="Catatan").click()
    p.fill("#note-in", "Rapat bulanan TMMIN selesai"); p.keyboard.press("Enter"); p.fill("#note-in", "Warehouse jadi 1 unit"); p.locator(".dec input").check(); p.locator(".note-box .input:not(#note-in)").fill("lebih murah"); p.locator(".note-box .btn.primary").click(); x.idle()
    p.locator(".note", has_text="Warehouse jadi 1").hover(); p.locator(".note", has_text="Warehouse jadi 1").locator("text=Ganti").click(); p.fill("#note-in", "Warehouse jadi 2 unit, suplai langsung ke workstation"); p.locator(".note-box .input:not(#note-in)").fill("lebih ramping untuk GAME 7"); p.locator(".note-box .btn.primary").click()
    p.fill("#note-in", "Repo Digital TPS https://github.com/x/y"); p.keyboard.press("Enter"); p.wait_for_timeout(200); p.click("text=Tambah link"); p.fill("#ln-url", "D:\\Lab TPS"); p.locator(".modal .btn.primary").click(); x.idle(); x.shots("catatan")
    ns = a.rows("notes").values(); o = next(n for n in ns if n["body"].startswith("Warehouse jadi 1")); chk("keputusan lama ditautkan ke yang baru", o["superseded_by"] and a.rows("notes")[o["superseded_by"]]["body"].startswith("Warehouse jadi 2")); chk("link dikenali", sorted(n["url"] for n in ns if n["kind"] == "link") == ["D:\\Lab TPS", "https://github.com/x/y"])
    p.locator(".link-b", has_text="Repo Digital").click(); p.locator(".link-b", has_text="laptop").click(); p.wait_for_timeout(200); c = [k for k in x.S("__calls") if k[0] == "open_link"]; chk("link web ke browser, folder hanya disalin", c == [["open_link", {"url": "https://github.com/x/y"}]] and p.evaluate("navigator.clipboard.readText()") == "D:\\Lab TPS", c)
    p.locator(".link-row", has_text="Repo").hover(); p.locator(".link-row", has_text="Repo").locator(".x").click(); x.idle(); x.undo(); x.idle(); chk("hapus link lalu urungkan", a.one("notes", url="https://github.com/x/y") is not None)
    # milestone mundur -> tawarkan geser
    p.locator(".head .tabs button", has_text="Rencana").click(); p.evaluate("(id)=>{const pl=S.plans[UI.plan];msModal(pl,S.milestones[id])}", d["ms"][2]); p.locator(".modal .pick-btn").click(); (day(37)[:7] != day(38)[:7]) and p.locator(".pop [aria-label='Bulan berikutnya']").click(); p.locator(".pop .day-c").nth(-1).click(); p.locator(".modal .btn.primary").click(); p.wait_for_timeout(200); x.shot("geser-milestone")
    chk("tawaran geser", "Geser milestone sesudahnya juga?" in p.inner_text(".modal")); p.click("text=Geser juga"); x.idle(); m = a.rows("milestones"); sh = (D.date.fromisoformat(m[d["ms"][2]]["target"]) - TODAY).days - 37; chk("milestone sesudahnya ikut, target project tetap", m[d["ms"][3]]["target"] == day(47 + sh) and a.rows("plans")[d["plan"]]["target"] == day(54), sh)
    x.end("layar")


def milestone_selesai(br, a, d):
    pl = a("POST", "/v1/plans", {"loop_id": d["L"]["Kuliah"], "name": "Tubes", "milestones": [{"title": "Bab 1"}, {"title": "Bab 2"}], "first_task": {"title": "Tulis bab 1"}})
    x = App(br); p = x.p; p.evaluate("(id)=>openPlan(id)", pl["plan"]["id"]); p.wait_for_timeout(100); p.locator(".ptask .circ").first.click(); p.wait_for_timeout(200); x.shot("milestone-selesai"); chk("tanya milestone selesai", "Milestone selesai?" in p.inner_text(".modal"))
    p.click("text=Ya, selesai"); p.wait_for_timeout(200); chk("lalu berikutnya apa", "Berikutnya apa?" in p.inner_text(".modal")); p.fill("#next-new", "Tulis bab 2"); p.locator(".modal .btn.primary").click(); x.idle(); t = a.one("tasks", title="Tulis bab 2"); chk("langkah baru masuk milestone berikutnya", t and t["milestone_id"] == pl["milestones"][1]["id"] and t["kind"] == "work")
    x.loop("Kuliah"); p.locator(".lrow", has_text="Rapikan laporan").locator(".btn").click(); p.wait_for_timeout(200); chk("task lepas tidak pernah ditanya", p.locator(".modal").count() == 0); x.undo(); x.idle(); chk("urungkan selesai", a.rows("tasks")[d["k"]]["status"] == "todo")
    x.end("milestone")


def buat(br, a, d):
    x = App(br); p = x.p; x.nav("Projects"); p.click("text=+ Project"); p.locator(".modal .btn.primary").click(); chk("nama wajib", "Isi nama" in p.inner_text("#toast")); p.fill("#np-name", "Sidang proposal"); p.locator(".modal .pill", has_text="Tesis").click()
    p.locator(".np-top .pick-btn").click(); p.locator(".cal-h .x").nth(1).click(); p.locator(".pop .day-c", has_text=re.compile("^20$")).click(); ins = p.locator(".np-row input"); ins.nth(0).fill("Draf"); ins.nth(1).fill("Revisi"); ins.nth(2).fill("Sidang"); p.click("text=+ Tambah baris"); p.fill("#np-first", "Ringkas 2 paper HAR"); x.shots("project-baru")
    p.locator(".modal .btn.primary").click(); x.idle(); pl = a.one("plans", name="Sidang proposal"); ms = sorted((m for m in a.rows("milestones").values() if m["plan_id"] == pl["id"]), key=lambda m: m["position"]); exp = p.evaluate("([t])=>Plan.spread(today(),t,3)", [pl["target"]]); chk("tanggal milestone dibagi rata", [m["target"] for m in ms] == exp, (ms, exp))
    t = a.one("tasks", title="Ringkas 2 paper HAR"); chk("langkah pertama terjadwal", t["milestone_id"] == ms[0]["id"] and any(b["task_id"] == t["id"] for b in a.rows("blocks").values())); x.shot("project-dibuat")
    x.undo(); x.idle(); chk("urungkan buat project", a.one("plans", name="Sidang proposal") is None and a.one("tasks", title="Ringkas 2 paper HAR") is None)
    # hapus project (keep) lalu urungkan, lalu lewat Tempat sampah
    n = len(a.rows("milestones")); x.nav("Projects"); p.locator(".plan-row", has_text="Lab TPS").click(); p.locator(".head-s .linkbtn").click(); x.shot("project-ubah"); p.click("text=Hapus…"); x.shot("project-hapus"); p.locator(".modal .btn.danger").click(); x.idle(); chk("hapus project simpan task", a.rows("tasks")[d["t1"]]["plan_id"] is None and d["plan"] not in a.rows("plans")); x.shot("undo-toast"); x.undo(); x.idle()
    chk("urungkan memulihkan project, milestone, dan tautan", a.rows("tasks")[d["t1"]]["plan_id"] == d["plan"] and len(a.rows("milestones")) == n)
    x.loop("Kuliah"); p.locator(".lrow,.card", has_text="Rapikan laporan").click(); p.click("text=Hapus task"); x.idle(); x.nav("Settings"); p.wait_for_timeout(500); x.shots("settings"); p.locator(".srow", has_text="Tempat sampah").locator(".btn").click(); p.wait_for_timeout(700); x.shots("sampah"); p.locator(".trow", has_text="Rapikan laporan").locator(".btn").click(); x.idle(700); chk("pulihkan dari Tempat sampah", d["k"] in a.rows("tasks"))
    # sesi yang dihapus sendiri tidak bisa pulih sebelum task-nya; pesan server ditampilkan
    b = a("POST", "/v1/blocks", {"task_id": d["k"], "start": at(3, 9), "end": at(3, 10)})["id"]; a("DELETE", f"/v1/blocks/{b}?batch=satu"); a("DELETE", f"/v1/tasks/{d['k']}?batch=dua"); x.beat(); p.evaluate("()=>{UI.trash=null;render(true)}"); p.wait_for_timeout(600); p.locator(".trow", has_text="Sesi").first.locator(".btn").click(); p.wait_for_timeout(300); chk("409 pulihkan induk dulu", "Pulihkan task" in p.inner_text("#toast"), p.inner_text("#toast"))
    lp = d["L"]["Tesis"]; a("DELETE", f"/v1/projects/{lp}?tasks=keep"); x.beat(); x.nav("Projects"); chk("Loop dihapus (simpan): Project tetap tampil", "Proposal tesis" in p.inner_text(".main"))
    x.end("buat")


def konflik(br, a, d):
    x = App(br); p = x.p; x.offline(True); p.evaluate("(id)=>{write(patchTask(S.tasks[id],{title:'Judul dari PC'}))}", d["k"]); hp = Api(B).login("HP"); hp("PATCH", "/v1/tasks/" + d["k"], {"title": "Judul dari HP"}); x.offline(False); x.beat()
    chk("terakhir menang", a.rows("tasks")[d["k"]]["title"] == "Judul dari PC"); c = a("GET", "/v1/conflicts"); chk("versi lain tersimpan", len(c) == 1 and c[0]["fields"] == {"title": "Judul dari HP"}, c)
    p.evaluate("()=>{UI.view='trash';UI.trash=null;render(true)}"); p.wait_for_timeout(700); x.shot("versi-lain"); p.locator(".trow", has_text="Versi HP").locator(".btn").click(); x.idle(700); chk("pulihkan versi lain", a.rows("tasks")[d["k"]]["title"] == "Judul dari HP" and x.S(f"S.tasks['{d['k']}'].title") == "Judul dari HP")
    p.evaluate("(id)=>{write(patchTask(S.tasks[id],{title:'A'}));write(patchTask(S.tasks[id],{title:'B'}))}", d["k"]); x.idle(); p.evaluate("(id)=>{write(patchTask(S.tasks[id],{title:'Rapikan laporan tubes PBS'}))}", d["k"]); x.idle(); chk("perubahan beruntun sendiri bukan konflik", a("GET", "/v1/conflicts") == [])
    x.end("konflik")


def offline(br, a, d):
    b = a("POST", "/v1/blocks", {"task_id": d["k"], "start": (NOW - D.timedelta(minutes=5)).isoformat(), "end": (NOW + D.timedelta(minutes=55)).isoformat()}); x = App(br, stub=True); p = x.p; n0 = len(a.rows("tasks"))
    x.offline(True); x.nav("Today"); p.wait_for_timeout(400); chk("pita offline tanpa perubahan", "Tanpa internet." in p.inner_text(".net"))
    x.loop("Kuliah"); p.fill("#quick-todo", "Dibuat offline"); p.keyboard.press("Enter"); p.wait_for_timeout(200); p.locator(".lrow,.card", has_text="Dibuat offline").first.click(); p.fill(".title-in", "Dibuat offline, diubah"); p.keyboard.press("Tab"); p.fill("#sub-add", "sub satu"); p.keyboard.press("Enter"); p.wait_for_timeout(100); p.locator(".drawer .btn", has_text="Jadwalkan").click(); p.wait_for_timeout(150); p.locator(".drawer .seg3 button", has_text="Kerja").click(); p.keyboard.press("Escape")
    p.evaluate("(id)=>write(W('PATCH','/v1/blocks/'+id,{end:iso(new Date(S.blocks[id].end_ts*1000+18e5))},'x'))", b["id"]); chk("panjang sesi -> durasi (lokal)", x.S(f"S.tasks['{d['k']}'].estimate_min") == 90)
    x.nav("Today"); x.shots("offline"); t = p.inner_text(".body"); chk("pita & penanda", re.search(r"Tanpa internet\. \d+ perubahan menunggu", t) and "Belum terkirim" in t, t); chk("server belum berubah", len(a.rows("tasks")) == n0)
    al = [c for c in x.S("__calls") if c[0] == "set_alarms"][-1][1]["alarms"]; chk("alarm offline ikut jadwal baru", any(k["title"] == "Dibuat offline, diubah" for k in al) and any(k["key"].startswith("blk:" + b["id"]) for k in al), al)
    q = x.S("Store.unsent(S).length"); p.reload(); p.wait_for_timeout(500); chk("muat ulang saat offline: antrean & data utuh", x.S("Store.unsent(S).length") == q and x.S("Object.values(S.tasks).some(t=>t.title==='Dibuat offline, diubah')"), q)
    # hapus offline + urungkan offline; hapus task yang belum pernah terkirim
    p.evaluate("(id)=>undoToast('x',write(W('DELETE','/v1/tasks/'+id)))", d["t2"]); p.locator("#undo button").click(); chk("urungkan hapus saat offline", x.S(f"!!S.tasks['{d['t2']}']")); 
    # sementara itu HP mengubah kolom lain task yang sama
    Api(B).login("HP")("PATCH", "/v1/tasks/" + d["k"], {"notes": "catatan dari HP"}); x.offline(False); x.beat(); x.idle()
    r = a.one("tasks", title="Dibuat offline, diubah"); chk("tersambung: task, subtask, sesi terkirim sekali", r and r["kind"] == "work" and len([t for t in a.rows("tasks").values() if t["title"].startswith("Dibuat offline")]) == 1 and len([s for s in a.rows("subtasks").values() if s["task_id"] == r["id"]]) == 1 and len([s for s in a.rows("blocks").values() if s["task_id"] == r["id"]]) == 1, r)
    k = a.rows("tasks")[d["k"]]; chk("gabungan perubahan dua perangkat", k["estimate_min"] == 90 and k["notes"] == "catatan dari HP" and x.S(f"S.tasks['{d['k']}'].notes") == "catatan dari HP"); chk("pita hilang, antrean kosong", p.locator(".net").count() == 0 and x.S("S.q.length") == 0 and x.S("Object.keys(S.base).length") == 0)
    # balasan hilang di jalan: server sudah menerima, klien tidak tahu
    seen = {"n": 0}
    def lose(rt):
        if rt.request.method == "POST" and seen["n"] == 0: seen["n"] = 1; rt.fetch(); rt.abort()
        else: rt.continue_()
    x.cx.route(f"{B}/v1/tasks", lose); p.evaluate("write(newTask('Balasan hilang',{}))"); p.wait_for_timeout(500); chk("balasan hilang: masih di antrean", x.S("Store.unsent(S).length") == 1); x.beat(); x.cx.unroute(f"{B}/v1/tasks"); chk("kirim ulang tidak dobel", len([t for t in a.rows("tasks").values() if t["title"] == "Balasan hilang"]) == 1)
    # 4xx membuang op dan memberi tahu, sisanya tetap terkirim
    g = a("POST", "/v1/tasks", {"title": "Dihapus di HP"})["id"]; x.beat(); x.offline(True); p.evaluate("(id)=>{write(patchTask(S.tasks[id],{title:'Telat'}));write(newTask('Sesudahnya',{}))}", g); a("DELETE", "/v1/tasks/" + g); x.offline(False); x.beat(); chk("4xx dibuang + diberi tahu", "ditolak server" in p.inner_text("#toast") and x.S("S.q.length") == 0 and not x.S(f"!!S.tasks['{g}']"), p.inner_text("#toast")); chk("op sesudahnya tetap terkirim", a.one("tasks", title="Sesudahnya") is not None)
    # token habis: antrean menunggu masuk lagi
    x.offline(True); p.evaluate("write(newTask('Menunggu masuk',{}))"); p.wait_for_timeout(300); p.evaluate("S.token='salah';save()"); x.offline(False); p.evaluate("beat()"); p.wait_for_timeout(700); chk("401: layar masuk, antrean tetap", p.locator(".login").count() == 1 and x.S("Store.unsent(S).length") == 1); x.shot("login"); chk("401: alarm tetap", len([c for c in x.S("__calls") if c[0] == "set_alarms"][-1][1]["alarms"]) > 0)
    p.fill(".login input[type=password]", PW); p.locator(".login .btn.primary").click(); p.wait_for_timeout(900); x.idle(); chk("masuk lagi: antrean terkirim", a.one("tasks", title="Menunggu masuk") is not None)
    # penyimpanan penuh
    p.evaluate("""()=>{const r=Storage.prototype.setItem;window.__cap=30000;Storage.prototype.setItem=function(k,v){if(k==='pengingat'&&v.length>window.__cap)throw new DOMException('penuh','QuotaExceededError');return r.call(this,k,v)};window.__cap=JSON.stringify(S).length-2000}"""); x.offline(True); p.evaluate("write(newTask('Saat penuh',{}))"); chk("penyimpanan penuh: antrean tetap tersimpan", "Saat penuh" in x.S("localStorage.getItem('pengingat.q')") and not x.S("UI.full")); p.reload(); p.wait_for_timeout(400); chk("penuh lalu muat ulang", x.S("Store.unsent(S).length") == 1 and x.S("!!S.token")); x.offline(False); x.beat(); chk("penuh: akhirnya terkirim & data lengkap lagi", a.one("tasks", title="Saat penuh") is not None and x.S("Object.keys(S.tasks).length") == len(a.rows("tasks")))
    p.evaluate("()=>{const r=Storage.prototype.setItem;Storage.prototype.setItem=()=>{throw new DOMException('penuh','QuotaExceededError')}}"); x.offline(True); p.evaluate("write(newTask('Tidak muat',{}))"); p.wait_for_timeout(200); chk("antrean pun tidak muat: diberi tahu", "Penyimpanan PC penuh" in p.inner_text(".net")); x.offline(False); x.beat()
    x.end("offline")


def pulih(br, a, d):
    """Server dipulihkan dari cadangan (epoch baru, rev bisa sama besar): salinan lokal diganti, antrean selamat."""
    x = App(br); p = x.p; con = sqlite3.connect(DIR / "t.db"); bak = sqlite3.connect(DIR / "cadangan.db"); con.backup(bak); bak.close(); con.close()
    a("POST", "/v1/tasks", {"title": "Hilang karena pemulihan"}); x.beat(); chk("terlihat sebelum dipulihkan", x.S("Object.values(S.tasks).some(t=>t.title.startsWith('Hilang'))"))
    x.offline(True); p.evaluate("(id)=>{write(newTask('Dari antrean',{}));write(patchTask(S.tasks[id],{title:'Diubah offline'}))}", d["k"]); x.srv[0].kill(); x.srv[0].wait()
    for s in ("-wal", "-shm"): (DIR / f"t.db{s}").unlink(missing_ok=True)
    shutil.copy(DIR / "cadangan.db", DIR / "t.db"); con = sqlite3.connect(DIR / "t.db"); con.execute("UPDATE meta SET value='epoch-baru' WHERE key='epoch'"); con.commit(); con.close()
    x.srv[0] = start_server(ROOT / "server", API, x.srv[1])[0]
    for i in range(3): a("POST", "/v1/hydration", {"ts": 1000 + i, "sips": 1, "ml_per_sip": 20})  # rev kembali setinggi rev lokal
    x.offline(False); x.beat(); x.idle(); ti = {t["title"] for t in a.rows("tasks").values()}; lo = set(x.S("Object.values(S.tasks).map(t=>t.title)"))
    chk("antrean terkirim ke server yang dipulihkan", {"Dari antrean", "Diubah offline"} <= ti); chk("salinan lokal = server", lo == ti, lo ^ ti); x.end("pulih")


def ketahanan(br, a, d):
    """Kasus dari tinjauan ulang: antrean tidak boleh hilang atau macet, alarm tetap maju, keyboard tetap di dialog."""
    x = App(br); p = x.p
    # jawaban 4xx dari proxy/portal wifi (bukan JSON server) tidak membuang antrean
    x.cx.route(f"{B}/**", lambda r: r.fulfill(status=403, content_type="text/html", body="<h1>Forbidden</h1>", headers={"access-control-allow-origin": "*"})); p.evaluate("write([newTask('Lewat portal',{}),newTask('Lewat portal 2',{})])"); p.wait_for_timeout(500); chk("4xx dari proxy: antrean tetap", x.S("Store.unsent(S).length") == 2); x.cx.unroute(f"{B}/**"); x.beat(); chk("sesudahnya terkirim", a.one("tasks", title="Lewat portal 2") is not None)
    # emoji terpotong tidak memacetkan antrean (server 500)
    p.evaluate("write([newTask('Rusak \\ud83d',{}),newTask('Sesudah rusak',{})])"); p.wait_for_timeout(900); chk("emoji terpotong tidak memacetkan antrean", a.one("tasks", title="Sesudah rusak") is not None and x.S("S.q.length") == 0)
    # teks panjang
    x.loop("Kuliah"); p.fill("#quick-todo", "x" * 350); p.keyboard.press("Enter"); x.idle(); chk("judul panjang tetap tersimpan", any(len(t["title"]) == 300 for t in a.rows("tasks").values()))
    p.evaluate("(id)=>{openPlan(id);UI.tab='notes';render(true)}", d["plan"]); p.fill("#note-in", "y" * 10050); p.keyboard.press("Enter"); chk("catatan terlalu panjang tidak hilang", len(p.input_value("#note-in")) == 10050 and "terlalu panjang" in p.inner_text("#toast")); p.fill("#note-in", "")
    # tanggal sesi yang sudah dipilih tidak kembali ke hari ini saat sync, juga saat kalendernya sedang terbuka
    p.evaluate("(id)=>{UI.view='loop';UI.open=id;render(true)}", d["k"]); b = p.locator(".drawer button[aria-label='Tanggal sesi']"); b.scroll_into_view_if_needed(); p.wait_for_timeout(200); was = b.inner_text(); b.click(); x.beat(); p.locator(".pop .chip-btn", has_text="+1 minggu").click(); got = b.inner_text(); x.beat(); p.wait_for_timeout(1600); x.beat(); chk("tanggal pilihan bertahan", was != got == b.inner_text(), (was, got, b.inner_text())); p.keyboard.press("Escape")
    # balasan hilang lalu Urungkan
    st = {"n": 0}
    def lose(r):
        if st["n"] == 0 and r.request.method == "DELETE": st["n"] = 1; r.fetch(); r.abort()
        elif st["n"] == 1: r.abort()
        else: r.continue_()
    x.cx.route(f"{B}/v1/**", lose); p.evaluate("(id)=>undoToast('x',write(W('DELETE','/v1/tasks/'+id)))", d["k"]); p.wait_for_timeout(500); x.undo(); st["n"] = 2; x.beat(); x.beat(); x.cx.unroute(f"{B}/v1/**"); chk("urungkan hapus walau balasannya hilang", d["k"] in a.rows("tasks") and x.S(f"!!S.tasks['{d['k']}']"))
    # semua jam mulai 22.00: tidak ada slot, membuat project tetap beres
    p.evaluate("write([W('PUT','/v1/prefs/cicil.weekday_start',{value:1320},'x'),W('PUT','/v1/prefs/cicil.weekend_start',{value:1320},'x')])"); x.idle(); x.nav("Projects"); p.click("text=+ Project"); p.fill("#np-name", "Malam"); p.locator(".modal .pill", has_text="Lab").click(); p.fill("#np-first", "langkah malam"); p.locator(".modal .btn.primary").click(); x.idle(); chk("project tanpa slot kosong", a.one("tasks", title="langkah malam") is not None and "belum dapat jam" in p.inner_text("#undo"))
    lum = lambda c: sum(w * (v / 12.92 if v <= .03928 else ((v + .055) / 1.055) ** 2.4) for w, v in zip((.2126, .7152, .0722), (int(c[i:i + 2], 16) / 255 for i in (1, 3, 5)))); css = (ROOT / "desktop/ui/style.css").read_text(); col = lambda n: re.search(rf"--{n}: (#\w{{6}})", css)[1]
    chk("kontras teks redup minimal 4,5", all((lum(col(g)) + .05) / (lum(col("muted")) + .05) >= 4.5 for g in ("bg", "side", "card", "soft")))
    # keyboard di dialog
    inside = lambda: p.evaluate("!!document.activeElement.closest('.modal')"); p.locator(".head-s .linkbtn").click(); p.click("text=Hapus…"); ok = [inside()]; p.locator(".modal input[type=radio]").first.focus(); p.keyboard.press("ArrowDown"); ok.append(inside() and p.evaluate("document.activeElement.type") == "radio"); p.locator(".modal .btn").last.focus(); x.beat(); ok.append(inside() and "danger" in p.evaluate("document.activeElement.className"))
    for _ in range(6): p.keyboard.press("Tab"); ok.append(inside())
    p.keyboard.press("Shift+Tab"); ok.append(inside()); chk("fokus keyboard tetap di dialog", all(ok), ok); p.keyboard.press("Escape")
    x.loop("Lab"); p.locator(".lsec-h .tabs button", has_text="Daftar").click(); p.locator(".lrow").first.focus(); p.keyboard.press("Enter"); chk("baris task dibuka dengan Enter", p.locator(".drawer").count() == 1); p.keyboard.press("Escape")
    # alarm: offline berhari-hari, sesi 4 hari lagi tetap didaftarkan ke Windows
    b4 = a("POST", "/v1/blocks", {"task_id": d["k"], "start": at(4, 9), "end": at(4, 10)})["id"]; y = App(br, stub=True, clock=NOW); y.offline(True); y.p.clock.pause_at(D.datetime.combine(TODAY + D.timedelta(days=3), D.time(20), WIB)); y.p.clock.run_for(120_000); y.p.wait_for_timeout(300)
    chk("alarm tetap maju saat offline berhari-hari", any(k["key"].startswith("blk:" + b4) for k in [c for c in y.S("__calls") if c[0] == "set_alarms"][-1][1]["alarms"])); y.end("ketahanan alarm")
    # jawaban 503 yang isinya tidak pernah selesai: antrean mencoba lagi, bukan macet
    s = socket.create_server(("127.0.0.1", 0)); n, keep = [], []
    def gantung():
        while True:
            try: c, _ = s.accept()
            except OSError: return
            r = c.recv(65536); head = b"Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\n"
            if r.startswith(b"OPTIONS"): c.sendall(b"HTTP/1.1 200 OK\r\n" + head + b"Content-Length: 0\r\nConnection: close\r\n\r\n"); c.close()
            else: n.append(1); keep.append(c); c.sendall(b"HTTP/1.1 503 X\r\n" + head + b"Content-Length: 99\r\n\r\n{")
    threading.Thread(target=gantung, daemon=True).start(); cx = br.new_context(); q = cx.new_page(); q.clock.install(); q.goto(U + "/index.html"); q.evaluate("(s)=>{localStorage.clear();localStorage.setItem('pengingat',JSON.stringify(s))}", {"schema": 6, "server": f"http://127.0.0.1:{s.getsockname()[1]}", "token": "t", "user": USER, "rev": 1}); q.reload(); q.wait_for_timeout(300)
    n0 = len(n)
    for _ in range(3): q.clock.run_for(60_000); q.wait_for_timeout(200)
    chk("jawaban menggantung tidak memacetkan sync", len(n) > n0, (n0, len(n))); cx.close(); s.close()
    x.end("ketahanan")


def tagih(br, a, d):
    a("PATCH", "/v1/tasks/" + d["t3"], {"chase": day(0), "chase_count": 0}); w = a("POST", "/v1/tasks", {"title": "Telat tapi menunggu", "due": day(-3), "chase": day(9), "project_id": d["L"]["Kuliah"]})["id"]; bl = a("POST", "/v1/blocks", {"task_id": w, "start": at(-1, 9), "end": at(-1, 10)})["id"]
    x = App(br); p = x.p; x.nav("Today"); x.shots("tagih"); t = p.inner_text(".main"); chk("kartu tagih", "Tag stiker 20 lembar sudah ada?" in t and "Menunggu Tim Lab TPS sejak" in t, t); chk("task menunggu tidak telat & tidak basi", "Telat tapi menunggu" not in t)
    x.loop("Kuliah"); p.locator(".lsec-h .tabs button", has_text="Ringkasan").click(); chk("menunggu tidak masuk prioritas", "Telat tapi menunggu" not in p.inner_text(".sum-wrap")); p.locator(".lsec-h .tabs button", has_text="Papan").click(); chk("menunggu tetap terlihat di papan", "Telat tapi menunggu" in p.inner_text(".waits")); x.shot("papan-menunggu")
    for name, size in (("pet", (210, 240)), ("widget", (300, 276))):
        q = x.page(*size); q.add_init_script(STUB.replace("SCALE", "1")); q.goto(f"{U}/{name}.html"); q.wait_for_timeout(900); q.evaluate("document.body.style.background='#D8E4EA'"); q.screenshot(path=str(OUT / f"tagih-{name}.png")); tx = q.inner_text("body"); chk(f"{name} menagih", "sudah ada?" in tx and "Tagih" in tx, tx)
        q.locator("button", has_text=re.compile("^Tagih$")).click(); q.locator("button", has_text=re.compile("^Sudah$")).click(); chk(f"{name} mengirim aksi", q.evaluate("__ev") == ["voice:hello", "chase:" + d["t3"], "got:" + d["t3"]], q.evaluate("__ev"))
        if name == "pet": q.locator("button", has_text="Nanti").click(); q.wait_for_timeout(300); chk("Nanti 3 jam: Toki diam", "sudah ada?" not in q.inner_text("#bubble")); p.evaluate("Stale.unlater('chase:%s')" % d["t3"])
        q.close()
    p.evaluate("dailyAction('chase:%s')" % d["t3"]); p.wait_for_timeout(200); chk("Tagih dari Toki membuka pesannya", p.evaluate("document.activeElement.id") == "msg-" + d["t3"]); p.keyboard.press("End"); p.keyboard.type(" Makasih!"); p.click("text=Salin pesan"); x.idle(); r = a.rows("tasks")[d["t3"]]
    chk("pesan (diedit) tersalin", p.evaluate("navigator.clipboard.readText()").endswith("sudah ada kabar belum ya? Makasih!")); chk("tagih lagi +3 hari kerja, hitungan +1", r["chase"] == p.evaluate("Plan.addWorkdays(today(),3)") and r["chase_count"] == 1, r)
    a("PATCH", "/v1/tasks/" + d["t3"], {"chase_count": 2}); x.beat(); p.evaluate("(id)=>openPlan(id,null,'health')", d["plan"]); chk("2x ditagih = perlu dicek", "Sudah ditagih 2 kali" in p.inner_text(".side-panel"))
    a("DELETE", "/v1/tasks/" + w); x.end("tagih")


def tinjau(br, a, d):
    sun = TODAY + D.timedelta(days=(6 - TODAY.weekday()) % 7 or 7)
    x = App(br, clock=D.datetime.combine(sun, D.time(18, 30), WIB)); p = x.p; x.nav("Today"); x.shots("today-tinjauan"); chk("kartu tinjauan Minggu 18.00", "Tinjauan minggu ini" in p.inner_text(".main")); p.locator(".btn", has_text=re.compile("^Mulai$")).click(); ids = x.S("UI.review.ids.length"); chk("hanya macet/perlu dicek", ids == 2, ids); p.locator(".rv-foot .btn", has_text="Lanjut").click()
    for i in range(ids):
        t = p.inner_text(".review")
        if "Proposal tesis" in t: x.shots("tinjau"); chk("macet dijelaskan", "tanpa langkah berikutnya" in t and "FS Kertosono–Boyolali sedang menunggu" in t, t); p.locator(".rv-foot .btn", has_text="Jeda dulu").click()
        else: x.shot("tinjau-cek"); p.locator(".rv-foot .btn.ghost").click()
        p.wait_for_timeout(150)
    chk("jeda sampai awal bulan depan", x.S("S.plans['%s'].paused_until" % d["pt"]) == ((sun.replace(day=1) + D.timedelta(days=32)).replace(day=1)).isoformat()); p.click("text=Kembali ke Today"); chk("kartu hilang setelah ditinjau", "Tinjauan minggu ini" not in p.inner_text(".main")); x.end("tinjau")


def cadangan(br, a, d):
    now = int(time.time()); (DIR / "backup-status.json").write_text(json.dumps({"last_local": now - 7200, "last_offsite": now - 7000, "last_restore_test": now - 3 * 86400, "restore_ok": True, "offsite_configured": True, "error": None}))
    x = App(br, stub=True); p = x.p; x.nav("Settings"); p.wait_for_timeout(500); p.locator(".sgroup", has_text="Data dan cadangan").scroll_into_view_if_needed(); x.shot("cadangan"); t = p.locator(".sgroup", has_text="Data dan cadangan").inner_text(); chk("status cadangan", t.count("Aman") == 2 and "tersimpan di VPS dan di luar VPS" in t and "aplikasi HP" in t, t)
    st = json.loads((DIR / "backup-status.json").read_text()); (DIR / "backup-status.json").write_text(json.dumps({**st, "restore_ok": False, "error": "Google Drive tidak terjangkau"})); p.evaluate("loadBackup()"); p.wait_for_timeout(300); t = p.locator(".sgroup", has_text="Data dan cadangan").inner_text(); chk("uji pulih gagal & peringatan luar VPS", "Uji terakhir gagal, terakhir berhasil" in t and "Google Drive tidak terjangkau" in t and "Aman" not in t, t)
    p.click("text=Cadangkan sekarang"); p.wait_for_timeout(300); chk("permintaan cadangan sampai", (DIR / "backup-request").exists()); p.click("text=Unduh semua data"); p.wait_for_timeout(500); c = [k for k in x.S("__calls") if k[0] == "save_export"]; chk("ekspor lengkap", c and "Lab TPS" in c[0][1]["text"] and len(json.loads(c[0][1]["text"])["tasks"]) > 5)
    p.locator("input[aria-label='hydration.target_ml']").fill("2500"); p.keyboard.press("Tab"); p.locator("input[aria-label='Jam mulai hari kerja']").fill("20:00"); p.keyboard.press("Tab"); x.idle(); pr = a.rows("prefs"); chk("pengaturan tersinkron (PUT lewat override)", pr["hydration.target_ml"]["value"] == "2500" and pr["cicil.weekday_start"]["value"] == "1200", pr)
    x.end("cadangan")


def hari_ini(br, a, d):
    """Today: perlu perhatian (maks 3, digilir), penting belum dijadwalkan, pilih task saat fokus, Ctrl+K."""
    K = d["L"]["Kuliah"]; T = lambda t, **k: a("POST", "/v1/tasks", {"title": t, "project_id": K, **k})["id"]
    a("PATCH", "/v1/tasks/" + d["t3"], {"chase": day(0)}); s1 = T("Kirim draf bab 2"); a("POST", "/v1/blocks", {"task_id": s1, "start": at(-1, 9), "end": at(-1, 10)}); s2 = T("Rapat lab kemarin"); a("POST", "/v1/blocks", {"task_id": s2, "start": at(-2, 9), "end": at(-2, 10)})
    late = T("Revisi bab 3", due=day(-2), estimate_min=60); imp = T("Review paper penelitian", priority=1, estimate_min=60); T("Biasa saja"); dd = T("Isi kuesioner", due=day(0), priority=3)
    a("POST", f"/v1/plans/{d['plan']}/notes", {"body": "Pakai antena luar untuk RFID", "kind": "decision", "reason": "Rak logam"})
    x = App(br, stub=True); p = x.p; x.S(REVIEWED); x.nav("Today"); x.shots("hari-ini"); box = lambda: p.inner_text(".attn")
    t = box(); chk("perhatian: tiga jenis berbeda", p.locator(".attn-row").count() == 3 and all(s in t for s in ("3 dari ", "Kirim draf bab 2", "sudah ada?", "Revisi bab 3", "lewat 2 hari")) and "Rapat lab" not in t, t)
    p.click("text=/^Lihat \\d+ lagi$/"); x.shots("hari-ini-semua"); t = box(); chk("perhatian lengkap: project ikut, tanpa ganda", all(s in t for s in ("Rapat lab kemarin", "Proposal tesis", "tanpa langkah berikutnya", "Lab TPS")) and t.count("Kirim draf") == 1, t); p.click("text=Tampilkan 3 saja")
    t = p.inner_text(".main"); chk("penting belum dijadwalkan", "Penting, belum dijadwalkan" in t and "Review paper penelitian" in t and "Biasa saja" not in t); chk("deadline hari ini tetap ada, Terlambat tidak dobel", "Isi kuesioner" in t and t.count("Revisi bab 3") == 1)
    p.locator(".lrow", has_text="Review paper").locator(".btn").click(); x.shot("hari-ini-jadwalkan"); p.locator(".modal .btn.primary").click(); x.idle(); chk("jadwalkan dari Today", any(b["task_id"] == imp for b in a.rows("blocks").values()) and "Review paper" not in p.inner_text(".main"))
    p.locator(".attn .late .btn", has_text="Jadwalkan").click(); p.locator(".modal .btn.primary").click(); x.idle(); chk("task telat terjadwal: masih perlu perhatian, tanpa tombol Jadwalkan", "dijadwalkan" in box() and p.locator(".attn .late .btn", has_text="Jadwalkan").count() == 0, box())
    p.locator(".attn .ask .btn", has_text="Tagih").click(); chk("Tagih membuka pesannya", p.evaluate("document.activeElement.id") == "msg-" + d["t3"]); x.shots("hari-ini-tagih"); p.click("text=Salin pesan"); x.idle(); chk("selesai menagih: baris hilang", "sudah ada?" not in box())
    p.locator(".attn .stale .btn", has_text="Sudah").first.click(); x.idle(); chk("sudah: selesai di server", a.rows("tasks")[s1]["status"] == "done"); x.undo(); x.idle(); chk("urungkan", a.rows("tasks")[s1]["status"] == "todo")
    # fokus
    starts = lambda: [c[1]["taskId"] for c in x.S("__calls") if c[0] == "pomo_start"]
    p.locator(".pomo-go").click(); x.shots("fokus-pilih"); t = p.inner_text(".modal"); chk("pilihan fokus: hanya Kerja, plus umum", "Tes baca tag di rak" in t and "Fokus umum" in t and "Biasa saja" not in t, t); p.locator(".pick-row", has_text="Tes baca tag").click(); chk("fokus ke task", starts() == [d["t1"]], starts())
    p.locator(".pomo-go").click(); p.locator(".pick-row", has_text="Fokus umum").click(); chk("fokus umum", starts()[-1] is None and len(starts()) == 2)
    a("POST", "/v1/blocks", {"task_id": d["t2"], "start": (NOW - D.timedelta(minutes=5)).isoformat(), "end": (NOW + D.timedelta(minutes=55)).isoformat()}); x.beat(); p.locator(".pomo-go").click(); chk("sesi sedang jalan: langsung mulai tanpa dialog", starts()[-1] == d["t2"] and p.locator(".modal").count() == 0)
    # cari, tanpa internet
    x.offline(True); p.keyboard.press("Control+k"); chk("Ctrl+K: kursor di kotak cari", p.evaluate("document.activeElement.id") == "find"); p.keyboard.type("rfid"); x.shots("cari"); t = p.inner_text(".modal"); chk("cari: milestone & catatan", all(s in t for s in ("MILESTONE", "Prototipe RFID", "CATATAN", "Pakai antena luar")) or all(s in t for s in ("Milestone", "Prototipe RFID", "Catatan", "Pakai antena luar")), t)
    p.locator(".find-row", has_text="antena").click(); chk("cari -> catatan terbuka", p.locator(".note", has_text="antena luar").count() == 1); p.keyboard.press("Control+k"); p.keyboard.type("lab tps"); p.keyboard.press("ArrowDown"); p.keyboard.press("ArrowUp"); p.keyboard.press("Enter"); chk("Enter membuka hasil teratas", "Lab TPS" in p.inner_text("h1") and p.locator(".modal").count() == 0)
    p.keyboard.press("Control+k"); p.keyboard.type("biasa"); p.keyboard.press("Enter"); chk("cari -> task terbuka", x.S("UI.open") is not None); p.keyboard.press("Escape"); p.keyboard.press("Control+k"); p.keyboard.type("zzz"); chk("tidak ketemu", "Tidak ketemu" in p.inner_text(".modal")); p.keyboard.press("Escape"); chk("Esc menutup", p.locator(".modal").count() == 0); x.offline(False); x.end("hari_ini")


REVIEWED = "localStorage.setItem('reviewDone',reviewWeek()||'')"  # Minggu malam dan Senin project pindah ke Tinjauan: jangan tergantung hari


def today_sulit(br, a, d):
    """Cari dan Today di keadaan sulit: Tab, draf, link tanpa nama, Loop arsip, HTML, data yang hilang, tengah malam."""
    K = d["L"]["Kuliah"]; T = lambda t, **k: a("POST", "/v1/tasks", {"title": t, "project_id": K, **k})["id"]
    a("POST", f"/v1/plans/{d['pt']}/notes", {"body": "", "kind": "link", "url": "https://github.com/contoh/tanpa-nama"}); h = T("<img src=x onerror=window.__x=1>", priority=1, due=day(-3))
    x = App(br, stub=True); p = x.p; x.S(REVIEWED); cari = lambda q: (p.keyboard.press("Control+k"), p.keyboard.type(q)); act = lambda: p.evaluate("document.activeElement.id")
    cari("tubes"); s = []
    for k in ("Tab", "Shift+Tab", "Tab"): p.keyboard.press(k); s.append(act())
    p.keyboard.type(" pbs"); chk("cari: Tab tidak keluar dari dialog", s == ["find"] * 3 and p.input_value("#find") == "tubes pbs", s); p.keyboard.press("Escape")
    cari("tanpa-nama"); chk("cari: link tanpa nama tetap terbaca", "contoh/tanpa-nama" in p.inner_text(".find-row"), p.inner_text(".modal")); p.keyboard.press("Escape")
    x.loop("Kuliah"); p.click("#quick-todo"); p.keyboard.type("Ide setengah"); cari("tubes"); p.keyboard.press("Escape"); p.keyboard.type(" jadi"); chk("Ctrl+K tidak menghapus draf task", act() == "quick-todo" and p.input_value("#quick-todo").endswith(" jadi") and "Ide setengah" in p.input_value("#quick-todo"), p.input_value("#quick-todo"))
    cari("lab tps"); p.keyboard.press("Escape"); x.loop("Lab"); chk("draf tidak pindah ke Loop lain", p.input_value("#quick-todo") == "")
    x.nav("Today"); cari("<img"); chk("HTML tampil sebagai teks", x.S("window.__x") is None and p.locator(".find-row img, .attn img").count() == 0 and p.locator(".find-row").count() == 1)
    a("DELETE", "/v1/tasks/" + h); x.beat(); p.keyboard.press("Enter"); x.idle(); chk("task sudah dihapus: dialog tertutup, layar utuh", p.locator(".modal").count() == 0 and "Perlu perhatian" in p.inner_text(".main"))
    a("PATCH", "/v1/projects/" + d["L"]["Lab"], {"archived": True}); a("DELETE", "/v1/projects/" + d["L"]["Tesis"]); x.beat(); t = p.inner_text(".attn"); chk("Loop arsip keluar dari Perlu perhatian, project tanpa Loop tetap ada", "Lab TPS" not in t and "Proposal tesis" in t, t)
    cari("lab"); t = p.inner_text(".modal"); chk("cari: Loop arsip hanya muncul sebagai Loop", "Diarsipkan" in t and p.locator(".find-row").count() == 1, t); x.end("today_sulit")
    sun = TODAY + D.timedelta(days=(6 - TODAY.weekday()) % 7 or 7); T("Tenggat Minggu", due=sun.isoformat(), priority=3); y = App(br, stub=True, clock=D.datetime.combine(sun, D.time(23, 58), WIB)); q = y.p; y.nav("Today"); t = q.inner_text(".main"); chk("Minggu malam: project hanya di Tinjauan", "Tinjauan minggu ini" in t and "Proposal tesis" not in t and "Deadline hari ini" in t, t)
    q.clock.run_for(180_000); q.wait_for_timeout(300); chk("lewat tengah malam: jadi telat", "Tenggat Minggu" in q.inner_text(".attn") and "Deadline hari ini" not in q.inner_text(".main")); q.locator(".next .btn", has_text="Lewati").click(); chk("Tinjauan dilewati: project kembali", "Proposal tesis" in q.inner_text(".attn"), q.inner_text(".attn")); y.end("tengah malam")


def lama_tetap(br, a, d):
    """Fitur lama: sudah?, geser, kalender, prioritas, Daily Life, pomodoro, Toki, dering, Loop."""
    due = day(1); P = a("POST", "/v1/projects", {"name": "Percobaan"})["id"]; t1 = a("POST", "/v1/tasks", {"title": "Ambil data SPBU Coco", "project_id": d["L"]["Kuliah"], "due": due})["id"]; b1 = a("POST", "/v1/blocks", {"task_id": t1, "start": at(-2, 9), "end": at(-2, 10), "ring_lead_min": 80})["id"]
    t2 = a("POST", "/v1/tasks", {"title": "PPT kick-off", "kind": "work"})["id"]; a("POST", "/v1/blocks", {"task_id": t2, "start": at(-1, 9), "end": at(-1, 10)}); t3 = a("POST", "/v1/tasks", {"title": "Coba-coba", "project_id": P})["id"]
    x = App(br, stub=True); p = x.p; x.S(REVIEWED); x.nav("Today"); x.shots("today"); p.click("text=/^Lihat \\d+ lagi$/"); chk("2 kartu sudah?", p.locator(".attn .stale").count() == 2)
    q = x.page(210, 240); q.add_init_script(STUB.replace("SCALE", "1")); q.goto(U + "/pet.html"); q.wait_for_timeout(900); q.locator("#bubble .q button").nth(0).click(); q.locator("#bubble .q button").nth(1).click(); chk("Toki: done & move", q.evaluate("__ev") == ["voice:hello", "done:" + t2, "move:" + t2], q.evaluate("__ev")); q.close()
    w = x.page(300, 276); w.add_init_script(STUB.replace("SCALE", "1")); w.goto(U + "/widget.html"); w.wait_for_timeout(500); chk("widget bertanya", "SUDAH?" in w.inner_text("body")); w.close()
    p.locator(".stale", has_text="SPBU").locator("text=Geser").click(); p.locator(".modal .btn.primary").click(); x.idle(); nb = [b for b in a.rows("blocks").values() if b["task_id"] == t1]; chk("geser pengingat: sesi yang sama", len(nb) == 1 and nb[0]["id"] == b1 and nb[0]["start"][:10] == due and nb[0]["ring_lead_min"] == 80, nb)
    p.locator(".stale", has_text="PPT").locator("text=Geser").click(); p.locator(".modal .btn.primary").click(); x.idle(); chk("geser kerja: sesi baru", len([b for b in a.rows("blocks").values() if b["task_id"] == t2]) == 2 and p.locator(".stale").count() == 0)
    x.nav("Calendar"); x.shots("kalender"); p.fill("#quick-pool", "Dari kalender"); p.keyboard.press("Enter"); x.idle(); t = a.one("tasks", title="Dari kalender"); chk("task dari kalender", t is not None); p.locator("button[aria-label='Minggu berikutnya']").click()
    p.locator(".pool .card", has_text="Dari kalender").drag_to(p.locator(".day").nth(2), target_position={"x": 40, "y": 440}); x.idle(); nb = [b for b in a.rows("blocks").values() if b["task_id"] == t["id"]]; chk("seret ke kalender", len(nb) == 1, nb)
    r = p.locator(".blk", has_text="Dari kalender"); bx = r.bounding_box(); p.mouse.move(bx["x"] + 20, bx["y"] + bx["height"] - 3); p.mouse.down(); p.mouse.move(bx["x"] + 20, bx["y"] + bx["height"] + 43, steps=5); p.mouse.up(); x.idle(); chk("tarik durasi: sesi & task ikut", a.rows("tasks")[t["id"]]["estimate_min"] == 120, a.rows("tasks")[t["id"]]["estimate_min"])
    p.locator(".day").nth(4).dblclick(position={"x": 40, "y": 500}); p.fill("#qs-title", "Rapat baru"); x.shot("quick"); p.locator(".modal .btn.primary").click(); x.idle(); chk("buat dari sel kalender", a.one("tasks", title="Rapat baru") is not None)
    p.keyboard.press("Control+n"); p.wait_for_timeout(150); chk("Ctrl+N", p.evaluate("document.activeElement.id") == "quick-todo"); p.keyboard.type("Cepat"); p.keyboard.press("Enter"); x.idle(); chk("task cepat", a.one("tasks", title="Cepat") is not None); x.shots("semua")
    p.locator(".main").evaluate("e=>e.scrollTo(0,0)"); c = p.locator(".card").first; ti = c.locator(".t").inner_text(); c.drag_to(p.locator(".col").nth(1)); x.idle(); chk("seret di papan", a.one("tasks", title=ti)["status"] == "doing", ti)
    x.nav("Daily"); p.click("text=+1 teguk"); p.click("text=+1 teguk"); p.locator(".act-row .btn", has_text="Urungkan").click(); p.locator(".btn.dark").click(); p.wait_for_timeout(1200); p.locator(".btn.dark").click(); x.idle(); chk("Daily Life", len(a.rows("hydration")) == 1 and all(s["wake_ts"] for s in a.rows("sleep").values()) and len(a.rows("sleep")) == 1, (a.rows("hydration"), a.rows("sleep"))); p.locator("[aria-label='Detail SLEEP']").click(); x.shots("daily"); p.locator(".dl-log .x").first.click(); x.undo(); x.idle(); chk("hapus tidur diurungkan", len(a.rows("sleep")) == 1)
    p.evaluate("(t)=>{window.__logs=[{id:'fx1',task_id:t,start_ts:1000,end_ts:2500,minutes:25},{id:'fx2',task_id:'tidak-ada',start_ts:3000,end_ts:4500,minutes:25}];return flushFocus()}", t2); x.idle(); f = a.rows("focus"); chk("catatan fokus", f["fx1"]["task_id"] == t2 and f["fx2"]["task_id"] is None, f)
    p.evaluate("(t)=>{UI.open=t;render(true)}", t2); p.locator(".pomo-row .btn").click(); chk("mulai fokus dari task", any(c[0] == "pomo_start" and c[1]["taskId"] == t2 for c in x.S("__calls"))); x.shots("drawer-kerja"); p.keyboard.press("Escape")
    x.loop("Percobaan"); p.click("text=Kelola Loop"); x.shot("loop-kelola"); p.locator(".modal-more .btn", has_text="Arsipkan").click(); x.idle(); chk("arsip Loop", p.locator(".side .proj", has_text="Percobaan").count() == 0 and a.rows("projects")[P]["archived"]); p.locator(".side .proj", has_text="Arsip").click(); p.locator(".modal .btn", has_text="Hapus").click(); p.locator(".opt", has_text="Hapus semua").click(); x.shot("loop-hapus"); p.locator(".modal .btn.danger").click(); x.idle(); chk("hapus Loop + isinya", t3 not in a.rows("tasks")); x.undo(); x.idle(); chk("urungkan hapus Loop", t3 in a.rows("tasks") and P in a.rows("projects"))
    p.click("text=+ Loop baru"); p.fill("#proj-name", "Loop X"); p.locator(".modal .btn.primary").click(); x.idle(); chk("Loop baru langsung terbuka dengan papan", a.one("projects", name="Loop X") is not None and "Loop X" in p.inner_text("h1"))
    for k in ("reminder", "work"):
        g = x.page(440, 300); g.add_init_script(STUB.replace("SCALE", "1") + "window.__ring={title:'x',subtitle:'y',start_ms:Date.now()+6e5,end_ms:Date.now()+4e6,kind:'%s'};" % k); g.goto(U + "/ring.html"); g.wait_for_timeout(400); chk(f"dering {k}", g.locator("#focus").is_visible() == (k == "work")); g.close()
    x.end("lama_tetap")


REP = """(rid)=>{const o={};for(const t of Object.values(S.tasks))if(t.repeat_id===rid)o[t.id]=[t.title,t.notes||'',t.project_id,t.plan_id,t.due,t.estimate_min,t.priority,t.kind,t.status,t.repeat_date,!!t.repeat_own,
  ...Object.values(S.blocks).filter(b=>b.task_id===t.id).sort((a,b)=>a.id<b.id?-1:1).map(b=>[b.id,b.start_ts,b.end_ts,!!b.ring,b.ring_lead_min].join())];const r=S.repeats[rid];return [o,r&&[r.title,r.freq,r.every,r.days||null,r.month_day,r.time,r.until,!!r.paused,r.skips||'',r.start_date,r.project_id,r.estimate_min]]}"""


def srv_rep(a, rid):
    """Bentuk yang sama dengan REP, langsung dari server."""
    s = a("GET", "/v1/sync"); bl = [b for b in s["blocks"] if not b["deleted"]]; r = next((r for r in s["repeats"] if r["id"] == rid and not r["deleted"]), None)
    return [{t["id"]: [t["title"], t["notes"] or "", t["project_id"], t["plan_id"], t["due"], t["estimate_min"], t["priority"], t["kind"], t["status"], t["repeat_date"], t["repeat_own"],
                       *[f"{b['id']},{b['start_ts']},{b['end_ts']},{str(b['ring']).lower()},{b['ring_lead_min']}" for b in sorted(bl, key=lambda b: b["id"]) if b["task_id"] == t["id"]]] for t in s["tasks"] if t["repeat_id"] == rid and not t["deleted"]},
            r and [r["title"], r["freq"], r["every"], r["days"] or None, r["month_day"], r["time"], r["until"], r["paused"], r["skips"] or "", r["start_date"], r["project_id"], r["estimate_min"]]]


def berulang(br, a, d):
    """Aturan dari panel, satu yang tampil di semua daftar, pertanyaan cakupan, daftar Berulang, alarm."""
    x = App(br, stub=True); p = x.p; dow = (TODAY.weekday() + 1) % 7; nd = lambda n: (dow + n) % 7; H = ["Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"]
    same = lambda name, rid: (x.idle(), chk(name + ": lokal = server", p.evaluate(REP, rid) == srv_rep(a, rid), (p.evaluate(REP, rid), srv_rep(a, rid))))
    x.loop("Kuliah"); p.locator(".lrow,.card", has_text="Rapikan laporan").first.click(); f = p.locator(".drawer button[aria-label='Ulangi']"); chk("baris Ulangi: Tidak", f.inner_text().strip() == "Tidak"); f.scroll_into_view_if_needed(); x.shots("ulangi-panel"); f.click()
    x.shots("ulangi"); p.locator(".modal .pill", has_text=re.compile("^Tiap bulan$")).click(); x.shot("ulangi-bulan"); p.locator(".modal .pill", has_text=re.compile("^Tiap minggu$")).click(); p.click("text=Lainnya"); x.shots("ulangi-lainnya"); p.locator(".modal input[aria-label='Tiap berapa']").fill("20"); p.locator(".modal .btn.primary").click(); chk("angka salah ditolak", "1 sampai 12" in p.inner_text("#toast") and p.locator(".modal").count() == 1); p.locator(".modal input[aria-label='Tiap berapa']").fill("1")
    p.locator(".modal .days7 .pill", has_text=H[nd(1)]).click(); p.locator(".modal .days7 .pill", has_text=H[nd(3)]).click(); p.locator(".modal .days7 .pill", has_text=H[dow]).click(); p.fill("input[aria-label='Jam pengulangan (hh:mm)']", "19.00"); lbl = "Tiap " + " dan ".join(H[k] for k in sorted((nd(1), nd(3)), key=lambda k: (k - 1) % 7)) + ", 19.00"; chk("teks aturan", lbl in p.inner_text(".modal .rep-form"), p.inner_text(".modal .rep-form"))
    p.locator(".modal .btn.primary").click(); x.idle(); r = a.one("repeats", title="Rapikan laporan tubes PBS"); rid = r["id"]; same("buat dari panel", rid); t = a.rows("tasks")[d["k"]]; chk("task yang ada jadi pengulangan pertama", t["repeat_id"] == rid and t["repeat_date"] == day(1), t); chk("panel menampilkan aturan", f.inner_text().strip() == lbl, f.inner_text()); f.scroll_into_view_if_needed(); x.shots("ulangi-terpasang"); p.keyboard.press("Escape")
    n = lambda: p.locator(".lrow,.card", has_text="Rapikan laporan").count(); chk("daftar: hanya satu, dengan ikon", n() == 1 and p.locator(".lrow .rep,.card .rep").count() == 1, n()); chk("semuanya di server", len(srv_rep(a, rid)[0]) == 4, len(srv_rep(a, rid)[0])); chk("hitungan & cari satu", x.S("tasks().filter(t=>t.title.startsWith('Rapikan laporan')).length") == 1 and x.S("searchRows().filter(t=>t.title.startsWith('Rapikan laporan')).length") == 1)
    al = lambda: [c for c in x.S("__calls") if c[0] == "set_alarms"][-1][1]["alarms"]; chk("alarm ada", any(k["title"].startswith("Rapikan laporan") for k in al()), al())
    # Loop -> Berulang (n)
    p.locator(".lsec-h .tabs button", has_text="Papan").click(); x.shots("loop-berulang"); p.click("text=Berulang (1)"); x.shots("berulang-daftar"); p.locator(".modal .btn", has_text="Jeda").click(); x.idle(); same("jeda", rid); chk("jeda: yang akan datang hilang", len(srv_rep(a, rid)[0]) == 0 and "Dijeda" in p.inner_text(".modal")); p.locator(".modal .btn", has_text="Lanjut").click(); x.idle(); same("lanjut", rid); chk("lanjut: kembali", len(srv_rep(a, rid)[0]) == 4)
    p.locator(".modal .btn", has_text="Ubah").click(); p.fill("#rep-name", "Laporan PBS"); x.shot("berulang-ubah"); p.locator(".modal .btn.primary").click(); x.idle(); same("ubah judul aturan", rid); chk("judul ikut semua", all(v[0] == "Laporan PBS" for v in srv_rep(a, rid)[0].values()))
    # pertanyaan cakupan
    p.locator(".card", has_text="Laporan PBS").click(); p.fill(".title-in", "Laporan khusus"); p.keyboard.press("Tab"); p.wait_for_timeout(150); x.shots("cakupan"); p.keyboard.press("Escape"); chk("Esc: batal, judul kembali", p.input_value(".title-in") == "Laporan PBS"); p.fill(".title-in", "Laporan khusus"); p.keyboard.press("Tab"); p.click("text=Yang ini saja"); x.idle(); same("yang ini saja", rid); v = [k[0] for k in srv_rep(a, rid)[0].values()]; chk("hanya satu berubah", v.count("Laporan khusus") == 1 and v.count("Laporan PBS") == 3, v)
    p.locator(".drawer .seg3 button", has_text="Tinggi").click(); p.click("text=Ini dan berikutnya"); x.idle(); same("ini dan berikutnya", rid); v = srv_rep(a, rid); chk("semua berubah, juga yang pernah diubah sendiri", all(k[6] == 1 for k in v[0].values()) and [k[0] for k in v[0].values()].count("Laporan khusus") == 1, v)
    x.undo(); x.idle(); same("urungkan ini dan berikutnya", rid); chk("urungkan: kepentingan kembali", all(k[6] == 2 for k in srv_rep(a, rid)[0].values()))
    p.locator(".drawer .pill", has_text="Sedang jalan").click(); p.wait_for_timeout(100); chk("status tidak bertanya", p.locator(".modal").count() == 0); x.idle(); p.locator(".drawer .pill", has_text="Belum").click(); x.idle()
    # hapus satu, hentikan, urungkan
    p.click("text=Hapus task"); x.shots("hapus-berulang"); p.click("text=Yang ini saja"); x.idle(); same("hapus yang ini saja", rid); chk("dilewati, yang berikutnya tampil", len(srv_rep(a, rid)[0]) == 3 and n() + p.locator(".card", has_text="Laporan PBS").count() == 1); x.undo(); x.idle(); same("urungkan hapus satu", rid); chk("tidak jadi dilewati", len(srv_rep(a, rid)[0]) == 4 and srv_rep(a, rid)[1][8] == "")
    p.locator(".card", has_text="Laporan khusus").click(); p.click("text=Hapus task"); p.click("text=Hentikan pengulangan"); x.idle(); chk("hentikan: aturan & yang terbuka hilang", srv_rep(a, rid) == [{}, None] and p.locator(".head-s", has_text="Berulang").count() == 0); x.undo(); x.idle(); same("urungkan hentikan", rid); chk("pulih utuh", len(srv_rep(a, rid)[0]) == 4)
    # dari Calendar, lalu ubah jam dengan menyeret
    x.nav("Calendar"); p.locator("button[aria-label='Minggu berikutnya']").click(); p.evaluate("document.getElementById('cal-scroll').scrollTop=300"); p.locator(".day").nth(1).dblclick(position={"x": 30, "y": 444}); p.fill("#qs-title", "Rapat tim"); x.shots("kalender-baru"); p.locator(".modal .pill", has_text=re.compile("^Tiap minggu$")).click(); x.shots("kalender-baru-ulang"); p.locator(".modal .btn.primary").click(); x.idle(); r2 = a.one("repeats", title="Rapat tim")["id"]; same("buat dari Calendar", r2); mon = TODAY + D.timedelta(days=7 - TODAY.weekday()); w = srv_rep(a, r2); chk("mulai di hari yang dipilih", w[1][9] == (mon + D.timedelta(days=1)).isoformat() and w[1][5] == "10:00", w); x.shots("kalender-berulang")
    b = p.locator(".blk", has_text="Rapat tim"); b.drag_to(p.locator(".day").nth(1), target_position={"x": 30, "y": 530}); p.wait_for_timeout(200); chk("seret di hari yang sama: ditanya", "Ubah yang mana?" in p.inner_text(".modal")); p.click("text=Ini dan berikutnya"); x.idle(); same("ubah jam", r2); chk("jam aturan ikut", srv_rep(a, r2)[1][5] == "12:00", srv_rep(a, r2)[1])
    b = p.locator(".blk", has_text="Rapat tim"); b.drag_to(p.locator(".day").nth(3), target_position={"x": 30, "y": 530}); x.idle(); chk("seret ke hari lain: hanya yang ini, tidak bertanya", p.locator(".modal").count() == 0 and srv_rep(a, r2)[1][5] == "12:00"); same("pindah hari", r2)
    # yang terlewat tidak ditanyakan; Today & Toki memakai aturan tampil yang sama
    h1 = a("POST", "/v1/repeats", {"title": "Minum vitamin", "freq": "day", "start_date": day(0), "time": "23:55", "estimate_min": 5}); x.beat(); x.nav("Today"); chk("harian tampil sekali di Today", p.locator(".tl-row", has_text="Minum vitamin").count() == 1); p.locator(".tl-row", has_text="Minum vitamin").locator(".btn", has_text="Selesai").click(); x.idle(); chk("besok belum perlu perhatian", "Minum vitamin" not in (p.inner_text(".attn") if p.locator(".attn").count() else "")); chk("selesai: berikutnya jadi yang tampil", x.S("tasks().filter(t=>t.title==='Minum vitamin'&&t.status!=='done').map(t=>t.repeat_date)") == [day(1)])
    a("DELETE", "/v1/repeats/" + h1["repeat"]["id"]); x.end("berulang")


def berulang_offline(br, a, d):
    """Buat, ubah, hapus, urungkan saat offline: setelah tersambung identik dengan server, tidak dobel."""
    x = App(br, stub=True); p = x.p; L = d["L"]["Kuliah"]; al = lambda: [c for c in x.S("__calls") if c[0] == "set_alarms"][-1][1]["alarms"]
    mk = lambda rid, **k: p.evaluate("(b)=>{write(W('POST','/v1/repeats',b,b.title))}", {"id": rid, "title": rid, "notes": "", "project_id": L, "priority": 2, "kind": "reminder", "freq": "day", "every": 1, "days": [], "time": "23:50", "start_date": day(0), "estimate_min": 5, **k})
    ids = lambda rid: sorted(srv_rep(a, rid)[0]); lo = lambda rid: p.evaluate(REP, rid); x.offline(True)
    mk("ra"); chk("offline: 14 pengulangan & alarmnya ada", len(lo("ra")[0]) == 14 and sum(k["title"] == "ra" for k in al()) >= 2, len(lo("ra")[0])); mk("rb", freq="week", days=[(TODAY.weekday() + 1) % 7], time=None); mk("rc", freq="month", month_day=31, time="08:00"); mk("rd"); mk("re")
    k = "rt-ra-" + day(2).replace("-", ""); p.evaluate("([k,b,k0])=>{write(patchTask(S.tasks[k],{title:'ra khusus'}));write(W('PATCH','/v1/repeats/ra',{time:'22:30',estimate_min:30},'ra'));write(patchTask(S.tasks[k0],{status:'done'}));write(W('PATCH','/v1/repeats/rb',{every:2},'rb'));write(W('DELETE','/v1/tasks/'+b,undefined,'x'))}", [k, "rt-ra-" + day(4).replace("-", ""), "rt-ra-" + day(0).replace("-", "")])
    p.evaluate("()=>{write(W('DELETE','/v1/repeats/rd',undefined,'rd'));undoToast('x',write(W('DELETE','/v1/repeats/re',undefined,'re')))}"); x.undo(); snap = {r: lo(r) for r in ("ra", "rb", "rc", "rd", "re")}; chk("offline: aturan terhapus & diurungkan", snap["rd"] == [{}, None] and len(snap["re"][0]) == 14); x.loop("Kuliah"); x.shots("berulang-offline"); chk("offline: tampil satu per aturan", p.locator(".lrow,.card", has_text="re").filter(has=p.locator(".rep")).count() >= 1 and x.S("tasks().filter(t=>t.repeat_id&&t.status!=='done').length") == 4, x.S("tasks().filter(t=>t.repeat_id&&t.status!=='done').map(t=>t.title)"))
    p.reload(); p.wait_for_timeout(400); chk("muat ulang offline: tetap sama", {r: lo(r) for r in snap} == snap); x.offline(False); x.beat(); x.idle()
    for r in snap: chk(f"{r}: buatan lokal = server", snap[r] == srv_rep(a, r) and lo(r) == srv_rep(a, r), (snap[r], srv_rep(a, r)))
    chk("antrean kosong, tidak dobel", x.S("S.q.length") == 0 and x.S("Object.keys(S.base).length") == 0 and len([t for t in a.rows("tasks").values() if t["repeat_id"] == "ra"]) == 13, len(ids("ra")))
    # task yang ada + sesinya, dari Calendar, jeda, dan Loop dihapus: juga dibuat offline
    b0 = a("POST", "/v1/blocks", {"task_id": d["k"], "start": at(1, 9), "end": at(1, 10)})["id"]; x.beat(); x.offline(True); p.evaluate("(id)=>{UI.view='loop';UI.open=id;render(true)}", d["k"]); p.locator(".drawer button[aria-label='Ulangi']").click(); p.fill("input[aria-label='Jam pengulangan (hh:mm)']", "20:30"); p.locator(".modal .btn.primary").click(); p.keyboard.press("Escape"); rk = x.S(f"S.tasks['{d['k']}'].repeat_id")
    x.nav("Calendar"); p.locator("button[aria-label='Minggu berikutnya']").click(); p.locator("button[aria-label='Minggu berikutnya']").click(); p.locator("button[aria-label='Minggu berikutnya']").click(); p.locator(".day").nth(2).dblclick(position={"x": 30, "y": 444}); p.fill("#qs-title", "Jauh"); p.locator(".modal .pill", has_text="Tiap hari").click(); p.locator(".modal .btn.primary").click(); p.wait_for_timeout(100); rj = x.S("Object.values(S.repeats).find(r=>r.title==='Jauh').id"); chk("mulai tiga minggu lagi langsung terlihat", p.locator(".blk", has_text="Jauh").count() == 1)
    p.evaluate("write(W('PATCH','/v1/repeats/ra',{paused:true},'ra'))"); snap = {r: lo(r) for r in (rk, rj, "ra")}; chk("sesi yang ada dipakai, jamnya disamakan", any(v[-1].startswith(b0) for v in snap[rk][0].values()) and len(snap[rk][0]) == 2, snap[rk]); x.offline(False); x.beat(); x.idle()
    for r in snap: chk(f"buatan offline {r} = server", snap[r] == srv_rep(a, r) == lo(r), (snap[r], srv_rep(a, r)))
    p.evaluate("write(W('PATCH','/v1/repeats/ra',{paused:false},'ra'))"); x.idle(); x.offline(True); p.evaluate("(l)=>undoToast('x',write(W('DELETE','/v1/projects/'+l+'?tasks=delete',undefined,'l')))", L); snap = {r: lo(r) for r in ("ra", "rb", rk)}; chk("Loop dihapus: aturannya ikut", all(v[1] is None for v in snap.values())); x.offline(False); x.beat(); x.idle(); chk("sama di server", all(snap[r] == srv_rep(a, r) for r in snap), [(r, snap[r], srv_rep(a, r)) for r in snap]); x.undo(); x.idle(); chk("Loop dipulihkan: aturan kembali", all(lo(r) == srv_rep(a, r) and lo(r)[1] for r in snap), [(lo(r), srv_rep(a, r)) for r in snap])
    # buat lalu urungkan: sebelum dan sesudah terkirim
    x.offline(True); mk("rf"); p.evaluate("undoToast('x',write(W('PATCH','/v1/repeats/rf',{title:'z'},'z')))"); x.undo(); chk("urungkan ubah offline", x.S("S.repeats.rf.title") == "rf"); x.offline(False); x.beat(); chk("rf sampai", len(ids("rf")) == 14); p.evaluate("()=>{undoToast('x',write(W('POST','/v1/repeats',{id:'rg',title:'rg',freq:'day',start_date:today()},'rg')))}"); x.idle(); chk("rg sampai", len(ids("rg")) == 14); x.undo(); x.idle(); chk("urungkan buat setelah terkirim", srv_rep(a, "rg") == [{}, None] and lo("rg") == [{}, None])
    # dua hari offline: yang lama tidak menumpuk, ditandai selesai tetap tercatat
    y = App(br, stub=True, clock=NOW); y.offline(True); y.p.evaluate("(b)=>{write(W('POST','/v1/repeats',b,b.title))}", {"id": "rh", "title": "rh", "freq": "day", "start_date": day(0), "time": "12:00", "days": []}); y.p.clock.pause_at(D.datetime.combine(TODAY + D.timedelta(days=2), D.time(13, 30), WIB)); y.p.evaluate("render(true)")
    chk("dua hari kemudian: hanya hari ini yang tampil & ditanya", y.S("tasks().filter(t=>t.repeat_id==='rh').map(t=>t.repeat_date)") == [day(2)] and y.S("staleList().filter(z=>z.task.repeat_id==='rh').length") == 1, y.S("staleList().map(z=>z.task.id)")); y.end("berulang lewat hari")
    x.end("berulang_offline")


def kapasitas(br, a, d):
    """Batas jam per hari: Settings, kepala hari, peringatan + Pindah ke, dan usulan yang melewati hari penuh."""
    K = d["L"]["Kuliah"]; T = lambda t, **k: a("POST", "/v1/tasks", {"title": t, "project_id": K, **k})["id"]; B_ = lambda t, n, h1, h2: a("POST", "/v1/blocks", {"task_id": t, "start": at(n, h1), "end": at(n, h2)})["id"]
    mon = 7 - TODAY.weekday(); penuh = T("Survei lapangan"); B_(penuh, mon + 1, 8, 13); t = T("Olah data", estimate_min=120); g = T("Rapat besar"); b1 = B_(g, -1, 9, 11)
    x = App(br, stub=True); p = x.p; day_txt = p.evaluate("(s)=>fmtDate(s)", day(mon + 1)); nxt = p.evaluate("(s)=>fmtDate(s)", day(mon + 2)); warn = f"{day_txt} sudah 5 jam. Dengan ini jadi 7 dari 6 jam."
    x.nav("Calendar"); p.locator("button[aria-label='Minggu berikutnya']").click(); hd = lambda i: p.locator(".days > div:not(.gut)").nth(i).inner_text(); chk("kepala hari", "5 / 6 jam" in hd(1) and p.locator(".days .over").count() == 0, hd(1))
    p.evaluate("document.getElementById('cal-scroll').scrollTop=400"); p.locator(".pool .card", has_text="Olah data").drag_to(p.locator(".day").nth(1), target_position={"x": 30, "y": 660}); x.idle(200); chk("seret ke hari penuh: tetap disimpan, diperingatkan", warn in p.inner_text("#undo") and "7 / 6 jam" in hd(1) and p.locator(".days .over").count() == 1, p.inner_text("#undo")); x.shots("kapasitas-kalender")
    p.locator("#undo button", has_text=f"Pindah ke {nxt}").click(); x.idle(); nb = [b for b in a.rows("blocks").values() if b["task_id"] == t]; chk("pindah: hari berikutnya, jam sama", len(nb) == 1 and nb[0]["start"][:16] == day(mon + 2) + "T15:00", nb); chk("kembali longgar", "5 / 6 jam" in hd(1) and p.locator(".days .over").count() == 0); a("DELETE", "/v1/blocks/" + nb[0]["id"]); x.beat()
    p.locator(".day").nth(1).dblclick(position={"x": 30, "y": 14 * 44 + 4}); chk("dari sel: 1 jam masih muat", p.locator(".modal .cap-box").inner_text() == ""); p.keyboard.press("Escape")
    p.evaluate("(id)=>{UI.open=id;UI.sched={id,date:'%s',time:'15:00'};render(true)}" % day(mon + 1), t); c = p.locator(".drawer .cap-box"); c.scroll_into_view_if_needed(); chk("panel task", warn in c.inner_text(), c.inner_text()); x.shots("kapasitas-panel"); c.locator(".btn").click(); chk("panel: tanggal pindah, peringatan hilang", c.inner_text() == "" and x.S("UI.sched.date") == day(mon + 2)); p.keyboard.press("Escape")
    x.nav("Today"); p.evaluate("(id)=>whenModal(S.tasks[id])", t); chk("usulan slot melewati hari penuh", day_txt.rsplit(" ", 1)[0] not in p.inner_text(".modal .pills"), p.inner_text(".modal .pills")); p.locator(".modal .pill", has_text="Pilih waktu").click(); p.locator(".modal .pick-btn").click(); D1 = TODAY + D.timedelta(days=mon + 1)
    if D1.month != p.evaluate("Number(Plan.addDays(today(),1).slice(5,7))"): p.locator(".cal-h .x").nth(1).click()
    p.locator(".pop .day-c", has_text=re.compile(f"^{D1.day}$")).click(); p.locator(".modal input[aria-label='Jam mulai (hh:mm)']").fill("15:00"); chk("Kapan dikerjakan: diperingatkan", warn in p.inner_text(".modal"), p.inner_text(".modal")); x.shots("kapasitas-kapan"); p.locator(".modal .cap-box .btn").click(); p.locator(".modal .btn.primary").click(); x.idle(); nb = [b for b in a.rows("blocks").values() if b["task_id"] == t]; chk("terjadwal di hari pindahan", len(nb) == 1 and nb[0]["start"][:16] == day(mon + 2) + "T15:00", nb)
    p.evaluate("([t,b])=>moveModal(S.tasks[t],S.blocks[b])", [g, b1]); p.locator(".modal .pick-btn").click()
    if D1.month != p.evaluate("new Date(Date.now()+864e5).getMonth()+1"): p.locator(".cal-h .x").nth(1).click()
    p.locator(".pop .day-c", has_text=re.compile(f"^{D1.day}$")).click(); p.locator(".modal input[aria-label='Jam mulai (hh:mm)']").fill("16:00"); chk("Geser: diperingatkan", warn in p.inner_text(".modal"), p.inner_text(".modal")); x.shots("kapasitas-geser"); p.locator(".modal .btn.primary").click(); x.idle(); chk("tidak pernah melarang", a.rows("blocks")[b1]["start"][:10] == day(mon + 1))
    x.nav("Settings"); g_ = p.locator(".sgroup", has_text="Kapasitas harian"); g_.scroll_into_view_if_needed(); x.shots("kapasitas-settings"); i = p.locator("input[aria-label='Kapasitas hari kerja']"); chk("bawaan 6 jam", i.input_value() == "6"); i.fill("7,5"); p.keyboard.press("Tab"); p.locator("input[aria-label='Kapasitas akhir pekan']").fill("0"); p.keyboard.press("Tab"); x.idle(); pr = a.rows("prefs"); chk("tersimpan di server", pr["cap.weekday"]["value"] == "450" and pr["cap.weekend"]["value"] == "0", pr); chk("0 = tanpa batas", x.S("Plan.cap('2026-12-27',cicilOpts())") == 0)
    x.nav("Calendar"); chk("kepala hari ikut", "/ 7,5 jam" in hd(1), hd(1)); x.end("kapasitas")


def angka(br, a, d):
    """Tinjauan mingguan: angka dulu, juga kalau tidak ada project yang butuh keputusan."""
    sun = TODAY + D.timedelta(days=(6 - TODAY.weekday()) % 7 or 7); mon = sun - D.timedelta(days=6)
    for i, (t, m) in enumerate(((d["t1"], 95), (d["k"], 50), (None, 25))): e = int(NOW.timestamp()) - i * 9000; a("POST", "/v1/focus", {"id": f"w{i}", "task_id": t, "start_ts": e - m * 60, "end_ts": e, "minutes": m})
    if mon > TODAY: return print("   (dilewati: hari Minggu)")
    a("POST", "/v1/focus", {"id": "wp", "task_id": d["k"], "start_ts": int(NOW.timestamp()) - 8 * 86400, "end_ts": int(NOW.timestamp()) - 7 * 86400, "minutes": 30})
    x = App(br, clock=D.datetime.combine(sun, D.time(18, 30), WIB)); p = x.p; x.nav("Today"); p.locator(".btn", has_text=re.compile("^Mulai$")).click(); t = p.inner_text(".review"); x.shots("angka-minggu"); chk("angka mingguan", all(s in t for s in ("Task selesai", "Fokus tercatat", "2,8 jam", "minggu lalu 0", "minggu lalu 30 mnt", "Lab", "1,6 jam", "Umum")) and t.index("Lab") < t.index("Kuliah") < t.index("Umum"), t)
    p.locator(".rv-foot .btn", has_text="Lanjut").click(); chk("lalu project", p.locator(".review h1").inner_text() in ("Lab TPS", "Proposal tesis")); p.evaluate("(l)=>{for(const p of allPlans())write(W('PATCH','/v1/plans/'+p.id,{done:true},'x'))}", 0); x.idle(); x.nav("Today"); t = p.inner_text(".main"); x.shots("angka-tanpa-project"); chk("kartu tetap ada tanpa project", "Tinjauan minggu ini" in t and "1 task selesai, 2,8 jam fokus" in t, t)
    p.locator(".next .btn", has_text="Lihat").click(); p.locator(".rv-foot .btn", has_text="Selesai").click(); chk("selesai: kartu hilang", "Tinjauan minggu ini" not in p.inner_text(".main")); x.end("angka")
    a("POST", "/v1/repeats", {"id": "wr", "title": "Lari", "freq": "day", "start_date": day(-3), "project_id": d["L"]["OnG"]}); a("POST", "/v1/focus", {"id": "wm", "task_id": "rt-wr-" + day(-1).replace("-", ""), "start_ts": int(NOW.timestamp()) - 600, "end_ts": int(NOW.timestamp()), "minutes": 10})
    z = App(br, clock=D.datetime.combine(sun, D.time(18, 30), WIB)); z.p.evaluate("(t)=>{delete S.tasks[t]}", "rt-wr-" + day(-1).replace("-", "")); chk("fokus pengulangan yang terlewat tetap milik Loop-nya", z.S("weekStats(reviewWeek()).loops.find(l=>l.id==='%s')" % d["L"]["OnG"]) == {"id": d["L"]["OnG"], "minutes": 10}, z.S("weekStats(reviewWeek()).loops")); z.end("fokus terlewat")


def server_09(br, a, d):
    """PC 0.13 di server 0.9: hanya berulang dan pengaturan kapasitas yang menunggu; setelah diperbarui aturannya muncul."""
    old = TMP / "s09"; old.mkdir(); subprocess.run(f"git -C {ROOT} archive {V09} server | tar x -C {old}", shell=True, check=True)
    pr, env = server(old / "server", API_OLD, "s09.db"); o = Api(f"http://localhost:{API_OLD}").login(); L = o("POST", "/v1/projects", {"name": "Kuliah"})["id"]; t = o("POST", "/v1/tasks", {"title": "Task biasa", "project_id": L})["id"]; o("POST", "/v1/plans", {"loop_id": L, "name": "Tubes"}); x = App(br, API_OLD); p = x.p; msg = "Server perlu di-update supaya task bisa diulang."
    x.loop("Kuliah"); p.locator(".lrow,.card", has_text="Task biasa").click(); p.locator(".drawer button[aria-label='Ulangi']").click(); chk("panel: diberi tahu", msg in p.inner_text("#toast") and p.locator(".modal").count() == 0, p.inner_text("#toast")); p.fill(".title-in", "Task diubah"); p.keyboard.press("Tab"); x.idle(); chk("ubah task tetap jalan", o.rows("tasks")[t]["title"] == "Task diubah"); p.locator(".drawer .btn", has_text="Jadwalkan").click(); x.idle(); chk("jadwal tetap jalan", len(o.rows("blocks")) == 1); p.keyboard.press("Escape")
    x.nav("Calendar"); p.locator("button[aria-label='Minggu berikutnya']").click(); p.locator(".day").nth(1).dblclick(position={"x": 30, "y": 444}); p.locator(".modal .pill", has_text=re.compile("^Tiap minggu$")).click(); chk("kalender: diberi tahu", msg in p.inner_text("#toast")); p.fill("#qs-title", "Sekali saja"); p.locator(".modal .btn.primary").click(); x.idle(); chk("task tanpa ulangan tetap dibuat", o.one("tasks", title="Sekali saja") is not None)
    x.nav("Settings"); i = p.locator("input[aria-label='Kapasitas hari kerja']"); i.fill("4"); p.keyboard.press("Tab"); p.wait_for_timeout(200); chk("kapasitas: diberi tahu", "Server perlu di-update" in p.inner_text("#toast") and x.S("S.q.length") == 0, p.inner_text("#toast")); x.nav("Projects"); chk("Project tetap jalan", "Tubes" in p.inner_text(".main") and p.locator(".net").count() == 0)
    pr.kill(); pr.wait(); np = start_server(ROOT / "server", API_OLD, env)[0]; n = Api(o.base).login(); n("POST", "/v1/repeats", {"title": "Dari HP", "freq": "day", "start_date": day(0), "project_id": L}); p.wait_for_timeout(300); x.beat(); x.idle(); chk("setelah diperbarui: aturan dari HP terbaca", x.S("S.rep") is True and x.S("Object.values(S.repeats).length") == 1 and x.S("tasks().filter(t=>t.title==='Dari HP').length") == 1); x.end("server_09"); np.kill(); np.wait()


def server_lama(br, a, d):
    """PC 0.11 di server 0.8, lalu server diperbarui: tidak ada data yang hilang."""
    old = TMP / "old"; old.mkdir(); subprocess.run(f"git -C {ROOT} archive {OLD} server | tar x -C {old}", shell=True, check=True)
    pr, env = server(old / "server", API_OLD, "old.db"); o = Api(f"http://localhost:{API_OLD}").login(); L = o("POST", "/v1/projects", {"name": "Kuliah"})["id"]; t = o("POST", "/v1/tasks", {"title": "Task lama", "project_id": L})["id"]
    # keadaan PC 0.10: skema 5 dengan antrean lama yang belum terkirim
    s = o("GET", "/v1/sync"); st = {"schema": 5, "server": o.base, "token": o.tok, "user": USER, "rev": s["rev"], "projects": {L: s["projects"][0]}, "tasks": {t: s["tasks"][0]}, "subtasks": {}, "blocks": {}, "focus": {}, "sleep": {}, "prefs": {}, "hydration": {"h1": {"id": "h1", "ts": int(time.time()), "sips": 1, "ml_per_sip": 20}},
          "dlQueue": [{"op": "hyd_add", "body": {"id": "h1", "ts": int(time.time()), "sips": 1, "ml_per_sip": 20}}, {"op": "pref", "key": "hydration.target_ml", "value": 1800}], "focusQueue": [{"id": "f1", "task_id": t, "start_ts": 100, "end_ts": 1600, "minutes": 25}]}
    x = App(br, API_OLD, state=st); p = x.p; chk("antrean 0.10 terkirim", "h1" in o.rows("hydration") and "f1" in o.rows("focus") and o.rows("prefs")["hydration.target_ml"]["value"] == "1800" and x.S("S.q.length") == 0)
    x.nav("Projects"); x.shots("server-lama"); chk("diberi tahu", "Server perlu di-update" in p.inner_text(".main")); p.click("text=+ Project"); chk("dialog tidak dibuka", p.locator(".modal").count() == 0)
    x.loop("Kuliah"); p.fill("#quick-todo", "Baru di server lama"); p.keyboard.press("Enter"); x.idle(); chk("fitur lama jalan", o.one("tasks", title="Baru di server lama") is not None)
    p.locator(".card", has_text="Baru di server").click(); p.click("text=Hapus task"); p.wait_for_timeout(400); chk("hapus ditahan selama Urungkan tampil", o.one("tasks", title="Baru di server lama") is not None); x.undo(); x.idle(); chk("urungkan di server lama", o.one("tasks", title="Baru di server lama") is not None and "Baru di server lama" in p.inner_text(".main"))
    p.evaluate("([l,t])=>{const id='planq';write([W('POST','/v1/plans',{id,loop_id:l,name:'Disimpan dulu',milestones:[]},'P'),newTask('Isi project',{plan_id:id,project_id:l}),patchTask(S.tasks[t],{title:'Task lama, diubah'})])}", [L, t]); x.idle(); chk("op baru ditahan, op lama lewat", x.S("Store.parked(S).size") == 2 and o.rows("tasks")[t]["title"] == "Task lama, diubah"); chk("pita server lama", "Server perlu di-update." in p.inner_text(".net")); x.shot("server-lama-antre"); x.nav("Settings"); p.wait_for_timeout(400); chk("cadangan: diberi tahu", "Server perlu di-update supaya status cadangan" in p.inner_text(".main")); p.reload(); p.wait_for_timeout(700)
    pr.kill(); pr.wait(); start_server(ROOT / "server", API_OLD, env); p.wait_for_timeout(300); x.beat(); x.idle(); n = Api(o.base).login(); pl = n.rows("plans"); chk("setelah server diperbarui semua terkirim", "planq" in pl and (n.one("tasks", title="Isi project") or {}).get("plan_id") == "planq" and x.S("S.q.length") == 0 and x.S("S.v9") is True, (pl, x.S("S.q")))
    x.end("server_lama")


# ------------------------------------------------------------------ Catat suara
# Mikrofon ditiru dengan osilator (nada = bicara, diam = jeda); voice_* di Rust ditiru: tiap potongan dijawab kalimat berikutnya.
VOICE = """(o)=>{const T=window.__TAURI__.core,old=T.invoke;window.__v=Object.assign({engine:true,model:true,part:0,size:190085487,say:[],heard:[],wait:0,fail:null,mic:null,cancel:0},o);
T.invoke=async(c,a)=>{const v=window.__v;if(!c.startsWith('voice_'))return old(c,a);window.__calls.push([c,a instanceof Uint8Array?a.length:a]);
 if(c==='voice_status')return {engine:v.engine,model:v.model,part:v.part,size:v.size};
 if(c==='voice_download'){v.stop=false;for(let g=v.part;g<=v.size;g+=v.size/8){await new Promise(r=>setTimeout(r,v.slow||30));if(v.stop)throw 'batal';v.part=g;if(v.dlfail&&g>v.size/3){const m=v.dlfail;v.dlfail=null;throw m}window.__on['voice-dl']({payload:[g,v.size]})}v.part=0;v.model=true;return null}
 if(c==='voice_download_cancel'){v.stop=true;return null} if(c==='voice_remove'){v.model=false;return null} if(c==='voice_cancel'){v.cancel++;v.kill&&v.kill('batal');return null}
 if(c==='voice_transcribe'){v.heard.push(a.length/32000);await new Promise((r,x)=>{v.kill=x;setTimeout(r,v.wait)});if(v.fail){const m=v.fail;v.fail=null;throw m}return v.say.shift()??''}};
navigator.mediaDevices.getUserMedia=async()=>{const v=window.__v;if(v.mic)throw new DOMException('x',v.mic);const c=new AudioContext(),g=c.createGain(),d=c.createMediaStreamDestination(),s=c.createOscillator();g.gain.value=0;s.frequency.value=220;s.connect(g).connect(d);s.start();v.talk=(on)=>{g.gain.value=on?.4:0};v.track=d.stream.getAudioTracks()[0];return d.stream}}"""
ITEM = lambda **k: {"title": "x", "notes": "", "project_id": None, "plan_id": None, "kind": "reminder", "priority": 2, "estimate_min": 60, "due": None, "start": None, "repeat": None, "waiting": None, "unsure": [], "quote": "", **k}


def voice_app(br, **o):
    x = App(br, stub=True); x.p.evaluate(VOICE, o); return x


def suara(br, a, d):
    """Rekam sampai tersimpan: teks bertahap, usulan dicek, satu Urungkan. Endpoint ditiru."""
    L = d["L"]; mon = 7 - TODAY.weekday(); a("POST", "/v1/blocks", {"task_id": d["k"], "start": at(mon, 9), "end": at(mon, 13)}); x = voice_app(br, say=["Besok rapat.", "Revisi bab tiga."]); p = x.p; st = {"n": 0, "code": 200, "wait": 0}
    items = [ITEM(title="Rapat TMMIN", project_id=L["Lab"], plan_id=d["plan"], start=day(mon) + "T10:00", estimate_min=90, unsure=["start", "estimate"], quote="senin jam sepuluh rapat TMMIN"),
             ITEM(title="Revisi bab 3", kind="work", project_id=L["Tesis"], start=day(mon) + "T14:00", estimate_min=180, due=day(mon + 4), priority=1, quote="revisi bab tiga paling lambat jumat"),
             ITEM(title="Olahraga", repeat={"freq": "week", "every": 1, "days": [1, 4], "month_day": None, "time": "06:00", "start_date": day(0), "until": None}, estimate_min=45, quote="tiap senin kamis olahraga jam enam"),
             ITEM(title="Data suplai", project_id=L["OnG"], waiting={"for": "Pak Budi", "what": "data suplai", "chase": day(5)}, unsure=["waiting"], quote="nunggu data suplai dari Pak Budi"),
             ITEM(title="<img src=x onerror=window.__x=1>", project_id="palsu", quote="<b>x</b>")]
    def reply(r):
        st["n"] += 1; st["body"] = r.request.post_data_json
        if not st["wait"]: r.fulfill(status=st["code"], json={"items": items, "note": st.get("note", "")} if st["code"] == 200 else {"detail": st["msg"]}, headers={"Access-Control-Allow-Origin": "*"})
    x.cx.route("**/v1/voice/status", lambda r: r.fulfill(json={"ready": True, "model": "m", "host": "h"}, headers={"Access-Control-Allow-Origin": "*"})); x.cx.route("**/v1/voice/parse", lambda r: reply(r) if r.request.method == "POST" else r.continue_())
    n0 = len(a.rows("tasks")); p.keyboard.press("Control+Shift+M"); p.wait_for_timeout(200); x.shots("suara-kosong"); chk("Ctrl+Shift+M membuka layar, Rekam siap ditekan", p.evaluate("document.activeElement.id") == "vc-rec" and p.inner_text("#vc-rec") == "Rekam", p.inner_text(".main"))
    p.keyboard.press("Enter"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(2500); x.shots("suara-rekam"); p.evaluate("__v.talk(false)"); p.wait_for_function("document.getElementById('vc-text').value==='Besok rapat.'", timeout=6000); chk("teks muncul selagi merekam", p.locator("#vc-time").count() == 1)
    x.nav("Today"); chk("pindah halaman: rekaman jalan, tampak di sidebar", p.locator("#vc-side").count() == 1); x.shot("suara-sidebar"); p.keyboard.press("Control+Shift+M"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(1200); p.keyboard.press("Control+Shift+M")
    p.wait_for_function("document.getElementById('vc-text').value==='Besok rapat. Revisi bab tiga.'", timeout=6000); h_ = x.S("__v.heard"); chk("sunyinya tidak ikut dikirim", len(h_) == 2 and h_[0] < 3.6 and h_[1] < 2.2 and p.evaluate("__v.track.readyState") == "ended", h_)
    p.locator("#vc-text").click(); p.keyboard.press("Control+End"); p.keyboard.type(" Selesai."); x.shots("suara-teks"); p.reload(); p.wait_for_timeout(500); p.evaluate(VOICE, {}); p.locator(".nav", has_text="Catat suara").click(); chk("teks tetap ada setelah aplikasi ditutup", p.input_value("#vc-text") == "Besok rapat. Revisi bab tiga. Selesai.", p.input_value("#vc-text"))
    # galat: pesan server, Coba lagi, dibatalkan
    st.update(code=502, msg="Saldo AI habis. Isi dulu di situs penyedianya."); p.click("#vc-parse"); p.wait_for_selector(".vc-err"); x.shots("suara-galat"); chk("galat terbaca, teks tetap", "Saldo AI habis" in p.inner_text(".vc-err") and p.input_value("#vc-text") != ""); st.update(code=200, wait=1)
    p.locator(".vc-err .btn").click(); p.wait_for_timeout(200); x.shot("suara-menyusun"); p.locator(".vc-foot .btn", has_text="Batal").click(); p.wait_for_timeout(1300); chk("dibatalkan: tidak pindah layar", p.locator("#vc-parse").count() == 1 and "Catat suara" in p.inner_text("h1")); st["wait"] = 0
    p.click("#vc-parse"); p.wait_for_selector(".vc-card"); t = p.inner_text(".vc"); x.shots("suara-cek"); chk("teks yang dikirim", st["body"] == {"text": "Besok rapat. Revisi bab tiga. Selesai."}, st["body"])
    chk("kartu lengkap", all(s in t for s in ("Rapat TMMIN", "Lab, Lab TPS", "Cek: durasi, waktu", "Bentrok dengan “Rapikan laporan tubes PBS”", "jadi 7 dari 6 jam", "Tiap Sen dan Kam, 06.00", "Menunggu data suplai dari Pak Budi", "Simpan 5 task", "“revisi bab tiga paling lambat jumat”")), t)
    chk("isi dari server tidak dijalankan", x.S("window.__x") is None and p.locator(".vc img").count() == 0 and "Cek: Loop" in t); chk("belum ada yang tersimpan", len(a.rows("tasks")) == n0 and x.S("S.q.length") == 0)
    # ubah: tanda Cek hilang, jam yang sudah lewat ditolak
    c = p.locator(".vc-card").nth(0); c.locator(".btn", has_text="Ubah").click(); x.shots("suara-ubah"); c = p.locator(".vc-card.open"); c.locator("input[id^=vc-est]").fill("30"); chk("tanda Cek hilang begitu diubah", "Cek: waktu" in c.inner_text() and "durasi" not in c.locator(".hchip").inner_text(), c.inner_text()); c.locator("input[id^=vc-time]").fill("13.30"); chk("semua tanda hilang, bentrok ikut dihitung ulang", c.locator(".hchip,.clash-note").count() == 0, c.inner_text())
    c.locator("input[id^=vc-title]").fill("Rapat TMMIN bulanan"); p.locator(".pick-btn[aria-label=Loop]").click(); p.locator(".menu-item", has_text="Kuliah").click(); c.locator(".btn", has_text="Tutup").click(); chk("ringkasan ikut", "Rapat TMMIN bulanan" in p.inner_text(".vc-card >> nth=0") and "Kuliah" in p.inner_text(".vc-card >> nth=0"))
    c = p.locator(".vc-card").nth(1); c.locator(".cap-box .btn").click(); chk("kapasitas: pindah hari dari kartu", p.locator(".cap-box").count() == 0, p.inner_text(".vc")); c.locator(".btn", has_text="Ubah").click(); c.locator("input[id^=vc-time]").fill("xx"); p.click("#vc-save"); p.wait_for_timeout(100); chk("jam salah: tidak disimpan", "Isi jamnya" in p.inner_text(".vc-card.open") and x.S("S.q.length") == 0); c.locator("input[id^=vc-time]").fill("14:00")
    c = p.locator(".vc-card").nth(2); c.locator(".btn", has_text="Ubah").click(); p.locator(".vc-card.open button[aria-label=Ulangi]").click(); x.shots("suara-ulangi"); p.locator(".modal .days7 .pill", has_text="Rab").click(); p.locator(".modal .btn.primary").click(); chk("ubah pengulangan", "Tiap Sen, Rab, dan Kam" in p.inner_text(".vc-card.open button[aria-label=Ulangi]"), p.inner_text(".vc-card.open")); x.shot("suara-ubah-ulangi")
    c = p.locator(".vc-card").nth(3); c.locator(".btn", has_text="Ubah").click(); x.shot("suara-ubah-menunggu"); p.locator(".vc-card.open .btn", has_text="Tutup").click()
    p.locator(".vc-card").nth(4).locator(".btn", has_text="Buang").click(); chk("Buang", "Simpan 4 task" in p.inner_text("#vc-save")); x.undo(); chk("Buang bisa diurungkan", "Simpan 5 task" in p.inner_text("#vc-save")); p.locator(".vc-card").nth(4).locator(".check").uncheck(); chk("tidak dicentang = tidak ikut", "Simpan 4 task" in p.inner_text("#vc-save"))
    p.reload(); p.wait_for_timeout(500); p.evaluate(VOICE, {}); p.keyboard.press("Control+Shift+M"); p.wait_for_timeout(200); chk("usulan yang sudah dicek tetap ada setelah aplikasi ditutup", "Rapat TMMIN bulanan" in p.inner_text(".vc") and "Simpan 4 task" in p.inner_text("#vc-save"), p.inner_text(".main"))
    # simpan: klik dua kali, satu Urungkan
    p.evaluate("()=>{const b=document.getElementById('vc-save');b.click();b.click()}"); p.wait_for_timeout(150); x.shot("suara-tersimpan"); chk("satu bar Urungkan", "4 task disimpan" in p.inner_text("#undo")); x.idle(); s = a.rows("tasks"); by = lambda t: [v for v in s.values() if v["title"] == t]
    r = by("Rapat TMMIN bulanan"); b = [v for v in a.rows("blocks").values() if r and v["task_id"] == r[0]["id"]]; chk("task & sesi di server, tidak dobel", len(r) == 1 and r[0]["project_id"] == L["Kuliah"] and len(b) == 1 and b[0]["start"][:16] == day(mon) + "T13:30" and b[0]["end_ts"] - b[0]["start_ts"] == 1800, (r, b))
    w = by("Data suplai"); chk("menunggu tersimpan", any(v["waiting_for"] == "Pak Budi" and v["chase"] == day(5) for v in w), w); rp = a.one("repeats", title="Olahraga"); chk("berulang tersimpan, lokal = server", rp and p.evaluate(REP, rp["id"]) == srv_rep(a, rp["id"]), rp); chk("yang tidak dicentang tidak tersimpan", not any("<img" in v["title"] for v in s.values())); chk("alarm ikut terpasang", x.S("__calls.filter(c=>c[0]==='set_alarms').length") > 0)
    x.undo(); x.idle(); chk("satu Urungkan membatalkan semuanya", len(a.rows("tasks")) == n0 and a.one("repeats", title="Olahraga") is None, len(a.rows("tasks")) - n0); chk("kembali ke Cek dulu", "Cek dulu" in p.inner_text("h1") and "Simpan 4 task" in p.inner_text("#vc-save")); p.click("#vc-save"); x.idle(); chk("disimpan lagi setelah diurungkan", len(a.rows("tasks")) > n0 and a.one("tasks", title="Rapat TMMIN bulanan") is not None)
    p.keyboard.press("Control+Shift+M"); chk("draf bersih setelah disimpan", p.input_value("#vc-text") == "" and x.S("Object.keys(localStorage).filter(k=>k.startsWith('timeloo.suara')).length") == 0)
    # catatan AI, teks yang ditambah sesudah disusun, dan tombol yang ditekan selagi teks berdatangan
    st["note"] = "Mengubah task lama dilakukan di aplikasi."; p.fill("#vc-text", "Besok rapat."); p.click("#vc-parse"); p.wait_for_selector(".vc-card"); chk("catatan AI tampil walau ada usulan", "dilakukan di aplikasi" in p.inner_text(".vc")); x.shots("suara-catatan")
    p.click("text=Kembali ke teks"); p.locator("#vc-text").click(); p.keyboard.press("Control+End"); p.keyboard.type(" Beli tinta."); p.locator(".vc-foot .btn", has_text="Lihat 5 usulan").click(); chk("diberi tahu ada teks yang belum disusun", "belum disusun" in p.inner_text(".vc .sub")); x.shots("suara-tambahan"); p.click("#vc-save"); x.idle()
    p.keyboard.press("Control+Shift+M"); p.wait_for_timeout(150); chk("teks tambahan tetap jadi draf", p.input_value("#vc-text") == "Beli tinta.", p.input_value("#vc-text")); x.undo(); x.idle(); chk("diurungkan: usulan dan teksnya kembali", "Cek dulu" in p.inner_text("h1") and x.S("V.d.text") == "Besok rapat. Beli tinta."); p.click("text=Kembali ke teks")
    p.evaluate("()=>{__v.say=['Masuk.'];__v.wait=250}"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(700); p.evaluate("__v.talk(false)"); p.wait_for_function("V.busy"); bx = p.locator("#vc-rec").bounding_box(); p.mouse.move(bx["x"] + 20, bx["y"] + 15); p.mouse.down(); p.wait_for_timeout(600); p.mouse.up(); p.wait_for_timeout(150)
    chk("Selesai tetap kena selagi teks datang", x.S("V.rec") is None and p.input_value("#vc-text").endswith("Masuk."), p.input_value("#vc-text")); x.end("suara")


def suara_widget(br, a, d):
    """Ngobrol dengan Toki dari widget: rekam, tanya jawab, ralat, Loop dan Project baru, simpan, urungkan, ubah. Kejadian antar jendela diteruskan dari sini."""
    x = voice_app(br, say=["Pelajari kertas kerja."], wait=300); p = x.p; L = d["L"]; st = {"code": 200, "wait": 0, "seen": [], "msg": "Saldo AI habis."}
    def reply(r):
        if r.request.method != "POST": return r.continue_()
        b = r.request.post_data_json; st["seen"].append(b); n = len(((b["state"] or {}).get("turns") or []))
        if st["wait"]: time.sleep(st["wait"])
        body = {"say": "Oke.", "ask": False, "options": [], "items": [], "new_loops": [], "new_projects": [], "state": {"key": "k", "turns": [*((b["state"] or {}).get("turns") or []), {"role": "user", "content": b["text"]}, {"role": "assistant", "content": "{}"}]}, **st["out"]}
        r.fulfill(status=st["code"], json=body if st["code"] == 200 else {"detail": st["msg"]}, headers={"Access-Control-Allow-Origin": "*"})
    x.cx.route("**/v1/voice/status", lambda r: r.fulfill(json={"ready": True, "model": "m", "host": "h", "hear": None}, headers={"Access-Control-Allow-Origin": "*"})); x.cx.route("**/v1/voice/chat", reply)
    ST = STUB.replace("SCALE", "1"); w = x.page(300, 276); w.add_init_script(ST); w.goto(U + "/widget.html"); t = x.page(210, 240); t.add_init_script(ST); t.goto(U + "/pet.html"); tb = x.page(330, 440); tb.add_init_script(ST); tb.goto(U + "/talk.html"); tq = x.page(330, 46); tq.add_init_script(ST); tq.goto(U + "/ask.html"); w.wait_for_timeout(500)
    p.evaluate("()=>{window.__mini=[];const e=window.__TAURI__.event,old=e.emit;e.emit=async(n,v)=>{if(n==='voice-mini')window.__mini.push(v);return old&&old(n,v)}}")
    calls = lambda q, c: q.evaluate("(c)=>window.__calls.filter(x=>x[0]===c).length", c); opened = lambda: calls(p, "open_main")
    seen = {w: 0, t: 0, tb: 0, tq: 0}
    def pump(ms=0):
        """Meneruskan perintah widget/Toki ke jendela utama dan keadaannya kembali."""
        end = time.time() + ms / 1000
        while True:
            for q in seen:
                ev = q.evaluate("__ev"); new, seen[q] = ev[seen[q]:], len(ev)
                for k in new: p.evaluate("(k)=>{dailyAction(k)}", k)
            for s in p.evaluate("()=>window.__mini.splice(0)"):
                for q in seen: q.evaluate("(s)=>window.__on['voice-mini']({payload:s})", s)
            tall = [c[1]["on"] for c in w.evaluate("__calls") if c[0] == "widget_tall"]; w.set_viewport_size({"width": 300, "height": 470 if tall and tall[-1] else 276})
            if time.time() >= end: return
            time.sleep(.05)
    def until(f, what, ms=8000):
        end = time.time() + ms / 1000
        while time.time() < end:
            pump()
            if f(): pump(); return True
            time.sleep(.05)
        chk(what, False, (w.inner_text("body"), t.inner_text("#bubble"), p.evaluate("JSON.stringify([V.mini,V.busy,V.queue.length,V.err,K])"))); return False
    btn = lambda s: w.locator(".w-btn", has_text=s); W = lambda n: w.screenshot(path=str(OUT / f"{n}.png")); KS = lambda n: t.screenshot(path=str(OUT / f"{n}.png")); body = lambda: w.inner_text("body"); mic_ = lambda: w.locator("[aria-label='Ngobrol dengan suara'],[aria-label='Catat suara'],[aria-label='Jawab dengan suara']").first.click(); view = p.evaluate("UI.view"); n0 = len(a.rows("tasks"))
    fits = lambda n: chk(f"widget muat: {n}", w.evaluate("()=>{const e=document.querySelector('#w');return e.scrollHeight<=e.clientHeight+1&&e.scrollWidth<=e.clientWidth+1&&document.documentElement.scrollHeight<=innerHeight}"))
    # 1. merekam, jendela utama tetap tersembunyi
    W("toki-0"); mic_(); until(lambda: btn("Selesai").count(), "widget masuk mode merekam"); t.wait_for_timeout(500); KS("toki-suara-rekam"); chk("jendela utama tidak dibuka", opened() == 0 and p.evaluate("UI.view") == view); chk("Toki ikut", "Merekam" in t.inner_text("#bubble"))
    p.evaluate("window.__on['main-hidden']({})"); chk("jendela utama ditutup: rekaman jalan terus", p.evaluate("!!V.rec")); p.evaluate("__v.talk(true)"); pump(1200); p.evaluate("__v.talk(false)"); until(lambda: "Pelajari kertas kerja." in body(), "teks tampil selagi merekam"); W("toki-1-rekam"); fits("merekam")
    kk = ITEM(title="Pelajari kertas kerja 3 FT", project_id="new:N1", plan_id="new:Q1", kind="work", start=day(2) + "T19:00", estimate_min=120, auto=True, unsure=["start"]); lap = ITEM(title="Laporan beres", project_id=L["Tesis"], due=day(4), start=day(4) + "T09:00", estimate_min=15, auto=True)
    news = {"new_loops": [{"id": "new:N1", "code": "N1", "name": "Migas"}], "new_projects": [{"id": "new:Q1", "code": "Q1", "name": "Kertas kerja FT", "loop_id": "new:N1", "target": None, "milestones": [{"title": "Bangka", "target": day(7)}, {"title": "Banggai", "target": None}]}]}
    st["out"] = {"say": "Laporannya yang mana, SLE atau tesis?", "ask": True, "options": ["SLE", "Tesis"], "items": [kk, lap], **news}; st["wait"] = .5; btn("Selesai").click(); until(lambda: w.locator(".w-card").count() == 2, "usulan tampil"); st["wait"] = 0
    W("toki-2-tanya"); fits("bertanya"); b = body(); chk("balasan, pilihan, usulan, dan tempat baru", all(z in b for z in ("Pelajari kertas kerja.", "Laporannya yang mana", "SLE", "Pelajari kertas kerja 3 FT", "Migas, Kertas kerja FT", "Loop baru: Migas", "Project baru: Kertas kerja FT, 2 milestone", "Simpan 2 task")), b); chk("ucapan yang dikirim", st["seen"][0] == {"text": "Pelajari kertas kerja.", "state": None}, st["seen"][0]); chk("belum ada yang tersimpan", len(a.rows("tasks")) == n0 and x.S("S.q.length") == 0 and opened() == 0)
    # 2. jawab dengan tombol, lalu ralat dengan ketikan; AI gagal sekali
    st["out"] = {"say": "Oke, SLE.", "items": [kk, {**lap, "title": "Laporan SLE beres"}], **news}; btn("SLE").first.click(); until(lambda: "Laporan SLE beres" in body(), "jawaban tombol"); chk("percakapan ikut dikirim", st["seen"][1]["text"] == "SLE" and len(st["seen"][1]["state"]["turns"]) == 2)
    st["code"] = 502; w.fill("#w-in", "yang pertama malam jam 8 aja"); w.keyboard.press("Enter"); until(lambda: "Saldo AI habis" in body(), "galat tampil"); W("toki-3-galat"); chk("usulan tidak hilang", w.locator(".w-card").count() == 2); st["code"] = 200; st["out"]["say"] = "Jadi jam 20.00."; st["out"]["items"] = [{**kk, "start": day(2) + "T20:00", "auto": False, "unsure": []}, {**lap, "title": "Laporan SLE beres"}]
    btn("Coba lagi").click(); until(lambda: "Jadi jam 20.00." in body(), "coba lagi"); chk("ucapan tidak dobel", body().count("yang pertama malam jam 8 aja") == 1); W("toki-4-ralat"); fits("ralat"); chk("fokus kembali ke kotak ketik", w.evaluate("document.activeElement.id") in ("w-in", ""))
    w.fill("#w-in", "sedang diketik"); w.locator("#w-in").focus(); p.evaluate("miniTell(true)"); pump(200); chk("ketikan tidak hilang saat keadaan datang lagi", w.input_value("#w-in") == "sedang diketik"); w.fill("#w-in", "")
    # 3. tutup lalu buka lagi, simpan, urungkan, simpan
    w.locator("[aria-label='Tutup obrolan']").click(); until(lambda: btn("Batal").count() == 0 and "BERIKUTNYA" in body(), "ditutup"); W("toki-5-ditutup"); w.locator("[aria-label='Catat suara']").click(); until(lambda: w.locator(".w-card").count() == 2, "dibuka lagi, usulan masih ada"); chk("tidak langsung merekam", p.evaluate("!V.rec"))
    btn("Simpan 2 task").click(); until(lambda: "2 task dan 2 tempat baru disimpan" in body(), "tersimpan"); W("toki-6-simpan"); fits("tersimpan"); x.idle(); lo = a.one("projects", name="Migas"); pl = a.one("plans", name="Kertas kerja FT"); tk = a.one("tasks", title="Pelajari kertas kerja 3 FT"); bl = [v for v in a.rows("blocks").values() if tk and v["task_id"] == tk["id"]]
    chk("Loop, Project, milestone, task, dan sesi di server", lo and pl and tk and pl["loop_id"] == lo["id"] and tk["plan_id"] == pl["id"] and tk["project_id"] == lo["id"] and bl and bl[0]["start"][11:16] == "20:00" and sorted(m["title"] for m in a.rows("milestones").values() if m["plan_id"] == pl["id"]) == ["Banggai", "Bangka"], (lo, pl, tk, bl))
    btn("Urungkan").click(); until(lambda: w.locator(".w-card").count() == 2, "urungkan: obrolan kembali"); x.idle(); chk("satu Urungkan membatalkan semuanya", len(a.rows("tasks")) == n0 and not a.one("projects", name="Migas") and not a.one("plans", name="Kertas kerja FT"))
    btn("Simpan 2 task").click(); until(lambda: "disimpan" in body(), "disimpan lagi"); x.idle(); chk("simpan setelah urungkan berhasil", len(a.rows("tasks")) == n0 + 2 and a.one("projects", name="Migas") is not None); btn("Tutup").click(); until(lambda: "BERIKUTNYA" in body(), "kembali biasa"); chk("ukuran widget kembali", w.viewport_size["height"] == 276 or (pump(100) or w.viewport_size["height"] == 276))
    # 4. ngetik dari awal, lalu Ubah: ke Cek dulu dengan Project baru yang belum ada
    p.evaluate("__v.say=['Salah.']"); w.locator("[aria-label='Catat suara']").click(); until(lambda: btn("Ketik").count(), "merekam lagi"); btn("Ketik").click(); until(lambda: w.locator("#w-in").count(), "mode ketik"); W("toki-7-ketik"); chk("mikrofon mati", p.evaluate("!V.rec&&__v.track.readyState==='ended'")); st["out"] = {"say": "Gue taruh di Project baru.", "items": [ITEM(title="Beli tag", plan_id="new:Q1", project_id=L["Lab"]), ITEM(title="Jam lewat", start=day(-1) + "T09:00")], "new_projects": [{"id": "new:Q1", "code": "Q1", "name": "Rak kedua", "loop_id": L["Lab"], "target": None, "milestones": []}]}
    w.fill("#w-in", "beli tag buat rak kedua"); w.keyboard.press("Enter"); until(lambda: w.locator(".w-card").count() == 2, "usulan kedua"); chk("percakapan baru", st["seen"][-1]["state"] is None); btn("Simpan").click(); until(lambda: opened() == 1, "jam lewat: dibuka di Cek dulu"); tx = p.inner_text(".vc"); x.shots("toki-cek"); chk("Cek dulu berisi usulan Toki", "Cek dulu" in p.inner_text("h1") and "Beli tag" in tx and "Rak kedua" in tx and "sudah lewat" in tx, tx)
    p.locator(".vc-card").nth(1).locator(".btn", has_text="Buang").click(); p.click("#vc-save"); x.idle(); chk("Project baru ikut tersimpan dari Cek dulu", (a.one("tasks", title="Beli tag") or {}).get("plan_id") == (a.one("plans", name="Rak kedua") or {"id": "x"})["id"]); x.undo(); x.idle(); chk("urungkan dari Cek dulu", not a.one("plans", name="Rak kedua") and "Rak kedua" in p.inner_text(".vc")); p.evaluate("voiceClear();UI.view='today';render(true)")
    # 5. Toki: klik kanan, klik sekali untuk selesai, pindah ke widget, lalu kembali
    p.evaluate("__v.say=['Besok ngapain?']"); st["out"] = {"say": "Besok kosong, cuma ada kelas jam 9."}; t.locator("#toki").click(button="right"); KS("toki-suara-menu")
    for hh in (240, 210): t.set_viewport_size({"width": 210, "height": hh}); chk(f"menu Toki muat {hh}", t.evaluate("document.getElementById('menu').getBoundingClientRect().top>=0"))
    t.set_viewport_size({"width": 210, "height": 240}); t.mouse.move(2, 2); t.mouse.click(2, 2); t.locator("#toki").hover(); t.wait_for_timeout(300); KS("toki-pil"); chk("pil ketik dan rekam muncul", t.locator("#pill.show").count() == 1); room = lambda: t.evaluate("__calls.filter(c=>c[0]==='pet_room').pop()[1]"); B = lambda n: tb.screenshot(path=str(OUT / f"{n}.png")); Q = lambda n: tq.screenshot(path=str(OUT / f"{n}.png")); row = lambda: t.evaluate("ANIM[state].row")
    t.click("#p-type"); until(lambda: tq.locator("#w-in").is_visible(), "kotak ketik"); chk("hanya kotak ketik, langsung siap diketik", room() == {"on": True, "panel": False, "typing": True} and tq.evaluate("document.activeElement.id") == "w-in", room()); Q("toki-ketik")
    say = "Laporannya yang mana, SLE atau tesis? Gue taruh hari Selasa pagi dulu ya."; st["out"] = {"say": say, "ask": True, "options": ["SLE", "Tesis"], "items": [{**lap}]}; st["wait"] = .6; tq.fill("#w-in", "laporan beres hari Selasa"); tq.click(".send"); pump(250); chk("balon muncul selagi berpikir, tanpa merebut fokus", room() == {"on": True, "panel": True, "typing": False} and tb.locator(".wait").count() == 1, room()); B("toki-mikir")
    until(lambda: tb.locator(".typing").count() == 1, "huruf mulai muncul"); st["wait"] = 0; t0 = time.time(); half = tb.evaluate("document.querySelector('.typing .w-b.it:last-of-type span')?.textContent||''"); chk("mulut Toki bergerak", row() == 8, row()); B("toki-bicara"); chk("belum semua hurufnya", len(half) < len(say), half); until(lambda: tb.locator(".typing").count() == 0, "selesai bicara", 3000); chk("tidak bertele-tele", time.time() - t0 < 2.2, time.time() - t0); pump(200); chk("teksnya lengkap, mulut berhenti", say in tb.inner_text("body") and row() != 8, (tb.inner_text("body"), row())); tb.wait_for_timeout(250); B("toki-balas")
    fh = [c[1]["height"] for c in tb.evaluate("__calls") if c[0] == "talk_fit"]; chk("tinggi balon mengikuti isi", 120 < fh[-1] < 330, fh); tb.set_viewport_size({"width": 330, "height": int(fh[-1])}); chk("isi balon tidak terpotong", tb.evaluate("()=>{const l=document.getElementById('w-log');return l.scrollHeight<=l.clientHeight+1}")); tb.evaluate("window.__on['room-side']({payload:false})"); tb.wait_for_timeout(200); B("toki-balon-bawah"); tb.evaluate("window.__on['room-side']({payload:true})"); chk("tidak pindah ke widget", calls(p, "pet_to_widget") == 0)
    p.evaluate("miniTell(true)"); pump(100); chk("keadaan yang sama tidak mengulang ketikan", tb.locator(".typing").count() == 0); tb.locator(".w-btn", has_text="Simpan 1 task").click(); until(lambda: "1 task disimpan" in tb.inner_text("body"), "simpan dari Toki"); x.idle(); chk("tersimpan di server", len([v for v in a.rows("tasks").values() if v["title"] == "Laporan beres"]) == 1); tb.locator(".w-btn", has_text="Urungkan").click(); pump(300); x.idle(); chk("diurungkan dari Toki", not a.one("tasks", title="Laporan beres")); tq.locator("#w-in").focus(); tq.keyboard.press("Escape"); pump(300); chk("Esc menutup", room()["on"] is False); p.evaluate("tokiReset();miniTell(true)"); pump(100)
    # klik balon: langsung lengkap
    st["out"] = {"say": "x" * 300}; t.mouse.move(2, 2); t.locator("#toki").hover(); t.wait_for_timeout(200); t.click("#p-type"); until(lambda: tq.locator("#w-in").is_visible(), "ketik lagi"); tq.fill("#w-in", "tes"); tq.keyboard.press("Enter"); until(lambda: tb.locator(".typing").count() == 1, "mulai bicara"); tb.click("#box"); chk("klik balon: teks langsung lengkap", tb.locator(".typing").count() == 0 and "x" * 300 in tb.inner_text("body")); tb.locator("[aria-label='Tutup obrolan']").click(); pump(200); p.evaluate("tokiReset();miniTell(true)"); pump(100)
    # merekam dari pil, klik Toki untuk selesai
    st["out"] = {"say": "Besok kosong, cuma ada kelas jam 9."}; t.mouse.move(2, 2); t.locator("#toki").hover(); t.wait_for_timeout(200); t.click("#p-mic"); until(lambda: "Merekam" in t.inner_text("#bubble"), "Toki merekam"); p.evaluate("__v.talk(true)"); pump(900); t.locator("#toki").click(); until(lambda: "Besok kosong" in tb.inner_text("body"), "jawaban di balon Toki"); chk("widget menampilkan obrolan yang sama", "Besok kosong" in body()); chk("tidak ada tombol Simpan", btn("Simpan").count() == 0); tb.locator("[aria-label='Tutup obrolan']").click(); pump(200)
    # 6. sunyi, mikrofon ditolak, belum diunduh, Batal selagi berpikir
    w.locator("[aria-label='Catat suara']").click(); until(lambda: w.locator("#w-in").count(), "obrolan lama"); w.locator("[aria-label='Mulai obrolan baru']").click(); pump(100); mic_(); until(lambda: btn("Selesai").count(), "merekam sunyi"); btn("Selesai").click(); until(lambda: "Tidak ada suara" in body(), "sunyi: penjelasan"); p.evaluate("__v.mic='NotAllowedError'"); mic_(); until(lambda: "tidak diizinkan" in body(), "mikrofon ditolak: penjelasan"); W("toki-9-ditolak"); fits("galat"); p.evaluate("__v.mic=null;__v.model=false")
    mic_(); until(lambda: btn("Siapkan").count(), "belum diunduh"); n1 = opened(); btn("Siapkan").click(); until(lambda: opened() == n1 + 1, "Siapkan membuka layarnya"); p.wait_for_timeout(200); chk("tombol unduh", "Unduh" in p.inner_text("#vc-rec")); p.evaluate("__v.model=true")
    w.locator("[aria-label='Catat suara']").click(); until(lambda: btn("Ketik").count() or w.locator("#w-in").count(), "buka lagi")
    if btn("Ketik").count(): btn("Ketik").click(); until(lambda: w.locator("#w-in").count(), "ketik")
    st["wait"] = 1; w.fill("#w-in", "halo"); w.keyboard.press("Enter"); pump(200); W("toki-10-mikir")
    if btn("Batal").count(): btn("Batal").click()
    pump(1300); chk("Batal: balasan telat tidak masuk", p.evaluate("!K.ask") and w.locator("#w-in").count() == 1); st["wait"] = 0
    # 7. server lama: cara lama lewat Cek dulu
    x.cx.unroute("**/v1/voice/chat"); x.cx.route("**/v1/voice/chat", lambda r: r.fulfill(status=404, json={"detail": "Not Found"}, headers={"Access-Control-Allow-Origin": "*"}) if r.request.method == "POST" else r.continue_()); x.cx.route("**/v1/voice/parse", lambda r: r.fulfill(json={"items": [ITEM(title="Rapat lab")], "note": ""}, headers={"Access-Control-Allow-Origin": "*"}) if r.request.method == "POST" else r.continue_())
    w.fill("#w-in", "besok rapat lab"); w.keyboard.press("Enter"); until(lambda: p.locator(".vc-card").count() == 1, "server lama: Cek dulu"); chk("isinya sampai", "Rapat lab" in p.inner_text(".vc")); p.evaluate("voiceClear()")
    # 8. Settings
    x.nav("Settings"); g = p.locator(".sgroup", has_text="Aturan buat AI"); g.scroll_into_view_if_needed(); x.shots("toki-settings"); chk("Loop migas tertutup, yang lain terbuka", x.S("[loopRead({id:'x',name:'FT Kertosono'}),loopRead({id:'y',name:'Kuliah'})]") == [False, True]); p.fill("#ai-rules", "Semua FT masuk OnG."); p.fill(f"#ai-loop-{L['OnG']}", "logistik migas"); p.locator(f"[aria-label='AI boleh membaca OnG']").click(); x.idle(); pr = a.rows("prefs"); chk("aturan tersimpan di server", pr["ai.rules"]["value"] == "Semua FT masuk OnG." and pr[f"ai.loop.{L['OnG']}"]["value"] == "logistik migas" and pr[f"ai.read.{L['OnG']}"]["value"] == "1", list(pr))
    pump(200); w.close(); t.close(); tb.close(); tq.close(); x.end("suara_widget")


def suara_sulit(br, a, d):
    """Unduhan, mikrofon bermasalah, pengenal gagal, server lama, AI belum dipasang, offline, ketikan selagi merekam."""
    x = voice_app(br, model=False, dlfail="Unduhan terputus. Cek internet, lalu lanjutkan.", slow=60); p = x.p; H = {"Access-Control-Allow-Origin": "*"}; top = lambda: p.inner_text(".vc-top")
    x.cx.route("**/v1/voice/status", lambda r: r.fulfill(json={"ready": False, "model": None, "host": None}, headers=H)); p.keyboard.press("Control+Shift+M"); p.wait_for_timeout(250); x.shots("suara-unduh"); chk("belum diunduh: ditawarkan, tidak mulai sendiri", "Unduh (190 MB)" in top() and not any(c[0] == "voice_download" for c in x.S("__calls")), top()); chk("AI belum dipasang dijelaskan", "AI belum dipasang" in p.inner_text(".vc-foot"), p.inner_text(".vc-foot"))
    p.fill("#vc-text", "Bayar listrik"); chk("mengetik tetap bisa", p.locator("#vc-parse").is_enabled()); p.click("#vc-rec"); p.wait_for_timeout(130); x.shot("suara-mengunduh"); p.wait_for_function("document.querySelector('.vc-top').innerText.includes('terputus')"); chk("unduhan terputus: lanjutkan", "Lanjutkan unduhan" in top(), top()); x.shots("suara-lanjutkan")
    p.click("#vc-rec"); p.wait_for_timeout(100); p.click("#vc-rec"); p.wait_for_timeout(200); chk("unduhan dibatalkan", "Lanjutkan unduhan" in top() and "terputus" not in top(), top()); p.click("#vc-rec"); p.wait_for_function("document.getElementById('vc-rec').innerText==='Rekam lagi'"); chk("selesai diunduh: langsung bisa merekam", x.S("V.pc.model"))
    for e, s in (("NotAllowedError", "tidak diizinkan"), ("NotFoundError", "Tidak ada mikrofon"), ("NotReadableError", "aplikasi lain")): p.evaluate("(e)=>{__v.mic=e}", e); p.click("#vc-rec"); p.wait_for_timeout(120); chk(f"mikrofon {e}", s in top(), top())
    x.shots("suara-mikrofon"); p.evaluate("()=>{__v.mic=null;__v.say=['Satu.','Dua.'];__v.fail='Pengenal suara gagal (kode 1).'}"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.wait_for_timeout(5700); x.shot("suara-sunyi"); chk("diberi tahu kalau sunyi", p.locator("#vc-quiet").is_visible())
    p.evaluate("__v.talk(true)"); p.wait_for_timeout(1000); p.click("#vc-rec"); p.wait_for_selector(".vc-err >> text=kode 1"); chk("pengenal gagal: suaranya disimpan untuk dicoba lagi", "kode 1" in p.inner_text(".vc-err"), p.inner_text(".vc")); p.locator(".vc-err .btn").click(); p.wait_for_function("document.getElementById('vc-text').value==='Bayar listrik Satu.'", timeout=4000)
    # dicabut, dan mengetik selagi teks bertambah
    p.evaluate("__v.wait=700"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(900); p.evaluate("()=>{const t=__v.track;t.stop();t.dispatchEvent(new Event('ended'))}"); p.wait_for_timeout(80); p.locator("#vc-text").click(); p.keyboard.press("Control+Home"); p.keyboard.type("Jangan lupa "); p.wait_for_function("document.getElementById('vc-text').value.endsWith('Dua.')", timeout=4000); p.keyboard.type("juga ")
    chk("mikrofon dicabut: yang terekam tetap diproses, ketikan tidak terganggu", p.input_value("#vc-text") == "Jangan lupa juga Bayar listrik Satu. Dua." and "terputus" in top(), (p.input_value("#vc-text"), top()))
    p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__on['main-hidden']()"); chk("jendela ditutup: mikrofon mati", x.S("V.rec") is None and p.evaluate("__v.track.readyState") == "ended"); p.evaluate("__v.wait=3000"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(800); p.click("#vc-rec"); p.wait_for_timeout(100); x.shot("suara-proses"); p.click("#vc-rec"); chk("Hentikan memutus pengenal", x.S("__v.cancel") == 1 and p.locator("#vc-parse").is_enabled())
    # galat server
    for code, js, s in ((404, {"detail": "Not Found"}, "Server perlu di-update"), (409, {"detail": "AI belum dipasang di server"}, "AI belum dipasang"), (504, {"detail": "AI tidak menjawab. Coba lagi."}, "AI tidak menjawab"), (200, {"items": [], "note": "Isinya cuma cerita, tidak ada pekerjaan."}, "cuma cerita"), (200, ["ngawur"], "Tidak ada pekerjaan")):
        x.cx.unroute("**/v1/voice/parse"); x.cx.route("**/v1/voice/parse", (lambda code, js: lambda r: r.fulfill(status=code, json=js, headers=H) if r.request.method == "POST" else r.continue_())(code, js)); p.click("#vc-parse"); p.wait_for_timeout(250); chk(f"balasan {code} dijelaskan: {s}", s in p.inner_text(".vc-err") and p.input_value("#vc-text") != "", p.inner_text(".vc-foot"))
    x.offline(True); p.click("#vc-parse"); p.wait_for_timeout(300); chk("offline: teks tetap, bisa dicoba lagi", "Cek koneksi" in p.inner_text(".vc-err") and "Coba lagi" in p.inner_text(".vc-err")); x.offline(False)
    p.evaluate("()=>{const t='kata '.repeat(3000);V.d.text=t;document.getElementById('vc-text').value=t}"); p.click("#vc-parse"); chk("teks terlalu panjang", "paling banyak 12.000" in p.inner_text(".vc-err"), p.inner_text(".vc-foot")); p.locator(".vc-foot .btn", has_text="Hapus").click(); chk("Hapus", p.input_value("#vc-text") == ""); x.undo(); chk("Hapus bisa diurungkan", p.input_value("#vc-text").startswith("kata"))
    x.nav("Settings"); g = p.locator(".sgroup", has_text="Pengenal suara"); g.scroll_into_view_if_needed(); x.shots("suara-settings"); g.locator(".btn", has_text="Hapus").click(); p.wait_for_timeout(200); chk("hapus pengenal suara", "Unduh (190 MB)" in g.inner_text() and not x.S("__v.model"), g.inner_text()); x.end("suara_sulit")


def suara_server(br, a, d):
    """Server asli dengan AI tiruan: ucapan sampai jadi task."""
    from http.server import BaseHTTPRequestHandler, HTTPServer
    out = {"items": [{"title": "Rapat vendor", "loop": "L2", "project": "P1", "kind": "reminder", "priority": 2, "estimate_min": 60, "start": day(2) + "T10:00", "unsure": ["start"], "quote": "lusa jam sepuluh rapat vendor"}, {"title": "Setor tugas", "loop": "L1", "kind": "work", "due": day(3), "estimate_min": 30},
                     {"title": "Lari pagi", "repeat": {"freq": "week", "every": 1, "days": [2, 6], "time": "06:00"}}, {"title": "Kabar vendor", "waiting": {"for": "Vendor", "what": "harga", "chase": day(4)}}], "note": ""}; seen = []
    class H(BaseHTTPRequestHandler):
        def do_POST(s): seen.append(s.rfile.read(int(s.headers["Content-Length"])).decode()); b = json.dumps({"choices": [{"message": {"content": json.dumps(out)}}]}).encode(); s.send_response(200); s.send_header("Content-Length", str(len(b))); s.end_headers(); s.wfile.write(b)
        def log_message(s, *a): pass
    x = voice_app(br); p = x.p; chk("belum pernah ada Groq: tidak dianggap ada", not x.S("cloudOn()")); p.keyboard.press("Control+Shift+M"); p.wait_for_timeout(400); chk("server asli tanpa AI", "AI belum dipasang" in p.inner_text(".vc-foot"), p.inner_text(".vc-foot")); p.fill("#vc-text", "lusa jam sepuluh rapat vendor"); p.click("#vc-parse"); p.wait_for_selector(".vc-err .btn"); chk("409 asli", "pasang-ai.sh" in p.inner_text(".vc-err"))
    w = HTTPServer(("127.0.0.1", 0), H); threading.Thread(target=w.serve_forever, daemon=True).start(); (DIR / "ai.json").write_text(json.dumps({"url": f"http://127.0.0.1:{w.server_port}", "key": "k", "model": "tiruan"})); n0 = len(a.rows("tasks")); p.locator(".vc-err .btn").click(); p.wait_for_selector(".vc-card"); t = p.inner_text(".vc"); x.shots("suara-asli"); chk("usulan dari server asli", "Lab, Lab TPS" in t and "Cek: waktu" in t and "Tiap Sel dan Sab, 06.00" in t and "Menunggu harga dari Vendor" in t and "lusa jam sepuluh" in seen[0], t); chk("menyusun tidak menulis apa pun", len(a.rows("tasks")) == n0)
    p.click("#vc-save"); x.idle(); s = a.one("tasks", title="Rapat vendor"); rp = a.one("repeats", title="Lari pagi"); chk("tersimpan", s and s["plan_id"] == d["plan"] and rp and p.evaluate(REP, rp["id"]) == srv_rep(a, rp["id"]) and a.one("tasks", title="Kabar vendor")["chase"] == day(4)); w.shutdown(); x.end("suara_server")


def suara_groq(br, a, d):
    """Suara lewat server asli ke pengenal tiruan; gagal → pengenal di PC; pilihan PC ini; istilah."""
    from http.server import BaseHTTPRequestHandler, HTTPServer
    seen, box = [], {"code": 200, "text": "Pelajari FT Bangka.", "wait": 0}
    class H(BaseHTTPRequestHandler):
        def do_POST(s):
            seen.append(s.rfile.read(int(s.headers["Content-Length"]))); time.sleep(box["wait"]); b = json.dumps({"text": box["text"]}).encode(); s.send_response(box["code"]); s.send_header("Content-Length", str(len(b))); s.end_headers(); s.wfile.write(b)
        def log_message(s, *a): pass
    w = HTTPServer(("127.0.0.1", 0), H); threading.Thread(target=w.serve_forever, daemon=True).start(); (DIR / "telinga.json").write_text(json.dumps({"url": f"http://127.0.0.1:{w.server_port}", "key": "k", "model": "whisper-large-v3"}))
    x = voice_app(br, model=False, say=["Dari PC."]); p = x.p; val = lambda: p.input_value("#vc-text")
    def talk(ms=900): p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(ms); p.evaluate("__v.talk(false)"); p.wait_for_timeout(200); p.click("#vc-rec"); p.wait_for_function("!V.busy")
    p.keyboard.press("Control+Shift+M"); p.wait_for_function("cloudOn()&&document.getElementById('vc-rec')?.innerText==='Rekam'"); x.shots("groq-siap"); chk("tanpa unduhan sudah bisa merekam, tujuan suaranya ditulis", "Suara dikirim ke 127.0.0.1" in p.inner_text(".vc-foot"), p.inner_text(".vc-foot"))
    talk(); chk("teks dari Groq", val() == "Pelajari FT Bangka." and not any(c[0] == "voice_transcribe" for c in x.S("__calls")), val()); chk("nama Loop, istilah, dan WAV ikut", b"FT Banggai" in seen[0] and b"Tesis" in seen[0] and b"RIFF" in seen[0]); box["text"] = "Laporan hari Minggu."; talk(); chk("teks sebelumnya ikut jadi petunjuk", b"Pelajari FT Bangka." in seen[1] and val() == "Pelajari FT Bangka. Laporan hari Minggu.", val())
    # gagal tanpa pengenal cadangan: suaranya disimpan
    box["code"] = 429; talk(); chk("jatah habis: pesan, suara disimpan", "Jatah pengenal suara" in p.inner_text(".vc-err") and x.S("V.queue.length") == 1, p.inner_text(".vc")); x.shots("groq-galat"); box.update(code=200, text="Lanjut."); p.locator(".vc-err .btn").click(); p.wait_for_function("!V.busy&&!V.queue.length"); chk("Coba lagi berhasil", val().endswith("Lanjut."), val())
    # gagal dengan cadangan: langsung PC, tidak mencoba server lagi selama semenit
    p.evaluate("()=>{__v.model=true;return voiceStatus()}"); x.offline(True); n = len(seen); talk(); chk("offline: pengenal di PC", val().endswith("Dari PC."), val()); x.offline(False); p.evaluate("__v.say=['Lagi.']"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); x.shots("groq-cadangan"); chk("diberi tahu", "kurang teliti" in p.inner_text(".vc-top"), p.inner_text(".vc-top")); p.evaluate("__v.talk(true)"); p.wait_for_timeout(700); p.evaluate("__v.talk(false)"); p.click("#vc-rec"); p.wait_for_function("!V.busy"); chk("semenit tidak mencoba server", val().endswith("Lagi.") and len(seen) == n, val())
    p.evaluate("V.tired=0"); box["text"] = "Pulih."; talk(); chk("kembali ke Groq", val().endswith("Pulih.") and x.S("V.slow") == "", val())
    # Hentikan selagi menunggu Groq
    box.update(wait=2, text="Telat."); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); p.evaluate("__v.talk(true)"); p.wait_for_timeout(700); p.evaluate("__v.talk(false)"); p.click("#vc-rec"); p.wait_for_timeout(1600); p.click("text=Hentikan"); p.wait_for_function("!V.busy"); p.wait_for_timeout(1500); chk("dihentikan: tidak ada teks susulan", val().endswith("Pulih.") and x.S("V.queue.length") == 0 and x.S("V.err") is None, val()); box["wait"] = 0
    # Settings: PC ini, dan istilah
    x.nav("Settings"); g = p.locator(".sgroup", has_text="Suara jadi teks"); g.scroll_into_view_if_needed(); x.shots("groq-settings"); p.fill("#vc-terms", "Banggai, TMMIN"); g.locator("button", has_text="PC ini").click(); x.idle(); chk("istilah tersimpan di server", a.rows("prefs")["voice.terms"]["value"] == "Banggai, TMMIN"); n = len(seen)
    p.keyboard.press("Control+Shift+M"); p.evaluate("__v.say=['Rahasia.']"); chk("PC ini: ditulis tidak dikirim", "Suara diproses di PC ini" in p.inner_text(".vc-foot")); talk(); chk("PC ini: suara tidak keluar", val().endswith("Rahasia.") and len(seen) == n, val()); w.shutdown(); x.end("suara_groq")


def bunyi(br, a, d):
    """Bunyi kecil: kapan berbunyi, diam selama merekam, bisa dimatikan. Yang dicatat Sfx.log adalah yang benar-benar dijadwalkan ke perangkat suara."""
    x = voice_app(br, say=["Besok rapat."]); p = x.p; log = lambda: p.evaluate("Sfx.log.join(' ')"); clear = lambda: p.evaluate("()=>{Sfx.log.length=0}"); wait = p.wait_for_timeout
    x.cx.route("**/v1/voice/status", lambda r: r.fulfill(json={"ready": True, "model": "m", "host": "h", "hear": None}, headers={"Access-Control-Allow-Origin": "*"}))
    x.nav("Settings"); wait(300); row = p.locator(".srow", has_text="Nada dering"); chk("pilihan nada", "Timeloo" in row.inner_text() and "Windows" in row.inner_text()); row.locator("button", has_text="Dengar").click(); row.locator("text=Windows").click(); wait(200)
    chk("nada dikirim ke aplikasi", p.evaluate("JSON.stringify(__calls.filter(c=>c[0]==='tone_try'||(c[0]==='set_setting'&&c[1].key==='own_tone')))") == '[["tone_try",{"on":true}],["tone_try",{"on":false}],["set_setting",{"key":"own_tone","value":false}]]', p.evaluate("JSON.stringify(__calls.slice(-5))")); x.shots("bunyi-settings")
    for n in ("simpan", "rekam-mulai", "rekam-selesai", "gagal", "naik-level"): chk(f"berkas {n}", p.evaluate("(n)=>Sfx.play(n).then(s=>s>0.1&&s<3)", n)); wait(900)
    clear(); p.keyboard.press("Control+Shift+M"); p.wait_for_selector("#vc-rec"); p.click("#vc-rec"); p.wait_for_selector("#vc-time"); chk("aba-aba sebelum mikrofon tersambung", log() == "rekam-mulai", log())
    p.evaluate("Sfx.play('simpan')"); p.evaluate("Sfx.say('Halo semuanya di sana', Date.now())"); wait(300); chk("diam selama merekam", log() == "rekam-mulai", log())
    p.evaluate("__v.talk(true)"); wait(900); p.evaluate("__v.talk(false)"); wait(200); p.click("#vc-rec"); p.wait_for_function("!V.busy"); wait(300); chk("selesai merekam", log() == "rekam-mulai rekam-selesai", log())
    clear(); p.evaluate("()=>{V.err={msg:'uji'};voicePaint(true);voicePaint(true)}"); wait(700); chk("gagal berbunyi sekali", log() == "gagal", log()); p.evaluate("()=>{V.err=null;voiceClear();voicePaint(true)}")
    clear(); p.evaluate("()=>{K.on=true;K.at=Date.now();return Sfx.say('Oke, besok jam sembilan ya. Mau dijadwalkan sekarang?', K.at)}"); chk("Toki ngomong", log() == "ngomong" and p.evaluate("!!Sfx.talk")); p.evaluate("dailyAction('voice:hush')"); chk("dilewati = diam", p.evaluate("Sfx.talk===null"))
    td = p.evaluate("today()"); [a("PATCH", f"/v1/tasks/{i}", {"status": "done"}) for i, t in a.rows("tasks").items() if t["status"] != "done"]; p.evaluate("([t])=>{write([newTask('Satu',{due:t}),newTask('Dua',{due:t})])}", [td]); x.idle(); x.beat(); clear()
    p.evaluate("()=>{const t=Object.values(S.tasks).find(t=>t.title==='Satu');markDone(t)}"); wait(400); chk("belum semua beres: tidak naik level", log() == "", log()); p.evaluate("()=>{const t=Object.values(S.tasks).find(t=>t.title==='Dua');markDone(t)}"); wait(400); chk("semua task hari ini beres: naik level", log() == "naik-level", (log(), p.evaluate("Object.values(S.blocks).filter(b=>isoDate(bStart(b))===today())")))
    x.nav("Settings"); wait(200); p.locator(".srow", has_text="Bunyi kecil").locator("[role=switch],button,input").first.click(); wait(200); clear(); p.evaluate("Sfx.play('simpan')"); p.evaluate("Sfx.say('Halo semuanya', Date.now())"); wait(200); chk("dimatikan = diam", log() == "" and p.evaluate("!Sfx.on()"), log())
    x.end("bunyi")


def main():
    global DIR
    want = sys.argv[1:]; all_ = [layar, milestone_selesai, buat, konflik, offline, pulih, ketahanan, tagih, tinjau, cadangan, hari_ini, today_sulit, berulang, berulang_offline, kapasitas, angka, suara, suara_widget, suara_sulit, suara_server, suara_groq, bunyi, lama_tetap, server_09, server_lama]
    try:
        PROCS.append(subprocess.Popen([sys.executable, "-m", "http.server", str(WEB), "-d", str(ROOT / "desktop/ui")], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)); time.sleep(.8)
        with sync_playwright() as pw:
            br = pw.chromium.launch()
            for f in all_:
                if want and f.__name__ not in want: continue
                print("==", f.__name__, flush=True); t0 = time.time(); DIR = TMP / f.__name__; DIR.mkdir()
                App.srv = list(server(ROOT / "server", API, "t.db"))
                try: a = Api(B).login(); f(br, a, seed(a))
                except Exception as e: traceback.print_exc(limit=2); chk(f"{f.__name__} selesai dijalankan", False, str(e)[:300])
                print(f"   {time.time() - t0:.0f} dtk")
                for c in br.contexts: c.close()
                App.srv[0].kill(); App.srv[0].wait()
    finally:
        for q in PROCS: q.kill()
        shutil.rmtree(TMP, ignore_errors=True)
    print("SEMUA OK" if not FAIL else f"{len(FAIL)} GAGAL: " + "; ".join(FAIL)); sys.exit(bool(FAIL))


if __name__ == "__main__": main()
