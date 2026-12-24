package ai.alphacompute.os.settings.vault

import android.text.InputType
import android.view.View
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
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
        assertEquals(
            listOf(AutofillFieldKind.USERNAME, AutofillFieldKind.EMAIL),
            listOf("usernameEditText" to "Username", "emailInput" to "Email address").map { (idEntry, hint) ->
                AlphaAutofillEngine.classifyNode(
                    AutofillNodeSnapshot(
                        nodeId = idEntry,
                        className = "android.widget.EditText",
                        idEntry = idEntry,
                        hint = hint,
                        autofillType = View.AUTOFILL_TYPE_TEXT,
                    ),
                )
            },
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
                    webDomain = "login.github.com",
                    webScheme = "https",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "text", "name" to "login", "autocomplete" to "username"),
                    textValue = "nubs@alpha.test",
                ),
                AutofillNodeSnapshot(
                    nodeId = "pass",
                    webDomain = "login.github.com",
                    webScheme = "https",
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
    fun changePasswordFormFillsOnlyTheCurrentPasswordAndSavesTheNewOne() {
        fun field(id: String, autocomplete: String, value: String) = AutofillNodeSnapshot(
            nodeId = id,
            webDomain = "login.github.com",
            webScheme = "https",
            htmlTag = "input",
            htmlAttrs = mapOf("type" to "password", "autocomplete" to autocomplete),
            textValue = value,
        )
        val user = field("user", "username", "nubs@alpha.test").copy(htmlAttrs = mapOf("type" to "text", "autocomplete" to "username"))
        val current = field("current", "current-password", "OldPass!1")
        val new = field("new", "new-password", "NewPass!2")
        val repeat = field("repeat", "new-password", "NewPass!2")
        fun parse(vararg nodes: AutofillNodeSnapshot) =
            AlphaAutofillEngine.parseForm("ai.alphacompute.native.browser", nodes.toList(), forSave = true)

        val stored = VaultCredentialRecord(
            id = "1", label = "GitHub", username = "nubs@alpha.test", password = "OldPass!1",
            website = "login.github.com", createdAtMs = 100L, updatedAtMs = 200L,
        )
        val otherLogin = stored.copy(id = "2", username = "work@alpha.test", password = "Other!3")
        fun named(node: AutofillNodeSnapshot, name: String) =
            node.copy(htmlAttrs = mapOf("type" to "password", "name" to name))
        val layouts = listOf(
            listOf(user, current, new, repeat),
            listOf(user, new, repeat, current),
            listOf(user, named(new, "new_password"), named(repeat, "confirm_password"), named(current, "current_password")),
            listOf(current, new, repeat),
            listOf(new, repeat, current),
        )
        for (layout in layouts) for (focused in layout.map { it.nodeId }) {
            val form = parse(*layout.map { it.copy(isFocused = it.nodeId == focused) }.toTypedArray())
            assertEquals(listOf("user", "current").filter { id -> layout.any { it.nodeId == id } }, form.autofillTargetNodeIds)
            assertEquals("new", form.newPasswordNodeId)
            val outcome = AlphaAutofillEngine.evaluateSaveRequest(true, listOf(form), { listOf(otherLogin, stored) })
            assertTrue(outcome is AutofillSaveOutcome.Upsert)
            val upsert = outcome as AutofillSaveOutcome.Upsert
            assertTrue(upsert.isUpdate)
            assertEquals("1", upsert.draft.editingId)
            assertEquals("nubs@alpha.test", upsert.draft.username)
            assertEquals("NewPass!2", upsert.draft.password)
        }

        val unlabelledRepeat = parse(user, new, named(repeat, "password_confirmation"))
        assertEquals(listOf("user", "new", "repeat"), unlabelledRepeat.autofillTargetNodeIds)
        assertEquals("NewPass!2", unlabelledRepeat.passwordValue)

        val email = user.copy(nodeId = "email", textValue = "new@alpha.test")
        val signIn = parse(user, current.copy(isFocused = true), email, new, repeat)
        assertEquals(listOf("user", "current"), signIn.autofillTargetNodeIds)
        assertEquals("OldPass!1", signIn.passwordValue)
        val signUp = parse(user, current, email, new.copy(isFocused = true), repeat)
        assertEquals(listOf("email", "new", "repeat"), signUp.autofillTargetNodeIds)
        assertEquals("NewPass!2", signUp.passwordValue)
    }

    @Test
    fun matchesOnlyExactSitesAndExplicitNativeAppBindings() {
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
        assertEquals(listOf("2"), webMatches.map { it.record.id })
        assertEquals(100, webMatches[0].score)
        val otherSites = listOf(
            gistForm.copy(webDomain = "www.gist.github.com"),
            gistForm.copy(webDomain = "gist.github.com:8443"),
            gistForm.copy(webDomain = "owner@gist.github.com"),
            gistForm.copy(webDomain = "gist.github.com/login"),
            gistForm.copy(webDomain = "http://gist.github.com"),
            gistForm.copy(webScheme = null),
            gistForm.copy(packageName = "com.unlisted.browser"),
            gistForm.copy(packageName = "com.github"),
        )
        for (form in otherSites) {
            assertTrue(AlphaAutofillEngine.matchCredentials(form, records).isEmpty())
        }
        assertEquals(webMatches.map { it.record.id }, AlphaAutofillEngine.matchCredentials(
            gistForm.copy(webDomain = "GIST.github.com.:443"), records,
        ).map { it.record.id })
        val securePort = gistForm.copy(webDomain = "gist.github.com:8443")
        val portRecord = records[1].copy(website = "https://gist.github.com:8443/login")
        assertEquals(1, AlphaAutofillEngine.matchCredentials(securePort, listOf(portRecord)).size)
        assertTrue(AlphaAutofillEngine.matchCredentials(gistForm, listOf(portRecord)).isEmpty())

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
        // A reversed package, a label or a bare website is not an app binding.
        assertTrue(slackMatches.isEmpty())
        assertTrue(AlphaAutofillEngine.matchCredentials(
            nativeSlackForm, listOf(records[2].copy(label = "Slack", website = "com.slack")),
        ).isEmpty())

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

        val rotatedForm = signInForm.copy(passwordValue = "RotatedPass!2027")
        for (other in listOf(
            rotatedForm.copy(webDomain = "linear.app"),
            rotatedForm.copy(webDomain = "www.accounts.linear.app"),
            rotatedForm.copy(webDomain = "accounts.linear.app:8443"),
            rotatedForm.copy(webScheme = "http"),
        )) {
            val separate = AlphaAutofillEngine.buildSaveDraft(other, vault.loadAll()) as AutofillSaveDecision.Upsert
            assertFalse(separate.isUpdate)
            assertNull(separate.draft.editingId)
        }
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
    fun everyFillRequiresItsOwnAuthenticationBeforeReadingEvenAnEmptyVault() {
        val form = ParsedAutofillForm(
            packageName = "ai.alphacompute.native.browser",
            webDomain = "example.test",
            webScheme = "https",
            usernameNodeId = "user",
            passwordNodeId = "password",
            confirmPasswordNodeId = null,
            usernameValue = "",
            passwordValue = "",
            isSignUpForm = false,
        )
        var reads = 0
        fun request(approved: Boolean) = AlphaAutofillEngine.matchesForFill(form, approved) {
            reads++
            emptyList()
        }

        AlphaAutofillSession.lock()
        try {
            assertNull(request(false))
            AlphaAutofillSession.markUnlocked()
            assertNull(request(false))
            assertEquals(0, reads)
            assertTrue(requireNotNull(request(true)).isEmpty())
            assertNull(request(false))
            assertEquals(1, reads)
        } finally {
            AlphaAutofillSession.lock()
        }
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
            "alpha-core" to "ai.alphacompute.alphaphone",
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

    @Test
    fun matchCredentialsBlocksHttpDowngradeWhileAllowingExplicitHttpAndHttpsRecords() {
        val records = listOf(
            VaultCredentialRecord(
                id = "https-implicit",
                label = "GitHub",
                username = "alice@alpha.test",
                password = "pw1",
                website = "github.com",
                createdAtMs = 100L,
                updatedAtMs = 200L,
            ),
            VaultCredentialRecord(
                id = "https-explicit",
                label = "GitHub Explicit",
                username = "bob@alpha.test",
                password = "pw2",
                website = "https://github.com",
                createdAtMs = 100L,
                updatedAtMs = 250L,
            ),
            VaultCredentialRecord(
                id = "http-explicit",
                label = "Home Router",
                username = "admin",
                password = "pw3",
                website = "http://router.local",
                createdAtMs = 100L,
                updatedAtMs = 300L,
            ),
        )

        val httpGithubForm = ParsedAutofillForm(
            packageName = "ai.alphacompute.native.browser",
            webDomain = "github.com",
            webScheme = "http",
            usernameNodeId = "u",
            passwordNodeId = "p",
            confirmPasswordNodeId = null,
            usernameValue = "",
            passwordValue = "",
            isSignUpForm = false,
        )
        assertTrue(AlphaAutofillEngine.matchCredentials(httpGithubForm, records).isEmpty())
        assertTrue(AlphaAutofillEngine.matchCredentials(httpGithubForm.copy(webScheme = "javascript"), records).isEmpty())
        assertEquals(
            listOf("https-explicit", "https-implicit"),
            AlphaAutofillEngine.matchCredentials(httpGithubForm.copy(webScheme = "https"), records).map { it.record.id },
        )

        val httpRouterForm = httpGithubForm.copy(webDomain = "router.local", webScheme = "http")
        assertEquals(
            listOf("http-explicit"),
            AlphaAutofillEngine.matchCredentials(httpRouterForm, records).map { it.record.id },
        )

        val savedHttpDecision = AlphaAutofillEngine.buildSaveDraft(
            httpRouterForm.copy(webDomain = "printer.local", usernameValue = "admin", passwordValue = "pw4"),
            records,
        )
        assertTrue(savedHttpDecision is AutofillSaveDecision.Upsert)
        val savedHttpDraft = (savedHttpDecision as AutofillSaveDecision.Upsert).draft
        assertEquals("http://printer.local", savedHttpDraft.website)
        val vault = AlphaKeystorePasswordVault(
            vaultFile = File(tempFolder.newFolder("http-vault"), "vault.enc"),
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        vault.save(savedHttpDraft)
        val reloaded = vault.loadAll()
        assertEquals("http://printer.local", reloaded.single().website)
        val printer = httpRouterForm.copy(webDomain = "printer.local")
        assertEquals(1, AlphaAutofillEngine.matchCredentials(printer, reloaded).size)
        assertTrue(AlphaAutofillEngine.matchCredentials(printer.copy(webScheme = "https"), reloaded).isEmpty())
        val savedHttpRecord = VaultCredentialRecord(
            id = "http-saved",
            label = savedHttpDraft.label,
            username = savedHttpDraft.username,
            password = savedHttpDraft.password,
            website = savedHttpDraft.website,
            createdAtMs = 400L,
            updatedAtMs = 400L,
        )
        assertEquals(
            listOf("http-saved"),
            AlphaAutofillEngine.matchCredentials(
                httpRouterForm.copy(webDomain = "printer.local"),
                records + savedHttpRecord,
            ).map { it.record.id },
        )

        val parsedHttpFromDomain = AlphaAutofillEngine.parseForm(
            packageName = "ai.alphacompute.native.browser",
            nodes = listOf(
                AutofillNodeSnapshot(nodeId = "root", webDomain = "http://github.com", webScheme = "", isFocusable = false),
                AutofillNodeSnapshot(
                    nodeId = "p",
                    webDomain = "github.com",
                    webScheme = "http",
                    htmlTag = "input",
                    htmlAttrs = mapOf("type" to "password", "autocomplete" to "current-password"),
                ),
            ),
        )
        assertEquals("http", parsedHttpFromDomain.webScheme)
        assertTrue(AlphaAutofillEngine.matchCredentials(parsedHttpFromDomain, records).isEmpty())
    }

    @Test
    fun unverifiedAndMixedWebClaimsNeverReachTheVault() {
        val page = AutofillNodeSnapshot("root", webDomain = "site.test", webScheme = "https", isFocusable = false)
        val password = AutofillNodeSnapshot(
            "field", htmlTag = "input", htmlAttrs = mapOf("type" to "password"), textValue = "test",
            webDomain = "site.test", webScheme = "https",
        )
        for (other in listOf(
            page.copy(webDomain = "other.site.test"), page.copy(webScheme = "http"),
            page.copy(webScheme = ""), page.copy(webDomain = "site.test:8443"),
        )) {
            val form = AlphaAutofillEngine.parseForm("ai.alphacompute.native.browser", listOf(page, password, other))
            assertFalse(form.hasCredentialFields)
            val result = AlphaAutofillEngine.evaluateSaveRequest(true, listOf(form), { error("read a refused target") })
            assertEquals(AutofillSaveOutcome.Skipped, result)
        }
        val browser = "ai.alphacompute.native.browser"
        val native = password.copy(webDomain = "", webScheme = "", htmlTag = "", autofillHints = listOf("password"))
        assertTrue(AlphaAutofillEngine.parseForm(browser, listOf(page, password)).hasCredentialFields)
        assertFalse(AlphaAutofillEngine.parseForm(browser, listOf(page, password, native)).hasCredentialFields)
        assertFalse(AlphaAutofillEngine.parseForm(browser, listOf(page, password.copy(isVisible = false))).hasCredentialFields)
        assertTrue(AlphaAutofillEngine.parseForm(browser, listOf(page, password.copy(isVisible = false)), forSave = true).hasCredentialFields)
        val hinted = password.copy(autofillHints = listOf("password"))
        assertNull(AlphaAutofillEngine.classifyNode(hinted.copy(htmlAttrs = mapOf("type" to "hidden"))))
        assertNull(AlphaAutofillEngine.classifyNode(hinted.copy(htmlAttrs = mapOf("autocomplete" to "off"))))
        assertNull(AlphaAutofillEngine.classifyNode(hinted.copy(htmlAttrs = mapOf("autocomplete" to "one-time-code"))))
        assertNull(AlphaAutofillEngine.classifyNode(password.copy(htmlAttrs = mapOf("type" to "text", "name" to "password"))))
        assertFalse(AlphaAutofillEngine.parseForm("fake.browser", listOf(page, password)).hasCredentialFields)
        assertFalse(AlphaAutofillEngine.parseForm("com.site", listOf(page, password)).hasCredentialFields)
    }

    @Test
    fun twoStepLoginMergesSameSiteUsernameRejectsCrossDomainLeakAndGatesSaveOnDeviceSecureAndVaultHealth() {
        val page1Google = ParsedAutofillForm(
            packageName = "ai.alphacompute.native.browser",
            webDomain = "accounts.google.com",
            webScheme = "https",
            usernameNodeId = "u1",
            passwordNodeId = null,
            confirmPasswordNodeId = null,
            usernameValue = "nubs@example.com",
            passwordValue = "",
            isSignUpForm = false,
        )
        val page2Google = ParsedAutofillForm(
            packageName = "ai.alphacompute.native.browser",
            webDomain = "accounts.google.com",
            webScheme = "https",
            usernameNodeId = null,
            passwordNodeId = "p2",
            confirmPasswordNodeId = null,
            usernameValue = "",
            passwordValue = "TwoStepSecret!99",
            isSignUpForm = false,
        )

        val merged = requireNotNull(AlphaAutofillEngine.mergeSaveContexts(listOf(page1Google, page2Google)))
        assertEquals("nubs@example.com", merged.usernameValue)
        assertEquals("TwoStepSecret!99", merged.passwordValue)

        val crossDomainPage2 = page2Google.copy(webDomain = "github.com")
        val mergedCrossDomain = requireNotNull(AlphaAutofillEngine.mergeSaveContexts(listOf(page1Google, crossDomainPage2)))
        assertEquals("", mergedCrossDomain.usernameValue)
        for (other in listOf(
            page1Google.copy(webDomain = "google.com"),
            page1Google.copy(webDomain = "www.accounts.google.com"),
            page1Google.copy(webDomain = "accounts.google.com:8443"),
            page1Google.copy(webScheme = "http"),
            page1Google.copy(packageName = "com.android.chrome"),
        )) {
            val mixed = requireNotNull(AlphaAutofillEngine.mergeSaveContexts(listOf(page1Google, other, page2Google)))
            assertEquals("", mixed.usernameValue)
        }

        var readVaultAttempted = false
        val insecureOutcome = AlphaAutofillEngine.evaluateSaveRequest(
            deviceSecure = false,
            forms = listOf(page1Google, page2Google),
            loadExisting = {
                readVaultAttempted = true
                emptyList()
            },
        )
        assertTrue(insecureOutcome is AutofillSaveOutcome.Failed)
        assertFalse(readVaultAttempted)

        val corruptOutcome = AlphaAutofillEngine.evaluateSaveRequest(
            deviceSecure = true,
            forms = listOf(page1Google, page2Google),
            loadExisting = { throw VaultCorruptionException("Corrupt vault") },
        )
        assertTrue(corruptOutcome is AutofillSaveOutcome.Failed)

        val validOutcome = AlphaAutofillEngine.evaluateSaveRequest(
            deviceSecure = true,
            forms = listOf(page1Google, page2Google),
            loadExisting = { emptyList() },
        )
        assertTrue(validOutcome is AutofillSaveOutcome.Upsert)
        val upsert = validOutcome as AutofillSaveOutcome.Upsert
        assertEquals("nubs@example.com", upsert.draft.username)
        assertEquals("TwoStepSecret!99", upsert.draft.password)
        assertEquals("accounts.google.com", upsert.draft.website)
    }

    @Test
    fun autofillSessionUsesInjectableMonotonicClockAndAuthRunnerAlwaysCompletesOnError() {
        var monotonicNow = 500_000L
        try {
            AlphaAutofillSession.monotonicClockMs = { monotonicNow }
            AlphaAutofillSession.lock()
            assertFalse(AlphaAutofillSession.isUnlocked())

            AlphaAutofillSession.markUnlocked(ttlMs = 10_000L)
            assertTrue(AlphaAutofillSession.isUnlocked())
            monotonicNow += 9_999L
            assertTrue(AlphaAutofillSession.isUnlocked())
            monotonicNow += 1L
            assertFalse(AlphaAutofillSession.isUnlocked())
        } finally {
            AlphaAutofillSession.resetClockForTest()
        }

        val immediate = Executor { runnable -> runnable.run() }
        var deliveredSuccess: String? = null
        AlphaAutofillAuthRunner.execute(
            executor = immediate,
            work = { "ok-response" },
            onCompleteOnUi = { deliveredSuccess = it },
        )
        assertEquals("ok-response", deliveredSuccess)

        var deliveredAfterCrash: String? = "sentinel"
        var loggedCrash: Throwable? = null
        AlphaAutofillAuthRunner.execute(
            executor = immediate,
            work = { throw IllegalStateException("Keystore boom") },
            onCompleteOnUi = { deliveredAfterCrash = it },
            onErrorLog = { loggedCrash = it },
        )
        assertNull(deliveredAfterCrash)
        assertNotNull(loggedCrash)

        val rejecting = Executor { throw RejectedExecutionException("shutdown") }
        var deliveredAfterReject: String? = "sentinel"
        var loggedReject: Throwable? = null
        AlphaAutofillAuthRunner.execute(
            executor = rejecting,
            work = { "never-runs" },
            onCompleteOnUi = { deliveredAfterReject = it },
            onErrorLog = { loggedReject = it },
        )
        assertNull(deliveredAfterReject)
        assertNotNull(loggedReject)
    }
}
