package tw.expirybook

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

class Store(context: Context, name: String = "expiry-book.db") : SQLiteOpenHelper(context.applicationContext, name, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        createTagGroups(db)
        createTags(db)
        db.execSQL("CREATE TABLE Stuff(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, status INTEGER NOT NULL CHECK(status BETWEEN 0 AND 2), note TEXT NOT NULL, expiryDate TEXT NOT NULL, createDate TEXT NOT NULL, reminder INTEGER NOT NULL, reminder_days INTEGER NOT NULL, reminder_minute INTEGER NOT NULL, delivered TEXT)")
        createTagLinks(db)
        db.execSQL("CREATE TABLE Setting(setting_key TEXT PRIMARY KEY, setting_value TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL)")
        db.execSQL("INSERT INTO Tag(id,group_id,name,icon,color,sort_order) VALUES(1,1,'其他','標籤',${TagStyles.defaultColor},0)")
        db.execSQL("INSERT INTO Setting(setting_key,setting_value,updated_at) VALUES('enabled','true',0),('days','3',0),('minute','540',0)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2) { "Missing database migration $oldVersion → $newVersion" }
        createTagGroups(db)
        db.execSQL("ALTER TABLE Stuff_Tag RENAME TO Stuff_Tag_v1")
        db.execSQL("ALTER TABLE Tag RENAME TO Tag_v1")
        createTags(db)
        createTagLinks(db)
        db.execSQL("INSERT INTO Tag(id,group_id,name,icon,color,sort_order) SELECT id,1,name,icon,color,sort_order FROM Tag_v1")
        db.execSQL("INSERT INTO Stuff_Tag(stuff,tag) SELECT stuff,tag FROM Stuff_Tag_v1")
        db.execSQL("UPDATE sqlite_sequence SET seq = MAX(seq, COALESCE((SELECT seq FROM sqlite_sequence WHERE name='Tag_v1'), 0)) WHERE name='Tag'")
        db.execSQL("DROP TABLE Stuff_Tag_v1")
        db.execSQL("DROP TABLE Tag_v1")
    }

    private fun createTagGroups(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE TagGroup(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, color INTEGER NOT NULL, allow_multiple INTEGER NOT NULL CHECK(allow_multiple IN (0,1)), sort_order INTEGER NOT NULL)")
        db.execSQL("INSERT INTO TagGroup(id,name,color,allow_multiple,sort_order) VALUES(1,'其他',${TagStyles.defaultColor},1,0)")
    }

    private fun createTags(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE Tag(id INTEGER PRIMARY KEY AUTOINCREMENT, group_id INTEGER NOT NULL REFERENCES TagGroup(id) ON DELETE CASCADE, name TEXT NOT NULL, icon TEXT NOT NULL, color INTEGER NOT NULL, sort_order INTEGER NOT NULL, UNIQUE(group_id,name))")
    }

    private fun createTagLinks(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE Stuff_Tag(stuff INTEGER NOT NULL REFERENCES Stuff(id) ON DELETE CASCADE, tag INTEGER NOT NULL REFERENCES Tag(id) ON DELETE CASCADE, PRIMARY KEY(stuff,tag))")
        db.execSQL("CREATE INDEX Stuff_Tag_tag ON Stuff_Tag(tag)")
    }
    internal fun transaction(block: (SQLiteDatabase)->Unit) { val db=writableDatabase; db.beginTransaction(); try { block(db); db.setTransactionSuccessful() } finally { db.endTransaction() } }
}

fun Store.setting(key: String): String = readableDatabase.rawQuery("SELECT setting_value FROM Setting WHERE setting_key=?", arrayOf(key)).use { check(it.moveToFirst()); it.getString(0) }
val Store.enabled get() = setting("enabled").toBoolean()
fun Store.settings(enabled: Boolean, days: Int, minute: Int) = transaction { db ->
    mapOf("enabled" to enabled.toString(), "days" to days.toString(), "minute" to minute.toString()).forEach { (k,v) ->
        db.insertWithOnConflict("Setting", null, ContentValues().apply { put("setting_key",k); put("setting_value",v); put("updated_at",System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

/** Versioned interchange format for the local, read-only MCP companion. */
object McpSnapshot {
    fun json(items: List<Stuff>,tags: List<Tag>,now: Date=Date(),zone: TimeZone=TimeZone.getDefault()): String {
        val timestamp=SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",Locale.US).apply { timeZone=TimeZone.getTimeZone("UTC") }.format(now)
        val exportedOrder = tags.groupBy(Tag::groupId).values.flatMap { groupTags ->
            groupTags.sortedWith(compareBy<Tag> { it.order }.thenBy { it.id })
        }
        return JSONObject().apply {
            put("schema_version",1)
            put("app","有效期限簿")
            put("exported_at",timestamp)
            put("timezone",zone.id)
            put("tags",JSONArray().apply { exportedOrder.forEachIndexed { order,tag -> put(JSONObject().apply {
                put("id",tag.id); put("name",tag.name); put("icon",tag.icon)
                put("color",String.format(Locale.US,"#%06X",tag.color and 0xFFFFFF)); put("sort_order",order)
            }) } })
            put("items",JSONArray().apply { items.sortedBy { it.id }.forEach { item -> put(JSONObject().apply {
                put("id",item.id); put("name",item.name); put("expiry_date",item.expiry); put("created_date",item.created)
                put("status",listOf("in_use","used_up","discarded")[item.status]); put("note",item.note)
                put("tag_ids",JSONArray(item.tags.sorted()))
                put("reminder",JSONObject().apply { put("enabled",item.reminder); put("days_before",item.days); put("minute_of_day",item.minute) })
            }) } })
        }.toString(2)
    }
}
