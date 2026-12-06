package app.drivr.offline

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File

/** [Sql] on Android's own SQLite (FTS4 is built in). */
class AndroidSql(val db: SQLiteDatabase) : Sql {
  override fun exec(sql: String) = db.execSQL(sql)

  override fun prepare(sql: String): (Array<Any?>) -> Long {
    val st = db.compileStatement(sql)
    return { args ->
      st.clearBindings()
      args.forEachIndexed { i, a ->
        when (a) {
          null -> st.bindNull(i + 1)
          is Long -> st.bindLong(i + 1, a)
          is Int -> st.bindLong(i + 1, a.toLong())
          is Double -> st.bindDouble(i + 1, a)
          is ByteArray -> st.bindBlob(i + 1, a)
          else -> st.bindString(i + 1, a.toString())
        }
      }
      st.executeInsert()
    }
  }

  override fun <T> query(sql: String, args: Array<Any?>, row: (Sql.Row) -> T): List<T> =
      db.rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { c ->
        val r = CursorRow(c)
        buildList { while (c.moveToNext()) add(row(r)) }
      }

  override fun forEach(sql: String, row: (Sql.Row) -> Unit) {
    db.rawQuery(sql, null).use { c ->
      val r = CursorRow(c)
      while (c.moveToNext()) row(r)
    }
  }

  override fun <T> transaction(block: () -> T): T {
    if (db.inTransaction()) return block()
    db.beginTransaction()
    try {
      return block().also { db.setTransactionSuccessful() }
    } finally {
      db.endTransaction()
    }
  }

  override fun close() = db.close()

  private class CursorRow(val c: Cursor) : Sql.Row {
    override fun str(i: Int): String? = c.getString(i)
    override fun long(i: Int) = c.getLong(i)
    override fun dbl(i: Int) = c.getDouble(i)
    override fun blob(i: Int): ByteArray? = c.getBlob(i)
  }

  companion object {
    fun open(file: File, readOnly: Boolean): AndroidSql =
        AndroidSql(SQLiteDatabase.openDatabase(file.path, null,
            if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY))
  }
}

/**
 * The finished search indexes on the phone, one SQLite file per region (`search-<region>.db`). A
 * file only gets its final name once its index is complete, so every file here is ready to use.
 */
class SearchIndexFiles(val dir: File) {
  private val open = HashMap<String, Pair<Long, AndroidSql>>()

  init { dir.mkdirs() }

  fun file(regionId: String) = File(dir, "search-$regionId.db")
  fun tempFile(regionId: String) = File(dir, "search-$regionId.db.building")

  @Synchronized
  fun indexes(): List<Sql> {
    val files = dir.listFiles { f -> f.name.startsWith("search-") && f.name.endsWith(".db") }.orEmpty()
    val names = files.map { it.name }.toSet()
    open.keys.filter { it !in names }.forEach { open.remove(it)?.second?.close() }
    return files.mapNotNull { f ->
      val cached = open[f.name]
      if (cached != null && cached.first == f.lastModified()) return@mapNotNull cached.second
      cached?.second?.close()
      runCatching { AndroidSql.open(f, readOnly = true) }.getOrNull()?.also { open[f.name] = f.lastModified() to it }
    }
  }

  @Synchronized
  fun delete(regionId: String) {
    open.remove(file(regionId).name)?.second?.close()
    file(regionId).delete()
    tempFile(regionId).delete()
  }

  @Synchronized
  fun install(regionId: String) {
    open.remove(file(regionId).name)?.second?.close()
    tempFile(regionId).renameTo(file(regionId))
  }

  fun meta(regionId: String): Map<String, String> {
    val f = file(regionId)
    if (!f.exists()) return emptyMap()
    return runCatching {
      AndroidSql.open(f, readOnly = true).use { db -> db.query("SELECT k, v FROM meta", emptyArray()) { it.str(0)!! to (it.str(1) ?: "") }.toMap() }
    }.getOrDefault(emptyMap())
  }
}
