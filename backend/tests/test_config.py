"""Network settings keep one configured value across derived URLs and access policy."""

import os
import unittest
from unittest.mock import patch

import httpx
from pydantic import ValidationError
from real_debrid_vault.config import Settings
from real_debrid_vault.main import create_app
from real_debrid_vault.temporal.client import TemporalSettings


class ConfigurationTests(unittest.TestCase):
    def setUp(self):
        self.environment = patch.dict(os.environ, {}, clear=True)
        self.environment.start()
        self.addCleanup(self.environment.stop)

    def test_default_ports_remain_unchanged(self):
        settings = Settings(_env_file=None)
        temporal = TemporalSettings(_env_file=None)
        self.assertEqual(
            (settings.server_port, settings.frontend_port, settings.postgres_port), (8766, 3000, 55432)
        )
        self.assertEqual(temporal.address, "127.0.0.1:7233")
        self.assertEqual(temporal.ui_port, 8233)
        self.assertEqual(settings.browser_origins, ("http://localhost:3000", "http://127.0.0.1:3000"))
        self.assertIn(":55432/", settings.database_url.get_secret_value())

    def test_custom_ports_propagate_and_explicit_urls_take_precedence(self):
        with patch.dict(
            os.environ,
            {
                "SERVER_PORT": "18766",
                "FRONTEND_PORT": "13000",
                "VAULT_POSTGRES_PORT": "15432",
                "TEMPORAL_UI_PORT": "18233",
                "TEMPORAL_ADDRESS": "127.0.0.1:17233",
            },
        ):
            settings = Settings(_env_file=None)
            temporal = TemporalSettings(_env_file=None)
        self.assertEqual(settings.playback_origin, "http://127.0.0.1:18766")
        self.assertEqual(settings.browser_origins, ("http://localhost:13000", "http://127.0.0.1:13000"))
        self.assertIn(":15432/", settings.database_url.get_secret_value())
        self.assertEqual((temporal.address, temporal.ui_port), ("127.0.0.1:17233", 18233))
        explicit = Settings(
            _env_file=None,
            frontend_port=13000,
            postgres_port=15432,
            database_url="postgresql+psycopg://example:example@localhost:25432/example",
            browser_origins=("http://localhost:14000",),
            public_base_url="http://localhost:28766",
        )
        self.assertIn(":25432/", explicit.database_url.get_secret_value())
        self.assertEqual(explicit.browser_origins, ("http://localhost:14000",))
        self.assertEqual(explicit.playback_origin, "http://localhost:28766")

    def test_temporal_and_app_settings_read_same_configuration_file(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory

        with TemporaryDirectory() as folder:
            filename = Path(folder) / "configuration.env"
            filename.write_text(
                "FRONTEND_PORT=13000\nSERVER_PORT=18766\nTEMPORAL_UI_PORT=18233\nTEMPORAL_ADDRESS=127.0.0.1:17233\n"
            )
            self.assertEqual(Settings(_env_file=filename).frontend_port, 13000)
            self.assertEqual(TemporalSettings(_env_file=filename).ui_port, 18233)
            with patch.dict(os.environ, {"TEMPORAL_UI_PORT": "28233"}):
                self.assertEqual(TemporalSettings(_env_file=filename).ui_port, 28233)

    def test_ports_outside_tcp_range_fail_validation(self):
        for port in [0, -1, 65536, "invalid"]:
            for field in ["server_port", "frontend_port", "postgres_port"]:
                with self.subTest(field=field, port=port), self.assertRaises(ValidationError):
                    Settings(_env_file=None, **{field: port})
            with self.assertRaises(ValidationError):
                TemporalSettings(_env_file=None, ui_port=port)


class ConfiguredOriginTests(unittest.IsolatedAsyncioTestCase):
    async def test_browser_access_policy_uses_configured_frontend_port(self):
        with patch.dict(os.environ, {}, clear=True):
            settings = Settings(_env_file=None, frontend_port=13000)
        app = create_app()
        transport = httpx.ASGITransport(app=app, client=("127.0.0.1", 1234))
        with patch("real_debrid_vault.api.middleware.get_settings", return_value=settings):
            async with httpx.AsyncClient(transport=transport, base_url="http://localhost") as client:
                self.assertEqual(
                    (await client.get("/health", headers={"Origin": "http://localhost:13000"})).status_code,
                    200,
                )
                self.assertEqual(
                    (await client.get("/health", headers={"Origin": "http://localhost:3000"})).status_code,
                    403,
                )


class LauncherConfigurationTests(unittest.TestCase):
    def test_conflicting_ports_fail_before_migrations_or_service_start(self):
        import shutil
        import subprocess
        from pathlib import Path
        from tempfile import TemporaryDirectory

        project = Path(__file__).resolve().parents[2]
        with TemporaryDirectory() as folder:
            root = Path(folder)
            shutil.copyfile(project / "start.sh", root / "start.sh")
            (root / "start.sh").chmod(0o755)
            (root / ".venv").symlink_to(project / ".venv", target_is_directory=True)
            (root / "frontend/node_modules/.bin").mkdir(parents=True)
            (root / "frontend/node_modules/.bin/next").write_text("#!/bin/sh\nexit 99\n")
            (root / "frontend/node_modules/.bin/next").chmod(0o755)
            (root / "temporal").write_text("#!/bin/sh\nexit 99\n")
            (root / "temporal").chmod(0o755)
            env = {
                **os.environ,
                "PATH": str(root) + os.pathsep + os.environ.get("PATH", os.defpath),
                "SERVER_PORT": "18766",
                "FRONTEND_PORT": "18766",
                "TEMPORAL_ADDRESS": "127.0.0.1:17233",
                "TEMPORAL_UI_PORT": "18233",
            }
            result = subprocess.run(
                ["bash", str(root / "start.sh")],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
                timeout=10,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("ports must differ", result.stderr)
            self.assertFalse((root / ".local").exists())
