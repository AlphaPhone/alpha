package ai.alphacompute.nativeapp.files.drive

import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private const val GOOGLE = "/api/v1/eliza/google"
private const val DRIVE = "$GOOGLE/drive"
private const val PAGE_SIZE = 50
private const val READ = "google.drive.read"
private const val WRITE = "google.drive.write"
internal const val MAX_SELECTION = 10
internal const val FOLDER = "application/vnd.google-apps.folder"
private val driveId = Regex("[A-Za-z0-9_-]{1,256}")
private val mimeType = Regex("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+")

internal data class DriveAccount(
    val grant: String,
    val subject: String,
    val email: String,
    val writable: Boolean,
    val linkedAt: Instant? = null,
)

// A linked Google identity may have Gmail access only. It is never a Drive request target.
internal data class DriveInventory(val readable: List<DriveAccount>, val linkedEmails: List<String?>)

internal enum class DriveSection(val title: String) {
    HOME("Home"), STARRED("Starred"), SHARED("Shared"), FILES("My Drive"), DRIVES("Shared drives"),
    RECENT("Recent"), TRASH("Trash"), STORAGE("Storage"), SEARCH("Search"),
}

internal enum class DriveSort(val title: String, val order: String) {
    NAME("Name", "name_natural"), MODIFIED("Modified", "modifiedTime"),
    MINE("Modified by me", "modifiedByMeTime"), OPENED("Opened by me", "viewedByMeTime"),
    SIZE("Storage used", "quotaBytesUsed"),
}

internal data class DriveLocation(
    val section: DriveSection = DriveSection.HOME,
    val folders: List<DriveEntry> = emptyList(),
    val search: String = "",
    val sort: DriveSort? = null,
    val descending: Boolean = false,
    val filters: DriveFilters = DriveFilters(),
    val startedAt: ZonedDateTime? = null,
) {
    val folder get() = folders.lastOrNull()
    val drives get() = section == DriveSection.DRIVES && folder == null
    val parent get() = folder?.id ?: "root".takeIf { section == DriveSection.FILES }
    val title get() = folder?.name ?: section.title
    val searching get() = section == DriveSection.SEARCH && folder == null

    fun query(token: String?): Map<String, String> = buildMap {
        put("pageSize", PAGE_SIZE.toString())
        token?.let { put("pageToken", it) }
        if (drives) return@buildMap
        put("trashed", (section == DriveSection.TRASH).toString())
        val directory = parent
        if (directory != null) {
            put("parentId", directory)
            val shared = folder?.drive
            if (shared != null) {
                put("corpora", "drive")
                put("driveId", shared)
            }
            put("orderBy", "folder,name_natural")
        } else when (section) {
            DriveSection.HOME -> put("orderBy", "recency desc")
            DriveSection.RECENT -> {
                put("orderBy", "recency desc")
                put("excludeFolders", "true")
            }
            DriveSection.STARRED -> put("starred", "true")
            DriveSection.SHARED -> {
                put("sharedWithMe", "true")
                put("orderBy", "sharedWithMeTime desc")
            }
            DriveSection.SEARCH -> {
                require(search.length <= 512 && search.none(Char::isISOControl))
                require(search.isNotBlank() || filters.active)
                if (search.isNotBlank()) put("fullTextContains", search)
                if (filters.active) putAll(filters.query(requireNotNull(startedAt)))
            }
            DriveSection.STORAGE -> {
                put("orderBy", "quotaBytesUsed desc")
                put("excludeFolders", "true")
            }
            else -> put("orderBy", "name_natural")
        }
        if (sort != null && "fullTextContains" !in this) {
            put("orderBy", sort.order + if (descending) " desc" else "")
        }
    }
}

internal data class DriveEntry(
    val id: String,
    val name: String,
    val mime: String,
    val size: Long? = null,
    val modified: String? = null,
    val drive: String? = null,
    val starred: Boolean = false,
    val trashed: Boolean = false,
    val capabilities: Set<String> = emptySet(),
    val parents: List<String> = emptyList(),
    val description: String? = null,
    val owner: String? = null,
    val version: String? = null,
) {
    init {
        require(driveId.matches(id) && (drive == null || driveId.matches(drive)))
        require(name.isNotBlank() && name.length <= 4096 && mimeType.matches(mime) && mime.length <= 256)
        require(parents.all(driveId::matches) && (size == null || size >= 0))
    }

    val folder get() = mime == FOLDER
    fun can(action: DriveAction): Boolean = when (action) {
        DriveAction.CREATE -> folder && !trashed && "canAddChildren" in capabilities
        DriveAction.RENAME -> !trashed && "canRename" in capabilities
        DriveAction.STAR -> !trashed && !starred
        DriveAction.UNSTAR -> !trashed && starred
        DriveAction.TRASH -> !trashed && "canTrash" in capabilities
        DriveAction.RESTORE -> trashed && "canUntrash" in capabilities
    }
}

