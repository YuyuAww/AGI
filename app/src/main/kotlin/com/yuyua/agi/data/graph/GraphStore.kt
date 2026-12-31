package com.yuyua.agi.data.graph

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import com.yuyua.agi.data.db.AgiDatabase

/** 与引擎无关的最小行视图，便于在本地 JVM 用 SQLite JDBC 覆盖同一套事务逻辑。 */
internal class GraphRow(private val values: List<String?>) {
    fun string(index: Int): String = requireNotNull(values[index])
    fun long(index: Int): Long = requireNotNull(values[index]).toLong()
    fun isNull(index: Int): Boolean = values[index] == null
}

internal interface GraphSqlDb {
    fun execSQL(sql: String, args: Array<out Any?> = emptyArray())
    fun update(sql: String, args: Array<out Any?>): Int
    fun queryRows(sql: String, args: Array<out Any?> = emptyArray()): List<GraphRow>
}

internal interface GraphDatabase {
    val readable: GraphSqlDb
    fun writable(): GraphSqlDb
    suspend fun <T> inTransaction(block: () -> T): T
}

internal class RoomGraphDatabase(private val db: AgiDatabase) : GraphDatabase {
    override val readable: GraphSqlDb = SupportGraphSql(db.openHelper.readableDatabase)
    override fun writable(): GraphSqlDb = SupportGraphSql(db.openHelper.writableDatabase)
    override suspend fun <T> inTransaction(block: () -> T): T = db.withTransaction { block() }

    private class SupportGraphSql(private val sdb: SupportSQLiteDatabase) : GraphSqlDb {
        override fun execSQL(sql: String, args: Array<out Any?>) {
            if (args.isEmpty()) sdb.execSQL(sql) else sdb.execSQL(sql, args)
        }

        override fun update(sql: String, args: Array<out Any?>): Int {
            sdb.compileStatement(sql).use { statement ->
                bind(statement, args)
                return statement.executeUpdateDelete()
            }
        }

        override fun queryRows(sql: String, args: Array<out Any?>): List<GraphRow> {
            val cursor = if (args.isEmpty()) sdb.query(sql) else sdb.query(sql, args)
            return cursor.use { c ->
                val out = ArrayList<GraphRow>()
                while (c.moveToNext()) {
                    out.add(
                        GraphRow(
                            (0 until c.columnCount).map { i -> if (c.isNull(i)) null else c.getString(i) },
                        ),
                    )
                }
                out
            }
        }

        private fun bind(statement: SupportSQLiteStatement, args: Array<out Any?>) {
            args.forEachIndexed { index, value ->
                when (value) {
                    is Long -> statement.bindLong(index + 1, value)
                    is Int -> statement.bindLong(index + 1, value.toLong())
                    is Boolean -> statement.bindLong(index + 1, if (value) 1L else 0L)
                    is String -> statement.bindString(index + 1, value)
                    else -> throw IllegalArgumentException("Unsupported SQL bind type")
                }
            }
        }
    }
}
