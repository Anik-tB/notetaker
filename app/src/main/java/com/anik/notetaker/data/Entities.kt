package com.anik.notetaker.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

/** Page sizes are in "page units": an A4 page is 1240 x 1754 units (150 dpi). */
object PageSizes {
    const val A4_W = 1240f
    const val A4_H = 1754f
    const val LETTER_W = 1275f
    const val LETTER_H = 1650f

    data class Size(val label: String, val width: Float, val height: Float, val infinite: Boolean = false)

    val all = listOf(
        Size("Infinite", A4_W, A4_H, infinite = true),
        Size("A4 portrait", A4_W, A4_H),
        Size("A4 landscape", A4_H, A4_W),
        Size("Letter", LETTER_W, LETTER_H),
        // Same aspect ratio as the Xiaomi Pad 7 screen (3200 x 2136), portrait.
        Size("Pad screen", A4_W, A4_W * 3200f / 2136f),
        Size("Square", A4_W, A4_W),
    )
}

@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: Int,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "notebooks", indices = [Index("folderId")])
data class Notebook(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val folderId: Long? = null,
    val coverColor: Int,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val favorite: Boolean = false,
    val defaultTemplate: String = Template.LINED.name,
    val defaultPaper: Int = PaperColors.WHITE,
    val pageWidth: Float = PageSizes.A4_W,
    val pageHeight: Float = PageSizes.A4_H,
    val lastPage: Int = 0,
    val trashed: Boolean = false,
    /** New pages in this notebook grow downward as you write. */
    @ColumnInfo(defaultValue = "0") val infinite: Boolean = false,
    /** Opening requires fingerprint / face / device PIN. */
    @ColumnInfo(defaultValue = "0") val locked: Boolean = false,
)

@Entity(tableName = "pages", indices = [Index("notebookId")])
data class Page(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val notebookId: Long,
    val position: Int,
    val template: String,
    val paperColor: Int,
    val width: Float,
    val height: Float,
    /** File name (inside the notebook folder) of a PDF this page shows as background. */
    val pdfFile: String? = null,
    val pdfPage: Int = -1,
    /** File name of an image (e.g. a scanned page) shown as background. */
    val imageFile: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    /** Infinite page: height grows automatically when you write near the bottom. */
    @ColumnInfo(defaultValue = "0") val infinite: Boolean = false,
    @ColumnInfo(defaultValue = "0") val bookmarked: Boolean = false,
)

data class PageCount(val notebookId: Long, val count: Int)

/** Full-text index: handwriting (recognised), PDF text and typed text per page. */
@Fts4
@Entity(tableName = "page_text")
data class PageText(
    @PrimaryKey @ColumnInfo(name = "rowid") val pageId: Long,
    val notebookId: Long,
    val ink: String,
    val pdf: String,
    val typed: String,
)

data class SearchHit(
    val pageId: Long,
    val notebookId: Long,
    val snippet: String,
)

enum class Template(val label: String) {
    BLANK("Blank"),
    LINED("Lined"),
    NARROW("Narrow lined"),
    GRID("Grid"),
    DOTS("Dotted"),
    CORNELL("Cornell"),
    TODO("To-do"),
    MUSIC("Music staff"),
    ISOMETRIC("Isometric"),
    PLANNER("Daily planner");

    companion object {
        fun of(name: String?): Template = entries.firstOrNull { it.name == name } ?: BLANK
    }
}

object PaperColors {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val CREAM = 0xFFFBF5E6.toInt()
    const val GRAY = 0xFFEEEFF1.toInt()
    const val GREEN = 0xFFE8F3EA.toInt()
    const val BLUE = 0xFFE7F0FA.toInt()
    const val DARK = 0xFF23252B.toInt()
    const val BLACK = 0xFF111111.toInt()

    val all = listOf(WHITE, CREAM, GRAY, GREEN, BLUE, DARK, BLACK)

    fun isDark(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) < 128
    }
}

object CoverColors {
    val all = listOf(
        0xFF2F5BEA.toInt(), 0xFF7B4DE0.toInt(), 0xFFE0504D.toInt(), 0xFFF29D38.toInt(),
        0xFF2BA36B.toInt(), 0xFF18A3B5.toInt(), 0xFF3D4452.toInt(), 0xFFD9578F.toInt(),
    )
}
