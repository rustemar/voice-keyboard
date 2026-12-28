import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

from restore import restore


class RestoreTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.cache = self.root / "cache"
        self.cache.mkdir()
        archive = self.cache / "inputs.zip"
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("source/third-party-sources/example", "ok")
            z.writestr("source/README.md", "old code")
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        self.bundle = archive.rename(self.cache / digest)
        (self.root / "bundles.tsv").write_text(
            f"id\tsha256\tprefix\turl\nbase\t{digest}\tsource\thttps://example.invalid/a.zip\n")
        self.target = self.root / "third-party-sources/example"
        self.manifest = self.root / "files.tsv"
        self.manifest.write_text("bundle\tsha256\tbytes\tpath\nbase\t" + hashlib.sha256(b"ok").hexdigest()
                                 + "\t2\tthird-party-sources/example\n")

    def restore(self):
        restore(self.root, self.cache, offline=True, manifests=self.root)

    def test_only_named_files_are_restored_and_reusable(self):
        self.restore()
        self.bundle.unlink()
        self.restore()
        self.assertEqual(self.target.read_bytes(), b"ok")
        self.assertFalse((self.root / "README.md").exists())

    def test_missing_bundle(self):
        self.bundle.unlink()
        with self.assertRaisesRegex(ValueError, "Missing cached"):
            self.restore()

    def test_corrupt_bundle(self):
        self.bundle.write_bytes(b"bad")
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            self.restore()

    def test_corrupt_member_does_not_replace_project_files(self):
        self.manifest.write_text(self.manifest.read_text().replace(hashlib.sha256(b"ok").hexdigest(), "0"*64))
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            self.restore()
        self.assertFalse(self.target.exists())

    def test_never_replace_local_changes(self):
        self.restore()
        self.target.write_text("modified")
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            self.restore()
        self.assertEqual(self.target.read_text(), "modified")

    def test_refuse_traversal_and_redirects(self):
        manifest = self.manifest.read_text()
        for name in ("third-party-sources/../README.md", "app/local", "/absolute"):
            self.manifest.write_text(manifest.replace("third-party-sources/example", name))
            with self.assertRaisesRegex(ValueError, "Unsafe"):
                self.restore()
        self.manifest.write_text(manifest)
        self.target.parent.symlink_to(self.cache)
        with self.assertRaisesRegex(ValueError, "Unsafe"):
            self.restore()
