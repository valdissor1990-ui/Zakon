package ru.zakon.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import org.json.JSONArray
import org.json.JSONObject

data class LegalDocument(
    val id: String,
    val title: String,
    val documentType: String,
    val number: String,
    val legalStatus: String,
    val verificationStatus: String,
    val sourceRevision: String? = null,
    val verifiedAt: String? = null,
    val effectiveFrom: String? = null
)

data class LegalArticle(
    val id: String,
    val documentId: String,
    val number: String,
    val title: String?,
    val body: String
)

data class SearchHit(
    val articleId: String,
    val documentTitle: String,
    val articleNumber: String,
    val articleTitle: String?,
    val preview: String
)

data class PackImportResult(
    val version: Int,
    val label: String,
    val documentsUpserted: Int,
    val articlesUpserted: Int
)

class LegalStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "zakon-content.db", null, 11) {
    companion object {
        // Serialize installs even if more than one screen requests an update at the same time.
        private val databaseInstallLock = Any()
        private const val BUNDLED_DB_MAX_EXPANDED_BYTES = 512L * 1024 * 1024

        @Volatile
        private var instance: LegalStore? = null

        // One helper per process: a background update swaps the file under this
        // same helper, and SQLiteOpenHelper reopens the new file on next access.
        fun getInstance(context: Context): LegalStore =
            instance ?: synchronized(this) {
                instance ?: LegalStore(context.applicationContext).also { instance = it }
            }
    }


    private val appContext = context.applicationContext
    private val metaPrefs = appContext.getSharedPreferences("zakon_content_meta", Context.MODE_PRIVATE)

