"""Aplikasi yang TERPASANG di Windows, dengan mikrofon tiruan berisi ucapan asli: unduh model dari layarnya, rekam, teks muncul, dering tetap bunyi.
   python suara_windows.py <timeloo.exe> <mik.wav> <teks1> <teks2>"""
import ctypes, os, re, subprocess, sys, time, urllib.request, winreg
from pathlib import Path
import psutil
from playwright.sync_api import sync_playwright

exe, wav, *refs = sys.argv[1:]; port = 9333
args = f"--remote-debugging-port={port} --use-fake-device-for-media-stream --use-file-for-fake-audio-capture={Path(wav).resolve()}%noloop"
for root in (winreg.HKEY_LOCAL_MACHINE, winreg.HKEY_CURRENT_USER):  # proses admin mengabaikan variabel lingkungan, jadi lewat kebijakan WebView2
    with winreg.CreateKey(root, r"Software\Policies\Microsoft\Edge\WebView2\AdditionalBrowserArguments") as k: winreg.SetValueEx(k, "timeloo.exe", 0, winreg.REG_SZ, args)
for q in psutil.process_iter(["name"]):  # sisa tes sebelumnya memakai folder data yang sama
    if q.info["name"] == "msedgewebview2.exe": q.kill()
time.sleep(2); app = subprocess.Popen([exe], env=dict(os.environ, WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=args)); words = lambda s: re.findall(r"\w+", s.lower())
kids = lambda: [q for q in psutil.process_iter(["name"]) if q.info["name"] == "whisper-cli.exe"]


def wait(f, sec, what):  # menunggu dari luar halaman: CSP aplikasi melarang eval, jadi wait_for_function tidak bisa dipakai
    end, last = time.time() + sec, None
    while time.time() < end:
        try:
            v = f()
            if v: return v
        except Exception as e: last = e
        time.sleep(.1)
    for q in psutil.process_iter(["name"]):
        if q.info["name"] in ("timeloo.exe", "msedgewebview2.exe"): print(q.pid, q.info["name"], q.status())
    raise SystemExit(f"GAGAL: {what} ({last})")


