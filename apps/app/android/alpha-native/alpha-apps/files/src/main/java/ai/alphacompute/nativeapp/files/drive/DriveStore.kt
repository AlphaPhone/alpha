package ai.alphacompute.nativeapp.files.drive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DriveRecovery { ACCOUNT, RETRY, VERIFY_MAIL }

internal data class DriveState(
    val accounts: List<DriveAccount> = emptyList(),
    val account: DriveAccount? = null,
    val location: DriveLocation = DriveLocation(),
    val items: List<DriveEntry> = emptyList(),
    val quota: DriveQuota? = null,
    val next: String? = null,
    val pages: Set<String> = emptySet(),
    val incomplete: Boolean = false,
    val selection: Set<String> = emptySet(),
    val selected: DriveEntry? = null,
    val preview: DrivePreview? = null,
    val review: DriveReview? = null,
    val undo: Boolean = false,
    val busy: Boolean = false,
    val writing: Boolean = false,
    val message: String? = null,
    val requestId: Long = 0L,
    val recovery: DriveRecovery = DriveRecovery.ACCOUNT,
    val linkedEmails: List<String?> = emptyList(),
) {
    val canSelect get() = account?.writable == true && !location.drives && !location.searching &&
        location.section != DriveSection.STORAGE && selected == null

    fun targets(action: DriveAction): List<DriveEntry> {
        if (!canSelect || selection.isEmpty() || action == DriveAction.CREATE || action == DriveAction.RENAME) {
            return emptyList()
        }
        val items = items.filter { it.id in selection }
        if (items.size != selection.size) return emptyList()
        val eligible = items.filter { it.can(action) }
        return if (eligible.size == items.size || action == DriveAction.STAR || action == DriveAction.UNSTAR) {
            eligible
        } else emptyList()
    }

    val canCreate get() = selection.isEmpty() && account?.writable == true && location.parent != null &&
        location.section != DriveSection.TRASH && selected == null &&
        (location.folder?.can(DriveAction.CREATE) != false)

    val canGoBack get() = selection.isNotEmpty() || review != null || undo || selected != null || preview != null ||
        location.folders.isNotEmpty() || location.section != DriveSection.HOME
}

