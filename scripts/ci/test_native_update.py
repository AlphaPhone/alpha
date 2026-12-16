"""Exercise the native release controller without network access, signing keys or a phone."""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import json
import os
import unittest
from unittest.mock import patch, Mock

import native_update as native


def stamp(data):
    return len(data), "sha256:" + hashlib.sha256(data).hexdigest()


def row(version):
    return dict(schema="alpha-update/v1", variant="core", versionCode=version, versionName="0.1.0",
                signerSha256="a" * 64, sha256="b" * 64, sizeBytes=51,
                apkUrl=f"{native.BASE}/suite-v{version}/{native.APK}")


class NativeUpdate(unittest.TestCase):
    def test_only_advances_an_intact_channel(self):
        data = json.dumps(row(42)).encode()
        inventory = {native.FILE: stamp(data), "alpha-update-42.json": stamp(data)}
        with patch.object(native, "public", return_value=data):
            self.assertEqual(native.check_pointer(row(43), inventory), 42)
            self.assertEqual(native.check_pointer(row(42), inventory), 42)
            for bad, assets in [
                (row(41), inventory),
                ({**row(42), "sha256": "f" * 64}, inventory),
                ({**row(43), "signerSha256": "c" * 64}, inventory),
                (row(43), {**inventory, "alpha-update-44.json": stamp(data)}),
                (row(43), {**inventory, native.FILE: stamp(data + b"!")}),
                (row(43), {native.FILE: stamp(data)}),
                (row(43), {}),
            ]:
                with self.assertRaises(ValueError):
                    native.check_pointer(bad, assets)

    def test_anonymous_redirects_truncation_corruption_and_limits(self):
        content = b"core-package"
        target = "https://release-assets.githubusercontent.com/example"
        with patch.object(native.http.client, "HTTPSConnection") as conn:
            def response(status, data, location=None):
                answer = Mock(status=status)
                answer.getheader.return_value = location
                answer.read.side_effect = [data, b""]
                return answer
            conn.return_value.getresponse.side_effect = [response(302, b"", target), response(200, content)]
            native.public(native.CORE_URL, len(content), hashlib.sha256(content).hexdigest())
            self.assertEqual(conn.call_count, 2)
            for call in conn.return_value.request.call_args_list:
                self.assertFalse({"Cookie", "Authorization"} & set(call.kwargs["headers"]))
            for bad in ["http://github.com/file", "https://github.com.example/file", "https://u@github.com/file",
                        "https://127.0.0.1/file", "https://github.com:81/file", "file:///tmp/test", "//example.net"]:
                conn.return_value.getresponse.side_effect = [response(302, b"", bad)]
                with self.assertRaises(ValueError):
                    native.public(native.CORE_URL, 8)
            for body in [content[:-1], b"z" * len(content), content + b"x"]:
                conn.return_value.getresponse.side_effect = [response(200, body)]
                with self.assertRaises(ValueError):
                    native.public(native.CORE_URL, len(content), hashlib.sha256(content).hexdigest())
            for responses in [[response(404, b"")], [response(302, b"", target)] * 4, [response(200, b"x" * 10)]]:
                conn.return_value.getresponse.side_effect = responses
                with self.assertRaises(ValueError):
                    native.public(native.CORE_URL, 8)

    def test_signed_build_and_manifest_must_match_core(self):
        sha = "1" * 40
        with TemporaryDirectory() as tmp, patch.dict(os.environ, GITHUB_RUN_ID="111", GITHUB_RUN_ATTEMPT="2", ANDROID_HOME=tmp):
            path = Path(tmp)
            receipt = dict(sourceSha=sha, runId="111", runAttempt="2", requestedVersionCode="43", resolvedVersion="43",
                           includeHeadlessCore=True, includeCapacitorSuite=False, headlessCoreApk=native.APK, apkCount=22)
            core = path / native.APK
            core.write_bytes(b"core-package")
            for n in range(21):
                (path / f"{n}.apk").touch()
            badging = "package: name='ai.alphacompute.alphaphone' versionCode='43' versionName='0.1.0'"
            pin = hashlib.sha256(native.CORE_URL.encode()).hexdigest()
            tree = ('A: android:name(0x01010003)="ai.alphacompute.alphaphone.UPDATE_MANIFEST_SHA256"\n'
                    f' A: android:value(0x01010024)="sha256:{pin}"')
            def manifest(overrides=None, badge=badging, xml=tree):
                (path / "build-manifest.json").write_text(json.dumps({**receipt, **(overrides or {})}))
                with patch.object(native.subprocess, "check_output", side_effect=[badge, xml]):
                    return native.offer(path, sha, "43", "a" * 64)
            self.assertEqual(manifest(), {**row(43), "sizeBytes": core.stat().st_size, "sha256": hashlib.sha256(core.read_bytes()).hexdigest()})
            for key, value in [("runAttempt", "1"), ("sourceSha", "0"*40), ("includeCapacitorSuite", True),
                               ("resolvedVersion", "42"), ("includeHeadlessCore", False), ("runId", "112")]:
                with self.assertRaises(ValueError):
                    manifest({key: value})
            for kwargs in [{"badge": badging.replace("43", "42")}, {"xml": tree + "android.intent.category.HOME"},
                           {"xml": tree.replace(pin, "0"*64)}]:
                with self.assertRaises(ValueError):
                    manifest(**kwargs)

    def test_production_does_not_move_before_download_and_second_readback(self):
        record = dict(id=8, draft=False, tag_name=native.CORE_TAG)
        data = json.dumps(row(42)).encode()
        inventory = {native.FILE: stamp(data), "alpha-update-42.json": stamp(data)}
        commit = "1" * 40
        with TemporaryDirectory() as temp, patch.object(native, "offer", return_value=row(43)), \
                patch.object(native, "verify_suite") as suite, patch.object(native.release, "versioned_release", return_value=record), \
                patch.object(native, "authorization", return_value=(commit, "43")), patch.object(native, "inventory") as assets, \
                patch.object(native, "public") as public, patch.object(native.subprocess, "run") as gh:
            def publish():
                native.publish(Path(temp), commit, "43", "a"*64)
            public.side_effect = ValueError("truncated")
            with self.assertRaisesRegex(ValueError, "truncated"):
                publish()
            gh.assert_not_called()
            public.side_effect = [None, data]
            assets.side_effect = [inventory, {**inventory, "unexpected": (1, None)}]
            with self.assertRaisesRegex(ValueError, "changed"):
                publish()
            gh.assert_not_called()
            public.side_effect = [None, data]
            assets.side_effect = [inventory]
            suite.side_effect = [None, ValueError("different suite")]
            with self.assertRaisesRegex(ValueError, "different suite"):
                publish()
            gh.assert_not_called()
            suite.side_effect = None
            new = (json.dumps(row(43), indent=2) + "\n").encode()
            staged = {**inventory, "alpha-update-43.json": stamp(new)}
            public.side_effect = [None, data, data, new]
            assets.side_effect = [inventory, inventory, staged, {**staged, native.FILE: stamp(new)}]
            publish()
            self.assertEqual(gh.call_count, 2)
            calls = [call.args[0] for call in gh.call_args_list]
            self.assertEqual([Path(call[4]).name for call in calls], ["alpha-update-43.json", native.FILE])
            self.assertNotIn("--clobber", calls[0])
            self.assertIn("--clobber", calls[1])
            self.assertTrue(all(call[3] == native.CORE_TAG for call in calls))

    def test_queue_requests_a_native_only_release_on_the_exact_commit(self):
        commit = "4"*40
        repo = dict(id=native.REPOSITORY_ID)
        run = dict(id=87, head_sha=commit, head_branch="main", event="workflow_dispatch",
                   path=".github/workflows/release-suite-apks.yml", repository=repo, head_repository=repo,
                   status="completed", conclusion="success", display_title="Native v1632 for launcher 70.2", run_attempt=1)
        with TemporaryDirectory() as tmp, patch.dict(os.environ, GITHUB_OUTPUT=str(Path(tmp)/"outputs")), \
                patch.object(native, "source", return_value=(commit, "1632", "2", "2026-12-01")), \
                patch.object(native, "github_rows", return_value=[]), patch.object(native, "gh_json") as github, \
                patch.object(native.subprocess, "check_output", return_value=b'{"workflow_run_id":87}') as dispatch, \
                patch.object(native.time, "sleep"):
            github.return_value = {"object": {"sha": "b"*40}}
            with self.assertRaises(ValueError):
                native.queue("70")
            dispatch.assert_not_called()
            head = {"object": {"sha": commit}}
            github.side_effect = [head, run]
            native.queue("70")
            self.assertEqual(json.loads(dispatch.call_args.kwargs["input"]),
                             {"ref": "main", "inputs": {"version_code": "1632", "include_headless_core": True,
                              "include_capacitor_suite": False, "publish_release": True, "launcher_publication": "70.2"}})
            self.assertEqual(Path(os.environ["GITHUB_OUTPUT"]).read_text(), "suite_run=87\nsuite_attempt=1\n")
            for problem in [dict(head_sha="d"*40), dict(display_title="another suite"), dict(conclusion="failure"),
                            dict(path=".github/workflows/other.yml"), dict(repository=dict(id=1))]:
                github.side_effect = [head, {**run, **problem}]
                with self.assertRaises(ValueError):
                    native.queue("70")
