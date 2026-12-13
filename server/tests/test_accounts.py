import os
import unittest
from uuid import uuid4
from unittest.mock import Mock, patch

from fastapi.testclient import TestClient
import psycopg

from server.app import REGISTRATION_CONSENT_SHA256, REGISTRATION_CONSENT_VERSION, create_app, initialize_database
from server.polza import PolzaResult
from server.tests.test_polza import summary_fixture


CONSENT = {"consent_accepted": True, "consent_version": REGISTRATION_CONSENT_VERSION}


@unittest.skipUnless(os.environ.get("TEST_DATABASE_URL"), "requires a dedicated PostgreSQL database")
class AccountsIntegrationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dsn = os.environ["TEST_DATABASE_URL"]
        initialize_database(cls.dsn)
        cls.client = TestClient(create_app(cls.dsn))

    def new_account(self, display_name=None):
        username = f"test_{uuid4().hex[:12]}"
        password = uuid4().hex
        payload = {"username": username, "password": password, **CONSENT}
        if display_name is not None:
            payload["display_name"] = display_name
        response = self.client.post("/v1/register", json=payload)
        self.assertEqual(response.status_code, 201)
        self.addCleanup(self.delete_account, response.json()["account_id"])
        return username, password, response.json()

    def delete_account(self, account_id):
        with psycopg.connect(self.dsn) as db:
            db.execute("DELETE FROM accounts WHERE id = %s", (account_id,))

    @staticmethod
    def bearer(token):
        return {"Authorization": f"Bearer {token['access_token']}"}

    @staticmethod
    def history():
        stamp = "2026-12-01T10:00:00Z"
        car_id, session_id = str(uuid4()), str(uuid4())
        return {
            "cars": [{"id": car_id, "make": "Test", "model": "Vehicle", "body": "SEDAN",
                      "paint": "BLUE", "created_at_utc": stamp, "updated_at_utc": stamp}],
            "sessions": [{"id": session_id, "car_id": car_id, "started_at_utc": stamp,
                          "ended_at_utc": stamp, "duration_ms": 4000, "status": "recorded",
                          "schema_version": "1.0"}],
            "results": [{"id": str(uuid4()), "session_id": session_id, "status": "completed",
                         "class_id": "healthy", "class_name": "Штатная работа",
                         "quality_status": "audio_checks_passed", "created_at_utc": stamp,
                         "confidence": 0.61, "warning": "Test fixture"}],
        }

    def test_registration_login_and_token_revocation(self):
        username, password, first = self.new_account()
        self.assertEqual(self.client.post("/v1/register", json={
            "username": username.upper(), "password": password, **CONSENT}).status_code, 409)
        self.assertEqual(self.client.post("/v1/login", json={
            "username": username, "password": "invalid password"}).status_code, 401)
        logged_in = self.client.post("/v1/login", json={"username": username.upper(), "password": password})
        self.assertEqual(logged_in.status_code, 200)
        self.assertEqual(first["account_id"], logged_in.json()["account_id"])
        self.assertNotEqual(first["access_token"], logged_in.json()["access_token"])
        self.assertEqual(self.client.post("/v1/logout", headers=self.bearer(first)).status_code, 204)
        self.assertEqual(self.client.get("/v1/history", headers=self.bearer(first)).status_code, 401)
        self.assertEqual(self.client.get("/v1/history", headers=self.bearer(logged_in.json())).status_code, 200)

    def test_registration_rejects_missing_or_outdated_consent_and_records_current_consent(self):
        credentials = {"username": f"test_{uuid4().hex[:12]}", "password": uuid4().hex}
        for fields, detail in (
            ({}, "REGISTRATION_CONSENT_REQUIRED"),
            ({**CONSENT, "consent_accepted": False}, "REGISTRATION_CONSENT_REQUIRED"),
            ({**CONSENT, "consent_version": "old-version"}, "REGISTRATION_CONSENT_VERSION_MISMATCH"),
        ):
            with self.subTest(fields=fields):
                refused = self.client.post("/v1/register", json=credentials | fields)
                self.assertEqual(refused.status_code, 422)
                self.assertEqual(refused.json()["detail"], detail)

        registered = self.client.post("/v1/register", json=credentials | CONSENT)
        self.assertEqual(registered.status_code, 201)
        account_id = registered.json()["account_id"]
        self.addCleanup(self.delete_account, account_id)
        with psycopg.connect(self.dsn) as db:
            row = db.execute(
                """SELECT c.document_version, c.document_sha256, c.accepted_at, a.created_at
                   FROM registration_consents AS c JOIN accounts AS a ON a.id = c.account_id WHERE a.id = %s""",
                (account_id,),
            ).fetchone()
        self.assertIsNotNone(row)
        version, checksum, accepted_at, created_at = row
        self.assertEqual(version, REGISTRATION_CONSENT_VERSION)
        self.assertEqual(checksum, REGISTRATION_CONSENT_SHA256)
        self.assertEqual(accepted_at, created_at)

    def test_two_devices_share_history_and_conflicting_updates_are_detected(self):
        username, password, first = self.new_account()
        second = self.client.post("/v1/login", json={"username": username, "password": password}).json()
        history = self.history()
        first_update = self.client.put("/v1/history", headers=self.bearer(first),
                                       json={"revision": 0, "history": history})
        self.assertEqual(first_update.status_code, 200)
        self.assertEqual(first_update.json()["revision"], 1)
        self.assertEqual(self.client.get("/v1/history", headers=self.bearer(second)).json(), first_update.json())
        self.assertEqual(self.client.put("/v1/history", headers=self.bearer(first),
                                         json={"revision": 0, "history": history}).json()["revision"], 1)
        history["cars"][0]["make"] = "Second edit"
        self.assertEqual(self.client.put("/v1/history", headers=self.bearer(second),
                                         json={"revision": 0, "history": history}).status_code, 409)
        self.assertEqual(self.client.put("/v1/history", headers=self.bearer(second),
                                         json={"revision": 1, "history": history}).json()["revision"], 2)

    def test_isolation_and_no_audio_paths(self):
        _, _, first = self.new_account()
        _, _, other = self.new_account()
        first_headers, other_headers = self.bearer(first), self.bearer(other)
        history = self.history()
        self.assertEqual(self.client.get("/v1/history").status_code, 401)
        self.assertEqual(self.client.put("/v1/history", headers=first_headers,
                                         json={"revision": 0, "history": history}).status_code, 200)
        self.assertEqual(self.client.get("/v1/history", headers=other_headers).json()["history"]["cars"], [])
        history["sessions"][0]["audio_file_path"] = "/invalid/device/path"
        response = self.client.put("/v1/history", headers=first_headers, json={"revision": 1, "history": history})
        self.assertEqual(response.status_code, 422)
        self.assertNotIn("/invalid/device/path", response.text)
        self.assertEqual(self.client.get("/v1/history", headers=first_headers).json()["revision"], 1)

    def test_expired_tokens_and_password_storage(self):
        username, password, token = self.new_account()
        with psycopg.connect(self.dsn) as db:
            saved = db.execute("SELECT password_hash FROM accounts WHERE username = %s", (username,)).fetchone()[0]
            self.assertTrue(saved.startswith("$argon2id$"))
            self.assertNotEqual(saved, password)
            db.execute("UPDATE account_tokens SET expires_at = now() WHERE account_id = %s", (token["account_id"],))
        self.assertEqual(self.client.get("/v1/history", headers=self.bearer(token)).status_code, 401)

    def test_polza_route_requires_login_and_enforces_account_budget(self):
        _, _, token = self.new_account()
        provider = Mock(model="openai/gpt-4.1-mini")
        provider.analyze.return_value = PolzaResult(
            class_id="misfire", explanation="Тестовый ответ API.", model=provider.model
        )
        with patch.dict(os.environ, {"POLZA_ACCOUNT_DAILY_LIMIT": "1", "POLZA_DAILY_LIMIT": "60"}):
            client = TestClient(create_app(self.dsn, polza=provider))
        endpoint = "/v1/diagnostics/polza"
        headers = self.bearer(token)
        self.assertEqual(client.post(endpoint, json=summary_fixture()).status_code, 401)
        self.assertEqual(client.post(endpoint, headers=headers,
                                     json={**summary_fixture(), "audio": "test-field"}).status_code, 422)
        disagreeing = {**summary_fixture(), "window_scores": [
            {"healthy": 0.1, "misfire": 0.9}, {"healthy": 0.8, "misfire": 0.2},
        ]}
        self.assertIsNone(client.post(endpoint, headers=headers, json=disagreeing).json()["class_id"])
        provider.analyze.assert_not_called()
        accepted = client.post(endpoint, headers=headers, json=summary_fixture())
        self.assertEqual(accepted.status_code, 200)
        self.assertEqual(accepted.json()["class_id"], "misfire")
        self.assertEqual(client.post(endpoint, headers=headers, json=summary_fixture()).status_code, 429)
        provider.analyze.assert_called_once()

    def test_profile_name_is_private_and_available_on_another_device(self):
        username, password, first = self.new_account("  Глеб  ")
        _, _, other = self.new_account()
        self.assertEqual(self.client.get("/v1/profile").status_code, 401)
        self.assertEqual(first["display_name"], "Глеб")
        self.assertEqual(self.client.get("/v1/profile", headers=self.bearer(first)).json()["display_name"], "Глеб")
        saved = self.client.put("/v1/profile", headers=self.bearer(first), json={"display_name": "  Новое имя  "})
        self.assertEqual(saved.status_code, 200)
        self.assertEqual(saved.json()["display_name"], "Новое имя")
        second = self.client.post("/v1/login", json={"username": username, "password": password}).json()
        self.assertEqual(second["display_name"], "Новое имя")
        self.assertIsNone(self.client.get("/v1/profile", headers=self.bearer(other)).json()["display_name"])
