"""OAuth 2.1 untuk konektor MCP (Claude).

Kerangka protokol (metadata, /register, /authorize, /token, PKCE S256) ditangani SDK `mcp`;
modul ini hanya menyediakan penyimpanan di SQLite dan halaman login Timeloo.

Alur: Claude mendaftar otomatis (DCR) → membuka /authorize → kami arahkan ke /oauth/login →
pengguna masuk dengan akun Timeloo → kode dikirim ke callback Claude → Claude menukar kode
dengan access token + refresh token (keduanya diputar saat refresh)."""

import hashlib
import html
import json
import os
import secrets
import time

from pydantic import AnyUrl
from starlette.requests import Request
from starlette.responses import HTMLResponse, RedirectResponse, Response

from mcp.server.auth.provider import (
    AccessToken,
    AuthorizationCode,
    AuthorizationParams,
    AuthorizeError,
    RefreshToken,
    RegistrationError,
    TokenError,
    construct_redirect_uri,
)
from mcp.shared.auth import OAuthClientInformationFull, OAuthToken

from . import auth, db

PUBLIC_URL = os.environ.get("PHONEREM_PUBLIC_URL", "https://api.tegariman.my.id").rstrip("/")
SCOPE = "pengingat"
ACCESS_TTL = 7 * 24 * 3600        # 7 hari; Claude memperbarui otomatis dengan refresh token
REFRESH_TTL = 90 * 24 * 3600      # 90 hari, diputar tiap kali dipakai
CODE_TTL = 5 * 60
LOGIN_TTL = 15 * 60

# Hanya callback resmi Claude dan loopback (Claude Code) yang boleh menerima kode.
ALLOWED_REDIRECT_PREFIXES = (
    "https://claude.ai/api/mcp/auth_callback",
    "https://claude.com/api/mcp/auth_callback",
    "http://localhost:",
    "http://127.0.0.1:",
    "http://localhost/",
    "http://127.0.0.1/",
)




def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def ensure_schema() -> None:
    """Tabel OAuth ada di db.SCHEMA (ikut dibuat bersama database)."""


def _redirect_ok(uri: str) -> bool:
    return uri.startswith(ALLOWED_REDIRECT_PREFIXES)


