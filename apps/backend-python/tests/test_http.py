from support import DatabaseTestCase  # isort: split


class HttpTests(DatabaseTestCase):
    def test_local_http_boundary(self):
        with self.client() as client:
            for path in (
                "/.env",
                "/vault.db",
                "/vault.db-wal",
                "/real_debrid_vault.db",
                "/src/real_debrid_vault/config.py",
            ):
                for method in ("GET", "HEAD"):
                    self.assertEqual(client.request(method, path).status_code, 404)
            self.assertEqual(client.get("/api/connections", headers={"X-Vault-Client": ""}).status_code, 403)
            self.assertEqual(
                client.get("/api/connections", headers={"Host": "rebind.example"}).status_code, 400
            )
            self.assertEqual(
                client.post("/api/sync", headers={"Origin": "https://attacker.example"}).status_code, 403
            )
            self.assertEqual(client.get("/ready").status_code, 200)
            self.assertEqual(client.post("/api/play", json={"entry_id": -1}).status_code, 422)
        with self.client("192.0.2.1") as client:
            self.assertEqual(client.get("/api/connections").status_code, 403)
