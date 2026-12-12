from pathlib import Path
import base64
import hashlib
import runpy
import zipfile
import json
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

INSTALLER_ROOT = Path(__file__).resolve().parent
ROOT = INSTALLER_ROOT.parent
BRANDING_SYSTEM_ENTRY = ROOT.parent / 'branding' / 'system-entry'
sys.path.insert(0, str(BRANDING_SYSTEM_ENTRY))

from portable_tools import android_api_jar, java_binary

API = android_api_jar(36)
FORBIDDEN_BINARY_SUFFIXES = {'.apk', '.apex', '.jar', '.dex', '.so', '.vdex', '.odex'}


class SandboxedPlayVerifierTest(unittest.TestCase):
    def test_device_makefile_owns_only_the_five_pinned_compat_artifacts(self):
        mk = (ROOT / 'sandboxed-play.mk').read_text()
        self.assertEqual(
            {line.strip().split()[0] for line in mk.splitlines() if line.strip().startswith('system/')},
            {
                'system/app/GmsCompat/GmsCompat.apk',
                'system/app/GmsCompatConfig/GmsCompatConfig.apk',
                'system/app/GmsCompatLib/GmsCompatLib.apk',
                'system/etc/default-permissions/app.grapheneos.gmscompat.xml',
                'system/etc/sysconfig/app.grapheneos.gmscompat.xml',
            },
        )
        self.assertNotIn('PRODUCT_ENFORCE_ARTIFACT_PATH_REQUIREMENTS', mk)

    def test_only_the_pinned_configuration_is_admitted(self):
        fetch = runpy.run_path(str(ROOT / 'fetch-gmscompat.py'))
        check = fetch['check_config_apk']
        scan = fetch['check_no_forbidden_binaries']
        repos = fetch['load_pin'](ROOT / 'gmscompat-pin.json')['repositories']
        self.assertIn('prebuilt/app-release.apk', {item['path'] for item in repos['GmsCompatConfig']['verifiedFiles']})
        self.assertIn('gmscompat_config', {item['path'] for item in repos['GmsCompat']['verifiedFiles']})
        with tempfile.TemporaryDirectory() as workspace:
            directory = Path(workspace)
            source = directory / 'gmscompat_config'
            source.write_bytes(b'config')
            apk = directory / 'app-release.apk'
            with zipfile.ZipFile(apk, 'w') as archive:
                archive.writestr('gmscompat_config', b'config')
            self.assertEqual(check(apk, source), [])
            self.assertTrue(scan(directory))
            self.assertEqual(scan(directory, apk), [])
            source.write_bytes(b'edited')
            self.assertTrue(check(apk, source))
            source.write_bytes(b'config')
            with zipfile.ZipFile(apk, 'a') as archive:
                archive.writestr('classes.dex', b'code')
            self.assertTrue(check(apk, source))
            (directory / 'other.apk').write_bytes(apk.read_bytes())
            self.assertTrue(scan(directory, apk))
            apk.write_bytes(b'not a zip')
            self.assertTrue(check(apk, source))

    def test_zero_proprietary_binaries_and_strict_aosp_metadata(self):
        for candidate in ROOT.rglob('*'):
            if candidate.is_file():
                self.assertNotIn(
                    candidate.suffix.lower(),
                    FORBIDDEN_BINARY_SUFFIXES,
                    f'Proprietary/binary artifact forbidden in Git: {candidate}',
                )

        mk = (ROOT / 'sandboxed-play.mk').read_text()
        for pkg in [
            'GmsCompat',
            'GmsCompatLib',
            'GmsCompatConfig',
            'AlphaPlayInstaller',
            'AlphaPlayInstallerPrivappPermissions',
            'AlphaWebViewConfigOverlay',
        ]:
            self.assertIn(pkg, mk)

        bp = (ROOT / 'Android.bp').read_text()
        self.assertIn('name: "AlphaWebViewConfigOverlay"', bp)
        self.assertIn('name: "AlphaPlayInstallerPrivappPermissions"', bp)
        self.assertIn('name: "AlphaPlayInstaller"', bp)
        self.assertEqual(bp.count('product_specific: true'), 3)
        self.assertNotIn('system_ext_specific: true', bp)

        android_ns = '{http://schemas.android.com/apk/res/android}'
        installer_manifest = ET.fromstring((INSTALLER_ROOT / 'AndroidManifest.xml').read_text())
        self.assertNotIn('android.permission.DELETE_PACKAGES', {
            node.attrib[android_ns + 'name'] for node in installer_manifest.findall('uses-permission')
        })
        queries = installer_manifest.find('queries')
        self.assertIsNotNone(queries)
        queried_packages = {node.attrib[android_ns + 'name'] for node in queries.findall('package')}
        self.assertIn('ai.alphacompute.alphaphone', queried_packages)
        self.assertIn('ai.alphacompute.os.settings', queried_packages)

        privapp = ET.fromstring((ROOT / 'privapp-permissions-alpha-play.xml').read_text())
        blocks = privapp.findall('privapp-permissions')
        self.assertEqual(len(blocks), 1)
        self.assertEqual(blocks[0].attrib['package'], 'ai.alphacompute.playinstaller')
        self.assertNotIn('com.google.android', (ROOT / 'privapp-permissions-alpha-play.xml').read_text())
        self.assertNotIn('com.android.vending', (ROOT / 'privapp-permissions-alpha-play.xml').read_text())
        granted = {node.attrib['name'] for node in blocks[0].findall('permission')}
        self.assertEqual(granted, {
            'android.permission.INSTALL_PACKAGES',
            'android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION',
        })

        pin = json.loads((ROOT / 'gmscompat-pin.json').read_text())
        self.assertEqual(pin['schemaVersion'], 1)
        self.assertEqual(pin['androidRelease'], '17')
        self.assertTrue(pin['failClosed'])
        self.assertFalse(pin['proprietaryBinariesInRepo'])
        self.assertTrue(pin['verificationPolicy']['failClosed'])
        self.assertFalse(pin['verificationPolicy']['allowUnverifiedFallback'])
        self.assertTrue(pin['verificationPolicy']['requireZeroPrivAppGrantsForGoogle'])
        self.assertEqual(pin['verificationPolicy']['targetPartitionForGoogleApps'], '/data/app')
        self.assertEqual(
            pin['installOrder'],
            ['com.google.android.gms', 'com.android.vending'],
        )
        for repo_name in ['GmsCompat', 'GmsCompatConfig', 'frameworksBaseGmsCompat']:
            repo = pin['repositories'][repo_name]
            self.assertTrue(repo['url'].startswith('https://github.com/GrapheneOS/'))
            self.assertRegex(repo['commit'], r'^[0-9a-f]{40}$')
            self.assertGreater(len(repo['verifiedFiles']), 0)
            for item in repo['verifiedFiles']:
                self.assertRegex(item['sha256'], r'^[0-9a-f]{64}$')

        webview_xml = ET.fromstring(
            (ROOT / 'overlay/frameworks/base/core/res/res/xml/config_webview_packages.xml').read_text()
        )
        providers = webview_xml.findall('webviewprovider')
        self.assertEqual(providers[0].attrib['packageName'], 'com.android.webview')
        self.assertEqual(providers[0].attrib.get('availableByDefault'), 'true')
        self.assertNotIn('isFallback', providers[0].attrib)
        vanadium_providers = [p for p in providers if p.attrib['packageName'] == 'app.vanadium.webview']
        self.assertEqual(len(vanadium_providers), 1)
        self.assertEqual(vanadium_providers[0].attrib.get('availableByDefault'), 'false')
        google_providers = [p for p in providers if p.attrib['packageName'] == 'com.google.android.webview']
        self.assertEqual(len(google_providers), 1)
        self.assertEqual(google_providers[0].attrib.get('availableByDefault'), 'false')
        sig_node = google_providers[0].find('signature')
        self.assertIsNotNone(sig_node)
        der_bytes = base64.b64decode(sig_node.text.strip())
        self.assertEqual(
            hashlib.sha256(der_bytes).hexdigest(),
            pin['googleWebViewCertificateSha256'],
        )

        for java_file in (INSTALLER_ROOT / 'src').rglob('*.java'):
            self.assertNotIn('//', java_file.read_text(), f'Inline comment in {java_file}')

    def test_platform_port_has_pinned_preimages_and_only_approved_destinations(self):
        sys.path.insert(0, str(ROOT))
        try:
            import platform_sources as sources
        finally:
            sys.path.pop(0)
        pin = json.loads((ROOT / 'gmscompat-pin.json').read_text())
        plan = sources.manifest()
        upstream = pin['repositories']['frameworksBaseGmsCompat']
        self.assertEqual(plan['upstream'], upstream['commit'])
        self.assertEqual(plan['tag'], pin['aospTag'])
        projects = {p['path']: p for p in plan['projects']}
        self.assertEqual(set(projects), {'frameworks/base', 'packages/apps/GmsCompat', 'art', 'bionic', 'libcore', 'system/tools/aidl'})
        self.assertEqual(len(projects), len(plan['projects']))
        for name, project in projects.items():
            self.assertRegex(project['revision'], r'^[a-f0-9]{40}$')
            patch = sources.checked(ROOT, project['patch']).read_bytes()
            self.assertEqual(sources.digest(patch), project['patchSha256'])
            touched = {line[6:] for line in patch.decode().splitlines() if line.startswith('+++ b/')}
            copied = set(project.get('copy', []))
            self.assertFalse(touched & copied)
            self.assertEqual(touched | copied, set(project['files']))
            for path, (before, after) in project['files'].items():
                self.assertFalse(Path(path).is_absolute())
                self.assertNotIn('..', Path(path).parts)
                self.assertNotIn(Path(path).suffix, FORBIDDEN_BINARY_SUFFIXES)
                if before is not None:
                    self.assertRegex(before, r'^[a-f0-9]{64}$')
                self.assertRegex(after, r'^[a-f0-9]{64}$')
        framework = projects['frameworks/base']
        for item in upstream['verifiedFiles']:
            expected = item.get('integratedSha256', item['sha256'])
            self.assertEqual(framework['files'][item['path']][1], expected)
        self.assertEqual(projects['packages/apps/GmsCompat']['revision'], pin['repositories']['GmsCompat']['commit'])
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / 'redirect').symlink_to(root)
            for invalid in ('', '../file', '/file', 'redirect/file'):
                with self.assertRaises(ValueError):
                    sources.checked(root, invalid)
            template = b'key=' + sources.SIGNER
            signed = template.replace(sources.SIGNER, b'a' * 64)
            self.assertTrue(sources.matches(signed, sources.LIB, sources.digest(template), b'a' * 64))
            self.assertFalse(sources.matches(signed, sources.LIB, sources.digest(template), b'b' * 64))
            self.assertFalse(sources.matches(signed, 'other', sources.digest(template), b'a' * 64))

    def test_missing_release_enrollment_refuses_before_fetch(self):
        from unittest.mock import patch
        sys.path.insert(0, str(ROOT))
        try:
            import platform_sources as sources
            fetch = runpy.run_path(str(ROOT / 'fetch-gmscompat.py'))
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory).resolve()
                (root / 'signing').mkdir()
                (root / 'signing/alpha-key-manifest.json').write_text(json.dumps({'schemaVersion': 1, 'keys': []}))
                with patch.object(sources, 'HERE', root / 'sandboxed-play'), \
                        patch.object(subprocess, 'run', side_effect=AssertionError("unexpected checkout")):
                    with self.assertRaisesRegex(ValueError, 'enrolled APK'):
                        fetch['main'](['--aosp-root', str(root), '--release'])
        finally:
            sys.path.pop(0)

    def test_release_uses_only_the_enrolled_final_signer_and_keeps_development_distinct(self):
        from unittest.mock import patch
        sys.path.insert(0, str(ROOT))
        try:
            import platform_sources as sources
        finally:
            sys.path.pop(0)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            dev_cert = root / (sources.SOURCE_KEY + '.x509.pem')
            dev_cert.parent.mkdir(parents=True)
            dev_cert.write_bytes(b'development certificate')
            public = root / 'signing/public'
            public.mkdir(parents=True)
            final_cert = public / 'module.x509.pem'
            final_cert.write_bytes(b'final certificate')
            dev = sources.digest(dev_cert.read_bytes())
            final = sources.digest(final_cert.read_bytes())
            role = {'name': 'module', 'kind': 'x509-pk8', 'bits': 4096, 'certificateSha256': final}
            module = {'apk': 'GmsCompatLib.apk', 'source': sources.SOURCE_KEY, 'certificateSha256': dev}
            manifest = {'schemaVersion': 1, 'keys': [{**role, 'apkSources': [module]}]}
            (root / 'signing/alpha-key-manifest.json').write_text(json.dumps(manifest))
            # Like every enrolled module, its public PEM and descriptor are separate from the base key list.
            (root / 'pixel10a-release.json').write_text(json.dumps({'signer': {'releaseCertificates': {'module': final}}}))
            committed = dev_cert.read_bytes()
            key_pub = b'source public key'
            final_pub = b'production public key'

            # No real key material. Model DER decoding, the locked git blob, and public-key extraction only.
            def read_public(args):
                if args[0] == 'git':
                    return committed
                if args[1] == 'pkey':
                    return key_pub
                path = args[args.index('-in') + 1]
                if '-pubkey' in args:
                    return final_pub if path == final_cert else b'source public key'
                return path.read_bytes()

            with patch.object(sources, 'HERE', root / 'sandboxed-play'), \
                    patch.object(subprocess, 'check_output', side_effect=read_public):
                self.assertEqual(sources.signer(root), dev.encode())
                self.assertEqual(sources.signer(root, release=True), final.encode())
                template = b'Pin=' + sources.SIGNER
                self.assertTrue(sources.matches(b'Pin=' + final.encode(), sources.LIB, sources.digest(template), final.encode()))
                self.assertFalse(sources.matches(b'Pin=' + dev.encode(), sources.LIB, sources.digest(template), final.encode()))
                key_pub = b'unrelated key'
                with self.assertRaisesRegex(ValueError, 'does not match'):
                    sources.signer(root, release=True)
                final_pub = b'source public key'
                with self.assertRaisesRegex(ValueError, 'release keys cannot'):
                    sources.signer(root, release=True)
                committed = b'different source'
                with self.assertRaisesRegex(ValueError, 'pinned project'):
                    sources.signer(root, release=True)
                manifest['keys'][0]['bits'] = 2048
                (root / 'signing/alpha-key-manifest.json').write_text(json.dumps(manifest))
                with self.assertRaisesRegex(ValueError, 'signing role'):
                    sources.signer(root, release=True)
                manifest['keys'][0]['bits'] = 4096
                (root / 'signing/alpha-key-manifest.json').write_text(json.dumps(manifest))
                final_cert.write_bytes(b'unapproved')
                with self.assertRaisesRegex(ValueError, 'enrolled public'):
                    sources.signer(root, release=True)

    def test_platform_port_validates_the_entire_batch_before_writing(self):
        from unittest.mock import patch
        sys.path.insert(0, str(ROOT))
        try:
            import platform_sources as sources
        finally:
            sys.path.pop(0)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            project = root / 'project'
            project.mkdir()
            git = ['git', '-C', str(project)]
            subprocess.run([*git, 'init', '-q'], check=True)
            first = project / 'first'
            second = project / 'second'
            first.write_bytes(b'original\n')
            subprocess.run([*git, 'add', 'first'], check=True)
            subprocess.run([*git, '-c', 'user.email=test@example.invalid', '-c', 'user.name=Test',
                            '-c', 'commit.gpgsign=false', 'commit', '-qm', 'base'], check=True)
            head = subprocess.check_output([*git, 'rev-parse', 'HEAD'], text=True).strip()
            change = (b'--- a/first\n+++ b/first\n@@ -1 +1 @@\n-original\n+updated\n'
                      b'--- /dev/null\n+++ b/second\n@@ -0,0 +1 @@\n+new\n')
            (root / 'port.patch').write_bytes(change)
            files = {'first': [sources.digest(first.read_bytes()), sources.digest(b'updated\n')],
                     'second': [None, sources.digest(b'new\n')]}
            plan = {'upstream': head, 'projects': [{'path': 'project', 'revision': head, 'files': files,
                    'patch': 'port.patch', 'patchSha256': sources.digest(change)}]}
            def integrate(verify=False):
                return sources.integrate(root, {'commit': head}, verify=verify)
            with patch.object(sources, 'HERE', root), patch.object(sources, 'manifest', return_value=plan), \
                    patch.object(sources, 'signer', return_value=b'a' * 64):
                second.write_bytes(b'foreign\n')
                with self.assertRaises(ValueError):
                    integrate()
                self.assertEqual(first.read_bytes(), b'original\n')
                second.unlink()
                original = files['second'][1]
                files['second'][1] = '0' * 64
                with self.assertRaises(ValueError):
                    integrate()
                self.assertEqual(first.read_bytes(), b'original\n')
                self.assertFalse(second.exists())
                files['second'][1] = original
                self.assertEqual(integrate(), 2)
                self.assertEqual(integrate(), 2)
                self.assertEqual(integrate(True), 2)
                first.write_bytes(b'unexpected\n')
                for verify in (False, True):
                    with self.assertRaises(ValueError):
                        integrate(verify)
                (root / 'port.patch').write_bytes(b'bad')
                with self.assertRaisesRegex(ValueError, 'Unreviewed patch'):
                    integrate()

    def test_java_compile_and_play_verifier_unit_suite(self):
        self.assertTrue(API.exists(), 'Android API 36 android.jar required')
        with tempfile.TemporaryDirectory(prefix='alpha-play-verifier-') as directory:
            tmp = Path(directory)
            classes_dir = tmp / 'classes'
            classes_dir.mkdir()

            harness = tmp / 'PlayVerifierUnitTest.java'
            harness.write_text('''
package ai.alphacompute.playinstaller;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PlayVerifierUnitTest {
    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("Failed: " + label);
        }
    }

    public static void main(String[] args) throws Exception {
        Path staging = Files.createTempDirectory("alpha-play-apks-");
        Path gmsApk = staging.resolve("gms-2510.apk");
        Path vendingApk = staging.resolve("vending-4500.apk");
        byte[] gmsBytes = "official-gms-apk-payload".getBytes(StandardCharsets.UTF_8);
        byte[] vendingBytes = "official-vending-apk-payload".getBytes(StandardCharsets.UTF_8);
        Files.write(gmsApk, gmsBytes);
        Files.write(vendingApk, vendingBytes);

        String googleCert = PlayPackageVerifier.OFFICIAL_GOOGLE_SIGNER_SHA256;
        String attackerCert = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

        var gmsEntry = new PlayPackageVerifier.PlayPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, "gms-2510.apk",
                PlayPackageVerifier.sha256File(gmsApk), googleCert, gmsBytes.length);
        var vendingEntry = new PlayPackageVerifier.PlayPackageEntry(
                PlayPackageVerifier.PACKAGE_VENDING, 4500L, "vending-4500.apk",
                PlayPackageVerifier.sha256File(vendingApk), googleCert, vendingBytes.length);

        var validManifest = new PlayPackageVerifier.PlayReleaseManifest(
                1, "stable", 1790000000L, List.of(gmsEntry, vendingEntry));
        check(PlayPackageVerifier.verifyManifest(validManifest).ok(), "valid manifest passes");

        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("Ed25519");
        KeyPair keyPair = keyGen.generateKeyPair();
        byte[] manifestPayload = "canonical-sandboxed-play-manifest-v1".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(manifestPayload);
        byte[] validSig = signer.sign();
        check(PlayPackageVerifier.verifyManifestSignature(manifestPayload, validSig, keyPair.getPublic()).ok(),
                "valid Ed25519 signature passes");

        byte[] badSig = validSig.clone();
        badSig[0] ^= 0x01;
        check(!PlayPackageVerifier.verifyManifestSignature(manifestPayload, badSig, keyPair.getPublic()).ok(),
                "tampered Ed25519 signature rejected");

        var validGmsFacts = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, false, List.of(googleCert));
        check(PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, validGmsFacts).ok(),
                "valid GMS APK passes");

        var attackerFacts = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, false, List.of(attackerCert));
        var certMismatch = PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, attackerFacts);
        check(!certMismatch.ok() && "SIGNING_CERT_MISMATCH".equals(certMismatch.failureCode()),
                "non-Google signing cert rejected");

        var multiSignerFacts = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, true, List.of(googleCert, attackerCert));
        var multiSigner = PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, multiSignerFacts);
        check(!multiSigner.ok() && "MULTIPLE_SIGNERS_REFUSED".equals(multiSigner.failureCode()),
                "multi-signer APK rejected");

        String gms = PlayPackageVerifier.PACKAGE_GMS;
        String store = PlayPackageVerifier.PACKAGE_VENDING;
        var verified = new PlayPackageVerifier.InstalledPackage(validGmsFacts, true);
        var installed = Map.of(gms, verified);
        check(PlayPackageVerifier.verifyInstallTransition(gms, 2510L, Map.of()).ok(), "first install");
        check(PlayPackageVerifier.verifyInstallTransition(gms, 2511L, installed).ok(), "verified app can update");
        check(!PlayPackageVerifier.verifyInstallTransition(gms, 2510L, installed).ok(), "equal version cannot replace");
        check(!PlayPackageVerifier.verifyInstallTransition(gms, 2509L, installed).ok(), "installed downgrade refused");
        check(!PlayPackageVerifier.verifyInstallTransition(store, 4500L, Map.of()).ok(), "missing dependency refused");
        check(PlayPackageVerifier.verifyInstallTransition(store, 4500L, installed).ok(), "verified dependency");
        check(!PlayPackageVerifier.verifyInstallTransition("com.google.android.gsf", 34L, Map.of()).ok(),
                "legacy Google Services Framework rejected");
        for (var invalid : List.of(
                new PlayPackageVerifier.InstalledPackage(validGmsFacts, false),
                new PlayPackageVerifier.InstalledPackage(null, true),
                new PlayPackageVerifier.InstalledPackage(attackerFacts, true),
                new PlayPackageVerifier.InstalledPackage(multiSignerFacts, true))) {
            check(!PlayPackageVerifier.verifyInstallTransition(store, 4500L, Map.of(gms, invalid)).ok(),
                    "invalid installed dependency refused");
            check(!PlayPackageVerifier.verifyInstallTransition(gms, 2511L, Map.of(gms, invalid)).ok(),
                    "invalid installed app cannot update");
            check(!PlayPackageVerifier.verifyInstallReceipt(gms, 2510L, googleCert, invalid).ok(),
                    "invalid installed app cannot confirm receipt");
        }
        check(PlayPackageVerifier.verifyInstallReceipt(gms, 2510L, googleCert, verified).ok(), "observed receipt");
        check(!PlayPackageVerifier.verifyInstallReceipt(gms, 2510L, googleCert, null).ok(), "missing receipt");
        check(!PlayPackageVerifier.verifyInstallReceipt(gms, 2511L, googleCert, verified).ok(), "stale receipt");
        check(!PlayPackageVerifier.verifyInstallReceipt(store, 2510L, googleCert, verified).ok(), "wrong package receipt");
        check(!PlayPackageVerifier.verifyInstallReceipt(gms, 2510L, attackerCert, verified).ok(), "wrong signer receipt");

        var swappedPkgFacts = new PlayPackageVerifier.ApkArchiveFacts(
                "com.evil.spoof", 2510L, false, List.of(googleCert));
        var pkgSwap = PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, swappedPkgFacts);
        check(!pkgSwap.ok() && "PACKAGE_NAME_MISMATCH".equals(pkgSwap.failureCode()),
                "package swap rejected");

        var downgradeFacts = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 2509L, false, List.of(googleCert));
        var downgrade = PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, downgradeFacts);
        check(!downgrade.ok() && "VERSION_DOWNGRADE".equals(downgrade.failureCode()),
                "version downgrade rejected");

        byte[] tamperedBytes = gmsBytes.clone();
        tamperedBytes[0] ^= 0x01;
        Files.write(gmsApk, tamperedBytes);
        var tamperedResult = PlayPackageVerifier.verifyApk(gmsEntry, gmsApk, validGmsFacts);
        check(!tamperedResult.ok() && "APK_DIGEST_MISMATCH".equals(tamperedResult.failureCode()),
                "tampered APK bytes rejected");

        var wrongOrderManifest = new PlayPackageVerifier.PlayReleaseManifest(
                1, "stable", 1790000000L, List.of(vendingEntry, gmsEntry));
        var wrongOrder = PlayPackageVerifier.verifyManifest(wrongOrderManifest);
        check(!wrongOrder.ok() && "INVALID_INSTALL_ORDER".equals(wrongOrder.failureCode()),
                "Play Store before GMS rejected");

        var vendingFirst = PlayPackageVerifier.validateInstallOrder(
                List.of(PlayPackageVerifier.PACKAGE_VENDING, PlayPackageVerifier.PACKAGE_GMS));
        check(!vendingFirst.ok(), "Play Store first rejected");

        var traversalEntry = new PlayPackageVerifier.PlayPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, "../evil.apk",
                gmsEntry.apkSha256(), googleCert, gmsBytes.length);
        var traversalManifest = new PlayPackageVerifier.PlayReleaseManifest(
                1, "stable", 1790000000L, List.of(traversalEntry, vendingEntry));
        check(!PlayPackageVerifier.verifyManifest(traversalManifest).ok(),
                "path traversal filename rejected");

        var untrustedManifestEntry = new PlayPackageVerifier.PlayPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 2510L, "gms-2510.apk",
                gmsEntry.apkSha256(), attackerCert, gmsBytes.length);
        var untrustedManifest = new PlayPackageVerifier.PlayReleaseManifest(
                1, "stable", 1790000000L, List.of(untrustedManifestEntry, vendingEntry));
        check(!PlayPackageVerifier.verifyManifest(untrustedManifest).ok(),
                "non-Google signer in manifest rejected");

        check(PlayPackageVerifier.PACKAGE_GMS.equals(PlayPackageVerifier.nextRequiredPackage(Set.of())),
                "first required package is GMS");
        check(PlayPackageVerifier.PACKAGE_VENDING.equals(
                PlayPackageVerifier.nextRequiredPackage(Set.of(
                        PlayPackageVerifier.PACKAGE_GMS))),
                "second required package is Vending");
        check(PlayPackageVerifier.nextRequiredPackage(Set.of(
                PlayPackageVerifier.PACKAGE_GMS,
                PlayPackageVerifier.PACKAGE_VENDING)) == null,
                "complete install returns null");

        byte[] decodedDebug = AlphaPlayInstallerService.decodeHexDigest(
                AlphaPlayInstallerService.ALPHA_DEBUG_SIGNER_HEX);
        check(decodedDebug.length == 32, "debug signer hex decodes to 32 bytes");
        check(AlphaPlayInstallerService.isAuthorizedSigner(false, true, false),
                "user build accepts release signer");
        check(!AlphaPlayInstallerService.isAuthorizedSigner(false, false, true),
                "user build strictly rejects debug signer");
        check(AlphaPlayInstallerService.isAuthorizedSigner(true, false, true),
                "userdebug build accepts debug signer");
        check(!AlphaPlayInstallerService.isAuthorizedSigner(true, false, false),
                "userdebug build rejects unknown signer");
        check(AlphaPlayInstallerService.isAuthorizedCallerPackage("ai.alphacompute.alphaphone"),
                "core package authorized to invoke play installer");
        check(AlphaPlayInstallerService.isAuthorizedCallerPackage("ai.alphacompute.os.settings"),
                "native OS settings authorized to invoke play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage("ai.alphacompute.os.overlay"),
                "overlay package rejected by play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage("ai.alphacompute.native.assistant"),
                "assistant package rejected by play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage("com.google.android.gms"),
                "Google Play services rejected by play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage("com.android.vending"),
                "Play Store rejected by play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage(""),
                "empty package rejected by play installer");
        check(!AlphaPlayInstallerService.isAuthorizedCallerPackage(null),
                "null package rejected by play installer");
        check("ai.alphacompute.playinstaller.IAlphaPlayInstaller".equals(
                AlphaPlayInstallerService.BINDER_DESCRIPTOR),
                "binder IPC descriptor matches AlphaPlayBridge");
        check(AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE == android.os.IBinder.FIRST_CALL_TRANSACTION,
                "binder IPC install transaction code matches FIRST_CALL_TRANSACTION");
        check(AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE_SPLITS == android.os.IBinder.FIRST_CALL_TRANSACTION + 1,
                "binder IPC multi-split install transaction code matches FIRST_CALL_TRANSACTION + 1");

        String v3Cert = PlayPackageVerifier.OFFICIAL_GOOGLE_SIGNER_V3_SHA256;
        String gmsV3Cert = PlayPackageVerifier.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256;
        check(PlayPackageVerifier.isOfficialGoogleSigner(googleCert), "legacy Google cert pinned");
        check(PlayPackageVerifier.isOfficialGoogleSigner(v3Cert), "v3 Google cert pinned");
        check(PlayPackageVerifier.isOfficialGoogleSigner(gmsV3Cert), "GMS v3 Google cert pinned");
        check(!PlayPackageVerifier.isOfficialGoogleSigner(attackerCert), "attacker cert rejected");

        Path splitDir = Files.createTempDirectory("alpha-play-splits-");
        Path gmsBase = splitDir.resolve("gms__base.apk");
        Path gmsEn = splitDir.resolve("gms__split_config.en.apk");
        Path gmsDpi = splitDir.resolve("gms__split_config.xxhdpi.apk");
        byte[] gmsBaseBytes = "official-gms-base-split-payload".getBytes(StandardCharsets.UTF_8);
        byte[] gmsEnBytes = "official-gms-en-split-payload".getBytes(StandardCharsets.UTF_8);
        byte[] gmsDpiBytes = "official-gms-xxhdpi-split-payload".getBytes(StandardCharsets.UTF_8);
        Files.write(gmsBase, gmsBaseBytes);
        Files.write(gmsEn, gmsEnBytes);
        Files.write(gmsDpi, gmsDpiBytes);

        var sBase = new PlayPackageVerifier.SplitApkEntry(
                "gms__base.apk", PlayPackageVerifier.sha256File(gmsBase), gmsBaseBytes.length);
        var sEn = new PlayPackageVerifier.SplitApkEntry(
                "gms__split_config.en.apk", PlayPackageVerifier.sha256File(gmsEn), gmsEnBytes.length);
        var sDpi = new PlayPackageVerifier.SplitApkEntry(
                "gms__split_config.xxhdpi.apk", PlayPackageVerifier.sha256File(gmsDpi), gmsDpiBytes.length);
        var multiGms = new PlayPackageVerifier.MultiSplitPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 263234035L, gmsV3Cert, List.of(sBase, sEn, sDpi));
        var validSplitFacts = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 263234035L, false, List.of(gmsV3Cert));
        var validNames = new String[] { "config.en", "config.xxhdpi" };
        check(PlayPackageVerifier.verifySplitFiles(multiGms, List.of(gmsBase, gmsEn, gmsDpi)).ok(),
                "all files match the signed manifest");
        check(PlayPackageVerifier.verifyPackageCluster(multiGms, validSplitFacts, validNames).ok(),
                "GMS base and two configuration splits with rotated v3 Google cert pass");
        check(!PlayPackageVerifier.verifyPackageCluster(multiGms, null, validNames).ok(),
                "no standalone configuration APK is accepted as the package");
        check(!PlayPackageVerifier.verifyPackageCluster(multiGms, validSplitFacts, null).ok(),
                "base alone cannot satisfy a multi-split manifest");
        check(!PlayPackageVerifier.verifyPackageCluster(multiGms, validSplitFacts,
                new String[] { "config.en", "config.en" }).ok(), "duplicate Android split refused");
        check(!PlayPackageVerifier.verifyPackageCluster(multiGms, validSplitFacts,
                new String[] { "config.en", "config.xxhdpi", "unexpected" }).ok(), "extra Android split refused");
        var singleGms = new PlayPackageVerifier.MultiSplitPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 263234035L, gmsV3Cert, List.of(sBase));
        check(PlayPackageVerifier.verifyPackageCluster(singleGms, validSplitFacts, null).ok(),
                "one base without configuration splits still passes");

        var wrongSigner = new PlayPackageVerifier.ApkArchiveFacts(
                PlayPackageVerifier.PACKAGE_GMS, 263234035L, false, List.of(v3Cert));
        var mismatchedSplitCert = PlayPackageVerifier.verifyPackageCluster(multiGms, wrongSigner, validNames);
        check(!mismatchedSplitCert.ok() && "SIGNING_CERT_MISMATCH".equals(mismatchedSplitCert.failureCode()),
                "a split package signed by another Google cert than the manifest is refused");

        var dupSplits = new PlayPackageVerifier.MultiSplitPackageEntry(
                PlayPackageVerifier.PACKAGE_GMS, 263234035L, gmsV3Cert, List.of(sBase, sBase));
        var dupResult = PlayPackageVerifier.validateMultiSplitEntry(dupSplits);
        check(!dupResult.ok() && "DUPLICATE_SPLIT_FILENAME".equals(dupResult.failureCode()),
                "duplicate split filename rejected");

        java.util.List<PlayPackageVerifier.SplitApkEntry> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i <= PlayPackageVerifier.MAX_SPLITS_PER_PACKAGE; i++) {
            tooMany.add(new PlayPackageVerifier.SplitApkEntry("split_" + i + ".apk", sBase.apkSha256(), 16L));
        }
        var tooManyResult = PlayPackageVerifier.validateMultiSplitEntry(
                new PlayPackageVerifier.MultiSplitPackageEntry(PlayPackageVerifier.PACKAGE_GMS, 263234035L, gmsV3Cert, tooMany));
        check(!tooManyResult.ok() && "INVALID_SPLIT_COUNT".equals(tooManyResult.failureCode()),
                "excessive split count rejected");

        byte[] tamperedEn = gmsEnBytes.clone();
        tamperedEn[0] ^= 0x01;
        Files.write(gmsEn, tamperedEn);
        var tamperedSplit = PlayPackageVerifier.verifySplitFiles(multiGms, List.of(gmsBase, gmsEn, gmsDpi));
        check(!tamperedSplit.ok() && "APK_DIGEST_MISMATCH".equals(tamperedSplit.failureCode()),
                "tampered split APK digest rejected");

        System.out.println("PASS sandboxed-play compile and verifier unit suite");
    }
}
''')

            compile_files = [
                str(INSTALLER_ROOT / 'src/ai/alphacompute/playinstaller/PlayPackageVerifier.java'),
                str(INSTALLER_ROOT / 'src/ai/alphacompute/playinstaller/AlphaPlayInstallerService.java'),
                str(harness),
            ]
            compiled = subprocess.run(
                [
                    java_binary('javac'),
                    '--release', '17',
                    '-Xlint:all',
                    '-classpath', str(API),
                    '-d', str(classes_dir),
                    *compile_files,
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            output = subprocess.check_output(
                [
                    java_binary('java'),
                    '-cp', f'{classes_dir}:{API}',
                    'ai.alphacompute.playinstaller.PlayVerifierUnitTest',
                ],
                text=True,
            )
            self.assertIn('PASS sandboxed-play compile and verifier unit suite', output)


if __name__ == '__main__':
    unittest.main(verbosity=2)