class PengingatOAuthProvider:
    # ---------------------------------------------------------------- klien (DCR)
    async def get_client(self, client_id: str) -> OAuthClientInformationFull | None:
        r = db.get_con().execute("SELECT info FROM oauth_clients WHERE client_id = ?", (client_id,)).fetchone()
        return OAuthClientInformationFull.model_validate_json(r["info"]) if r else None

    async def register_client(self, client_info: OAuthClientInformationFull) -> None:
        uris = [str(u) for u in (client_info.redirect_uris or [])]
        if not uris or not all(_redirect_ok(u) for u in uris):
            raise RegistrationError("invalid_redirect_uri", "Redirect URI tidak diizinkan untuk server pribadi ini")
        with db.tx() as con:
            con.execute("INSERT OR REPLACE INTO oauth_clients(client_id, info, created_at) VALUES (?,?,?)",
                        (client_info.client_id, client_info.model_dump_json(), db.now_ms()))

    # ---------------------------------------------------------------- authorize → halaman login
    async def authorize(self, client: OAuthClientInformationFull, params: AuthorizationParams) -> str:
        if not _redirect_ok(str(params.redirect_uri)):
            raise AuthorizeError("invalid_request", "Redirect URI tidak diizinkan")
        rid = secrets.token_urlsafe(24)
        with db.tx() as con:
            con.execute("DELETE FROM oauth_pending WHERE expires_at < ?", (time.time(),))
            con.execute("INSERT INTO oauth_pending(id, client_id, params, expires_at) VALUES (?,?,?,?)",
                        (rid, client.client_id, params.model_dump_json(), time.time() + LOGIN_TTL))
        return f"{PUBLIC_URL}/oauth/login?req={rid}"

    def complete_login(self, rid: str, subject: str) -> str | None:
        """Dipanggil setelah password benar: buat kode, kembalikan URL callback Claude."""
        con = db.get_con()
        r = con.execute("SELECT * FROM oauth_pending WHERE id = ? AND expires_at > ?", (rid, time.time())).fetchone()
        if r is None:
            return None
        p = AuthorizationParams.model_validate_json(r["params"])
        code = secrets.token_urlsafe(32)
        ac = AuthorizationCode(code=code, scopes=p.scopes or [SCOPE], expires_at=time.time() + CODE_TTL,
                               client_id=r["client_id"], code_challenge=p.code_challenge, redirect_uri=p.redirect_uri,
                               redirect_uri_provided_explicitly=p.redirect_uri_provided_explicitly,
                               resource=p.resource, subject=subject)
        with db.tx() as c2:
            c2.execute("DELETE FROM oauth_pending WHERE id = ?", (rid,))
            c2.execute("INSERT INTO oauth_codes(code_hash, data, expires_at) VALUES (?,?,?)",
                       (_h(code), ac.model_dump_json(), ac.expires_at))
        return construct_redirect_uri(str(p.redirect_uri), code=code, state=p.state)

    def pending_client_name(self, rid: str) -> str | None:
        con = db.get_con()
        r = con.execute("SELECT client_id FROM oauth_pending WHERE id = ? AND expires_at > ?", (rid, time.time())).fetchone()
        if r is None:
            return None
        c = con.execute("SELECT info FROM oauth_clients WHERE client_id = ?", (r["client_id"],)).fetchone()
        info = json.loads(c["info"]) if c else {}
        return info.get("client_name") or "Claude"

    # ---------------------------------------------------------------- kode → token
    async def load_authorization_code(self, client: OAuthClientInformationFull, authorization_code: str):
        r = db.get_con().execute("SELECT data FROM oauth_codes WHERE code_hash = ?", (_h(authorization_code),)).fetchone()
        if r is None:
            return None
        ac = AuthorizationCode.model_validate_json(r["data"])
        if ac.client_id != client.client_id or ac.expires_at < time.time():
            return None
        return ac

    def _issue(self, client_id: str, subject: str, scopes: list[str], resource: str | None) -> OAuthToken:
        access, refresh = "pma_" + secrets.token_urlsafe(32), "pmr_" + secrets.token_urlsafe(32)
        now = int(time.time())
        with db.tx() as con:
            con.execute("DELETE FROM oauth_tokens WHERE expires_at < ?", (now,))
            for tok, kind, ttl, pair in ((access, "access", ACCESS_TTL, refresh), (refresh, "refresh", REFRESH_TTL, access)):
                con.execute(
                    "INSERT INTO oauth_tokens(token_hash, kind, client_id, subject, scopes, resource, pair_hash, expires_at, created_at) "
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                    (_h(tok), kind, client_id, subject, " ".join(scopes), resource, _h(pair), now + ttl, db.now_ms()))
        return OAuthToken(access_token=access, token_type="Bearer", expires_in=ACCESS_TTL,
                          refresh_token=refresh, scope=" ".join(scopes))

    async def exchange_authorization_code(self, client: OAuthClientInformationFull, authorization_code: AuthorizationCode) -> OAuthToken:
        with db.tx() as con:  # kode hanya sekali pakai
            n = con.execute("DELETE FROM oauth_codes WHERE code_hash = ?", (_h(authorization_code.code),)).rowcount
        if not n:
            raise TokenError("invalid_grant", "Kode sudah dipakai atau kedaluwarsa")
        return self._issue(client.client_id, authorization_code.subject or "", authorization_code.scopes, authorization_code.resource)

    async def load_refresh_token(self, client: OAuthClientInformationFull, refresh_token: str):
        r = db.get_con().execute(
            "SELECT * FROM oauth_tokens WHERE token_hash = ? AND kind = 'refresh' AND expires_at > ?",
            (_h(refresh_token), int(time.time()))).fetchone()
        if r is None or r["client_id"] != client.client_id:
            return None
        return RefreshToken(token=refresh_token, client_id=r["client_id"], scopes=r["scopes"].split(),
                            expires_at=r["expires_at"], resource=r["resource"], subject=r["subject"])

    async def exchange_refresh_token(self, client: OAuthClientInformationFull, refresh_token: RefreshToken, scopes: list[str]) -> OAuthToken:
        with db.tx() as con:  # putar: refresh lama dan access pasangannya dicabut
            r = con.execute("SELECT pair_hash FROM oauth_tokens WHERE token_hash = ?", (_h(refresh_token.token),)).fetchone()
            if r is None:
                raise TokenError("invalid_grant", "Refresh token tidak valid")
            con.execute("DELETE FROM oauth_tokens WHERE token_hash IN (?, ?)", (_h(refresh_token.token), r["pair_hash"]))
        return self._issue(client.client_id, refresh_token.subject or "", scopes or refresh_token.scopes, refresh_token.resource)

    # ---------------------------------------------------------------- verifikasi & cabut
    async def load_access_token(self, token: str) -> AccessToken | None:
        r = db.get_con().execute(
            "SELECT * FROM oauth_tokens WHERE token_hash = ? AND kind = 'access' AND expires_at > ?",
            (_h(token), int(time.time()))).fetchone()
        if r is None:
            return None
        return AccessToken(token=token, client_id=r["client_id"], scopes=r["scopes"].split(),
                           expires_at=r["expires_at"], resource=r["resource"], subject=r["subject"])

    async def revoke_token(self, token) -> None:
        with db.tx() as con:
            r = con.execute("SELECT pair_hash FROM oauth_tokens WHERE token_hash = ?", (_h(token.token),)).fetchone()
            if r:
                con.execute("DELETE FROM oauth_tokens WHERE token_hash IN (?, ?)", (_h(token.token), r["pair_hash"]))


