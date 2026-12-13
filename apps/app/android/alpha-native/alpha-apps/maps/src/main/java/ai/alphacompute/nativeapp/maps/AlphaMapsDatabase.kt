package ai.alphacompute.nativeapp.maps

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

enum class SavedPlaceSlot(val label: String) {
    HOME("Home"),
    WORK("Work"),
    FAVORITE("Favorite"),
}

// spec/app/maps/places.md, "A saved place keeps its name, its coordinates and the provider's identity of it, and nothing else"
data class SavedPlaceEntry(
    val id: String,
    val name: String,
    val slot: SavedPlaceSlot,
    val point: GeoPoint,
    val providerId: String = "",
    val providerPlaceId: String = "",
    val updatedEpochMs: Long = 0L,
) {
    // spec/app/maps/places.md, "A saved provider place is used only with the open-data provider that served it"
    internal val unverifiedReference = providerId.trim().equals("eliza-cloud", ignoreCase = true)
    internal val canDrawMarker = !unverifiedReference && !providerId.isGoogleProvider() && point.valid()
}

object MapsDbSchema {
    const val DB_NAME = "alpha_maps.db"
    const val DB_VERSION = 1

    const val TABLE_SAVED_PLACES = "saved_places"
    const val COL_ID = "id"
    const val COL_NAME = "name"
    const val COL_ADDRESS = "address"
    const val COL_CATEGORY = "category"
    const val COL_SLOT = "slot"
    const val COL_LATITUDE = "latitude"
    const val COL_LONGITUDE = "longitude"
    const val COL_PROVIDER_ID = "provider_id"
    const val COL_PROVIDER_PLACE_ID = "provider_place_id"
    const val COL_UPDATED_MS = "updated_epoch_ms"

    val CREATE_SAVED_PLACES_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_SAVED_PLACES (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_NAME TEXT NOT NULL,
            $COL_ADDRESS TEXT NOT NULL,
            $COL_CATEGORY TEXT NOT NULL,
            $COL_SLOT TEXT NOT NULL,
            $COL_LATITUDE REAL NOT NULL,
            $COL_LONGITUDE REAL NOT NULL,
            $COL_PROVIDER_ID TEXT NOT NULL,
            $COL_PROVIDER_PLACE_ID TEXT NOT NULL,
            $COL_UPDATED_MS INTEGER NOT NULL
        )
    """.trimIndent()

    fun parseSlot(raw: String?): SavedPlaceSlot =
        SavedPlaceSlot.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: SavedPlaceSlot.FAVORITE
}

interface SavedPlacesPersistence {
    fun loadAll(): List<SavedPlaceEntry>
    fun upsert(place: SavedPlaceEntry)
    fun delete(id: String)
    fun deleteBySlot(slot: SavedPlaceSlot)
}

class InMemorySavedPlacesPersistence : SavedPlacesPersistence {
    private val map = LinkedHashMap<String, SavedPlaceEntry>()

    override fun loadAll(): List<SavedPlaceEntry> =
        map.values.sortedByDescending { it.updatedEpochMs }

    override fun upsert(place: SavedPlaceEntry) {
        if (place.slot == SavedPlaceSlot.HOME || place.slot == SavedPlaceSlot.WORK) {
            map.entries.removeAll { it.value.slot == place.slot && it.key != place.id }
        }
        map[place.id] = place
    }

    override fun delete(id: String) {
        map.remove(id)
    }

    override fun deleteBySlot(slot: SavedPlaceSlot) {
        map.entries.removeAll { it.value.slot == slot }
    }
}

class AlphaMapsDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    MapsDbSchema.DB_NAME,
    null,
    MapsDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(MapsDbSchema.CREATE_SAVED_PLACES_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

class SqliteSavedPlacesPersistence(
    private val dbHelper: AlphaMapsDatabase,
) : SavedPlacesPersistence {

    override fun loadAll(): List<SavedPlaceEntry> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<SavedPlaceEntry>()
        db.query(
            MapsDbSchema.TABLE_SAVED_PLACES,
            arrayOf(
                MapsDbSchema.COL_ID,
                MapsDbSchema.COL_NAME,
                MapsDbSchema.COL_SLOT,
                MapsDbSchema.COL_LATITUDE,
                MapsDbSchema.COL_LONGITUDE,
                MapsDbSchema.COL_PROVIDER_ID,
                MapsDbSchema.COL_PROVIDER_PLACE_ID,
                MapsDbSchema.COL_UPDATED_MS,
            ),
            null,
            null,
            null,
            null,
            "${MapsDbSchema.COL_UPDATED_MS} DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += SavedPlaceEntry(
                    id = cursor.getString(0),
                    name = cursor.getString(1),
                    slot = MapsDbSchema.parseSlot(cursor.getString(2)),
                    point = GeoPoint(
                        latitude = cursor.getDouble(3),
                        longitude = cursor.getDouble(4),
                    ),
                    providerId = cursor.getString(5),
                    providerPlaceId = cursor.getString(6),
                    updatedEpochMs = cursor.getLong(7),
                )
            }
        }
        return out
    }

    override fun upsert(place: SavedPlaceEntry) {
        val db = dbHelper.writableDatabase
        db.transaction {
            if (place.slot == SavedPlaceSlot.HOME || place.slot == SavedPlaceSlot.WORK) {
                db.delete(
                    MapsDbSchema.TABLE_SAVED_PLACES,
                    "${MapsDbSchema.COL_SLOT} = ? AND ${MapsDbSchema.COL_ID} != ?",
                    arrayOf(place.slot.name, place.id),
                )
            }
            val values = ContentValues().apply {
                put(MapsDbSchema.COL_ID, place.id)
                put(MapsDbSchema.COL_NAME, place.name)
                put(MapsDbSchema.COL_ADDRESS, "")
                put(MapsDbSchema.COL_CATEGORY, "")
                put(MapsDbSchema.COL_SLOT, place.slot.name)
                put(MapsDbSchema.COL_LATITUDE, place.point.latitude)
                put(MapsDbSchema.COL_LONGITUDE, place.point.longitude)
                put(MapsDbSchema.COL_PROVIDER_ID, place.providerId)
                put(MapsDbSchema.COL_PROVIDER_PLACE_ID, place.providerPlaceId)
                put(MapsDbSchema.COL_UPDATED_MS, place.updatedEpochMs)
            }
            check(db.insertWithOnConflict(
                MapsDbSchema.TABLE_SAVED_PLACES,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            ) != -1L)
        }
    }

    override fun delete(id: String) {
        val db = dbHelper.writableDatabase
        db.delete(
            MapsDbSchema.TABLE_SAVED_PLACES,
            "${MapsDbSchema.COL_ID} = ?",
            arrayOf(id),
        )
    }

    override fun deleteBySlot(slot: SavedPlaceSlot) {
        val db = dbHelper.writableDatabase
        db.delete(
            MapsDbSchema.TABLE_SAVED_PLACES,
            "${MapsDbSchema.COL_SLOT} = ?",
            arrayOf(slot.name),
        )
    }
}
