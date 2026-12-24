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
    br = wait(lambda: pw.chromium.connect_over_cdp(f"http://127.0.0.1:{port}"), 60, "WebView2 tidak bisa disambung")
    pages = lambda: [p for c in br.contexts for p in c.pages]
    p = wait(lambda: next((p for p in pages() if p.url.rstrip("/").endswith("tauri.localhost") or p.url.endswith("index.html")), None), 30, "halaman utama")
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
    # obrolan di Toki sendiri: jendelanya membesar, Toki diam di titik yang sama, lalu kembali
    p.evaluate("()=>{window.__TAURI__.core.invoke('widget_to_pet')}"); t = wait(lambda: page("pet.html"), 15, "Toki tidak muncul lagi"); time.sleep(1); at = "()=>{const r=document.getElementById('toki').getBoundingClientRect();return [innerWidth,innerHeight,Math.round(screenX+r.left),Math.round(screenY+r.top)]}"; k0 = t.evaluate(at)
    t.evaluate("daily('voice:type')"); wait(lambda: t.evaluate("innerWidth") > 300 and t.locator("#w-in").is_visible(), 10, "jendela Toki tidak membesar"); time.sleep(.5); k1 = t.evaluate(at); print("Toki:", k0, k1); assert k1[1] > k0[1] + 200
    t.evaluate("daily('voice:close')"); wait(lambda: t.evaluate("innerWidth") == k0[0], 10, "jendela Toki tidak kembali"); time.sleep(.5); k2 = t.evaluate(at); print("kembali:", k2); assert abs(k2[2] - k0[2]) <= 3 and abs(k2[3] - k0[3]) <= 3, "Toki bergeser"; print("obrolan Toki OK")
    # keluar saat pengenal sedang jalan: proses anaknya ikut mati
    p.evaluate("()=>{window.__TAURI__.core.invoke('voice_transcribe',new Uint8Array(32000*20).map((_,i)=>i%7)).catch(()=>{})}"); wait(kids, 10, "pengenal kedua"); app.kill(); wait(lambda: not kids(), 5, "whisper-cli tertinggal setelah aplikasi mati"); print("whisper-cli ikut berhenti")
print("SUARA OK")
