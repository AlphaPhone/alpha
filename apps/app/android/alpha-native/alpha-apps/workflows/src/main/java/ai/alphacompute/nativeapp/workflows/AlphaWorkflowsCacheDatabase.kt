package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

object WorkflowsCacheSchema {
    const val DB_NAME = "alpha_workflows_cache.db"
    const val DB_VERSION = 1
    const val TABLE_ROUTINES = "routines"

    val CREATE_ROUTINES_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_ROUTINES (
            id TEXT PRIMARY KEY NOT NULL,
            kind TEXT NOT NULL,
            name TEXT NOT NULL,
            description TEXT NOT NULL,
            instructions TEXT NOT NULL,
            enabled INTEGER NOT NULL,
            version_id TEXT NOT NULL,
            revision INTEGER NOT NULL,
            schedule_summary TEXT NOT NULL,
            cron_expression TEXT,
            scheduled_at_iso TEXT,
            timezone TEXT NOT NULL,
            status TEXT NOT NULL,
            last_fired_at TEXT,
            last_decision_log TEXT
        )
    """.trimIndent()
}

interface WorkflowsCachePersistence {
    fun loadRoutines(): List<RoutineItem>
    fun saveRoutines(items: List<RoutineItem>)
}

class InMemoryWorkflowsCachePersistence : WorkflowsCachePersistence {
    private var routines: List<RoutineItem> = emptyList()
    override fun loadRoutines(): List<RoutineItem> = routines
    override fun saveRoutines(items: List<RoutineItem>) {
        routines = items
    }
}

class AlphaWorkflowsCacheDatabase(context: Context, session: ResidentSession) : SQLiteOpenHelper(
    context.applicationContext,
    "${session.ownerScope}_${WorkflowsCacheSchema.DB_NAME}",
    null,
    WorkflowsCacheSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(WorkflowsCacheSchema.CREATE_ROUTINES_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

class SqliteWorkflowsCachePersistence(
    private val dbHelper: AlphaWorkflowsCacheDatabase,
) : WorkflowsCachePersistence {

    override fun loadRoutines(): List<RoutineItem> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<RoutineItem>()
        db.query(
            WorkflowsCacheSchema.TABLE_ROUTINES,
            arrayOf(
                "id", "kind", "name", "description", "instructions", "enabled",
                "version_id", "revision", "schedule_summary", "cron_expression",
                "scheduled_at_iso", "timezone", "status", "last_fired_at", "last_decision_log",
            ),
            null,
            null,
            null,
            null,
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val kind = AutomationKind.entries.firstOrNull { it.name == c.getString(1) }
                    ?: AutomationKind.WORKFLOW
                out += RoutineItem(
                    id = c.getString(0),
                    kind = kind,
                    name = c.getString(2),
                    description = c.getString(3),
                    instructions = c.getString(4),
                    enabled = c.getInt(5) == 1,
                    versionId = c.getString(6),
                    revision = c.getInt(7).coerceAtLeast(1),
                    scheduleSummary = c.getString(8),
                    cronExpression = if (c.isNull(9)) null else c.getString(9),
                    scheduledAtIso = if (c.isNull(10)) null else c.getString(10),
                    timezone = c.getString(11),
                    status = c.getString(12),
                    lastFiredAt = if (c.isNull(13)) null else c.getString(13),
                    lastDecisionLog = if (c.isNull(14)) null else c.getString(14),
                )
            }
        }
        return out
    }

    override fun saveRoutines(items: List<RoutineItem>) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(WorkflowsCacheSchema.TABLE_ROUTINES, null, null)
            for (item in items) {
                val cv = ContentValues().apply {
                    put("id", item.id)
                    put("kind", item.kind.name)
                    put("name", item.name)
                    put("description", item.description)
                    put("instructions", item.instructions)
                    put("enabled", if (item.enabled) 1 else 0)
                    put("version_id", item.versionId)
                    put("revision", item.revision)
                    put("schedule_summary", item.scheduleSummary)
                    if (item.cronExpression == null) putNull("cron_expression") else put("cron_expression", item.cronExpression)
                    if (item.scheduledAtIso == null) putNull("scheduled_at_iso") else put("scheduled_at_iso", item.scheduledAtIso)
                    put("timezone", item.timezone)
                    put("status", item.status)
                    if (item.lastFiredAt == null) putNull("last_fired_at") else put("last_fired_at", item.lastFiredAt)
                    if (item.lastDecisionLog == null) putNull("last_decision_log") else put("last_decision_log", item.lastDecisionLog)
                }
                db.insertWithOnConflict(WorkflowsCacheSchema.TABLE_ROUTINES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