    init {
        // One-time, non-destructive migration for users upgrading from the legacy combined DB.
        // Checkpoint WAL first: copying only the main SQLite file could otherwise omit committed
        // rows that still reside in the legacy -wal sidecar.
        val target = appContext.getDatabasePath("zakon-content.db")
        val legacy = appContext.getDatabasePath("zakon-local.db")
        if (!target.exists() && legacy.isFile) {
            val parent = requireNotNull(target.parentFile) { "Не удалось определить каталог базы данных" }
            parent.mkdirs()

            val legacyDb = SQLiteDatabase.openDatabase(
                legacy.absolutePath, null, SQLiteDatabase.OPEN_READWRITE
            )
            try {
                legacyDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                    if (cursor.moveToFirst()) {
                        require(cursor.getInt(0) == 0) {
                            "Не удалось безопасно завершить запись старой базы; миграция отложена"
                        }
                    }
                }
            } finally {
                legacyDb.close()
            }

            val staged = java.io.File(parent, "zakon-content.db.migration")
            try {
                legacy.copyTo(staged, overwrite = true)
                val stagedDb = SQLiteDatabase.openDatabase(
                    staged.absolutePath, null, SQLiteDatabase.OPEN_READONLY
                )
                try {
                    stagedDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        require(cursor.moveToFirst() && cursor.getString(0) == "ok") {
                            "Старая база повреждена; исходный файл сохранён, миграция не выполнена"
                        }
                    }
                } finally {
                    stagedDb.close()
                }
                require(staged.renameTo(target)) { "Не удалось завершить перенос старой базы" }
            } finally {
                staged.delete()
            }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("DROP TABLE IF EXISTS articles_fts")
            db.execSQL(
                "CREATE VIRTUAL TABLE articles_fts USING fts4(article_id UNINDEXED, document_title, article_number, article_title, body, tokenize=unicode61)"
            )
            db.execSQL(
                """INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body)
                SELECT a.id,d.title,a.number,COALESCE(a.title,''),a.body FROM articles a JOIN documents d ON d.id=a.document_id""".trimIndent()
            )
        }
        if (oldVersion < 10) {
            db.execSQL("CREATE TABLE IF NOT EXISTS content_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        }
        ensureDocumentMetadataColumns(db)
        // Schema upgrades must never seed or overwrite legal content.
        // Content is delivered independently as a verified SQLite release.
    }

    private fun ensureDocumentMetadataColumns(db: SQLiteDatabase) {
        val existing = db.rawQuery("PRAGMA table_info(documents)", null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(1)) }
        }
        for (column in listOf("source_revision", "verified_at", "effective_from")) {
            if (column !in existing) db.execSQL("ALTER TABLE documents ADD COLUMN $column TEXT")
        }
        if (oldVersion < 9) {
            dropFtsTriggers(db)
            createFtsTriggers(db)
            // v8 replaced the official KOAP/Constitution with seeds on some
            // devices. Ask for a fresh download instead of reporting "up to date".
            if (installedPackVersion() > 0) {
                val koapArticles = db.rawQuery(
                    "SELECT count(*) FROM articles WHERE document_id='koap'", null
                ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                if (koapArticles < 100) {
                    metaPrefs.edit().putInt("pack_version", 0)
                        .putString("pack_label", "требуется обновление").apply()
                }
            }
        }
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS content_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS documents (
            id TEXT PRIMARY KEY, title TEXT NOT NULL, document_type TEXT NOT NULL DEFAULT '',
            number TEXT NOT NULL DEFAULT '', legal_status TEXT NOT NULL DEFAULT 'не проверен',
            verification_status TEXT NOT NULL DEFAULT 'unverified',
            source_revision TEXT, verified_at TEXT, effective_from TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS articles (
            id TEXT PRIMARY KEY, document_id TEXT NOT NULL, ordinal INTEGER NOT NULL DEFAULT 0,
            number TEXT NOT NULL, title TEXT, body TEXT NOT NULL,
            FOREIGN KEY(document_id) REFERENCES documents(id) ON DELETE CASCADE)"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_articles_doc ON articles(document_id, ordinal)")
        db.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS articles_fts USING fts4(article_id UNINDEXED, document_title, article_number, article_title, body, tokenize=unicode61)"
        )
        createFtsTriggers(db)
    }

    private fun createFtsTriggers(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS articles_fts_insert AFTER INSERT ON articles BEGIN
            INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body)
            SELECT NEW.id,d.title,NEW.number,COALESCE(NEW.title,''),NEW.body FROM documents d WHERE d.id=NEW.document_id;
        END"""
        )
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS articles_fts_delete AFTER DELETE ON articles BEGIN
            DELETE FROM articles_fts WHERE article_id=OLD.id;
        END"""
        )
        // Reindex only when indexed content really changes: a pack import rewrites
        // every row, and an unconditional DELETE by UNINDEXED article_id scans the
        // whole FTS table per row (measured ~30 s for 9k articles).
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS articles_fts_update
            AFTER UPDATE OF body, title, number, document_id ON articles
            WHEN OLD.body IS NOT NEW.body OR OLD.title IS NOT NEW.title
                OR OLD.number IS NOT NEW.number OR OLD.document_id IS NOT NEW.document_id
            BEGIN
            DELETE FROM articles_fts WHERE article_id=OLD.id;
            INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body)
            SELECT NEW.id,d.title,NEW.number,COALESCE(NEW.title,''),NEW.body FROM documents d WHERE d.id=NEW.document_id;
        END"""
        )
        db.execSQL(
            """CREATE TRIGGER IF NOT EXISTS documents_fts_title_update
            AFTER UPDATE OF title ON documents
            WHEN OLD.title IS NOT NEW.title
            BEGIN
            DELETE FROM articles_fts WHERE article_id IN (SELECT id FROM articles WHERE document_id=NEW.id);
            INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body)
            SELECT a.id,NEW.title,a.number,COALESCE(a.title,''),a.body FROM articles a WHERE a.document_id=NEW.id;
        END"""
        )
    }

    // The database is the source of truth: version and legal rows move atomically.
    // SharedPreferences remains a compatibility fallback for databases created by older builds.
    fun installedPackVersion(): Int = readContentMetadata("pack_version")?.toIntOrNull()
        ?: metaPrefs.getInt("pack_version", 0)

    fun installedPackLabel(): String = readContentMetadata("pack_label")
        ?: (metaPrefs.getString("pack_label", "не загружена") ?: "не загружена")

    private fun readContentMetadata(key: String): String? = try {
        synchronized(databaseInstallLock) {
            readableDatabase.rawQuery("SELECT value FROM content_metadata WHERE key=?", arrayOf(key)).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }
    } catch (_: SQLiteException) { null }

    private fun writeContentMetadata(db: SQLiteDatabase, version: Int, label: String) {
        db.execSQL("INSERT OR REPLACE INTO content_metadata(key,value) VALUES('pack_version',?)", arrayOf(version.toString()))
        db.execSQL("INSERT OR REPLACE INTO content_metadata(key,value) VALUES('pack_label',?)", arrayOf(label))
    }

    private fun setInstalledPack(version: Int, label: String) {
        synchronized(databaseInstallLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                writeContentMetadata(db, version, label)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        metaPrefs.edit().putInt("pack_version", version).putString("pack_label", label).apply()
    }

    fun getDocuments(): List<LegalDocument> = synchronized(databaseInstallLock) {
        readableDatabase.rawQuery(
            "SELECT id,title,document_type,number,legal_status,verification_status,source_revision,verified_at,effective_from FROM documents ORDER BY title", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(readDocument(c))
            }
        }
    }

    fun getDocument(id: String): LegalDocument? = synchronized(databaseInstallLock) {
        readableDatabase.rawQuery(
            "SELECT id,title,document_type,number,legal_status,verification_status,source_revision,verified_at,effective_from FROM documents WHERE id=?", arrayOf(id)
        ).use { c ->
            if (!c.moveToFirst()) null else readDocument(c)
        }
    }

    private fun readDocument(c: android.database.Cursor) = LegalDocument(
        c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
        c.getString(6)?.takeIf { it.isNotBlank() },
        c.getString(7)?.takeIf { it.isNotBlank() },
        c.getString(8)?.takeIf { it.isNotBlank() }
    )

    // The table of contents needs only number/title: selecting bodies would load
    // several MB (and parse every row) just to list articles.
    fun getArticles(documentId: String): List<LegalArticle> = synchronized(databaseInstallLock) {
        readableDatabase.rawQuery(
            "SELECT id,document_id,number,title,'' FROM articles WHERE document_id=? ORDER BY ordinal", arrayOf(documentId)
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    LegalArticle(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                )
            }
        }
    }

    fun getArticle(id: String): LegalArticle? = synchronized(databaseInstallLock) {
        readableDatabase.rawQuery(
            "SELECT id,document_id,number,title,body FROM articles WHERE id=?", arrayOf(id)
        ).use { c ->
            if (!c.moveToFirst()) null
            else LegalArticle(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
        }
    }

    fun search(query: String): List<SearchHit> = synchronized(databaseInstallLock) {
        val db = readableDatabase
        val ftsQuery = buildFtsQuery(query)
        if (ftsQuery.isEmpty()) return@synchronized emptyList()
        try {
            db.rawQuery(
                """SELECT a.id,d.title,a.number,a.title,substr(a.body,1,240)
                FROM articles_fts f JOIN articles a ON a.id=f.article_id JOIN documents d ON d.id=a.document_id
                WHERE articles_fts MATCH ? ORDER BY d.title,a.ordinal LIMIT 100""".trimIndent(),
                arrayOf(ftsQuery)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        SearchHit(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                    )
                }
            }
        } catch (_: SQLiteException) {
            val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            val pattern = "%$escaped%"
            db.rawQuery(
                """SELECT a.id,d.title,a.number,a.title,substr(a.body,1,240)
                FROM articles a JOIN documents d ON d.id=a.document_id
                WHERE a.number LIKE ? ESCAPE '\' OR COALESCE(a.title,'') LIKE ? ESCAPE '\' OR a.body LIKE ? ESCAPE '\' OR d.title LIKE ? ESCAPE '\'
                ORDER BY d.title,a.ordinal LIMIT 100""".trimIndent(),
                arrayOf(pattern, pattern, pattern, pattern)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        SearchHit(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                    )
                }
            }
        }
    }

    /**
     * First-launch install of the bundled content database. Assets ship inside the
     * signed APK, so the bundled release is trusted without the network manifest.
     */
    fun ensureBundledContentInstalled(): Boolean {
        if (installedPackVersion() > 0 && getDocuments().isNotEmpty()) return true
        val manifestText = try {
            appContext.assets.open("content/manifest.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            return false
        }
        val manifest = try { org.json.JSONObject(manifestText) } catch (_: Exception) { return false }
        val version = manifest.optInt("version_code", 0)
        if (version <= 0) return false
        val label = manifest.optString("content_version", "")
            .ifBlank { manifest.optString("effective_as_of", "") }
            .ifBlank { "встроенная база" }
        if (installedPackVersion() >= version && getDocuments().isNotEmpty()) return true
        val sqliteFile = java.io.File(appContext.cacheDir, "bundled-content.sqlite")
        try {
            appContext.assets.open("content/zakon-content.sqlite.gz").use { raw ->
                java.util.zip.GZIPInputStream(raw).use { gz ->
                    sqliteFile.outputStream().buffered().use { out ->
                        copyBoundedForStore(gz, out, BUNDLED_DB_MAX_EXPANDED_BYTES)
                    }
                }
            }
            installDatabaseFile(sqliteFile, version, label, requireValidated = false)
            return getDocuments().isNotEmpty()
        } finally {
            sqliteFile.delete()
        }
    }

    private fun copyBoundedForStore(input: java.io.InputStream, output: java.io.OutputStream, maxBytes: Long) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Встроенная база превышает допустимый размер" }
            output.write(buffer, 0, count)
        }
    }

    /**
     * Atomically installs a prebuilt content SQLite database.
     * The caller must verify the downloaded SHA-256 before calling this method.
     */
    fun installDatabaseFile(
        source: java.io.File,
        version: Int,
        label: String,
        requireValidated: Boolean = true
    ): Int =
        synchronized(databaseInstallLock) {
            require(source.isFile && source.length() > 0L) { "Файл базы пуст или отсутствует" }

            val target = appContext.getDatabasePath("zakon-content.db")
            val parent = requireNotNull(target.parentFile) { "Не удалось определить каталог базы данных" }
            check(parent.exists() || parent.mkdirs()) { "Не удалось создать каталог базы данных" }
            val staged = java.io.File(parent, "zakon-content.db.staged")
            val backup = java.io.File(parent, "zakon-content.db.backup")

            // Recover an interrupted previous swap before considering another update.
            if (!target.exists() && backup.exists()) {
                check(backup.renameTo(target)) {
                    "Не удалось восстановить резервную базу; файл сохранён: ${backup.absolutePath}"
                }
                try {
                    validateContentDatabase(target, requireValidated)
                } catch (failure: Exception) {
                    if (!target.renameTo(backup)) {
                        throw IllegalStateException(
                            "Резервная база не прошла проверку и не может быть возвращена на место; файл сохранён: ${target.absolutePath}",
                            failure
                        )
                    }
                    throw IllegalStateException("Резервная база не прошла проверку целостности", failure)
                }
            } else if (target.exists() && backup.exists()) {
                // A valid target means the previous install completed and only backup cleanup was interrupted.
                var targetIsValid = true
                try {
                    validateContentDatabase(target, requireValidated)
                } catch (targetFailure: Exception) {
                    targetIsValid = false
                    if (!target.delete()) {
                        throw IllegalStateException(
                            "Текущая база повреждена, но её не удалось убрать; резервная копия сохранена: ${backup.absolutePath}",
                            targetFailure
                        )
                    }
                    if (!backup.renameTo(target)) {
                        throw IllegalStateException(
                            "Не удалось восстановить резервную базу; файл сохранён: ${backup.absolutePath}",
                            targetFailure
                        )
                    }
                    try {
                        validateContentDatabase(target, requireValidated)
                    } catch (backupFailure: Exception) {
                        if (!target.renameTo(backup)) {
                            backupFailure.addSuppressed(
                                IllegalStateException("Не удалось вернуть резервный файл по пути ${backup.absolutePath}")
                            )
                        }
                        throw IllegalStateException("Резервная копия также не прошла проверку", backupFailure)
                    }
                }
                if (targetIsValid) {
                    // Never roll back a valid installed database merely because stale-backup cleanup failed.
                    check(backup.delete()) {
                        "Текущая база исправна, но не удалось удалить устаревшую резервную копию: ${backup.absolutePath}"
                    }
                }
            }

            val installedVersion = installedPackVersion()
            require(version >= installedVersion) {
                "Установка более старой базы запрещена: установлена v$installedVersion, получена v$version"
            }
            validateContentDatabase(source, requireValidated)

            source.copyTo(staged, overwrite = true)
            try {
                // Stamp release metadata before the staged database can replace the active file.
                val stagedDb = SQLiteDatabase.openDatabase(
                    staged.absolutePath, null, SQLiteDatabase.OPEN_READWRITE
                )
                try {
                    stagedDb.beginTransaction()
                    try {
                        stagedDb.execSQL(
                            "CREATE TABLE IF NOT EXISTS content_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)"
                        )
                        writeContentMetadata(stagedDb, version, label)
                        stagedDb.setTransactionSuccessful()
                    } finally {
                        stagedDb.endTransaction()
                    }
                } finally {
                    stagedDb.close()
                }
                validateContentDatabase(staged, requireValidated)

                // Close this helper before swapping files so SQLite has checkpointed its own handles.
                close()
                java.io.File(target.path + "-wal").delete()
                java.io.File(target.path + "-shm").delete()

                if (target.exists() && !target.renameTo(backup)) {
                    error("Не удалось сохранить предыдущую базу; действующая база не изменена")
                }

                var newDatabaseInstalled = false
                try {
                    if (!staged.renameTo(target)) {
                        if (backup.exists() && !backup.renameTo(target)) {
                            error("Не удалось установить новую базу или восстановить резервную; резервный файл сохранён: ${backup.absolutePath}")
                        }
                        error("Не удалось установить новую базу; предыдущая база восстановлена")
                    }
                    newDatabaseInstalled = true

                    // Validate the database at its final path before deleting the previous good copy.
                    validateContentDatabase(target, requireValidated)
                    writeInstalledPackCache(version, label)
                    if (backup.exists()) backup.delete()
                    version
                } catch (failure: Exception) {
                    if (newDatabaseInstalled && target.exists() && !target.delete()) {
                        throw IllegalStateException(
                            "Новая база не прошла проверку, но её не удалось убрать; резервная копия сохранена: ${backup.absolutePath}",
                            failure
                        )
                    }
                    if (backup.exists() && !backup.renameTo(target)) {
                        throw IllegalStateException(
                            "Не удалось восстановить предыдущую базу; резервный файл сохранён: ${backup.absolutePath}",
                            failure
                        )
                    }
                    throw failure
                }
            } finally {
                staged.delete()
            }
        }

    private fun writeInstalledPackCache(version: Int, label: String) {
        // SQLite content_metadata is authoritative; preferences are only a compatibility cache.
        metaPrefs.edit().putInt("pack_version", version).putString("pack_label", label).apply()
    }

    private fun validateContentDatabase(file: java.io.File, requireValidated: Boolean = true) {
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val integrity = db.rawQuery("PRAGMA integrity_check", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else "no result"
            }
            require(integrity == "ok") { "Проверка целостности SQLite не пройдена: $integrity" }
            val requiredTables = listOf(
                "sources", "documents", "articles", "articles_fts",
                "document_source_checks", "cross_references",
                "legal_status_history", "content_release", "content_metadata"
            )
            for (table in requiredTables) {
                db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type IN ('table','view') AND name=?",
                    arrayOf(table)
                ).use { c -> require(c.moveToFirst()) { "В базе отсутствует таблица $table" } }
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use { c ->
                require(!c.moveToFirst()) { "В базе нарушены связи между правовыми документами" }
            }
            if (requireValidated) {
                db.rawQuery("SELECT 1 FROM content_release WHERE status='validated' LIMIT 1", null).use { c ->
                    require(c.moveToFirst()) { "В базе нет проверенного выпуска правового контента" }
                }
            }
            val documentCount = db.rawQuery("SELECT count(*) FROM documents", null).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
            val articleCount = db.rawQuery("SELECT count(*) FROM articles", null).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
            require(documentCount > 0L && articleCount > 0L) { "База не содержит правовых документов" }
            val requiredDocumentColumns = setOf(
                "id", "title", "document_type", "number", "legal_status", "verification_status",
                "source_revision", "verified_at", "effective_from"
            )
            val actualDocumentColumns = db.rawQuery("PRAGMA table_info(documents)", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            require(actualDocumentColumns.containsAll(requiredDocumentColumns)) {
                "Несовместимая структура таблицы documents"
            }
            val requiredArticleColumns = setOf("id", "document_id", "ordinal", "number", "title", "body")
            val actualArticleColumns = db.rawQuery("PRAGMA table_info(articles)", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            require(actualArticleColumns.containsAll(requiredArticleColumns)) {
                "Несовместимая структура таблицы articles"
            }
        } finally {
            db.close()
        }
    }

    /**
     * Applies a signed/hashed version-bound row delta in one transaction.
     * The caller verifies the downloaded patch checksum/signature before invoking this method.
     */
    fun applyDatabaseDelta(json: String, label: String, expectedVersion: Int): Int =
        synchronized(databaseInstallLock) { applyDatabaseDeltaLocked(json, label, expectedVersion) }

    private fun applyDatabaseDeltaLocked(json: String, label: String, expectedVersion: Int): Int {
        val root = org.json.JSONObject(json)
        require(root.optInt("schema_version", 0) == 1) { "Неподдерживаемый формат обновления базы" }
        val fromVersion = root.getInt("from_version_code")
        val toVersion = root.getInt("to_version_code")
        require(fromVersion == installedPackVersion()) {
            "Обновление рассчитано для базы v$fromVersion, установлена v${installedPackVersion()}. Нужна полная база."
        }
        require(toVersion > fromVersion) { "Версия обновления должна быть новее установленной" }
        require(toVersion == expectedVersion) { "Пакет обновления не соответствует версии из манифеста" }

        val tables = linkedMapOf(
            "sources" to "id",
            "documents" to "id",
            "articles" to "id",
            "document_source_checks" to "id",
            "cross_references" to "id",
            "legal_status_history" to "id",
            "content_release" to "id"
        )
        val deleteOrder = listOf(
            "cross_references", "document_source_checks", "legal_status_history",
            "articles", "documents", "sources", "content_release"
        )
        val upsertOrder = listOf(
            "sources", "documents", "articles", "document_source_checks",
            "cross_references", "legal_status_history", "content_release"
        )
        val operations = root.getJSONObject("operations")
        val operationKeys = operations.keys()
        while (operationKeys.hasNext()) {
            require(tables.containsKey(operationKeys.next())) { "Обновление содержит неизвестную таблицу" }
        }
        val db = writableDatabase

        // A delta is accepted only for the complete content schema, not the legacy lightweight DB.
        for (table in tables.keys + "content_metadata") {
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                arrayOf(table)
            ).use { cursor ->
                require(cursor.moveToFirst()) { "Установленная база не поддерживает обновления-дельты; нужна полная база." }
            }
        }

        // Defer FK enforcement during row changes, then validate the final relational graph.
        db.setForeignKeyConstraintsEnabled(false)
        try {
            db.beginTransaction()
            try {
                for (table in deleteOrder) {
                    val operation = operations.optJSONObject(table) ?: continue
                    val deletes = operation.optJSONArray("delete") ?: org.json.JSONArray()
                    for (index in 0 until deletes.length()) {
                        val key = deletes.getJSONArray(index)
                        require(key.length() == 1 && !key.isNull(0)) { "Некорректный ключ удаления в таблице $table" }
                        db.delete(table, "${tables.getValue(table)}=?", arrayOf(key.get(0).toString()))
                    }
                }

                for (table in upsertOrder) {
                    val operation = operations.optJSONObject(table) ?: continue
                    val rows = operation.optJSONArray("upsert") ?: org.json.JSONArray()
                    for (index in 0 until rows.length()) {
                        val row = rows.getJSONObject(index)
                        val values = android.content.ContentValues()
                        val iterator = row.keys()
                        while (iterator.hasNext()) {
                            val column = iterator.next()
                            when (val value = row.get(column)) {
                                org.json.JSONObject.NULL -> values.putNull(column)
                                is String -> values.put(column, value)
                                is Int -> values.put(column, value)
                                is Long -> values.put(column, value)
                                is Double -> values.put(column, value)
                                is Float -> values.put(column, value)
                                is Boolean -> values.put(column, if (value) 1 else 0)
                                else -> error("Недопустимый тип значения $column в таблице $table")
                            }
                        }
                        val primaryKey = tables.getValue(table)
                        require(row.has(primaryKey) && !row.isNull(primaryKey)) {
                            "В обновлении отсутствует ключ $primaryKey для таблицы $table"
                        }
                        val keyValue = row.get(primaryKey).toString()
                        val updated = db.update(table, values, "$primaryKey=?", arrayOf(keyValue))
                        if (updated == 0) db.insertOrThrow(table, null, values)
                    }
                }

                // Commit content rows and their version marker in the same SQLite transaction.
                writeContentMetadata(db, toVersion, label)
                db.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                    require(!cursor.moveToFirst()) {
                        "Обновление нарушает связи между правовыми документами"
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.setForeignKeyConstraintsEnabled(true)
        }

        metaPrefs.edit().putInt("pack_version", toVersion).putString("pack_label", label).apply()
        return toVersion
    }

    fun importPackJson(
        json: String,
        requireNewer: Boolean = false,
        installedLabelOverride: String? = null,
        forcedVerification: String? = null
    ): PackImportResult = synchronized(databaseInstallLock) {
        val db = writableDatabase
        importPackJsonInto(db, json, requireNewer, installedLabelOverride, forcedVerification)
    }

    private fun importPackJsonInto(
        db: SQLiteDatabase,
        json: String,
        requireNewer: Boolean,
        installedLabelOverride: String?,
        forcedVerification: String?
    ): PackImportResult {
        val root = JSONObject(json)
        val version = root.optInt("version", 0)
        val label = root.optString("label", "pack")
        if (requireNewer && version > 0 && version <= installedPackVersion()) {
            return PackImportResult(installedPackVersion(), installedPackLabel(), 0, 0)
        }

        val docs = root.optJSONArray("documents") ?: JSONArray()
        val arts = root.optJSONArray("articles") ?: JSONArray()
        require(arts.length() > 0) { "Пакет не содержит статей" }
        var docCount = 0
        var artCount = 0

        // Track what this pack contains, so articles that disappeared from the
        // official text (repealed or merged norms) do not stay searchable forever.
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS imported_docs(id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS imported_articles(id TEXT PRIMARY KEY)")
        db.execSQL("DELETE FROM imported_docs")
        db.execSQL("DELETE FROM imported_articles")
        val markDocument = db.compileStatement("INSERT OR IGNORE INTO imported_docs(id) VALUES(?)")
        val markArticle = db.compileStatement("INSERT OR IGNORE INTO imported_articles(id) VALUES(?)")

        db.beginTransaction()
        try {
            for (i in 0 until docs.length()) {
                val o = docs.getJSONObject(i)
                val id = o.getString("id")
                val values = arrayOf(
                    o.optString("title", id),
                    o.optString("document_type", "code"),
                    o.optString("number", ""),
                    o.optString("legal_status", "справочный текст"),
                    forcedVerification ?: o.optString("verification_status", "pack")
                )
                val changed = db.update(
                    "documents",
                    android.content.ContentValues().apply {
                        put("title", values[0]); put("document_type", values[1])
                        put("number", values[2]); put("legal_status", values[3])
                        put("verification_status", values[4])
                    },
                    "id=?",
                    arrayOf(id)
                )
                if (changed == 0) db.execSQL(
                    "INSERT INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                    arrayOf(id, *values)
                )
                markDocument.bindString(1, id)
                markDocument.executeInsert()
                docCount++
            }
            for (i in 0 until arts.length()) {
                val o = arts.getJSONObject(i)
                val id = o.getString("id")
                val documentId = o.getString("document_id")
                db.rawQuery("SELECT 1 FROM documents WHERE id=? LIMIT 1", arrayOf(documentId)).use { c ->
                    if (!c.moveToFirst()) {
                        db.execSQL(
                            "INSERT OR IGNORE INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                            arrayOf(documentId, documentId, "code", "", "справочный текст", forcedVerification ?: "pack")
                        )
                    }
                    "articles" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            upsertArticle(db, reader, markArticle, forcedVerification)
                            artCount++
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
                val articleValues = android.content.ContentValues().apply {
                    put("document_id", documentId)
                    put("ordinal", o.optInt("ordinal", i))
                    put("number", o.optString("number", ""))
                    if (o.isNull("title")) putNull("title") else put("title", o.optString("title"))
                    put("body", o.optString("body", ""))
                }
                val changed = db.update("articles", articleValues, "id=?", arrayOf(id))
                if (changed == 0) {
                    articleValues.put("id", id)
                    db.insertOrThrow("articles", null, articleValues)
                }
                markArticle.bindString(1, id)
                markArticle.executeInsert()
                artCount++
            }
            // Only documents present in this pack are swept: a partial local
            // import must not erase articles of documents it does not contain.
            db.execSQL(
                """DELETE FROM articles
                WHERE document_id IN (SELECT id FROM imported_docs)
                    AND id NOT IN (SELECT id FROM imported_articles)"""
            )
            val installedLabel = installedLabelOverride ?: label
            if (version > 0) writeContentMetadata(db, version, installedLabel)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            markDocument.close()
            markArticle.close()
        }

        val installedLabel = installedLabelOverride ?: label
        if (version > 0) metaPrefs.edit().putInt("pack_version", version).putString("pack_label", installedLabel).apply()
        return PackImportResult(version, label, docCount, artCount)
    }

    private fun upsertDocument(
        db: SQLiteDatabase,
        reader: JsonReader,
        mark: SQLiteStatement,
        forcedVerification: String?
    ) {
        var id = ""
        var title = ""
        var type = "code"
        var number = ""
        var legalStatus = "справочный текст"
        var verification = "pack"
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = reader.nextString()
                "title" -> title = reader.nextStringOrEmpty()
                "document_type" -> type = reader.nextStringOrEmpty()
                "number" -> number = reader.nextStringOrEmpty()
                "legal_status" -> legalStatus = reader.nextStringOrEmpty()
                "verification_status" -> verification = reader.nextStringOrEmpty()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        require(id.isNotEmpty()) { "Документ без id" }
        if (title.isEmpty()) title = id
        if (forcedVerification != null) verification = forcedVerification
        // UPDATE then INSERT — avoids CASCADE delete of articles (ZAK-07)
        val updated = db.compileStatement(
            "UPDATE documents SET title=?,document_type=?,number=?,legal_status=?,verification_status=? WHERE id=?"
        ).use { st ->
            st.bindString(1, title)
            st.bindString(2, type)
            st.bindString(3, number)
            st.bindString(4, legalStatus)
            st.bindString(5, verification)
            st.bindString(6, id)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            db.execSQL(
                "INSERT INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                arrayOf(id, title, type, number, legalStatus, verification)
            )
        }
        mark.bindString(1, id)
        mark.executeInsert()
    }

    private fun upsertArticle(
        db: SQLiteDatabase,
        reader: JsonReader,
        mark: SQLiteStatement,
        forcedVerification: String?
    ) {
        var id = ""
        var documentId = ""
        var ordinal = 0
        var number = ""
        var title: String? = null
        var body = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = reader.nextString()
                "document_id" -> documentId = reader.nextString()
                "ordinal" -> ordinal = reader.nextInt()
                "number" -> number = reader.nextStringOrEmpty()
                "title" -> title = if (reader.peek() == JsonToken.NULL) {
                    reader.nextNull()
                    null
                } else {
                    reader.nextString()
                }
                "body" -> body = reader.nextString()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        require(id.isNotEmpty() && documentId.isNotEmpty()) { "Статья без id или document_id" }
        db.rawQuery("SELECT 1 FROM documents WHERE id=? LIMIT 1", arrayOf(documentId)).use { c ->
            if (!c.moveToFirst()) {
                db.execSQL(
                    "INSERT OR IGNORE INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                    arrayOf(documentId, documentId, "code", "", "справочный текст", forcedVerification ?: "pack")
                )
            }
        }
        // UPDATE first: REPLACE deletes and recreates the row, running delete
        // triggers and potentially breaking future foreign-key dependents.
        val updated = db.compileStatement(
            "UPDATE articles SET document_id=?,ordinal=?,number=?,title=?,body=? WHERE id=?"
        ).use { st ->
            st.bindString(1, documentId)
            st.bindLong(2, ordinal.toLong())
            st.bindString(3, number)
            if (title == null) st.bindNull(4) else st.bindString(4, title)
            st.bindString(5, body)
            st.bindString(6, id)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            db.execSQL(
                "INSERT INTO articles(id,document_id,ordinal,number,title,body) VALUES(?,?,?,?,?,?)",
                arrayOf(id, documentId, ordinal, number, title, body)
            )
        }
        mark.bindString(1, id)
        mark.executeInsert()
    }
}

private fun JsonReader.nextStringOrEmpty(): String =
    if (peek() == JsonToken.NULL) {
        nextNull()
        ""
    } else {
        nextString()
    }

// Packs may be plain JSON or gzip (published size is ~8x smaller).
internal fun maybeGunzip(input: InputStream): InputStream {
    val buffered = BufferedInputStream(input)
    buffered.mark(2)
    val magic = ByteArray(2)
    var read = 0
    while (read < 2) {
        val n = buffered.read(magic, read, 2 - read)
        if (n < 0) break
        read += n
    }
    buffered.reset()
    val gzipped = read == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
    return if (gzipped) GZIPInputStream(buffered) else buffered
}

/** Quotes every token so FTS4 operators (AND, OR, NOT, NEAR, wildcards, quotes) are plain text. */
internal fun buildFtsQuery(query: String): String =
    Regex("[\\p{L}\\p{N}]+").findAll(query)
        .map { it.value }
        .filter { it.isNotBlank() }
        .take(8)
        .joinToString(" ") { "\"$it\"" }
