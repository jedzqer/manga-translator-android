package com.manga.translate.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.RectF
import com.manga.translate.model.BubbleSource
import com.manga.translate.model.BubbleTranslation
import com.manga.translate.model.BubbleTranslationState
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import com.manga.translate.model.TranslationResult
import java.nio.ByteBuffer

// Android's default corruption handler deletes the database. Keep user translations for recovery.
internal class TranslationDatabase(context: Context) : SQLiteOpenHelper(context, "translations.db", null, 2,
    { throw android.database.sqlite.SQLiteDatabaseCorruptException("Corrupt translation database") }) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE pages (
            id INTEGER PRIMARY KEY, folder TEXT NOT NULL, name TEXT NOT NULL,
            image TEXT NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL,
            source_modified INTEGER NOT NULL, source_size INTEGER NOT NULL,
            mode TEXT NOT NULL, language TEXT NOT NULL, prompt TEXT NOT NULL,
            api_format TEXT NOT NULL, ocr_mode TEXT NOT NULL, version INTEGER NOT NULL,
            status TEXT NOT NULL, style TEXT, updated_at INTEGER NOT NULL, readable INTEGER NOT NULL,
            UNIQUE(folder, name))""")
        // A bubble's edit ID is independent of its position in the reading order.
        db.execSQL("""CREATE TABLE bubbles (
            page_id INTEGER NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
            position INTEGER NOT NULL, bubble_id INTEGER NOT NULL,
            x1 REAL NOT NULL, y1 REAL NOT NULL, x2 REAL NOT NULL, y2 REAL NOT NULL,
            original TEXT NOT NULL, translated TEXT NOT NULL, state TEXT NOT NULL,
            source TEXT NOT NULL, contour BLOB, owner TEXT,
            PRIMARY KEY(page_id, position))""")
        db.createShelfIndex()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.createShelfIndex()
    }
}

/** A single statement gives readers a consistent snapshot even during a concurrent edit. */
internal fun SQLiteDatabase.readPage(folder: String, name: String): StoredPage? {
    val sql = """SELECT p.image, p.width, p.height, p.source_modified, p.source_size, p.mode, p.language,
        p.prompt, p.api_format, p.ocr_mode, p.version, p.status, p.style, p.updated_at, p.readable,
        b.bubble_id, b.x1, b.y1, b.x2, b.y2, b.original, b.translated, b.state, b.source, b.contour, b.owner
        FROM pages p LEFT JOIN bubbles b ON b.page_id=p.id
        WHERE p.folder=? AND p.name=? ORDER BY b.position"""
    rawQuery(sql, arrayOf(folder, name)).use { row ->
        if (!row.moveToFirst()) return null
        val metadata = TranslationMetadata(
            sourceLastModified = row.getLong(3), sourceFileSize = row.getLong(4), mode = row.getString(5),
            language = row.getString(6), promptAsset = row.getString(7), apiFormat = row.getString(8),
            ocrCacheMode = row.getString(9), version = row.getInt(10),
            status = PageTranslationStatus.fromJson(row.getString(11)), styleFingerprint = row.getString(12)
        )
        val bubbles = mutableListOf<BubbleTranslation>()
        val result = TranslationResult(row.getString(0), row.getInt(1), row.getInt(2), bubbles, metadata)
        val page = StoredPage(result, row.getLong(13), row.getInt(14) != 0)
        if (!row.isNull(15)) do {
            bubbles.add(row.bubble())
        } while (row.moveToNext())
        return page
    }
}

private fun Cursor.bubble() = BubbleTranslation(
    id = getInt(15), rect = RectF(getFloat(16), getFloat(17), getFloat(18), getFloat(19)),
    originalText = getString(20), translatedText = getString(21),
    translationState = BubbleTranslationState.fromJson(getString(22)), source = BubbleSource.fromJson(getString(23)),
    maskContour = if (isNull(24)) null else ByteBuffer.wrap(getBlob(24)).asFloatBuffer().let { buffer ->
        FloatArray(buffer.remaining()).also { buffer.get(it) }
    }, ownerImageName = getString(25)
)

/** Caller holds the transaction spanning the page and all of its bubbles. */
internal fun SQLiteDatabase.writePage(folder: String, name: String, page: StoredPage, replace: Boolean): Boolean {
    val result = page.result
    val meta = result.metadata
    val fields = ContentValues().apply {
        put("folder", folder)
        put("name", name)
        put("image", result.imageName)
        put("width", result.width)
        put("height", result.height)
        put("source_modified", meta.sourceLastModified)
        put("source_size", meta.sourceFileSize)
        put("mode", meta.mode)
        put("language", meta.language)
        put("prompt", meta.promptAsset)
        put("api_format", meta.apiFormat)
        put("ocr_mode", meta.ocrCacheMode)
        put("version", meta.version)
        put("status", meta.status.jsonValue)
        put("style", meta.styleFingerprint)
        put("updated_at", page.updatedAt)
        put("readable", page.readable)
    }
    val conflict = if (replace) SQLiteDatabase.CONFLICT_REPLACE else SQLiteDatabase.CONFLICT_IGNORE
    val id = insertWithOnConflict("pages", null, fields, conflict)
    if (id == -1L) return false
    if (result.bubbles.isEmpty()) return true
    compileStatement("""INSERT INTO bubbles(page_id, position, bubble_id, x1, y1, x2, y2,
        original, translated, state, source, contour, owner) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)""").use { stmt ->
        result.bubbles.forEachIndexed { index, bubble ->
            stmt.clearBindings()
            stmt.bindLong(1, id)
            stmt.bindLong(2, index.toLong())
            stmt.bindLong(3, bubble.id.toLong())
            stmt.bindDouble(4, bubble.rect.left.toDouble())
            stmt.bindDouble(5, bubble.rect.top.toDouble())
            stmt.bindDouble(6, bubble.rect.right.toDouble())
            stmt.bindDouble(7, bubble.rect.bottom.toDouble())
            stmt.bindString(8, bubble.originalText)
            stmt.bindString(9, bubble.translatedText)
            stmt.bindString(10, bubble.translationState.jsonValue)
            stmt.bindString(11, bubble.source.jsonValue)
            bubble.maskContour?.let { points ->
                val bytes = ByteBuffer.allocate(points.size * Float.SIZE_BYTES)
                bytes.asFloatBuffer().put(points)
                stmt.bindBlob(12, bytes.array())
            }
            bubble.ownerImageName?.let { stmt.bindString(13, it) }
            stmt.executeInsert()
        }
    }
    return true
}
