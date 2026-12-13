"""Login satu pengguna: password di-hash dengan scrypt, sesi berupa token acak per perangkat
(yang disimpan di database hanya hash-nya)."""

import base64
import hashlib
import hmac
import secrets
import time

from fastapi import Depends, HTTPException, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from . import db

_N, _R, _P = 2**14, 8, 1
bearer = HTTPBearer(auto_error=False)


def hash_password(pw: str) -> str:
    salt = secrets.token_bytes(16)
    dk = hashlib.scrypt(pw.encode(), salt=salt, n=_N, r=_R, p=_P, dklen=32)
    return "scrypt$" + base64.b64encode(salt).decode() + "$" + base64.b64encode(dk).decode()


def verify_password(pw: str, stored: str) -> bool:
    try:
        _, s, h = stored.split("$")
        salt, expected = base64.b64decode(s), base64.b64decode(h)
    except ValueError:
        return False
    dk = hashlib.scrypt(pw.encode(), salt=salt, n=_N, r=_R, p=_P, dklen=len(expected))
    return hmac.compare_digest(dk, expected)


def _token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def create_user(username: str, password: str) -> None:
    with db.tx() as con:
        con.execute(
            "INSERT INTO users(id, username, pw_hash, created_at) VALUES (?,?,?,?) "
            "ON CONFLICT(username) DO UPDATE SET pw_hash = excluded.pw_hash",
            (db.new_id(), username, hash_password(password), db.now_ms()),
        )


def check_password(username: str, password: str) -> bool:
    """Untuk halaman login OAuth (konektor Claude): cek saja, tanpa membuat token perangkat."""
    row = db.get_con().execute("SELECT pw_hash FROM users WHERE username = ?", (username,)).fetchone()
    if row is None or not verify_password(password, row["pw_hash"]):
        time.sleep(1.0)  # perlambat tebak-tebakan password
        return False
    return True


def login(username: str, password: str, device: str) -> str | None:
    row = db.get_con().execute("SELECT id, pw_hash FROM users WHERE username = ?", (username,)).fetchone()
    if row is None or not verify_password(password, row["pw_hash"]):
        time.sleep(1.0)  # perlambat tebak-tebakan password
        return None
    token = "prm_" + secrets.token_urlsafe(32)
    with db.tx() as con:
        con.execute(
            "INSERT INTO tokens(token_hash, user_id, device, created_at) VALUES (?,?,?,?)",
            (_token_hash(token), row["id"], device[:60] or "perangkat", db.now_ms()),
        )
    return token


def logout(token: str) -> None:
    with db.tx() as con:
        con.execute("DELETE FROM tokens WHERE token_hash = ?", (_token_hash(token),))


def current_user(cred: HTTPAuthorizationCredentials | None = Depends(bearer)) -> dict:
    if cred is None or cred.scheme.lower() != "bearer":
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Butuh token", headers={"WWW-Authenticate": "Bearer"})
    con = db.get_con()
    row = con.execute(
        "SELECT t.token_hash, t.device, u.id, u.username FROM tokens t JOIN users u ON u.id = t.user_id "
        "WHERE t.token_hash = ?",
        (_token_hash(cred.credentials),),
    ).fetchone()
    if row is None:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Token tidak valid", headers={"WWW-Authenticate": "Bearer"})
    con.execute("UPDATE tokens SET last_used = ? WHERE token_hash = ?", (db.now_ms(), row["token_hash"]))
    return {"id": row["id"], "username": row["username"], "device": row["device"], "token": cred.credentials}
