from datetime import datetime, timedelta, timezone
from hashlib import sha256
import json
import os
from pathlib import Path
import secrets
from typing import Annotated
from uuid import uuid4

from cryptography.exceptions import InvalidKey
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id
from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

from server.schemas import Credentials, HistoryVersion, Profile, Registration, Token
from server.polza import AcousticSummary, PolzaClient, PolzaError, PolzaResult


TOKEN_LIFETIME = timedelta(days=30)
AUTH_HEADER = {"WWW-Authenticate": "Bearer"}
REGISTRATION_CONSENT = json.loads((Path(__file__).parent / "legal" / "registration-consent.json").read_text(encoding="utf-8"))
REGISTRATION_CONSENT_VERSION = REGISTRATION_CONSENT["version"]
REGISTRATION_CONSENT_SHA256 = sha256(
    json.dumps(REGISTRATION_CONSENT, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
).hexdigest()


def hash_password(password: str) -> str:
    return Argon2id(
        salt=secrets.token_bytes(16), length=32, iterations=2, lanes=1, memory_cost=19 * 1024
    ).derive_phc_encoded(password.encode("utf-8"))


def initialize_database(dsn: str) -> None:
    with psycopg.connect(dsn) as db:
        for migration in sorted(Path(__file__).parent.glob("[0-9][0-9][0-9]_*.sql")):
            db.execute(migration.read_text(encoding="utf-8"))


def create_app(database_url: str | None = None, polza: PolzaClient | None = None) -> FastAPI:
    dsn = database_url or os.environ["DATABASE_URL"]
    app = FastAPI(title="CarDiagnostics", version="1", docs_url=None, redoc_url=None, openapi_url=None)
    bearer = HTTPBearer(auto_error=False)
    dummy_password_hash = hash_password(secrets.token_urlsafe(32))
    polza = polza or PolzaClient.from_env()
    daily_limit = int(os.getenv("POLZA_DAILY_LIMIT", "60"))
    account_limit = int(os.getenv("POLZA_ACCOUNT_DAILY_LIMIT", "10"))

    def connect():
        return psycopg.connect(dsn, row_factory=dict_row, connect_timeout=5)

    @app.middleware("http")
    async def disable_caching(request: Request, call_next):
        response = await call_next(request)
        if request.url.path.startswith("/v1/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(RequestValidationError)
    async def invalid_input(_request: Request, _error: RequestValidationError):
        # Validation errors can contain the submitted password or entire history.
        return JSONResponse(status_code=422, content={"detail": "Invalid request data."})

    def issue_token(db, account_id, username, display_name=None) -> Token:
        token = secrets.token_urlsafe(32)
        expires_at = datetime.now(timezone.utc) + TOKEN_LIFETIME
        db.execute("DELETE FROM account_tokens WHERE account_id = %s AND expires_at <= now()", (account_id,))
        db.execute(
            "INSERT INTO account_tokens (token_hash, account_id, expires_at) VALUES (%s, %s, %s)",
            (sha256(token.encode()).digest(), account_id, expires_at),
        )
        return Token(account_id=account_id, username=username, access_token=token,
                     expires_at=expires_at, display_name=display_name)

    def authenticate(credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)]):
        if credentials is None or len(credentials.credentials) != 43 or not credentials.credentials.isascii():
            raise HTTPException(401, "Session expired. Sign in again.", headers=AUTH_HEADER)
        token_hash = sha256(credentials.credentials.encode("ascii")).digest()
        with connect() as db:
            token = db.execute(
                "SELECT account_id FROM account_tokens WHERE token_hash = %s AND expires_at > now()",
                (token_hash,),
            ).fetchone()
        if token is None:
            raise HTTPException(401, "Session expired. Sign in again.", headers=AUTH_HEADER)
        return token["account_id"], token_hash

    @app.get("/health")
    def health():
        with connect() as db:
            db.execute("SELECT 1 FROM account_history LIMIT 1")
        return {"status": "ok"}

    @app.post("/v1/register", response_model=Token, status_code=201)
    def register(credentials: Registration):
        if not credentials.consent_accepted or not credentials.consent_version:
            raise HTTPException(422, "REGISTRATION_CONSENT_REQUIRED")
        if credentials.consent_version != REGISTRATION_CONSENT_VERSION:
            raise HTTPException(422, "REGISTRATION_CONSENT_VERSION_MISMATCH")
        account_id = uuid4()
        username = credentials.username.lower()
        password_hash = hash_password(credentials.password)
        with connect() as db:
            inserted = db.execute(
                """INSERT INTO accounts (id, username, password_hash, display_name) VALUES (%s, %s, %s, %s)
                   ON CONFLICT (username) DO NOTHING RETURNING id""",
                (account_id, username, password_hash, credentials.display_name),
            ).fetchone()
            if inserted is None:
                raise HTTPException(409, "Username is already taken.")
            db.execute("INSERT INTO account_history (account_id) VALUES (%s)", (account_id,))
            db.execute(
                """INSERT INTO registration_consents (account_id, document_version, document_sha256)
                   VALUES (%s, %s, %s)""",
                (account_id, REGISTRATION_CONSENT_VERSION, REGISTRATION_CONSENT_SHA256),
            )
            return issue_token(db, account_id, username, credentials.display_name)

    @app.post("/v1/login", response_model=Token)
    def login(credentials: Credentials):
        with connect() as db:
            account = db.execute(
                "SELECT id, username, password_hash, display_name FROM accounts WHERE username = %s",
                (credentials.username.lower(),),
            ).fetchone()
        password_hash = account["password_hash"] if account else dummy_password_hash
        try:
            Argon2id.verify_phc_encoded(credentials.password.encode("utf-8"), password_hash)
        except InvalidKey:
            raise HTTPException(401, "Incorrect username or password.", headers=AUTH_HEADER) from None
        if account is None:
            raise HTTPException(401, "Incorrect username or password.", headers=AUTH_HEADER)
        with connect() as db:
            return issue_token(db, account["id"], account["username"], account["display_name"])

    @app.post("/v1/logout", status_code=204)
    def logout(account=Depends(authenticate)):
        account_id, token_hash = account
        with connect() as db:
            db.execute("DELETE FROM account_tokens WHERE account_id = %s AND token_hash = %s", (account_id, token_hash))
        return Response(status_code=204)

    @app.get("/v1/profile", response_model=Profile)
    def read_profile(account=Depends(authenticate)):
        with connect() as db:
            return db.execute("SELECT display_name FROM accounts WHERE id = %s", (account[0],)).fetchone()

    @app.put("/v1/profile", response_model=Profile)
    def update_profile(profile: Profile, account=Depends(authenticate)):
        with connect() as db:
            return db.execute(
                "UPDATE accounts SET display_name = %s WHERE id = %s RETURNING display_name",
                (profile.display_name, account[0])
            ).fetchone()

    @app.get("/v1/history", response_model=HistoryVersion)
    def read_history(account=Depends(authenticate)):
        with connect() as db:
            row = db.execute(
                "SELECT revision, content FROM account_history WHERE account_id = %s", (account[0],)
            ).fetchone()
        return {"revision": row["revision"], "history": row["content"]}

    @app.post("/v1/diagnostics/polza", response_model=PolzaResult)
    def analyze_with_polza(summary: AcousticSummary, account=Depends(authenticate)):
        if polza is None:
            raise HTTPException(503, "POLZA_NOT_CONFIGURED")
        candidate = summary.supported_class()
        if candidate is None:
            return PolzaResult(model=polza.model, class_id=None,
                               explanation="Акустические фрагменты дали разные результаты.")
        with connect() as db:
            for subject, limit in (("all", daily_limit), (str(account[0]), account_limit)):
                if limit < 1:
                    raise HTTPException(429, "POLZA_RATE_LIMIT")
                allowed = db.execute(
                    """INSERT INTO polza_usage (utc_day, subject, request_count)
                       VALUES ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date, %s, 1)
                       ON CONFLICT (utc_day, subject) DO UPDATE SET request_count = polza_usage.request_count + 1
                       WHERE polza_usage.request_count < %s RETURNING request_count""", (subject, limit)
                ).fetchone()
                if allowed is None:
                    raise HTTPException(429, "POLZA_RATE_LIMIT")
        try:
            return polza.analyze(summary, candidate)
        except PolzaError as error:
            raise HTTPException(error.status, error.code) from None

    @app.put("/v1/history", response_model=HistoryVersion)
    def replace_history(change: HistoryVersion, account=Depends(authenticate)):
        content = change.history.model_dump(mode="json")
        with connect() as db:
            current = db.execute(
                "SELECT revision, content FROM account_history WHERE account_id = %s FOR UPDATE", (account[0],)
            ).fetchone()
            if current["content"] == content:
                return {"revision": current["revision"], "history": content}
            if current["revision"] != change.revision:
                raise HTTPException(409, {"message": "History changed on another device.", "revision": current["revision"]})
            saved = db.execute(
                """UPDATE account_history SET content = %s, revision = revision + 1
                   WHERE account_id = %s RETURNING revision""",
                (Jsonb(content), account[0]),
            ).fetchone()
            return {"revision": saved["revision"], "history": content}

    return app


if __name__ == "__main__":
    initialize_database(os.environ["DATABASE_URL"])
