package ru.zakon.app

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LegalStoreMigrationTest {
    private val context by lazy {
        InstrumentationRegistry.getInstrumentation().targetContext
    }
    private lateinit var legacyFile: File
    private lateinit var contentFile: File

    @Before
    fun prepare() {
        context.deleteDatabase("zakon-local.db")
        context.deleteDatabase("zakon-content.db")
        context.deleteSharedPreferences("zakon_content_meta")
        legacyFile = context.getDatabasePath("zakon-local.db")
        contentFile = context.getDatabasePath("zakon-content.db")
        legacyFile.parentFile?.mkdirs()
        createLegacyVersionEightDatabase(legacyFile)
    }

    @After
    fun cleanup() {
        context.deleteDatabase("zakon-local.db")
        context.deleteDatabase("zakon-content.db")
        context.deleteSharedPreferences("zakon_content_meta")
    }

    @Test
    fun legacyDatabaseIsCopiedUpgradedAndPreserved() {
        val store = LegalStore(context)
        try {
            val documents = store.getDocuments()
            assertEquals(1, documents.size)
            assertEquals("legacy-doc", documents.single().id)
            assertEquals("Сохранённый документ", documents.single().title)

            val articles = store.getArticles("legacy-doc")
            assertEquals(1, articles.size)
            assertEquals("legacy-article", articles.single().id)
            assertEquals("Старая статья", articles.single().title)
            assertEquals("", articles.single().body)
            assertEquals("Текст старой статьи должен сохраниться", store.getArticle("legacy-article")?.body)

            assertTrue("New content DB must exist", contentFile.isFile)
            assertTrue("Legacy DB must not be deleted", legacyFile.isFile)
            assertEquals(8, SQLiteDatabase.openDatabase(
                legacyFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY
            ).use { it.version })
            assertEquals(11, SQLiteDatabase.openDatabase(
                contentFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY
            ).use { it.version })

            val searchHits = store.search("старой")
            assertTrue("FTS content must remain searchable after migration", searchHits.any {
                it.articleId == "legacy-article"
            })
        } finally {
            store.close()
        }
    }

    @Test
    fun validatedFullDatabaseCanReplaceContentWithoutTouchingLegacyFile() {
        val store = LegalStore(context)
        val candidate = File(context.cacheDir, "validated-content-candidate.sqlite")
        try {
            assertNotNull(store.getDocument("legacy-doc"))
            createValidatedCandidateDatabase(candidate)
            val installed = store.installDatabaseFile(candidate, 7, "7.0-test")
            assertEquals(7, installed)
            assertEquals(7, store.installedPackVersion())
            assertEquals("7.0-test", store.installedPackLabel())
            assertNotNull("Newly installed legal document must be readable", store.getDocument("new-doc"))
            assertTrue("Legacy DB must remain as a non-destructive migration backup", legacyFile.isFile)
        } finally {
            candidate.delete()
            store.close()
        }
    }

    private fun createValidatedCandidateDatabase(file: File) {
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.execSQL("CREATE TABLE content_metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE content_release (
                id INTEGER PRIMARY KEY, version TEXT NOT NULL, created_at TEXT NOT NULL,
                effective_as_of TEXT NOT NULL, manifest_sha256 TEXT NOT NULL, status TEXT NOT NULL
            )""")
            db.execSQL("""CREATE TABLE sources (id INTEGER PRIMARY KEY, name TEXT)""")
            db.execSQL("""CREATE TABLE documents (
                id TEXT PRIMARY KEY, title TEXT NOT NULL, document_type TEXT NOT NULL,
                number TEXT, legal_status TEXT NOT NULL, verification_status TEXT NOT NULL,
                source_revision TEXT, verified_at TEXT, effective_from TEXT
            )""")
            db.execSQL("""CREATE TABLE articles (
                id TEXT PRIMARY KEY, document_id TEXT NOT NULL, ordinal INTEGER NOT NULL,
                number TEXT NOT NULL, title TEXT, body TEXT NOT NULL
            )""")
            db.execSQL("CREATE TABLE document_source_checks (id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE cross_references (id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE legal_status_history (id INTEGER PRIMARY KEY)")
            db.execSQL("""CREATE VIRTUAL TABLE articles_fts USING fts4(
                article_id UNINDEXED, document_title, article_number, article_title, body,
                tokenize=unicode61
            )""")
            db.execSQL(
                "INSERT INTO content_release VALUES(1,?,?,?,?,?)",
                arrayOf("7.0-test", "2026-11-09T12:00:00Z", "2026-11-09", "a".repeat(64), "validated")
            )
            db.execSQL(
                "INSERT INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                arrayOf("new-doc", "Новая проверенная база", "code", "2", "действует", "approved")
            )
            db.execSQL(
                "INSERT INTO articles(id,document_id,ordinal,number,title,body) VALUES(?,?,?,?,?,?)",
                arrayOf("new-article", "new-doc", 1, "1", "Статья 1", "Текст новой базы")
            )
            db.execSQL(
                "INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body) VALUES(?,?,?,?,?)",
                arrayOf("new-article", "Новая проверенная база", "1", "Статья 1", "Текст новой базы")
            )
            db.version = 1
        } finally {
            db.close()
        }
    }

    @Test
    fun invalidReplacementDoesNotDamageMigratedDatabaseOrLegacyCopy() {
        val store = LegalStore(context)
        val invalid = File(context.cacheDir, "invalid-legal-content.sqlite")
        try {
            assertNotNull(store.getDocument("legacy-doc"))
            invalid.writeText("not a sqlite database")
            var rejected = false
            try {
                store.installDatabaseFile(invalid, 7, "invalid-test")
            } catch (_: Exception) {
                rejected = true
            }
            assertTrue("Invalid SQLite replacement must be rejected", rejected)
            assertNotNull("Current content DB must remain readable", store.getDocument("legacy-doc"))
            assertTrue("Legacy DB must remain available for recovery", legacyFile.isFile)
            assertTrue("Current DB must remain available", contentFile.isFile)
        } finally {
            invalid.delete()
            store.close()
        }
    }

    @Test
    fun localJsonImportForcesUnverifiedAndDropsStaleArticles() {
        val store = LegalStore(context)
        try {
            val pack = """
                {
                  "version": 11,
                  "label": "local-test",
                  "documents": [{
                    "id": "legacy-doc", "title": "Сохранённый документ", "document_type": "code",
                    "number": "1", "legal_status": "действует", "verification_status": "approved"
                  }],
                  "articles": [{
                    "id": "fresh-article", "document_id": "legacy-doc", "ordinal": 1,
                    "number": "2", "title": "Новая статья", "body": "Текст новой статьи"
                  }]
                }
            """.trimIndent()
            store.importPackJson(
                pack,
                installedLabelOverride = "Локальный импорт (не проверен)"
            )

            assertEquals("unverified", store.getDocument("legacy-doc")?.verificationStatus)
            assertEquals("Локальный импорт (не проверен)", store.installedPackLabel())
            assertNull(store.getArticle("legacy-article"))
            assertEquals("Текст новой статьи", store.getArticle("fresh-article")?.body)
        } finally {
            store.close()
        }
    }

    @Test
    fun localJsonImportWorksOnFullBundledSchemaAndKeepsOfficialVersion() {
        val bundled = File(context.cacheDir, "bundled-schema-test.sqlite")
        val store = LegalStore(context)
        try {
            extractBundledDatabase(bundled)
            store.installDatabaseFile(bundled, 8, "bundled-draft-for-import-test", requireValidated = false)
            val pack = """
                {
                  "version": 999999,
                  "label": "local-full-schema",
                  "documents": [{
                    "id": "local-import-doc", "title": "Импортированный документ", "document_type": "code",
                    "number": "1", "legal_status": "справочный текст", "verification_status": "approved"
                  }],
                  "articles": [{
                    "id": "local-import-article", "document_id": "local-import-doc", "ordinal": 1,
                    "number": "1", "title": "Статья 1", "body": "Текст импортированной статьи"
                  }]
                }
            """.trimIndent()
            store.importPackJson(pack, installedLabelOverride = "Локальный импорт (не проверен)")

            val imported = store.getDocument("local-import-doc")
            assertNotNull(imported)
            assertEquals("unverified", imported?.verificationStatus)
            assertEquals("Текст импортированной статьи", store.getArticle("local-import-article")?.body)
            assertEquals("Импортированный документ", store.getDocument("local-import-doc")?.title)
            // The untrusted file must not raise the installed version or block official updates.
            assertEquals(8, store.installedPackVersion())
            assertEquals("Локальный импорт (не проверен)", store.installedPackLabel())
            assertTrue("Expected existing bundled documents to remain", store.getDocuments().size > 1)

            SQLiteDatabase.openDatabase(contentFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery(
                    "SELECT d.source_id, d.text_sha256, s.source_type FROM documents d JOIN sources s ON s.id=d.source_id WHERE d.id='local-import-doc'",
                    null
                ).use { c ->
                    assertTrue("Imported document must reference a source", c.moveToFirst())
                    assertTrue(c.getLong(0) > 0)
                    assertEquals(64, c.getString(1).length)
                    assertEquals("local_import", c.getString(2))
                }
                db.rawQuery("SELECT value FROM content_metadata WHERE key='local_modified'", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("1", c.getString(0))
                }
            }
        } finally {
            bundled.delete()
            store.close()
        }
    }

    @Test
    fun everyCodeMenuEntryMapsToBundledDocument() {
        val bundled = File(context.cacheDir, "bundled-code-map-test.sqlite")
        val store = LegalStore(context)
        try {
            extractBundledDatabase(bundled)
            store.installDatabaseFile(bundled, 8, "bundled-draft-for-map-test", requireValidated = false)
            for (code in AllRfCodes) {
                val ids = documentIdsForCode(code.id)
                assertTrue("Code ${code.id} has no document mapping", ids.isNotEmpty())
                for (id in ids) {
                    assertNotNull("Code ${code.id} maps to missing document $id", store.getDocument(id))
                }
            }
            assertNotNull(store.getDocument("ru-constitution"))
        } finally {
            bundled.delete()
            store.close()
        }
    }

    private fun extractBundledDatabase(target: File) {
        val raw = try {
            context.assets.open("content/zakon-content.sqlite")
        } catch (_: java.io.FileNotFoundException) {
            java.util.zip.GZIPInputStream(context.assets.open("content/zakon-content.sqlite.gz"))
        }
        raw.use { input ->
            target.outputStream().buffered().use { out -> input.copyTo(out) }
        }
    }

    private fun createLegacyVersionEightDatabase(file: File) {
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.execSQL(
                """CREATE TABLE documents (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    document_type TEXT NOT NULL DEFAULT '',
                    number TEXT NOT NULL DEFAULT '',
                    legal_status TEXT NOT NULL DEFAULT 'не проверен',
                    verification_status TEXT NOT NULL DEFAULT 'unverified'
                )"""
            )
            db.execSQL(
                """CREATE TABLE articles (
                    id TEXT PRIMARY KEY,
                    document_id TEXT NOT NULL,
                    ordinal INTEGER NOT NULL DEFAULT 0,
                    number TEXT NOT NULL,
                    title TEXT,
                    body TEXT NOT NULL,
                    FOREIGN KEY(document_id) REFERENCES documents(id) ON DELETE CASCADE
                )"""
            )
            db.execSQL(
                """CREATE VIRTUAL TABLE articles_fts USING fts4(
                    article_id UNINDEXED, document_title, article_number,
                    article_title, body, tokenize=unicode61
                )"""
            )
            db.execSQL(
                "INSERT INTO documents(id,title,document_type,number,legal_status,verification_status) VALUES(?,?,?,?,?,?)",
                arrayOf("legacy-doc", "Сохранённый документ", "code", "1", "действует", "approved")
            )
            db.execSQL(
                "INSERT INTO articles(id,document_id,ordinal,number,title,body) VALUES(?,?,?,?,?,?)",
                arrayOf("legacy-article", "legacy-doc", 1, "1", "Старая статья", "Текст старой статьи должен сохраниться")
            )
            db.execSQL(
                "INSERT INTO articles_fts(article_id,document_title,article_number,article_title,body) VALUES(?,?,?,?,?)",
                arrayOf("legacy-article", "Сохранённый документ", "1", "Старая статья", "Текст старой статьи должен сохраниться")
            )
            db.version = 8
        } finally {
            db.close()
        }
    }
}