internal enum class DriveAction(val label: String) {
    CREATE("New folder"), RENAME("Rename"), STAR("Star"), UNSTAR("Unstar"), TRASH("Move to trash"), RESTORE("Restore"),
}

internal data class DriveReview(
    val action: DriveAction,
    val account: DriveAccount,
    val target: DriveEntry,
    val name: String = "",
    val others: List<DriveEntry> = emptyList(),
) {
    val targets get() = listOf(target) + others
    val valid get() = account.writable && targets.all { it.can(action) } &&
        targets.size <= MAX_SELECTION && targets.distinctBy { it.id }.size == targets.size &&
        (others.isEmpty() || (action != DriveAction.CREATE && action != DriveAction.RENAME)) &&
        (action != DriveAction.RENAME || name.trim() != target.name) &&
        (action !in listOf(DriveAction.RENAME, DriveAction.CREATE) ||
            (name.isNotBlank() && name.length <= 255 && name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }))
}

internal data class DrivePage(val items: List<DriveEntry>, val next: String?, val incomplete: Boolean)
internal data class DriveQuota(val used: Long, val limit: Long?)
internal open class DriveFailure(
    val status: Int,
    val transportFailure: Boolean = false,
    val lostAccess: Boolean = status == 401 || status == 403 || status == 409,
) : Exception()

internal class DriveMailLeaseRequired : DriveFailure(403)

internal enum class DrivePreviewKind(val key: String, val limit: Int) {
    TEXT("text", 2 shl 20), HTML("html", 512 shl 10), IMAGE("image", 10 shl 20), PDF("pdf", 10 shl 20),
}

internal data class DrivePreview(val kind: DrivePreviewKind, val bytes: ByteArray)
internal data class DriveFormat(val kind: DrivePreviewKind, val export: String? = null)

internal fun DriveEntry.format(): DriveFormat? {
    if (trashed || "canDownload" !in capabilities) return null
    val format = when (mime) {
        "application/vnd.google-apps.document", "application/vnd.google-apps.spreadsheet",
        "application/vnd.google-apps.presentation", "application/vnd.google-apps.drawing" ->
            DriveFormat(DrivePreviewKind.PDF, "application/pdf")
        "application/pdf" -> DriveFormat(DrivePreviewKind.PDF)
        "image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/avif" -> DriveFormat(DrivePreviewKind.IMAGE)
        "text/html", "application/xhtml+xml" -> DriveFormat(DrivePreviewKind.HTML)
        "application/json", "application/xml" -> DriveFormat(DrivePreviewKind.TEXT)
        else -> if (mime.startsWith("text/")) DriveFormat(DrivePreviewKind.TEXT) else return null
    }
    return format.takeIf { it.export != null || size == null || size <= it.kind.limit }
}

internal fun interface DriveTransport {
    suspend fun send(frame: BrokerRequestFrame, query: String, byteLimit: Int): BrokerResponseFrame?
}

/** SDK contract from plugin-drive-client/src/client/index.vibe and cloud-worker/services/google/drive.vibe. */
internal class DriveApi(private val transport: DriveTransport) {
    private suspend fun call(
        path: String,
        query: Map<String, String> = emptyMap(),
        method: String = "GET",
        body: JSONObject? = null,
        limit: Int = 2 shl 20,
    ): Any {
        currentCoroutineContext().ensureActive()
        val frame = BrokerRequestFrame(
            UUID.randomUUID().toString(), method, path, body?.toString(),
            if (body == null) "{}" else """{"content-type":"application/json"}""",
        )
        val reply = transport.send(frame, JSONObject(query).toString(), limit) ?: throw DriveFailure(0, transportFailure = true)
        currentCoroutineContext().ensureActive()
        require(reply.callId == frame.callId)
        when (reply.errorCode) {
            "mail-lease-upgrade-required" -> {
                if (method == "GET" && reply.status == 0) throw DriveMailLeaseRequired()
                throw DriveFailure(401)
            }
            "sign-in-required", "reauth-required", "cancelled" -> throw DriveFailure(401)
            "reply-too-large", "body-too-large" -> throw DriveFailure(413)
        }
        if (!reply.isSuccess || (reply.status != 200 && !(method == "POST" && reply.status == 201))) {
            throw DriveFailure(reply.status, transportFailure = reply.errorCode == "network")
        }
        val token = JSONTokener(reply.bodyJson)
        val value = token.nextValue()
        require(token.nextClean().code == 0)
        return requireNotNull(value)
    }

