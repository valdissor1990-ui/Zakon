package ru.zakon.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

data class LegalDocument(
    val id: String,
    val title: String,
    val documentType: String,
    val number: String,
    val legalStatus: String,
    val verificationStatus: String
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

class LegalStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "zakon-local.db", null, 9) {

    private val appContext = context.applicationContext
    private val metaPrefs = appContext.getSharedPreferences("zakon_content_meta", Context.MODE_PRIVATE)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
        seedFromAssetsOrFallback(db)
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
        if (oldVersion < 7) {
            seedFromAssetsOrFallback(db)
        }
        if (oldVersion < 8) {
            // Only demo seeds are replaced. Devices that already imported the official
            // package keep their KOAP/Constitution texts; deleting them left demo
            // stubs while pack_version still claimed the base was current.
            db.execSQL(
                "DELETE FROM articles WHERE document_id IN ('koap','const') " +
                    "AND document_id IN (SELECT id FROM documents WHERE verification_status='seed')"
            )
            db.execSQL("DELETE FROM documents WHERE id IN ('koap','const') AND verification_status='seed'")
            seedFromAssetsOrFallback(db)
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
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS documents (
            id TEXT PRIMARY KEY, title TEXT NOT NULL, document_type TEXT NOT NULL DEFAULT '',
            number TEXT NOT NULL DEFAULT '', legal_status TEXT NOT NULL DEFAULT 'не проверен',
            verification_status TEXT NOT NULL DEFAULT 'unverified')"""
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

    private fun dropFtsTriggers(db: SQLiteDatabase) {
        for (name in listOf(
            "articles_fts_insert", "articles_fts_delete",
            "articles_fts_update", "documents_fts_title_update"
        )) {
            db.execSQL("DROP TRIGGER IF EXISTS $name")
        }
    }

    private fun seedFromAssetsOrFallback(db: SQLiteDatabase) {
        val loaded = tryLoadAssetPack()
        SeedData.populate(db)
    }

    private fun tryLoadAssetPack(): Boolean {
        return try {
            val am = appContext.assets
            val names = am.list("")?.toList().orEmpty()
            val input = when {
                "content_pack_v7.b64" in names -> {
                    val b64 = am.open("content_pack_v7.b64").use { stream ->
                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                            .replace("\\s".toRegex(), "")
                    }
                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT).inputStream()
                }
                "content_pack_v7.json.gz" in names -> am.open("content_pack_v7.json.gz")
                "content_pack_v7.json" in names -> am.open("content_pack_v7.json")
                else -> return false
            }
            val result = importPackStream(input)
            result.articlesUpserted > 0
        } catch (_: Exception) {
            false
        }
    }

    fun installedPackVersion(): Int = metaPrefs.getInt("pack_version", 0)

    fun installedPackLabel(): String = metaPrefs.getString("pack_label", "не загружена") ?: "не загружена"

    private fun setInstalledPack(version: Int, label: String) {
        metaPrefs.edit().putInt("pack_version", version).putString("pack_label", label).apply()
    }

    fun getDocuments(): List<LegalDocument> = readableDatabase.rawQuery(
        "SELECT id,title,document_type,number,legal_status,verification_status FROM documents ORDER BY title", null
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                LegalDocument(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5))
            )
        }
    }

    fun getDocument(id: String): LegalDocument? = readableDatabase.rawQuery(
        "SELECT id,title,document_type,number,legal_status,verification_status FROM documents WHERE id=?", arrayOf(id)
    ).use { c ->
        if (!c.moveToFirst()) null
        else LegalDocument(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5))
    }

    // The table of contents needs only number/title: selecting bodies would load
    // several MB (and parse every row) just to list articles.
    fun getArticles(documentId: String): List<LegalArticle> = readableDatabase.rawQuery(
        "SELECT id,document_id,number,title,'' FROM articles WHERE document_id=? ORDER BY ordinal", arrayOf(documentId)
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                LegalArticle(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
            )
        }
    }

    fun getArticle(id: String): LegalArticle? = readableDatabase.rawQuery(
        "SELECT id,document_id,number,title,body FROM articles WHERE id=?", arrayOf(id)
    ).use { c ->
        if (!c.moveToFirst()) null
        else LegalArticle(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
    }

    fun search(query: String): List<SearchHit> {
        val db = readableDatabase
        try {
            return db.rawQuery(
                """SELECT a.id,d.title,a.number,a.title,substr(a.body,1,240)
                FROM articles_fts f JOIN articles a ON a.id=f.article_id JOIN documents d ON d.id=a.document_id
                WHERE articles_fts MATCH ? ORDER BY d.title,a.ordinal LIMIT 100""".trimIndent(),
                arrayOf(query)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        SearchHit(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
                    )
                }
            }
        } catch (_: SQLiteException) {
            val pattern = "%$query%"
            return db.rawQuery(
                """SELECT a.id,d.title,a.number,a.title,substr(a.body,1,240)
                FROM articles a JOIN documents d ON d.id=a.document_id
                WHERE a.number LIKE ? OR COALESCE(a.title,'') LIKE ? OR a.body LIKE ? OR d.title LIKE ?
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

    fun importPackStream(
        input: InputStream,
        installedLabelOverride: String? = null,
        forcedVerification: String? = null
    ): PackImportResult {
        val db = writableDatabase
        return importPackInto(db, input, installedLabelOverride, forcedVerification)
    }

    private fun importPackInto(
        db: SQLiteDatabase,
        input: InputStream,
        installedLabelOverride: String? = null,
        forcedVerification: String? = null
    ): PackImportResult {
        var version = 0
        var label = "pack"
        var docCount = 0
        var artCount = 0

        // Streaming parse: the full-text pack is ~47 MB, building a JSONObject
        // for it needs several times that in heap and crashes low-RAM devices.
        val reader = JsonReader(InputStreamReader(maybeGunzip(input), Charsets.UTF_8))
        reader.isLenient = false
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
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "version" -> version = reader.nextInt()
                    "label" -> label = reader.nextStringOrEmpty()
                    "documents" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            upsertDocument(db, reader, markDocument, forcedVerification)
                            docCount++
                        }
                        reader.endArray()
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
            }
            reader.endObject()
            require(artCount > 0) { "Пакет не содержит статей" }
            // Only documents present in this pack are swept: a partial local
            // import must not erase articles of documents it does not contain.
            db.execSQL(
                """DELETE FROM articles
                WHERE document_id IN (SELECT id FROM imported_docs)
                    AND id NOT IN (SELECT id FROM imported_articles)"""
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            reader.close()
            markDocument.close()
            markArticle.close()
        }

        if (version > 0) setInstalledPack(version, installedLabelOverride ?: label)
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
