package com.privacy.agent.privacy

import android.content.Context
import android.database.sqlite.SQLiteException
import android.util.Log
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SQLiteOpenHelper
import java.io.FileInputStream
import java.util.UUID

/**
 * Session-scoped encrypted KV store for placeholder ↔ original value mapping (thesis §4.3.2).
 */
class PrivacyKVStore(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    data class Entry(
        val id: Long,
        val sessionId: String,
        val placeholder: String,
        val originalValue: String,
        val category: String,
        val source: String,
        val createdAt: Long
    )

    private val appContext = context.applicationContext
    private val passphrase: ByteArray = PrivacyDbKeyManager.getPassphrase(appContext)

    @Volatile
    private var currentSessionId: String = ""

    init {
        SQLiteDatabase.loadLibs(appContext)
        removeLegacyPlaintextDatabaseIfNeeded()
        ensureOpenableDatabase()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id TEXT NOT NULL,
                placeholder TEXT NOT NULL,
                original_value TEXT NOT NULL,
                category TEXT NOT NULL,
                source TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                UNIQUE(session_id, placeholder)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_session ON $TABLE(session_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < newVersion) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE")
            onCreate(db)
        }
    }

    private fun writableDb(): SQLiteDatabase = openDatabase(writable = true)

    private fun readableDb(): SQLiteDatabase = openDatabase(writable = false)

    private fun openDatabase(writable: Boolean): SQLiteDatabase {
        return try {
            if (writable) getWritableDatabase(passphrase) else getReadableDatabase(passphrase)
        } catch (e: SQLiteException) {
            if (!isRecoverableDbError(e)) throw e
            Log.w(TAG, "KV database open failed, recreating: ${e.message}")
            recreateDatabase()
            if (writable) getWritableDatabase(passphrase) else getReadableDatabase(passphrase)
        }
    }

    private fun ensureOpenableDatabase() {
        val dbFile = appContext.getDatabasePath(DB_NAME)
        if (!dbFile.exists()) return
        try {
            getReadableDatabase(passphrase).rawQuery("SELECT count(*) FROM sqlite_master", null).use {
                it.moveToFirst()
            }
        } catch (e: SQLiteException) {
            if (!isRecoverableDbError(e)) throw e
            Log.w(TAG, "KV database incompatible on init, deleting stale file: ${e.message}")
            recreateDatabase()
        }
    }

    private fun recreateDatabase() {
        close()
        appContext.deleteDatabase(DB_NAME)
    }

    private fun isRecoverableDbError(error: SQLiteException): Boolean {
        val message = error.message.orEmpty()
        return message.contains("file is not a database", ignoreCase = true) ||
            message.contains("malformed", ignoreCase = true) ||
            message.contains("unable to open database", ignoreCase = true)
    }

    private fun removeLegacyPlaintextDatabaseIfNeeded() {
        val dbFile = appContext.getDatabasePath(DB_NAME)
        if (!dbFile.exists()) return
        val isPlaintext = FileInputStream(dbFile).use { input ->
            val header = ByteArray(6)
            input.read(header) == 6 && header.contentEquals("SQLite".toByteArray())
        }
        if (isPlaintext) {
            appContext.deleteDatabase(DB_NAME)
            Log.w(TAG, "removed legacy plaintext KV database before SQLCipher init")
        }
    }

    fun newSession(): String {
        currentSessionId = UUID.randomUUID().toString()
        writableDb().delete(TABLE, null, null)
        Log.d(TAG, "newSession: $currentSessionId (cleared encrypted store)")
        return currentSessionId
    }

    fun currentSessionId(): String = currentSessionId

    fun put(
        placeholder: String,
        originalValue: String,
        category: String,
        source: String = "rule"
    ): Long {
        require(currentSessionId.isNotBlank()) { "Call newSession() before put()" }
        val db = writableDb()
        val now = System.currentTimeMillis()
        db.execSQL(
            """
            INSERT OR REPLACE INTO $TABLE
            (session_id, placeholder, original_value, category, source, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            arrayOf(currentSessionId, placeholder, originalValue, category, source, now)
        )
        val id = db.rawQuery(
            "SELECT id FROM $TABLE WHERE session_id=? AND placeholder=?",
            arrayOf(currentSessionId, placeholder)
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) else -1L
        }
        Log.d(TAG, "put session=$currentSessionId $placeholder -> ${originalValue.take(20)}… ($category)")
        return id
    }

    fun lookupPlaceholder(
        originalValue: String,
        category: String,
        sessionId: String? = null
    ): String? {
        val sid = sessionId?.takeIf { it.isNotBlank() } ?: currentSessionId
        if (sid.isBlank() || originalValue.isBlank()) return null
        return readableDb().rawQuery(
            """
            SELECT placeholder FROM $TABLE
            WHERE session_id=? AND original_value=? AND category=?
            LIMIT 1
            """.trimIndent(),
            arrayOf(sid, originalValue, category)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun store(region: MaskedRegion, sessionId: String? = null) {
        val sid = sessionId?.takeIf { it.isNotBlank() } ?: currentSessionId
        if (sid.isBlank()) return
        if (sid != currentSessionId) {
            val prev = currentSessionId
            currentSessionId = sid
            put(region.placeholder, region.originalText, region.category, "pipeline")
            currentSessionId = prev
        } else {
            put(region.placeholder, region.originalText, region.category, "pipeline")
        }
    }

    fun lookup(placeholder: String, sessionId: String = currentSessionId): Entry? {
        if (sessionId.isBlank()) return null
        return readableDb().rawQuery(
            "SELECT * FROM $TABLE WHERE session_id=? AND placeholder=? LIMIT 1",
            arrayOf(sessionId, placeholder)
        ).use { c ->
            if (!c.moveToFirst()) return null
            Entry(
                id = c.getLong(c.getColumnIndexOrThrow("id")),
                sessionId = c.getString(c.getColumnIndexOrThrow("session_id")),
                placeholder = c.getString(c.getColumnIndexOrThrow("placeholder")),
                originalValue = c.getString(c.getColumnIndexOrThrow("original_value")),
                category = c.getString(c.getColumnIndexOrThrow("category")),
                source = c.getString(c.getColumnIndexOrThrow("source")),
                createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
            )
        }
    }

    fun restore(text: String, sessionId: String = currentSessionId): String {
        if (sessionId.isBlank() || text.isBlank()) return text
        var result = text
        val placeholders = PLACEHOLDER_PATTERN.findAll(text).map { it.value }.distinct().toList()
        for (ph in placeholders) {
            val entry = lookup(ph, sessionId) ?: continue
            result = result.replace(ph, entry.originalValue)
        }
        return result
    }

    fun allEntries(sessionId: String = currentSessionId): List<Entry> {
        if (sessionId.isBlank()) return emptyList()
        return readableDb().rawQuery(
            "SELECT * FROM $TABLE WHERE session_id=? ORDER BY id",
            arrayOf(sessionId)
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        Entry(
                            id = c.getLong(c.getColumnIndexOrThrow("id")),
                            sessionId = c.getString(c.getColumnIndexOrThrow("session_id")),
                            placeholder = c.getString(c.getColumnIndexOrThrow("placeholder")),
                            originalValue = c.getString(c.getColumnIndexOrThrow("original_value")),
                            category = c.getString(c.getColumnIndexOrThrow("category")),
                            source = c.getString(c.getColumnIndexOrThrow("source")),
                            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                        )
                    )
                }
            }
        }
    }

    companion object {
        private const val TAG = "PrivacyKVStore"
        private const val DB_NAME = "privacy_kv.db"
        private const val DB_VERSION = 3
        private const val TABLE = "privacy_kv"

        private val PLACEHOLDER_PATTERN = PlaceholderFormatter.PLACEHOLDER_REGEX
    }
}