provider = PengingatOAuthProvider()

# ------------------------------------------------------------------ halaman login (gaya Timeloo)
_PAGE = """<!doctype html><html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Masuk · Timeloo</title><style>
body{{margin:0;min-height:100vh;display:grid;place-items:center;background:#F5F4ED;color:#3D3929;font-family:"Segoe UI",system-ui,-apple-system,sans-serif}}
.c{{width:min(380px,92vw);background:#FAF9F5;border:1px solid #E3E0D4;border-radius:18px;padding:28px;box-sizing:border-box;display:flex;flex-direction:column;gap:14px}}
h1{{margin:0;font-family:Georgia,"Source Serif 4",serif;font-weight:600;font-size:28px}}
p{{margin:0;color:#6B6858;line-height:1.5;font-size:14px}}
label{{display:flex;flex-direction:column;gap:4px;font-size:12px;color:#6B6858}}
input{{height:40px;border:1px solid #E3E0D4;border-radius:10px;padding:0 10px;font:inherit;font-size:15px;color:#3D3929;background:#fff}}
input:focus{{outline:2px solid #D87756;outline-offset:1px}}
button{{height:42px;border:0;border-radius:10px;background:#D87756;color:#1F1E1D;font:inherit;font-weight:600;font-size:15px;cursor:pointer}}
.err{{background:#F7E1DB;color:#A33A22;border-radius:10px;padding:9px 12px;font-size:13px}}
.logo{{width:56px;height:56px}}
.wm{{height:34px;width:auto;display:block}}
</style></head><body><form class="c" method="post" action="/oauth/login">
<img class="logo" src="/oauth/logo.svg" alt="">
<h1><img class="wm" src="/oauth/wordmark.svg" alt="Timeloo"></h1>
<p><b>{client}</b> meminta akses untuk membaca dan mengatur task serta jadwalmu.</p>
{error}
<input type="hidden" name="req" value="{req}">
<label>Username<input name="username" autocomplete="username" required autofocus></label>
<label>Password<input name="password" type="password" autocomplete="current-password" required></label>
<button type="submit">Izinkan &amp; masuk</button>
</form></body></html>"""

_LOGO = os.path.join(os.path.dirname(__file__), "logo.svg")
_WORDMARK = os.path.join(os.path.dirname(__file__), "wordmark.svg")


def _page(req: str, client: str, error: str = "") -> HTMLResponse:
    err = f'<div class="err">{html.escape(error)}</div>' if error else ""
    return HTMLResponse(_PAGE.format(client=html.escape(client), error=err, req=html.escape(req)),
                        headers={"Cache-Control": "no-store", "X-Frame-Options": "DENY"})


async def login_page(request: Request) -> Response:
    if request.method == "GET":
        rid = request.query_params.get("req", "")
        name = provider.pending_client_name(rid)
        if name is None:
            return HTMLResponse("<p style='font-family:sans-serif'>Permintaan login kedaluwarsa. Ulangi dari Claude.</p>", status_code=400)
        return _page(rid, name)
    form = await request.form()
    rid, user, pw = str(form.get("req", "")), str(form.get("username", "")).strip(), str(form.get("password", ""))
    name = provider.pending_client_name(rid)
    if name is None:
        return HTMLResponse("<p style='font-family:sans-serif'>Permintaan login kedaluwarsa. Ulangi dari Claude.</p>", status_code=400)
    if not auth.check_password(user, pw):
        return _page(rid, name, "Username atau password salah.")
    url = provider.complete_login(rid, user)
    if url is None:
        return HTMLResponse("<p style='font-family:sans-serif'>Permintaan login kedaluwarsa. Ulangi dari Claude.</p>", status_code=400)
    return RedirectResponse(url, status_code=302)


def _svg(path: str) -> Response:
    try:
        return Response(open(path, "rb").read(), media_type="image/svg+xml", headers={"Cache-Control": "max-age=86400"})
    except OSError:
        return Response(status_code=404)


async def logo(request: Request) -> Response:
    return _svg(_LOGO)


async def wordmark(request: Request) -> Response:
    return _svg(_WORDMARK)
