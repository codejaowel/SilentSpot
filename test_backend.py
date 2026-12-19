"""
SilentSpot Backend & Firebase Firestore Test Suite
Tests connectivity, password hashing, registration & approval workflow,
login verification, role-based access control, and study space ranking/CRUD.
"""

import hashlib
import json
import time
import unittest
import urllib.request
from datetime import datetime, timezone

PROJECT_ID = "silentspot-ba41e"
API_KEY = "AIzaSyBe5lu7O9qGffmSI52AncggCZL_5sCQfQo"
BASE_URL = f"https://firestore.googleapis.com/v1/projects/{PROJECT_ID}/databases/(default)/documents"


def with_key(url: str) -> str:
    sep = "&" if "?" in url else "?"
    return f"{url}{sep}key={API_KEY}"


def sha256_hash(password: str) -> str:
    return hashlib.sha256(password.encode("utf-8")).hexdigest()


def classify_noise_db(decibels: float) -> str:
    if decibels >= 70.0:
        return "NOISY"
    if decibels > 60.0:
        return "MODERATE"
    return "QUIET"


def http_get(url: str):
    req = urllib.request.Request(with_key(url), headers={"User-Agent": "SilentSpot-Test/1.0"})
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def http_post(url: str, payload: dict):
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        with_key(url),
        data=data,
        headers={"Content-Type": "application/json", "User-Agent": "SilentSpot-Test/1.0"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def http_patch(url: str, payload: dict, mask_fields=None):
    if mask_fields:
        query = "&".join(f"updateMask.fieldPaths={f}" for f in mask_fields)
        url = f"{url}?{query}"
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        with_key(url),
        data=data,
        headers={"Content-Type": "application/json", "User-Agent": "SilentSpot-Test/1.0"},
        method="PATCH",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def http_delete(url: str):
    req = urllib.request.Request(
        with_key(url),
        headers={"User-Agent": "SilentSpot-Test/1.0"},
        method="DELETE",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return resp.status


class SilentSpotBackendTests(unittest.TestCase):
    created_doc_names = []
    temp_user_doc = None
    temp_user_password = "SecretPassword123"

    @classmethod
    def tearDownClass(cls):
        for doc_name in cls.created_doc_names:
            try:
                http_delete(f"https://firestore.googleapis.com/v1/{doc_name}")
                print(f"\n[Cleanup] Deleted test doc: {doc_name.split('/')[-1]}")
            except Exception as e:
                print(f"\n[Cleanup Warning] Failed to delete {doc_name}: {e}")

    def test_01_firestore_connectivity(self):
        data = http_get(f"{BASE_URL}/users")
        self.assertIsInstance(data, dict, "Firestore users collection should respond with JSON object")
        print(f"\n[PASS] Connected to Firestore (project: {PROJECT_ID})")

    def test_02_password_hashing(self):
        plain = "Password123"
        hashed = sha256_hash(plain)
        expected = "008c70392e3abfbd0fa47bbc2ed96aa99bd49e159727fcba0f2e6abeb3a9d601"
        self.assertEqual(hashed, expected)
        print(f"\n[PASS] Password hashing verified ({plain} -> {hashed[:12]}...)")

    def test_03_user_registration_pending_and_approval_lifecycle(self):
        timestamp_slug = int(time.time())
        test_email = f"student_test_{timestamp_slug}@silentspot.edu"
        payload = {
            "fields": {
                "email": {"stringValue": test_email},
                "firstName": {"stringValue": "Temp"},
                "middleName": {"stringValue": ""},
                "lastName": {"stringValue": "Student"},
                "fullName": {"stringValue": "Temp Student"},
                "password": {"stringValue": sha256_hash(self.temp_user_password)},
                "role": {"stringValue": "student"},
                "approvalStatus": {"stringValue": "PENDING"},
                "createdAt": {"timestampValue": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")},
            }
        }

        created_doc = http_post(f"{BASE_URL}/users", payload)
        doc_name = created_doc.get("name")
        self.assertIsNotNone(doc_name)
        self.__class__.created_doc_names.append(doc_name)
        self.__class__.temp_user_doc = created_doc
        self.assertEqual(created_doc["fields"]["approvalStatus"]["stringValue"], "PENDING")

        doc_url = f"https://firestore.googleapis.com/v1/{doc_name}"
        approved_doc = http_patch(
            doc_url,
            {"fields": {"approvalStatus": {"stringValue": "APPROVED"}}},
            mask_fields=["approvalStatus"],
        )
        self.assertEqual(approved_doc["fields"]["approvalStatus"]["stringValue"], "APPROVED")

        rejected_doc = http_patch(
            doc_url,
            {"fields": {"approvalStatus": {"stringValue": "REJECTED"}}},
            mask_fields=["approvalStatus"],
        )
        self.assertEqual(rejected_doc["fields"]["approvalStatus"]["stringValue"], "REJECTED")
        print(f"\n[PASS] Registration & approval lifecycle verified (PENDING -> APPROVED -> REJECTED)")

    def test_04_login_password_verification(self):
        self.assertIsNotNone(self.__class__.temp_user_doc, "Temp user should exist from test_03")
        stored_hash = self.__class__.temp_user_doc["fields"]["password"]["stringValue"]
        self.assertEqual(sha256_hash(self.temp_user_password), stored_hash)
        self.assertNotEqual(sha256_hash("WrongPassword999"), stored_hash)
        print("\n[PASS] Login SHA-256 verification passed (correct accepted, wrong rejected)")

    def test_05_role_based_access_control(self):
        data = http_get(f"{BASE_URL}/users")
        docs = data.get("documents", [])

        admin_doc = next(
            (d for d in docs if d.get("fields", {}).get("email", {}).get("stringValue") == "admin@silentspot.edu"),
            None,
        )
        student_doc = next(
            (d for d in docs if d.get("fields", {}).get("email", {}).get("stringValue") == "student@silentspot.edu"),
            None,
        )

        self.assertIsNotNone(admin_doc, "admin@silentspot.edu should exist in Firestore")
        self.assertEqual(admin_doc["fields"]["role"]["stringValue"], "admin")
        self.assertEqual(admin_doc["fields"]["approvalStatus"]["stringValue"], "APPROVED")

        self.assertIsNotNone(student_doc, "student@silentspot.edu should exist in Firestore")
        self.assertEqual(student_doc["fields"]["role"]["stringValue"], "student")
        self.assertEqual(student_doc["fields"]["approvalStatus"]["stringValue"], "APPROVED")
        print("\n[PASS] Admin & approved Student accounts verified in Firestore")

    def test_06_study_space_crud_and_ranking(self):
        slug = int(time.time())
        now_iso = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        quiet_payload = {
            "fields": {
                "name": {"stringValue": f"Test Quiet Room {slug}"},
                "location": {"stringValue": "Building A, 2F"},
                "deviceId": {"stringValue": f"esp32_test_q_{slug}"},
                "noiseLevel": {"doubleValue": 42.0},
                "threshold": {"integerValue": 60},
                "status": {"stringValue": classify_noise_db(42.0)},
                "isAvailable": {"booleanValue": True},
                "lastUpdated": {"timestampValue": now_iso},
            }
        }
        noisy_payload = {
            "fields": {
                "name": {"stringValue": f"Test Noisy Hall {slug}"},
                "location": {"stringValue": "Building B, 1F"},
                "deviceId": {"stringValue": f"esp32_test_n_{slug}"},
                "noiseLevel": {"doubleValue": 74.0},
                "threshold": {"integerValue": 60},
                "status": {"stringValue": classify_noise_db(74.0)},
                "isAvailable": {"booleanValue": False},
                "lastUpdated": {"timestampValue": now_iso},
            }
        }

        quiet_doc = http_post(f"{BASE_URL}/studySpaces", quiet_payload)
        noisy_doc = http_post(f"{BASE_URL}/studySpaces", noisy_payload)
        quiet_name = quiet_doc["name"]
        noisy_name = noisy_doc["name"]

        try:
            self.assertEqual(classify_noise_db(60.0), "QUIET")
            self.assertEqual(classify_noise_db(65.0), "MODERATE")
            self.assertEqual(classify_noise_db(70.0), "NOISY")

            spaces = [
                {"name": quiet_doc["fields"]["name"]["stringValue"], "noise": 42.0, "available": True},
                {"name": noisy_doc["fields"]["name"]["stringValue"], "noise": 74.0, "available": False},
            ]
            avg_db = sum(s["noise"] for s in spaces) / len(spaces)
            self.assertAlmostEqual(avg_db, 58.0, places=2)

            quietest = min((s for s in spaces if s["available"]), key=lambda s: s["noise"])
            self.assertEqual(quietest["noise"], 42.0)
            print(f"\n[PASS] Study space CRUD, avg ({avg_db} dB), ranking & 3-tier classification verified")
        finally:
            self.assertEqual(http_delete(f"https://firestore.googleapis.com/v1/{quiet_name}"), 200)
            self.assertEqual(http_delete(f"https://firestore.googleapis.com/v1/{noisy_name}"), 200)


if __name__ == "__main__":
    unittest.main(verbosity=2)
