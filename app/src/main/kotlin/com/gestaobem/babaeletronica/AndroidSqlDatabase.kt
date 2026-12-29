package com.gestaobem.babaeletronica

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import br.com.babaeletronica.monitor.SqlDatabase

/** Adaptador Android do contrato [SqlDatabase]; o schema é criado pelo MonitorStore. */
class AndroidSqlDatabase(context: Context, name: String = "monitor.db") :
  SQLiteOpenHelper(context.applicationContext, name, null, 1), SqlDatabase {

  override fun onCreate(db: SQLiteDatabase) = Unit
  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

  override fun exec(sql: String, args: List<Any?>) {
    writableDatabase.execSQL(sql, typedArgs(args))
  }

  override fun query(sql: String, args: List<Any?>): List<Map<String, String?>> {
    val rows = ArrayList<Map<String, String?>>()
    val selectionArgs = args.map { it?.toString() }.toTypedArray()
    writableDatabase.rawQuery(sql, selectionArgs).use { cursor ->
      val columns = cursor.columnNames
      while (cursor.moveToNext()) {
        val row = LinkedHashMap<String, String?>(columns.size)
        for (i in columns.indices) {
          row[columns[i]] = if (cursor.isNull(i)) null else cursor.getString(i)
        }
        rows.add(row)
      }
    }
    return rows
  }

  override fun insert(sql: String, args: List<Any?>): Long {
    val statement = writableDatabase.compileStatement(sql)
    try {
      args.forEachIndexed { index, value -> bind(statement, index + 1, value) }
      return statement.executeInsert()
    } finally {
      statement.close()
    }
  }

  override fun <T> transaction(block: () -> T): T {
    val db = writableDatabase
    db.beginTransaction()
    try {
      val result = block()
      db.setTransactionSuccessful()
      return result
    } finally {
      db.endTransaction()
    }
  }

  private fun typedArgs(args: List<Any?>): Array<Any?> = args.map { value ->
    when (value) {
      is Int -> value.toLong()
      is Short -> value.toLong()
      is Float -> value.toDouble()
      is Boolean -> if (value) 1L else 0L
      else -> value
    }
  }.toTypedArray()

  private fun bind(statement: SQLiteStatement, index: Int, value: Any?) {
    when (value) {
      null -> statement.bindNull(index)
      is Long -> statement.bindLong(index, value)
      is Int -> statement.bindLong(index, value.toLong())
      is Short -> statement.bindLong(index, value.toLong())
      is Float -> statement.bindDouble(index, value.toDouble())
      is Double -> statement.bindDouble(index, value)
      is Boolean -> statement.bindLong(index, if (value) 1L else 0L)
      is ByteArray -> statement.bindBlob(index, value)
      else -> statement.bindString(index, value.toString())
    }
  }
}
