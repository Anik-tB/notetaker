package com.anik.notetaker.ink

import android.graphics.RectF
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.StrokeInputBatch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Everything drawn on one page. The list is always kept sorted by item id (== z-order).
 * Only touched on the main thread; [snapshot] gives an immutable copy for background work.
 */
class PageContent(items: List<PageItem> = emptyList()) {
    private val list = ArrayList<PageItem>(items.sortedBy { it.id })

    val items: List<PageItem> get() = list
    val isEmpty: Boolean get() = list.isEmpty()

    fun snapshot(): List<PageItem> = ArrayList(list)

    fun add(item: PageItem) {
        // Fast path: new items normally have the largest id.
        if (list.isEmpty() || list.last().id < item.id) {
            list.add(item)
        } else {
            val idx = list.binarySearch { it.id.compareTo(item.id) }
            if (idx < 0) list.add(-idx - 1, item)
        }
    }

    fun addAll(items: Collection<PageItem>) = items.forEach(::add)

    fun remove(item: PageItem): Boolean = list.removeAll { it.id == item.id }

    fun removeAll(items: Collection<PageItem>) {
        val ids = items.mapTo(HashSet()) { it.id }
        list.removeAll { it.id in ids }
    }

    fun inRect(r: RectF): List<PageItem> = list.filter { RectF.intersects(it.bounds, r) }

    companion object {
        private const val MAGIC = 0x4E545047 // "NTPG"
        /** 2: sticky notes section after images. 3: board objects (JSON) after stickies. 4: fonts of text/stickies. */
        private const val VERSION = 4

        fun read(file: File): PageContent {
            if (!file.exists() || file.length() == 0L) return PageContent()
            DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 16)).use { input ->
                require(input.readInt() == MAGIC) { "Not a page file: $file" }
                val version = input.readInt()
                require(version <= VERSION) { "Page file from a newer app version" }
                val items = ArrayList<PageItem>()

                val strokeCount = input.readInt()
                repeat(strokeCount) {
                    val id = input.readLong()
                    val kind = PenKind.of(input.readInt())
                    val color = input.readInt()
                    val size = input.readFloat()
                    val bytes = ByteArray(input.readInt())
                    input.readFully(bytes)
                    runCatching {
                        val batch = StrokeInputBatch.decode(ByteArrayInputStream(bytes))
                        if (batch.size > 0) items += InkItem.create(kind, color, size, batch, id)
                    }
                }

                val textCount = input.readInt()
                repeat(textCount) {
                    items += TextItem(
                        id = input.readLong(),
                        x = input.readFloat(), y = input.readFloat(), width = input.readFloat(),
                        fontSize = input.readFloat(), color = input.readInt(), bold = input.readBoolean(),
                        text = input.readUTF(),
                    )
                }

                val imageCount = input.readInt()
                repeat(imageCount) {
                    val id = input.readLong()
                    val name = input.readUTF()
                    val r = RectF(input.readFloat(), input.readFloat(), input.readFloat(), input.readFloat())
                    items += ImageItem(id, name, r)
                }
                if (version >= 2) {
                    repeat(input.readInt()) {
                        items += StickyItem(
                            id = input.readLong(), x = input.readFloat(), y = input.readFloat(), w = input.readFloat(), h = input.readFloat(),
                            color = input.readInt(), fontSize = input.readFloat(), text = input.readUTF(),
                        )
                    }
                }
                if (version >= 3) {
                    repeat(input.readInt()) {
                        val id = input.readLong()
                        val bytes = ByteArray(input.readInt()).also { input.readFully(it) }
                        runCatching { items += DataItem(id, org.json.JSONObject(String(bytes, Charsets.UTF_8))) }
                    }
                }
                if (version >= 4) {
                    // (id, font) for text boxes and sticky notes not in the default font
                    val fonts = HashMap<Long, Int>()
                    repeat(input.readInt()) { fonts[input.readLong()] = input.readInt() }
                    if (fonts.isNotEmpty()) for (i in items.indices) {
                        val f = fonts[items[i].id] ?: continue
                        when (val it = items[i]) {
                            is TextItem -> items[i] = TextItem(it.id, it.x, it.y, it.width, it.text, it.fontSize, it.color, it.bold, f)
                            is StickyItem -> items[i] = StickyItem(it.id, it.x, it.y, it.w, it.h, it.color, it.fontSize, it.text, f)
                            else -> Unit
                        }
                    }
                }
                return PageContent(items)
            }
        }

        /** Atomic write: a crash mid-save never corrupts the previous version. */
        fun write(file: File, items: List<PageItem>, syncToDisk: Boolean = false) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            val strokes = items.filterIsInstance<InkItem>()
            val texts = items.filterIsInstance<TextItem>()
            val images = items.filterIsInstance<ImageItem>()
            val stickies = items.filterIsInstance<StickyItem>()
            val objects = items.filterIsInstance<DataItem>()
            val buf = ByteArrayOutputStream(4096)
            FileOutputStream(tmp).use { fos ->
                DataOutputStream(BufferedOutputStream(fos, 1 shl 16)).let { out ->
                    out.writeInt(MAGIC)
                    out.writeInt(VERSION)
                    out.writeInt(strokes.size)
                    for (s in strokes) {
                        out.writeLong(s.id)
                        out.writeInt(s.kind.ordinal)
                        out.writeInt(s.color)
                        out.writeFloat(s.size)
                        buf.reset()
                        s.stroke.inputs.encode(buf)
                        out.writeInt(buf.size())
                        buf.writeTo(out)
                    }
                    out.writeInt(texts.size)
                    for (t in texts) {
                        out.writeLong(t.id)
                        out.writeFloat(t.x); out.writeFloat(t.y); out.writeFloat(t.width)
                        out.writeFloat(t.fontSize); out.writeInt(t.color); out.writeBoolean(t.bold)
                        out.writeUTF(t.text.take(20000))
                    }
                    out.writeInt(images.size)
                    for (im in images) {
                        out.writeLong(im.id)
                        out.writeUTF(im.file)
                        out.writeFloat(im.rect.left); out.writeFloat(im.rect.top)
                        out.writeFloat(im.rect.right); out.writeFloat(im.rect.bottom)
                    }
                    out.writeInt(stickies.size)
                    for (st in stickies) {
                        out.writeLong(st.id)
                        out.writeFloat(st.x); out.writeFloat(st.y); out.writeFloat(st.w); out.writeFloat(st.h)
                        out.writeInt(st.color); out.writeFloat(st.fontSize)
                        out.writeUTF(st.text.take(20000))
                    }
                    out.writeInt(objects.size)
                    for (o in objects) {
                        out.writeLong(o.id)
                        val bytes = o.data.toString().toByteArray(Charsets.UTF_8)
                        out.writeInt(bytes.size); out.write(bytes)
                    }
                    val fonted = texts.filter { it.font != Fonts.SANS }.map { it.id to it.font } + stickies.filter { it.font != Fonts.SANS }.map { it.id to it.font }
                    out.writeInt(fonted.size)
                    for ((id, f) in fonted) { out.writeLong(id); out.writeInt(f) }
                    out.flush()
                }
                if (syncToDisk) fos.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }
}
