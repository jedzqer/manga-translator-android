package com.manga.translate.storage

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import com.manga.translate.model.PageTranslationStatus
import com.manga.translate.model.TranslationMetadata
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ShelfStats(val modified: Long, val images: Int, val completed: Int) {
    val translated get() = images > 0 && completed == images
}

// Match TranslationStore.summaries, including readable manually saved pages.
private val completedPage = """readable != 0 AND (mode='${TranslationMetadata.MODE_MANUAL}'
    OR status='${PageTranslationStatus.SUCCESS.jsonValue}' COLLATE NOCASE)"""

internal fun SQLiteDatabase.createShelfIndex() {
    execSQL("""CREATE TABLE shelf (folder TEXT PRIMARY KEY, modified INTEGER NOT NULL,
        images INTEGER NOT NULL, completed INTEGER NOT NULL) WITHOUT ROWID""")
    // Saved pages can outlive their sources. Only count exact matches with current image names.
    execSQL("""CREATE TABLE shelf_sources (
        folder TEXT REFERENCES shelf(folder) ON DELETE CASCADE ON UPDATE CASCADE,
        name TEXT NOT NULL, completed INTEGER NOT NULL, PRIMARY KEY(folder, name)) WITHOUT ROWID""")
    execSQL("""CREATE TRIGGER shelf_count AFTER UPDATE OF completed ON shelf_sources
        WHEN NEW.completed != OLD.completed BEGIN
        UPDATE shelf SET completed=completed+NEW.completed-OLD.completed WHERE folder=NEW.folder;
        END""")
    // REPLACE may omit the delete trigger. Assign the new value instead of incrementing blindly.
    execSQL("""CREATE TRIGGER shelf_save AFTER INSERT ON pages BEGIN
        UPDATE shelf_sources SET completed=(SELECT $completedPage FROM pages WHERE id=NEW.id)
        WHERE folder=NEW.folder AND name=NEW.name;
        END""")
    execSQL("""CREATE TRIGGER shelf_delete AFTER DELETE ON pages BEGIN
        UPDATE shelf_sources SET completed=0 WHERE folder=OLD.folder AND name=OLD.name;
        END""")
}

internal class ShelfIndex(private val paths: LibraryPaths, private val database: () -> SQLiteDatabase) {
    fun invalidate(folder: File) {
        database().execSQL("UPDATE shelf SET modified=0 WHERE folder=?", arrayOf(paths.key(folder)))
    }

    fun snapshot(): Map<File, ShelfStats> = database().rawQuery(
        "SELECT folder, modified, images, completed FROM shelf", null
    ).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                put(paths.resolve(rows.getString(0)), ShelfStats(rows.getLong(1), rows.getInt(2), rows.getInt(3)))
            }
        }
    }

    suspend fun rebuild(folder: File, modified: Long, names: List<String>): ShelfStats? {
        val context = currentCoroutineContext()
        val key = paths.key(folder)
        return database().transaction(exclusive = false) {
            if (modified == 0L || modified != folder.lastModified()) return@transaction null
            execSQL("INSERT OR REPLACE INTO shelf VALUES (?, ?, ?, 0)", arrayOf<Any>(key, modified, names.size))
            compileStatement("INSERT INTO shelf_sources VALUES (?, ?, 0)").use { insert ->
                insert.bindString(1, key)
                for (name in names) {
                    context.ensureActive()
                    insert.bindString(2, name)
                    insert.execute()
                }
            }
            execSQL("""UPDATE shelf_sources SET completed=1 WHERE folder=? AND name IN
                (SELECT name FROM pages WHERE folder=? AND $completedPage)""", arrayOf(key, key))
            context.ensureActive()
            rawQuery("SELECT completed FROM shelf WHERE folder=?", arrayOf(key)).use {
                check(it.moveToFirst())
                ShelfStats(modified, names.size, it.getInt(0))
            }
        }
    }
}
