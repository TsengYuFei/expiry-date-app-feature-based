package tw.expirybook

import android.content.ContentValues
import android.icu.text.AlphabeticIndex
import java.util.Locale

data class Tag(val id: Long, val name: String, val icon: String, val color: Int)

private val tagOrder by lazy {
    // CLDR's stroke collation groups ideographs by count. Keep every bucket.
    val index = AlphabeticIndex<Unit>(Locale.forLanguageTag("zh-Hant-u-co-stroke"))
        .setMaxLabelCount(100)
        .buildImmutableIndex()
    TagNameOrder { codePoint ->
        val bucket = index.getBucket(index.getBucketIndex(String(Character.toChars(codePoint))))
        bucket.label.removeSuffix("劃").toIntOrNull() ?: Int.MAX_VALUE
    }
}

internal class TagNameOrder(private val strokes: (Int) -> Int) : Comparator<Tag> {
    override fun compare(first: Tag, second: Tag): Int {
        val byDefault = (first.id == 1L).compareTo(second.id == 1L)
        if (byDefault != 0) return byDefault

        val left = first.name
        val right = second.name
        val leftHan = left.isNotEmpty() && isHan(left.codePointAt(0))
        val rightHan = right.isNotEmpty() && isHan(right.codePointAt(0))
        val byScript = leftHan.compareTo(rightHan)
        if (byScript != 0) return byScript

        var l = 0
        var r = 0
        while (l < left.length && r < right.length) {
            val a = left.codePointAt(l)
            val b = right.codePointAt(r)
            if (a != b) {
                if (leftHan) {
                    val aHan = isHan(a)
                    val bHan = isHan(b)
                    val byCharacterScript = aHan.compareTo(bHan)
                    if (byCharacterScript != 0) return byCharacterScript
                    if (aHan) {
                        val byStrokes = strokes(a).compareTo(strokes(b))
                        if (byStrokes != 0) return byStrokes
                    }
                }
                // The name column uses SQLite's default binary collation.
                return a.compareTo(b)
            }
            l += Character.charCount(a)
            r += Character.charCount(b)
        }
        return (left.length - l).compareTo(right.length - r)
    }

    private fun isHan(codePoint: Int): Boolean = Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN
}

fun Store.tags(): List<Tag> = readableDatabase.rawQuery("SELECT id,name,icon,color FROM Tag", null).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            add(Tag(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3)))
        }
    }
}.sortedWith(tagOrder)

fun Store.saveTag(id: Long?, name: String, icon: String, color: Int) {
    val trimmedName = name.trim()
    require(trimmedName.isNotEmpty()) { "請輸入標籤名稱" }
    require(id != 1L) { "不可編輯預設標籤" }
    transaction { db ->
        val exists = db.rawQuery(
            "SELECT 1 FROM Tag WHERE name=? AND id<>?",
            arrayOf(trimmedName, (id ?: 0L).toString())
        ).use { it.moveToFirst() }
        require(!exists) { "標籤名稱已存在" }
        val values = ContentValues().apply {
            put("name", trimmedName)
            put("icon", icon)
            put("color", color)
        }
        if (id == null) {
            // Older databases require this column on insert.
            values.put("sort_order", 0)
            db.insertOrThrow("Tag", null, values)
        } else {
            db.update("Tag", values, "id=?", arrayOf(id.toString()))
        }
    }
}
fun Store.deleteTag(id: Long) { require(id!=1L); transaction { db ->
    db.delete("Tag","id=?",arrayOf(id.toString()))
    db.execSQL("INSERT INTO Stuff_Tag(stuff,tag) SELECT id,1 FROM Stuff WHERE NOT EXISTS(SELECT 1 FROM Stuff_Tag WHERE stuff=Stuff.id)")
} }

object TagStyles {
    val icons=listOf("標籤","糖果","飲料","餅乾","冰箱","水果","藥品","保養","日用品",
        "蔬菜","肉類","魚類","雞蛋","麵包","乳製品","咖啡","茶葉","罐頭","調味料","冷凍","清潔","衣物","寵物","文具","票券")
    val colors=listOf("白色" to "#FFFFFF", "石墨" to "#404040", "灰色" to "#A6A6A6", "深藍" to "#203864", "藍色" to "#4472C4",
        "紅色" to "#C00000", "橘色" to "#ED7D31", "黃色" to "#FFC000", "綠色" to "#548235", "紫色" to "#7030A0",
        "粉紅色" to "#FF66A3", "珊瑚" to "#FF6F61", "磚紅" to "#A63D40", "蜜桃" to "#F4B183", "杏色" to "#FFE699",
        "萊姆" to "#92D050", "橄欖" to "#808000", "松綠" to "#008050", "薄荷" to "#66CC99", "青色" to "#008C95",
        "湖水" to "#00B0F0", "靛藍" to "#3F51B5", "薰衣草" to "#B4A7D6", "玫瑰" to "#C0508B", "棕色" to "#996633")
    fun lightText(color: Int): Boolean {
        fun linear(channel: Int): Double { val v=channel/255.0; return if(v<=.04045) v/12.92 else Math.pow((v+.055)/1.055,2.4) }
        val luminance=.2126*linear((color shr 16) and 255)+.7152*linear((color shr 8) and 255)+.0722*linear(color and 255)
        return luminance<.179
    }
}