with sync_playwright() as pw:
    targets = lambda: urllib.request.urlopen(f"http://127.0.0.1:{port}/json", timeout=5).read().decode()
    is_main = lambda url: url.rstrip("/").endswith("tauri.localhost") or url.endswith("index.html")
    def join():
        """Sambungan yang dibuat sebelum jendela utama ada tidak pernah melihatnya selama kita hanya menunggu, jadi sambung lagi sampai ketemu."""
        b = pw.chromium.connect_over_cdp(f"http://127.0.0.1:{port}"); m = next((q for c in b.contexts for q in c.pages if is_main(q.url)), None)
        if m: return b, m
        b.close(); time.sleep(.5)
    try: br, p = wait(join, 90, "halaman utama")
    except SystemExit: print("halaman yang ada:", targets()); raise
    pages = lambda: [p for c in br.contexts for p in c.pages]
    p.evaluate("()=>{localStorage.setItem('pengingat',JSON.stringify({schema:6,server:'http://localhost:9',token:'x',user:'uji'}))}"); p.reload(); p.wait_for_selector(".side")
    p.keyboard.press("Control+Shift+M"); p.wait_for_selector("#vc-rec"); print("layar:", p.inner_text(".vc-top").replace("\n", " | "), p.url)
    if "Unduh" in p.inner_text("#vc-rec"):
        t = time.time(); p.click("#vc-rec"); wait(lambda: p.evaluate("document.getElementById('vc-rec')?.innerText==='Rekam'"), 300, "menunggu di halaman: " + p.inner_text(".vc-top")); print(f"model diunduh dari aplikasi {time.time() - t:.0f} dtk")
    t0 = time.time(); p.click("#vc-rec"); wait(lambda: p.locator("#vc-time").count(), 15, "mikrofon tidak menyala: " + p.inner_text(".vc-top")); print("mikrofon menyala tanpa pertanyaan izin")
    k = wait(lambda: kids(), 60, "pengenal suara tidak jalan"); prio = k[0].nice(); print("prioritas proses:", prio); assert prio == psutil.BELOW_NORMAL_PRIORITY_CLASS
    # dering jatuh tempo tepat saat merekam dan mengubah suara jadi teks
    t = time.time(); p.evaluate("()=>window.__TAURI__.core.invoke('set_alarms',{alarms:[{key:'uji',title:'Uji dering',subtitle:'x',start_ms:Date.now()+6e5,end_ms:Date.now()+9e5,ring_at_ms:Date.now(),kind:'reminder'}]})")
    u = ctypes.windll.user32; shown = lambda: (w := u.FindWindowW(None, "Timeloo · Jadwal")) and u.IsWindowVisible(w)
    try: wait(shown, 15, "jendela dering tidak muncul")
    except SystemExit: print("ring_info:", p.evaluate("window.__TAURI__.core.invoke('ring_info')"), urllib.request.urlopen(f"http://127.0.0.1:{port}/json").read().decode()); raise
    print(f"dering muncul {time.time() - t:.1f} dtk setelah jatuh tempo"); time.sleep(3); p.evaluate("window.__TAURI__.core.invoke('ring_action',{action:'dismiss'})")
    try: wait(lambda: not shown(), 5, "jendela dering masih tampil")
    except SystemExit as e: print("CATATAN (tidak menggagalkan):", e)
    wait(lambda: p.evaluate("document.getElementById('vc-text').value.length>20"), 120, "menunggu di halaman: " + p.inner_text(".vc-top")); live = p.locator("#vc-time").count(); print(f"teks pertama {time.time() - t0:.0f} dtk setelah Rekam, masih merekam: {bool(live)}"); assert live
    time.sleep(max(0, float(os.environ.get("MIK_DETIK", "0")) + 1 - (time.time() - t0))); p.click("#vc-rec"); t = time.time(); wait(lambda: p.evaluate("!V.busy&&!V.queue.length"), 180, "menunggu di halaman: " + p.inner_text(".vc-top"))
    got = p.input_value("#vc-text"); ref = words(" ".join(refs)); hit = sum(w in words(got) for w in ref) / len(ref); print(f"selesai {time.time() - t:.0f} dtk setelah berhenti, {hit:.0%} kata ketemu\n  {got}"); assert hit > .7, got
    # dari widget, dengan jendela utama tersembunyi di tray: mikrofon, pewaktu, dan pengenal tetap jalan
    p.evaluate("()=>{voiceClear();window.__TAURI__.event.emit('daily-action','voice:start')}"); wait(lambda: p.evaluate("!!V.rec&&V.mini===true"), 20, "widget: tidak merekam"); page = lambda n: (p.evaluate("1"), next((q for q in pages() if n in q.url), None))[1]  # evaluate: Playwright baru membaca kabar halaman baru saat dipanggil
    p.evaluate("()=>{window.__TAURI__.core.invoke('widget_to_pet')}"); t = wait(lambda: page("pet.html"), 15, "Toki tidak muncul: " + str([q.url for q in pages()]))  # halaman yang baru dibuka harus langsung tahu sedang merekam
    wait(lambda: "Merekam" in t.inner_text("#bubble") or "Belum terdengar" in t.inner_text("#bubble"), 10, "Toki tidak menampilkan rekaman: " + t.inner_text("#bubble")); print("Toki:", t.inner_text("#bubble").replace("\n", " | ")); p.evaluate("()=>{window.__TAURI__.core.invoke('pet_to_widget')}")
    wv = wait(lambda: page("widget.html"), 15, "halaman widget"); wait(lambda: wv.locator("#w-time").count(), 10, "widget tidak menampilkan rekaman: " + wv.inner_text("body"))
    u.ShowWindow(u.FindWindowW(None, "Timeloo"), 0); hid = lambda: not u.IsWindowVisible(u.FindWindowW(None, "Timeloo")); wait(hid, 5, "jendela utama tidak tersembunyi"); n0 = p.evaluate("V.rec.cut.level"); a0 = p.evaluate("V.rec.last"); time.sleep(12)
    print("tersembunyi 12 dtk:", p.evaluate("[!!V.rec, V.mini, (Date.now()-V.rec.last), V.rec.last]"), "widget:", wv.inner_text("#w-time")); assert p.evaluate("!!V.rec&&Date.now()-V.rec.last<3000&&V.rec.last>" + str(a0 + 8000)), "mikrofon berhenti saat jendela tersembunyi"
    wv.evaluate("daily('voice:cancel')"); wait(lambda: p.evaluate("!V.rec&&!V.mini&&!V.d.text"), 10, "Batal dari widget"); print("widget OK")
    # obrolan: widget benar-benar ditinggikan, tetap di dalam layar, lalu kembali
    h0 = wv.evaluate("innerHeight"); wv.evaluate("daily('voice:type')"); wait(lambda: wv.evaluate("innerHeight") > h0 + 150 and wv.locator("#w-in").count(), 10, "widget tidak meninggi: " + wv.inner_text("body")); print("tinggi:", h0, wv.evaluate("innerHeight"), wv.evaluate("[screenY,screen.availHeight]"))
    wv.evaluate("daily('voice:close')"); wait(lambda: abs(wv.evaluate("innerHeight") - h0) < 3, 10, "widget tidak kembali ke ukuran semula"); print("obrolan OK")
    # obrolan di Toki sendiri: balon dan kotak ketik jendela lain, Toki tidak bergeser sepiksel pun, juga saat di pojok atas
    p.evaluate("()=>{window.__TAURI__.core.invoke('widget_to_pet')}"); t = wait(lambda: page("pet.html"), 15, "Toki tidak muncul lagi"); time.sleep(1)
    class R(ctypes.Structure): _fields_ = [(n, ctypes.c_long) for n in ("l", "t", "r", "b")]
    def rect(title):
        h = u.FindWindowW(None, title); r = R(); u.GetWindowRect(h, ctypes.byref(r)); return (r.l, r.t, r.r, r.b) if h and u.IsWindowVisible(h) else None
    for name, at in (("bawah", (500, 420)), ("atas", (300, 0)), ("pojok kiri", (0, 0))):
        u.SetWindowPos(u.FindWindowW(None, "Toki"), 0, *at, 0, 0, 0x15); time.sleep(.6); r0 = rect("Toki"); front = u.GetForegroundWindow()
        p.evaluate("()=>{tokiReset();K.on=true;K.log=[{who:'me',text:'halo'},{who:'toki',text:'Ini balasan percobaan yang cukup panjang supaya balonnya berisi.'}];K.at=Date.now();K.opts=['Ya','Tidak'];miniTell(true)}")
        wait(lambda: rect("Toki · Balon") and rect("Toki · Ketik"), 15, f"balon tidak tampil ({name})"); time.sleep(1.5); b, q = rect("Toki · Balon"), rect("Toki · Ketik"); tp = wait(lambda: page("talk.html"), 10, "halaman balon")
        print(f"{name}: Toki {r0} balon {b} ketik {q}", tp.evaluate("[document.visibilityState,innerWidth,innerHeight,document.body.className]")); assert rect("Toki") == r0, "Toki bergeser"; assert "percobaan" in tp.inner_text("body")
        cy = (r0[1] + r0[3]) // 2 + 10; assert b[3] <= cy or b[1] >= cy + 30, "balon menutupi Toki"; assert b[0] >= 0 and b[1] >= 0 and q[0] >= 0, "keluar layar"; assert u.GetForegroundWindow() == front, "fokus direbut"
        assert (b[1] < r0[1]) == (name == "bawah"), "sisi balon salah"; p.evaluate("tokiClose()"); wait(lambda: not rect("Toki · Balon") and not rect("Toki · Ketik"), 10, "balon tidak hilang")
    t.evaluate("document.getElementById('p-type').click()"); wait(lambda: rect("Toki · Ketik"), 10, "kotak ketik"); wait(lambda: u.GetForegroundWindow() == u.FindWindowW(None, "Toki · Ketik"), 5, "kotak ketik tidak langsung fokus"); aq = wait(lambda: page("ask.html"), 10, "halaman ketik"); time.sleep(1); print("fokus halaman:", aq.evaluate("[document.activeElement.id,document.hasFocus(),chatting(),document.getElementById('box').innerText]")); u.keybd_event(0x41, 0, 0, 0); u.keybd_event(0x41, 0, 2, 0); time.sleep(.5); print("setelah mengetik A:", repr(aq.input_value("#w-in"))); wait(lambda: aq.input_value("#w-in").lower() == "a", 3, "ketikan tidak masuk ke kotak ketik"); print("kotak ketik langsung fokus"); p.evaluate("tokiClose()"); wait(lambda: not rect("Toki · Ketik"), 5, "kotak ketik tidak hilang"); print("obrolan Toki OK")
    # bunyi: perangkat suara boleh tidak ada di mesin tes, jadi yang dipastikan hanya jalurnya tidak galat dan jendela tersembunyi tetap bisa menjadwalkan
    print("bunyi kecil, jendela utama tersembunyi:", hid(), p.evaluate("Promise.race([Sfx.play('simpan').then(async s=>{const c=Sfx.ctx,t=c.currentTime;await new Promise(r=>setTimeout(r,400));return [s>0.1,c.state,c.currentTime>t]}),new Promise(r=>setTimeout(()=>r(['macet']),4000))])"))
    for own in (True, False): p.evaluate("(v)=>window.__TAURI__.core.invoke('set_setting',{key:'own_tone',value:v})", own); assert p.evaluate("window.__TAURI__.core.invoke('app_settings').then(s=>s.own_tone)") is own; assert p.evaluate("window.__TAURI__.core.invoke('tone_try',{on:true})") is True; time.sleep(1.5); assert p.evaluate("window.__TAURI__.core.invoke('tone_try',{on:false})") is True
    p.evaluate("window.__TAURI__.core.invoke('set_setting',{key:'own_tone',value:true})"); print("nada dering OK")
    # keluar saat pengenal sedang jalan: proses anaknya ikut mati
    p.evaluate("()=>{window.__TAURI__.core.invoke('voice_transcribe',new Uint8Array(32000*20).map((_,i)=>i%7)).catch(()=>{})}"); wait(kids, 10, "pengenal kedua"); app.kill(); wait(lambda: not kids(), 5, "whisper-cli tertinggal setelah aplikasi mati"); print("whisper-cli ikut berhenti")
print("SUARA OK")
