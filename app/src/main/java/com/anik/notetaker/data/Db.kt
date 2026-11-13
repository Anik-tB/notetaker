package com.anik.notetaker.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {
    // ---- folders
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun folders(): Flow<List<Folder>>

    @Insert
    suspend fun insertFolder(folder: Folder): Long

    @Update
    suspend fun updateFolder(folder: Folder)

    @Delete
    suspend fun deleteFolder(folder: Folder)

    @Query("UPDATE notebooks SET folderId = NULL WHERE folderId = :folderId")
    suspend fun clearFolder(folderId: Long)

    // ---- notebooks
    @Query("SELECT * FROM notebooks WHERE trashed = 0 ORDER BY updatedAt DESC")
    fun notebooks(): Flow<List<Notebook>>

    @Query("SELECT * FROM notebooks WHERE trashed = 1 ORDER BY updatedAt DESC")
    fun trashedNotebooks(): Flow<List<Notebook>>

    @Query("SELECT * FROM notebooks WHERE id = :id")
    suspend fun notebook(id: Long): Notebook?

    @Query("SELECT * FROM notebooks WHERE id = :id")
    fun notebookFlow(id: Long): Flow<Notebook?>

    @Insert
    suspend fun insertNotebook(notebook: Notebook): Long

    @Update
    suspend fun updateNotebook(notebook: Notebook)

    @Query("UPDATE notebooks SET updatedAt = :time WHERE id = :id")
    suspend fun touchNotebook(id: Long, time: Long = System.currentTimeMillis())

    @Query("UPDATE notebooks SET lastPage = :page WHERE id = :id")
    suspend fun setLastPage(id: Long, page: Int)

    @Query("DELETE FROM notebooks WHERE id = :id")
    suspend fun deleteNotebookRow(id: Long)

    // ---- pages
    @Query("SELECT * FROM pages WHERE notebookId = :notebookId ORDER BY position")
    suspend fun pages(notebookId: Long): List<Page>

    @Query("SELECT * FROM pages WHERE notebookId = :notebookId ORDER BY position")
    fun pagesFlow(notebookId: Long): Flow<List<Page>>

    @Query("SELECT COUNT(*) FROM pages WHERE notebookId = :notebookId")
    suspend fun pageCount(notebookId: Long): Int

    @Query("SELECT notebookId, COUNT(*) AS count FROM pages GROUP BY notebookId")
    fun pageCounts(): Flow<List<PageCount>>

    /** Notebooks that have PDF or scanned/image pages. */
    @Query("SELECT DISTINCT notebookId FROM pages WHERE pdfFile IS NOT NULL OR imageFile IS NOT NULL")
    fun notebooksWithDocuments(): Flow<List<Long>>

    @Query("UPDATE pages SET bookmarked = :on WHERE id = :pageId")
    suspend fun setBookmarked(pageId: Long, on: Boolean)

    @Query("SELECT * FROM pages WHERE id = :id")
    suspend fun page(id: Long): Page?

    @Insert
    suspend fun insertPage(page: Page): Long

    @Insert
    suspend fun insertPages(pages: List<Page>): List<Long>

    @Update
    suspend fun updatePage(page: Page)

    @Update
    suspend fun updatePages(pages: List<Page>)

    @Query("DELETE FROM pages WHERE id = :id")
    suspend fun deletePageRow(id: Long)

    @Query("DELETE FROM pages WHERE notebookId = :notebookId")
    suspend fun deletePagesOf(notebookId: Long)

    @Query("UPDATE pages SET position = position + :delta WHERE notebookId = :notebookId AND position >= :from")
    suspend fun shiftPositions(notebookId: Long, from: Int, delta: Int)

    // ---- search
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putText(text: PageText)

    @Query("SELECT rowid, notebookId, ink, pdf, typed FROM page_text WHERE rowid = :pageId")
    suspend fun text(pageId: Long): PageText?

    @Query("DELETE FROM page_text WHERE rowid = :pageId")
    suspend fun deleteText(pageId: Long)

    @Query("DELETE FROM page_text WHERE notebookId = :notebookId")
    suspend fun deleteTextsOf(notebookId: Long)

    @Query(
        "SELECT rowid AS pageId, notebookId, snippet(page_text, '‹', '›', '…', -1, 10) AS snippet " +
            "FROM page_text WHERE page_text MATCH :query LIMIT 200"
    )
    suspend fun search(query: String): List<SearchHit>

    @Transaction
    suspend fun movePage(notebookId: Long, fromIndex: Int, toIndex: Int) {
        val list = pages(notebookId).toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices) return
        val moved = list.removeAt(fromIndex)
        list.add(toIndex, moved)
        updatePages(list.mapIndexed { i, p -> p.copy(position = i) })
    }
}

@Database(
    entities = [Folder::class, Notebook::class, Page::class, PageText::class],
    version = 3,
    exportSchema = true,
)
abstract class NoteDatabase : RoomDatabase() {
    abstract fun dao(): NoteDao

    companion object {
        const val NAME = "notes.db"

        fun create(context: Context): NoteDatabase =
            // No destructive fallback: schema changes must ship a Migration so notes are never wiped.
            Room.databaseBuilder(context, NoteDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()

        /** v3: page bookmarks, notebook lock. */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN bookmarked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notebooks ADD COLUMN locked INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v2: infinite pages. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN infinite INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notebooks ADD COLUMN infinite INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