    suspend fun accounts(): DriveInventory {
        val rows = call("$GOOGLE/accounts", mapOf("side" to "owner")) as JSONArray
        require(rows.length() <= 256)
        val links = (0 until rows.length()).mapNotNull { rows.getJSONObject(it).googleLink() }
        val accounts = links.mapNotNull { it.driveAccount() }
        require(accounts.distinctBy { it.grant }.size == accounts.size)
        return DriveInventory(accounts, if (accounts.isEmpty()) links.map { it.email } else emptyList())
    }

    suspend fun verify(account: DriveAccount) {
        val current = try {
            val row = call("$GOOGLE/status", mapOf("side" to "owner", "grantId" to account.grant)) as JSONObject
            row.googleLink()?.driveAccount()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is DriveMailLeaseRequired) throw failure
            throw DriveFailure((failure as? DriveFailure)?.status ?: 0, lostAccess = true)
        }
        if (current != account) throw DriveFailure(403)
    }

    suspend fun list(account: DriveAccount, location: DriveLocation, token: String?): DrivePage {
        val field = if (location.drives) "drives" else "files"
        val result = call("$DRIVE/$field", account.scope() + location.query(token)) as JSONObject
        val rows = result.getJSONArray(field)
        require(rows.length() <= PAGE_SIZE)
        val next = result.stringOrNull("nextPageToken")
        require(next == null || (next.isNotBlank() && next.length <= 4096 && next != token))
        val files = List(rows.length()) { index -> rows.getJSONObject(index).entry(location.drives) }
        require(files.distinctBy { it.id }.size == files.size)
        val filter = location.filters.type
        val matched = if (location.searching && filter.local) files.filter {
            it.mime.startsWith(requireNotNull(filter.mime))
        } else files
        return DrivePage(matched, next, result.flag("incompleteSearch"))
    }

    suspend fun quota(account: DriveAccount): DriveQuota? {
        val data = (call("$DRIVE/about", account.scope()) as JSONObject).optJSONObject("storageQuota") ?: return null
        return DriveQuota(data.number("usage") ?: return null, data.number("limit"))
    }

    suspend fun metadata(account: DriveAccount, entry: DriveEntry): DriveEntry {
        val data = call("$DRIVE/files/${entry.id}", account.scope()) as JSONObject
        return data.getJSONObject("file").entry().also { require(it.id == entry.id) }
    }

    suspend fun destination(account: DriveAccount, folder: DriveEntry?): DriveEntry {
        val data = call("$DRIVE/files/${folder?.id ?: "root"}", account.scope()) as JSONObject
        val result = data.getJSONObject("file").entry()
        require(folder == null || (result.id == folder.id && (folder.id == folder.drive || result.name == folder.name)))
        if (!result.can(DriveAction.CREATE)) throw DriveFailure(412)
        return result
    }

    suspend fun preview(account: DriveAccount, entry: DriveEntry): DrivePreview {
        val format = requireNotNull(entry.format())
        val export = format.export
        val op = if (export == null) "content" else "export"
        val params = if (export == null) mapOf("previewKind" to format.kind.key)
            else mapOf("mimeType" to export, "sourceMimeType" to entry.mime)
        val limit = format.kind.limit
        val data = call("$DRIVE/files/${entry.id}/$op", account.scope() + params, limit = limit * 4 / 3 + 8192) as JSONObject
        require(data.opt("fileId") == entry.id && data.opt("mimeType") == (export ?: entry.mime))
        val size = requireNotNull(data.number("size"))
        require(size <= limit)
        if (export == null) {
            require(data.opt("partial") == false && data.number("totalBytes") == size)
            require(data.number("rangeStart") == 0L && data.number("rangeEnd") == (size - 1).coerceAtLeast(0))
            require(entry.size == null || entry.size == size)
        } else require(data.opt("sourceMimeType") == entry.mime)
        val encoded = data.get("dataBase64") as String
        require(encoded.length.toLong() == (size + 2) / 3 * 4)
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size.toLong() == size)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(hash == data.opt("sha256"))
        return DrivePreview(format.kind, bytes)
    }

    suspend fun commit(review: DriveReview): DriveEntry {
        require(review.valid && review.others.isEmpty())
        val target = review.target
        verify(review.account)
        if (metadata(review.account, target) != target) throw DriveFailure(412)
        val body = JSONObject(review.account.scope())
        val folder = review.action == DriveAction.CREATE
        val path = if (folder) "$DRIVE/files" else "$DRIVE/files/${target.id}"
        val name = review.name.trim()
        when (review.action) {
            DriveAction.CREATE -> body.put("name", name).put("mimeType", FOLDER)
                .put("parents", JSONArray().put(target.id))
            DriveAction.RENAME -> body.put("name", name)
            DriveAction.STAR, DriveAction.UNSTAR -> body.put("starred", review.action == DriveAction.STAR)
            DriveAction.TRASH, DriveAction.RESTORE -> body.put("trashed", review.action == DriveAction.TRASH)
        }
        val result = call(path, method = if (folder) "POST" else "PATCH", body = body) as JSONObject
        val raw = result.getJSONObject("file")
        val file = raw.entry()
        if (folder) {
            require(file.folder && file.id != target.id && !file.trashed && file.name == name)
            require(file.parents == listOf(target.id))
        } else {
            require(file.id == target.id && file.mime == target.mime)
            val field = when (review.action) {
                DriveAction.RENAME -> "name"
                DriveAction.STAR, DriveAction.UNSTAR -> "starred"
                else -> "trashed"
            }
            require(raw.opt(field) == body.get(field))
        }
        return file
    }
}

