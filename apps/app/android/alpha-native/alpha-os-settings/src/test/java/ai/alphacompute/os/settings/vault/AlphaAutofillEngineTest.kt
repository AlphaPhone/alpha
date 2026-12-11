package ai.alphacompute.os.settings.vault

import android.text.InputType
import android.view.View
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AlphaAutofillEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun hostNormalizationAndRegistrableDomainHandleSchemesPortsAndPublicSuffixes() {
        assertEquals("github.com", AlphaAutofillEngine.normalizeHost("https://www.GitHub.com:443/login?next=1"))
        assertEquals("accounts.google.com", AlphaAutofillEngine.normalizeHost("http://accounts.google.com./signin"))
        assertEquals("", AlphaAutofillEngine.normalizeHost("androidapp://com.slack"))
        assertEquals("com.slack", AlphaAutofillEngine.extractAndroidAppPackage("androidapp://com.slack"))
        assertNull(AlphaAutofillEngine.extractAndroidAppPackage("https://slack.com"))

        assertEquals("github.com", AlphaAutofillEngine.registrableDomain("login.eu.github.com"))
        assertEquals("bbc.co.uk", AlphaAutofillEngine.registrableDomain("account.bbc.co.uk"))
        assertEquals("bank.com.au", AlphaAutofillEngine.registrableDomain("www.secure.bank.com.au"))
        assertEquals("192.168.1.10", AlphaAutofillEngine.registrableDomain("192.168.1.10"))
        assertEquals("localhost", AlphaAutofillEngine.registrableDomain("localhost:8080"))
    }

    @Test
    fun classifyNodeHonorsHintsInputTypesAndRejectsNonCredentialFields() {
        assertEquals(
            AutofillFieldKind.USERNAME,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n1",
                    autofillHints = listOf(View.AUTOFILL_HINT_USERNAME),
                    autofillType = View.AUTOFILL_TYPE_TEXT,
                ),
            ),
        )
        assertEquals(
            AutofillFieldKind.EMAIL,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n2",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "email", "autocomplete" to "email"),
                ),
            ),
        )
        assertEquals(
            AutofillFieldKind.NEW_PASSWORD,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n3",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "password", "autocomplete" to "new-password"),
                ),
            ),
        )
        assertEquals(
            AutofillFieldKind.PASSWORD,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n4",
                    className = "android.widget.EditText",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    autofillType = View.AUTOFILL_TYPE_TEXT,
                ),
            ),
        )
        assertEquals(
            AutofillFieldKind.NEW_PASSWORD,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n5",
                    className = "android.widget.EditText",
                    idEntry = "confirm_password_input",
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    autofillType = View.AUTOFILL_TYPE_TEXT,
                ),
            ),
        )
        assertEquals(
            AutofillFieldKind.EMAIL,
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n6",
                    className = "android.widget.EditText",
                    hint = "Work email",
                    autofillType = View.AUTOFILL_TYPE_TEXT,
                ),
            ),
        )
        assertNull(
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n7",
                    className = "android.widget.EditText",
                    idEntry = "search_bar",
                    hint = "Search messages",
                    autofillType = View.AUTOFILL_TYPE_TEXT,
                ),
            ),
        )
        assertNull(
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n8",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "text", "autocomplete" to "one-time-code", "name" to "otp"),
                ),
            ),
        )
        assertNull(
            AlphaAutofillEngine.classifyNode(
                AutofillNodeSnapshot(
                    nodeId = "n9",
                    className = "android.widget.TextView",
                    hint = "Username",
                    isFocusable = false,
                    autofillType = View.AUTOFILL_TYPE_NONE,
                ),
            ),
        )
    }

    @Test
    fun parseFormHandlesBrowserSignInSignUpAndRefusesSelfPackage() {
        val webForm = AlphaAutofillEngine.parseForm(
            packageName = "ai.alphacompute.native.browser",
            nodes = listOf(
                AutofillNodeSnapshot(nodeId = "root", webDomain = "login.github.com", webScheme = "https", isFocusable = false),
                AutofillNodeSnapshot(nodeId = "search", className = "android.widget.EditText", idEntry = "search_query", autofillType = View.AUTOFILL_TYPE_TEXT),
                AutofillNodeSnapshot(
                    nodeId = "user",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "text", "name" to "login", "autocomplete" to "username"),
                    textValue = "nubs@alpha.test",
                ),
                AutofillNodeSnapshot(
                    nodeId = "pass",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "password", "autocomplete" to "current-password"),
                    textValue = "Secret!Pass123",
                    isFocused = true,
                ),
            ),
        )
        assertTrue(webForm.hasCredentialFields)
        assertEquals("login.github.com", webForm.webDomain)
        assertEquals("user", webForm.usernameNodeId)
        assertEquals("pass", webForm.passwordNodeId)
        assertNull(webForm.confirmPasswordNodeId)
        assertEquals("nubs@alpha.test", webForm.usernameValue)
        assertEquals("Secret!Pass123", webForm.passwordValue)
        assertFalse(webForm.isSignUpForm)

        val signUpForm = AlphaAutofillEngine.parseForm(
            packageName = "com.example.shop",
            nodes = listOf(
                AutofillNodeSnapshot(nodeId = "email", autofillHints = listOf(View.AUTOFILL_HINT_EMAIL_ADDRESS), autofillType = View.AUTOFILL_TYPE_TEXT),
                AutofillNodeSnapshot(nodeId = "pw1", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, autofillType = View.AUTOFILL_TYPE_TEXT),
                AutofillNodeSnapshot(nodeId = "pw2", idEntry = "confirm_password", inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, autofillType = View.AUTOFILL_TYPE_TEXT),
            ),
        )
        assertTrue(signUpForm.isSignUpForm)
        assertEquals("pw1", signUpForm.passwordNodeId)
        assertEquals("pw2", signUpForm.confirmPasswordNodeId)

        val selfForm = AlphaAutofillEngine.parseForm(
            packageName = AlphaAutofillEngine.SELF_PACKAGE,
            nodes = listOf(
                AutofillNodeSnapshot(nodeId = "u", autofillHints = listOf(View.AUTOFILL_HINT_USERNAME), autofillType = View.AUTOFILL_TYPE_TEXT),
                AutofillNodeSnapshot(nodeId = "p", autofillHints = listOf(View.AUTOFILL_HINT_PASSWORD), autofillType = View.AUTOFILL_TYPE_TEXT),
            ),
        )
        assertFalse(selfForm.hasCredentialFields)
    }

    @Test
    fun matchCredentialsRanksExactDomainOverSubdomainMatchesNativeAppsAndBlocksDomainlessBrowser() {
        val records = listOf(
            VaultCredentialRecord(
                id = "1",
                label = "GitHub Root",
                username = "root@alpha.test",
                password = "pw1",
                website = "github.com",
                createdAtMs = 100L,
                updatedAtMs = 200L,
            ),
            VaultCredentialRecord(
                id = "2",
                label = "GitHub Gist",
                username = "gist@alpha.test",
                password = "pw2",
                website = "gist.github.com",
                createdAtMs = 100L,
                updatedAtMs = 150L,
            ),
            VaultCredentialRecord(
                id = "3",
                label = "Slack",
                username = "nubs@slack.test",
                password = "pw3",
                website = "slack.com",
                createdAtMs = 100L,
                updatedAtMs = 300L,
            ),
            VaultCredentialRecord(
                id = "4",
                label = "Custom App",
                username = "nubs",
                password = "pw4",
                website = "androidapp://com.acme.banking",
                createdAtMs = 100L,
                updatedAtMs = 400L,
            ),
            VaultCredentialRecord(
                id = "5",
                label = "App",
                username = "generic@test",
                password = "pw5",
                website = "unrelated.example",
                createdAtMs = 100L,
                updatedAtMs = 500L,
            ),
        )

        val gistForm = ParsedAutofillForm(
            packageName = "com.android.chrome",
            webDomain = "gist.github.com",
            webScheme = "https",
            usernameNodeId = "u",
            passwordNodeId = "p",
            confirmPasswordNodeId = null,
            usernameValue = "",
            passwordValue = "",
            isSignUpForm = false,
        )
        val webMatches = AlphaAutofillEngine.matchCredentials(gistForm, records)
        assertEquals(listOf("2", "1"), webMatches.map { it.record.id })
        assertEquals(100, webMatches[0].score)
        assertEquals(85, webMatches[1].score)

        val domainlessBrowserForm = gistForm.copy(webDomain = null)
        assertTrue(AlphaAutofillEngine.matchCredentials(domainlessBrowserForm, records).isEmpty())

        val nativeSlackForm = ParsedAutofillForm(
            packageName = "com.slack",
            webDomain = null,
            webScheme = null,
            usernameNodeId = "u",
            passwordNodeId = "p",
            confirmPasswordNodeId = null,
            usernameValue = "",
            passwordValue = "",
            isSignUpForm = false,
        )
        val slackMatches = AlphaAutofillEngine.matchCredentials(nativeSlackForm, records)
        assertEquals(listOf("3"), slackMatches.map { it.record.id })
        assertEquals(75, slackMatches.first().score)

        val explicitAppForm = nativeSlackForm.copy(packageName = "com.acme.banking")
        val bankingMatches = AlphaAutofillEngine.matchCredentials(explicitAppForm, records)
        assertEquals(listOf("4"), bankingMatches.map { it.record.id })
        assertEquals(95, bankingMatches.first().score)

        val unrelatedNativeForm = nativeSlackForm.copy(packageName = "com.random.app")
        assertTrue(AlphaAutofillEngine.matchCredentials(unrelatedNativeForm, records).isEmpty())
    }

    @Test
    fun buildSaveDraftCreatesUpdatesSkipsUnchangedAndRoundTripsWithEncryptedVault() {
        val vaultFile = File(tempFolder.newFolder("autofill-vault"), "vault.enc")
        var idSeq = 1
        val vault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
            clockMs = { 1_750_000_000_000L },
            idGenerator = { "af-${idSeq++}" },
        )

        val signInForm = ParsedAutofillForm(
            packageName = "ai.alphacompute.native.browser",
            webDomain = "accounts.linear.app",
            webScheme = "https",
            usernameNodeId = "u",
            passwordNodeId = "p",
            confirmPasswordNodeId = null,
            usernameValue = "nubs@alpha.test",
            passwordValue = "InitialPass!2026",
            isSignUpForm = false,
        )

        val firstDecision = AlphaAutofillEngine.buildSaveDraft(signInForm, vault.loadAll())
        assertTrue(firstDecision is AutofillSaveDecision.Upsert)
        val createUpsert = firstDecision as AutofillSaveDecision.Upsert
        assertFalse(createUpsert.isUpdate)
        assertEquals("Linear", createUpsert.draft.label)
        assertEquals("accounts.linear.app", createUpsert.draft.website)
        assertEquals("nubs@alpha.test", createUpsert.draft.username)
        vault.save(createUpsert.draft)

        val duplicateDecision = AlphaAutofillEngine.buildSaveDraft(signInForm, vault.loadAll())
        assertEquals(AutofillSaveDecision.Unchanged, duplicateDecision)

        val rotatedForm = signInForm.copy(webDomain = "linear.app", passwordValue = "RotatedPass!2027")
        val updateDecision = AlphaAutofillEngine.buildSaveDraft(rotatedForm, vault.loadAll())
        assertTrue(updateDecision is AutofillSaveDecision.Upsert)
        val updateUpsert = updateDecision as AutofillSaveDecision.Upsert
        assertTrue(updateUpsert.isUpdate)
        assertNotNull(updateUpsert.draft.editingId)
        val afterUpdate = vault.save(updateUpsert.draft)
        assertEquals(1, afterUpdate.size)
        assertEquals("RotatedPass!2027", afterUpdate.first().password)
        assertEquals(2, afterUpdate.first().revision)

        val nativeAppForm = ParsedAutofillForm(
            packageName = "com.example.notes",
            webDomain = null,
            webScheme = null,
            usernameNodeId = "u",
            passwordNodeId = "p",
            confirmPasswordNodeId = null,
            usernameValue = "owner",
            passwordValue = "AppSecret!99",
            isSignUpForm = false,
        )
        val appDecision = AlphaAutofillEngine.buildSaveDraft(nativeAppForm, afterUpdate, appDisplayName = "Example Notes")
        assertTrue(appDecision is AutofillSaveDecision.Upsert)
        val appUpsert = appDecision as AutofillSaveDecision.Upsert
        assertEquals("Example Notes", appUpsert.draft.label)
        assertEquals("androidapp://com.example.notes", appUpsert.draft.website)

        assertEquals(
            AutofillSaveDecision.Skip,
            AlphaAutofillEngine.buildSaveDraft(signInForm.copy(passwordValue = ""), afterUpdate),
        )
        assertEquals(
            AutofillSaveDecision.Skip,
            AlphaAutofillEngine.buildSaveDraft(signInForm.copy(webDomain = null), afterUpdate),
        )
        assertEquals(
            AutofillSaveDecision.Skip,
            AlphaAutofillEngine.buildSaveDraft(nativeAppForm.copy(packageName = AlphaAutofillEngine.SELF_PACKAGE), afterUpdate),
        )
    }

    @Test
    fun autofillSessionTtlAndSelectionResolverWorkAccurately() {
        AlphaAutofillSession.lock()
        assertFalse(AlphaAutofillSession.isUnlocked(nowMs = 1_000L))
        AlphaAutofillSession.markUnlocked(nowMs = 1_000L, ttlMs = 30_000L)
        assertTrue(AlphaAutofillSession.isUnlocked(nowMs = 15_000L))
        assertFalse(AlphaAutofillSession.isUnlocked(nowMs = 31_000L))
        AlphaAutofillSession.lock()
        assertFalse(AlphaAutofillSession.isUnlocked(nowMs = 2_000L))

        assertEquals(
            "this-app" to "ai.alphacompute.os.settings",
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = true,
                componentPackage = null,
                secureSettingComponent = null,
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
        assertEquals(
            "this-app" to "ai.alphacompute.os.settings",
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = false,
                componentPackage = null,
                secureSettingComponent = "ai.alphacompute.os.settings/ai.alphacompute.os.settings.vault.AlphaAutofillService",
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
        assertEquals(
            "legacy-core" to "ai.alphacompute.alphaphone",
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = false,
                componentPackage = null,
                secureSettingComponent = "ai.alphacompute.alphaphone/ai.eliza.plugins.passwords.ElizaPasswordAutofillService",
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
        assertEquals(
            "proton" to AlphaVaultContract.PROTON_PASS_PACKAGE,
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = false,
                componentPackage = null,
                secureSettingComponent = "proton.android.pass/proton.android.pass.autofill.service.ProtonPassAutofillService",
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
        assertEquals(
            "other" to "com.google.android.gms",
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = false,
                componentPackage = null,
                secureSettingComponent = "com.google.android.gms/.autofill.service.AutofillService",
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
        assertEquals(
            "none" to "",
            AndroidPasswordSystemAdapter.resolveAutofillSelection(
                hasEnabledThisApp = false,
                componentPackage = null,
                secureSettingComponent = null,
                appPackage = "ai.alphacompute.os.settings",
            ),
        )
    }
}
