package com.emrobinso.overlaycalc

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Database Kanban. Aturan migrasi: hanya menambah (ALTER TABLE / CREATE TABLE IF NOT EXISTS),
 * tidak pernah DROP, supaya data lama tidak hilang.
 */
class KanbanStore(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "kanban.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tasks(id INTEGER PRIMARY KEY, data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS shortcuts(name TEXT PRIMARY KEY, content TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    fun tasks(): List<Task> {
        val out = ArrayList<Task>()
        readableDatabase.rawQuery("SELECT data FROM tasks ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                try {
                    out.add(decode(JSONObject(c.getString(0))))
                } catch (e: Exception) {
                    // baris rusak dilewati, tetap tersimpan
                }
            }
        }
        return out
    }

    /** Tulis hanya yang berubah antara [old] dan [new]. */
    fun saveTasks(old: List<Task>, new: List<Task>) {
        val before = old.associateBy { it.id }
        val keep = new.mapTo(HashSet()) { it.id }
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (t in old) if (t.id !in keep) db.delete("tasks", "id=?", arrayOf(t.id.toString()))
            for (t in new) {
                if (before[t.id] == t) continue
                val v = ContentValues()
                v.put("id", t.id)
                v.put("data", encode(t).toString())
                db.insertWithOnConflict("tasks", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun shortcuts(): List<Shortcut> {
        val out = ArrayList<Shortcut>()
        readableDatabase.rawQuery("SELECT name, content FROM shortcuts ORDER BY name", null).use { c ->
            while (c.moveToNext()) out.add(Shortcut(c.getString(0), c.getString(1)))
        }
        return out
    }

    fun putShortcut(s: Shortcut) {
        val v = ContentValues()
        v.put("name", s.name)
        v.put("content", s.content)
        writableDatabase.insertWithOnConflict("shortcuts", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteShortcut(name: String) {
        writableDatabase.delete("shortcuts", "name=?", arrayOf(name))
    }

    private fun encode(t: Task): JSONObject {
        val subs = JSONArray()
        for (s in t.subtasks) subs.put(JSONObject().put("text", s.text).put("done", s.done))
        return JSONObject()
            .put("id", t.id).put("title", t.title).put("status", t.status.name)
            .put("important", t.important).put("dueDate", t.dueDate?.toString())
            .put("dueTime", t.dueTime?.toString()).put("label", t.label).put("subtasks", subs)
            .put("focusDate", t.focusDate?.toString()).put("repeat", t.repeat.name)
            .put("spawned", t.spawned).put("createdAt", t.createdAt.toString())
            .put("movedAt", t.movedAt.toString()).put("doneAt", t.doneAt?.toString())
            .put("deletedAt", t.deletedAt?.toString())
    }

    private fun decode(o: JSONObject): Task {
        fun str(k: String): String? = if (o.isNull(k)) null else o.getString(k)
        val subs = o.optJSONArray("subtasks") ?: JSONArray()
        return Task(
            id = o.getLong("id"),
            title = o.getString("title"),
            status = Status.valueOf(o.getString("status")),
            important = o.optBoolean("important"),
            dueDate = str("dueDate")?.let { LocalDate.parse(it) },
            dueTime = str("dueTime")?.let { LocalTime.parse(it) },
            label = str("label"),
            subtasks = (0 until subs.length()).map {
                val s = subs.getJSONObject(it)
                Subtask(s.getString("text"), s.optBoolean("done"))
            },
            focusDate = str("focusDate")?.let { LocalDate.parse(it) },
            repeat = Repeat.valueOf(o.optString("repeat", "NONE")),
            spawned = o.optBoolean("spawned"),
            createdAt = LocalDateTime.parse(o.getString("createdAt")),
            movedAt = LocalDateTime.parse(o.getString("movedAt")),
            doneAt = str("doneAt")?.let { LocalDateTime.parse(it) },
            deletedAt = str("deletedAt")?.let { LocalDateTime.parse(it) }
        )
    }
}