/** A store belongs to just one live binder and resident incarnation. No file or grant data goes to disk. */
internal class DriveStore(
    private val scope: CoroutineScope,
    private val api: DriveApi,
    private val isCurrent: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val model = MutableStateFlow(DriveState())
    val state = model.asStateFlow()
    private var work: Job? = null
    private var watch: Job? = null
    private var closed = false
    private var sequence = 0L

    fun active() = !closed && isCurrent()

    fun close() {
        closed = true
        work?.cancel()
        watch?.cancel()
        model.value = DriveState()
    }

    private suspend fun landing(inventory: DriveInventory): DriveState {
        val base = DriveState(accounts = inventory.readable, linkedEmails = inventory.linkedEmails)
        val only = inventory.readable.singleOrNull() ?: return base
        return page(base.copy(account = only))
    }

    private fun DriveFailure.transient() =
        (transportFailure && status == 0) || status in setOf(408, 500, 502, 503, 504)

    private suspend fun inventory(): DriveInventory? = try {
        api.accounts()
    } catch (failure: DriveFailure) {
        if (failure.transient()) null else throw failure
    }

    private fun retryInventory() = DriveState(
        message = "Couldn’t reach Drive.", recovery = DriveRecovery.RETRY,
    )

    private fun accessFailure(error: Exception, fallback: String, outcome: String = "") =
        if (error is DriveMailLeaseRequired) DriveState(
            recovery = DriveRecovery.VERIFY_MAIL,
            message = outcome + "To restore Drive access, open Account settings and choose Verify Alpha sign-in.",
        ) else DriveState(message = outcome + fallback)

    fun connect() {
        if (!active() || model.value.writing) return
        watch?.cancel()
        run(DriveState()) {
            val accounts = inventory() ?: return@run retryInventory()
            landing(accounts)
        }
        watch = scope.launch {
            while (active()) {
                delay(30_000)
                if (!active()) break
                val snapshot = model.value
                val accounts = snapshot.accounts
                if (accounts.isEmpty() && (snapshot.busy || (snapshot.recovery != DriveRecovery.RETRY && snapshot.message != null))) continue
                try {
                    val refreshed = withContext(io) { inventory() }
                    if (accounts.isEmpty()) {
                        if (!active() || model.value !== snapshot) continue
                        when {
                            refreshed == null -> model.value = retryInventory()
                            refreshed.readable.isEmpty() -> model.value = DriveState(linkedEmails = refreshed.linkedEmails)
                            else -> run(DriveState()) { landing(refreshed) }
                        }
                    } else if (refreshed == null && !snapshot.writing) {
                        if (!active() || model.value !== snapshot) continue
                        work?.cancel()
                        model.value = retryInventory()
                    } else if (refreshed?.readable?.toSet() != accounts.toSet()) throw DriveFailure(403)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (!active() || model.value.accounts !== accounts || (accounts.isEmpty() && model.value !== snapshot)) continue
                    work?.cancel()
                    val warning = if (model.value.writing) "Change unconfirmed. " else ""
                    model.value = accessFailure(error, "Couldn’t verify Drive access.", warning)
                }
            }
        }
    }

    private fun run(
        pending: DriveState,
        writing: Boolean = false,
        load: suspend () -> DriveState,
    ) {
        work?.cancel()
        // spec/app/drive/index.md, "Only the newest listing ticket's answer updates the view"
        val requestId = ++sequence
        val loading = pending.copy(
            busy = true, writing = writing, review = null, undo = false, message = null, requestId = requestId,
        )
        model.value = loading
        work = scope.launch {
            val next = try {
                withContext(io) { load() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? DriveFailure
                when {
                    failure?.lostAccess == true -> accessFailure(
                        failure,
                        if (writing) "Check your Drive account in Settings." else "Drive access could not be verified. Refresh or check your account in Settings.",
                        if (writing) "Change unconfirmed. " else "",
                    )
                    writing && failure?.status != 412 -> DriveState(
                        message = "Change unconfirmed. Refresh and check Drive before trying again.",
                    )
                    pending.account == null && failure?.transient() == true -> retryInventory()
                    failure?.status == 412 -> pending.copy(message = "Item or access changed. Refresh before editing.")
                    failure?.status == 429 -> pending.copy(message = "Drive is busy. Please try again later.")
                    failure?.status == 404 -> DriveState(pending.accounts, pending.account,
                        message = "This item is no longer available. Refresh to reload Drive.")
                    failure?.status == 413 -> pending.copy(message = "This content is too large to preview on this device.")
                    else -> pending.copy(message = "Couldn’t load this Drive content. Check your connection and try again.")
                }
            }
            ensureActive()
            if (active() && model.value === loading) {
                model.value = next.copy(
                    busy = false, writing = false, undo = false,
                    requestId = if (next.accounts.isEmpty()) 0L else requestId,
                )
            }
        }
    }

    private suspend fun page(base: DriveState, token: String? = null): DriveState {
        val account = requireNotNull(base.account)
        val listing = api.list(account, base.location, token)
        val pages = if (token == null) emptySet() else base.pages + token
        require(listing.next !in pages)
        val items = if (token == null) listing.items else (base.items + listing.items).distinctBy { it.id }
        val quota = if (base.location.section == DriveSection.STORAGE && token == null) api.quota(account) else base.quota
        return base.copy(
            items = items, quota = quota, pages = pages, next = listing.next,
            incomplete = listing.incomplete || (token != null && base.incomplete),
        )
    }

    private fun accepts(snapshot: DriveState) = active() && model.value === snapshot && !snapshot.writing
    private fun idle(snapshot: DriveState) = accepts(snapshot) && !snapshot.busy && !snapshot.undo && snapshot.review == null

    fun choose(snapshot: DriveState, account: DriveAccount) {
        if (!accepts(snapshot) || account !in snapshot.accounts) return
        val pending = DriveState(accounts = snapshot.accounts)
        run(pending) {
            api.verify(account)
            page(pending.copy(account = account))
        }
    }

    fun navigate(snapshot: DriveState, location: DriveLocation) {
        if (!accepts(snapshot) || snapshot.account == null || snapshot.undo || snapshot.review != null) return
        val base = DriveState(snapshot.accounts, snapshot.account, location)
        run(base) { page(base) }
    }

    fun more(snapshot: DriveState) {
        val token = snapshot.next ?: return
        if (!idle(snapshot)) return
        val base = snapshot.copy(message = null)
        run(base) { page(base, token) }
    }

    fun open(snapshot: DriveState, item: DriveEntry, details: Boolean = false) {
        val account = snapshot.account ?: return
        if (!idle(snapshot) || item !in snapshot.items || snapshot.selection.isNotEmpty()) return
        val location = snapshot.location
        if (!details && item.folder && !item.trashed) {
            if (location.folders.any { it.id == item.id }) return
            navigate(snapshot, location.copy(folders = location.folders + item))
            return
        }
        run(snapshot) {
            val current = api.metadata(account, item)
            snapshot.copy(selected = current, message = null)
        }
    }

    fun preview(snapshot: DriveState) {
        val item = snapshot.selected ?: return
        val account = snapshot.account ?: return
        if (!idle(snapshot) || item.format() == null) return
        run(snapshot) {
            if (api.metadata(account, item) != item) throw DriveFailure(412)
            snapshot.copy(preview = api.preview(account, item), message = null)
        }
    }

    fun select(snapshot: DriveState, item: DriveEntry) {
        if (!idle(snapshot) || !snapshot.canSelect || item !in snapshot.items) return
        val ids = snapshot.selection
        val selected = when {
            item.id in ids -> ids - item.id
            ids.size < MAX_SELECTION -> ids + item.id
            else -> {
                model.value = snapshot.copy(message = "Select up to $MAX_SELECTION items at a time.")
                return
            }
        }
        model.value = snapshot.copy(selection = selected, message = null)
    }

    fun reviewSelection(snapshot: DriveState, action: DriveAction) {
        val account = snapshot.account ?: return
        if (!idle(snapshot)) return
        val requested = snapshot.targets(action)
        if (requested.isEmpty()) return
        run(snapshot) {
            api.verify(account)
            val fresh = requested.map { shown ->
                val item = api.metadata(account, shown)
                if (!item.can(action) || shown.name != item.name || shown.mime != item.mime ||
                    shown.parents != item.parents || shown.trashed != item.trashed || shown.starred != item.starred
                ) throw DriveFailure(412)
                item
            }
            snapshot.copy(
                review = DriveReview(action, account, fresh.first(), others = fresh.drop(1)),
                message = null,
            )
        }
    }

    fun review(snapshot: DriveState, action: DriveAction) {
        val account = snapshot.account ?: return
        if (!idle(snapshot) || !account.writable) return
        if (action == DriveAction.CREATE) {
            if (snapshot.canCreate) run(snapshot) {
                val parent = api.destination(account, snapshot.location.folder)
                snapshot.copy(review = DriveReview(action, account, parent), message = null)
            }
        } else {
            val item = snapshot.selected ?: return
            if (!item.can(action) || snapshot.preview != null) return
            model.value = snapshot.copy(
                review = DriveReview(action, account, item, if (action == DriveAction.RENAME) item.name else ""),
                message = null,
            )
        }
    }

    fun confirm(snapshot: DriveState, name: String) {
        val review = snapshot.review?.copy(name = name) ?: return
        if (!accepts(snapshot) || snapshot.busy || !review.valid || snapshot.account != review.account) return
        val base = snapshot.copy(review = null)
        if (review.action == DriveAction.TRASH) {
            val held = base.copy(undo = true)
            model.value = held
            work = scope.launch {
                delay(5_000)
                if (accepts(held)) commit(base, review)
            }
        } else commit(base, review)
    }

    private fun commit(base: DriveState, review: DriveReview) {
        run(base, writing = true) {
            val targets = review.targets
            var completed = 0
            try {
                for (item in targets) {
                    api.commit(review.copy(target = item, others = emptyList()))
                    completed++
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (completed == 0) throw error
                return@run accessFailure(
                    error, "Check Drive before trying again.", "$completed of ${targets.size} changes confirmed. ",
                )
            }
            val reset = DriveState(base.accounts, review.account, base.location)
            try {
                page(reset).copy(message = "Change saved in Drive.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is DriveFailure && failure.lostAccess) throw failure
                reset.copy(message = "Change saved. Refresh to load the latest files.")
            }
        }
    }

    fun back(snapshot: DriveState) {
        if (!accepts(snapshot)) return
        work?.cancel()
        val base = snapshot.copy(busy = false, message = null)
        val location = snapshot.location
        when {
            snapshot.undo || snapshot.review != null -> model.value = base.copy(undo = false, review = null)
            snapshot.selection.isNotEmpty() -> model.value = base.copy(selection = emptySet())
            snapshot.preview != null -> model.value = base.copy(preview = null)
            snapshot.selected != null -> model.value = base.copy(selected = null)
            location.folders.isNotEmpty() -> navigate(snapshot, location.copy(folders = location.folders.dropLast(1)))
            location.section != DriveSection.HOME -> navigate(snapshot, DriveLocation())
        }
    }
}
