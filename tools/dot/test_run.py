import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import run


class CurrencyEnvironmentTest(unittest.TestCase):
    def test_default_and_custom_engine_environment(self):
        with patch.dict(os.environ, {}, clear=True):
            base = run.child_environment(Path("demo"))
            self.assertEqual(run.with_currency_display(base), base)
            os.environ["BZN_CURRENCY_DISPLAY"] = "1|Vàng|Gold|G|🪙;2|Ngọc|Gems|N|💎"
            engine = run.with_currency_display(base)
            self.assertEqual(engine["BZN_CURRENCY_DISPLAY"], os.environ["BZN_CURRENCY_DISPLAY"])
            self.assertEqual(engine["LC_ALL"], "C.UTF-8")
            self.assertNotIn("BZN_CURRENCY_DISPLAY", base)

    def test_only_public_labels_cross_the_privilege_boundary(self):
        display = "1|Vàng|Gold|G|🪙;2|Ngọc|Gems|N|💎"
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            binaries = ("java/bin/java", "pg/bin/postgres", "pg/bin/initdb", "nats-server")
            names = ["runtime/" + name for name in binaries]
            for name in names:
                (base / name).parent.mkdir(parents=True, exist_ok=True)
                (base / name).touch()
            (base / "SHA256SUMS").write_text("".join("test  " + name + "\n" for name in names))
            with patch.object(run, "BASE", base), patch.object(run.subprocess, "Popen") as start, \
                    patch.dict(os.environ, {"BZN_CURRENCY_DISPLAY": display, "PRIVATE_TEST": "private"}, clear=True):
                run.unprivileged()
            args = start.call_args.kwargs
            self.assertNotEqual(args["user"], 0)
            self.assertEqual(args["env"], {"LANG": "C.UTF-8", "LC_ALL": "C.UTF-8",
                                           "PATH": os.defpath, "BZN_CURRENCY_DISPLAY": display})