private fun DriveAccount.scope() = mapOf("side" to "owner", "grantId" to grant, "expectedAccountId" to subject)

private data class GoogleLink(
    val grant: String,
    val subject: String,
    val email: String?,
    val capabilities: List<String>,
    val linkedAt: Instant?,
) {
    fun driveAccount() = if (READ in capabilities && email != null) {
        DriveAccount(grant, subject, email, WRITE in capabilities, linkedAt)
    } else null
}

private fun JSONObject.googleLink(): GoogleLink? {
    if (opt("connected") != true || opt("configured") != true) return null
    require(opt("side") == "owner" && opt("provider") == "google")
    val caps = strings("grantedCapabilities")
    fun value(raw: Any?): String? = (raw as? String)?.takeIf {
        it.isNotBlank() && it.trim() == it && it.length <= 512 && it.none(Char::isISOControl)
    }
    val identity = optJSONObject("identity")
    val grant = value(opt("connectionId"))
    val subject = value(identity?.opt("id"))
    val email = value(identity?.opt("email"))
    if (READ in caps) require(grant != null && subject != null && email != null)
    if (grant == null || subject == null) return null
    val linkedAt = if (READ !in caps) null else stringOrNull("linkedAt")?.let {
        require(it.length <= 64)
        Instant.parse(it)
    }
    return GoogleLink(grant, subject, email, caps, linkedAt)
}

private fun JSONObject.entry(sharedDrive: Boolean = false): DriveEntry {
    val id = get("id") as String
    val caps = optJSONObject("capabilities")
    return DriveEntry(
        id, get("name") as String, if (sharedDrive) FOLDER else get("mimeType") as String,
        number("size"), stringOrNull("modifiedTime"), if (sharedDrive) id else stringOrNull("driveId"),
        flag("starred"), flag("trashed"),
        setOf("canTrash", "canUntrash", "canRename", "canAddChildren", "canDownload").filterTo(mutableSetOf()) {
            caps?.opt(it) == true
        },
        strings("parents"), stringOrNull("description")?.take(4096),
        optJSONArray("owners")?.optJSONObject(0)?.stringOrNull("emailAddress"), stringOrNull("version"),
    )
}

private fun JSONObject.strings(key: String): List<String> {
    if (!has(key)) return emptyList()
    val array = getJSONArray(key)
    return List(array.length()) { array.get(it) as String }
}

private fun JSONObject.flag(key: String) = if (has(key)) get(key) as Boolean else false
private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else get(key) as String
private fun JSONObject.number(key: String): Long? {
    if (isNull(key)) return null
    val value = get(key)
    require(value is Long || value is Int || value is String)
    return value.toString().toLong().also { require(it >= 0) }
}
