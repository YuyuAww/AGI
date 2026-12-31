package com.yuyua.agi.data.graph

import com.yuyua.agi.data.db.GraphSchemaSql
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

/** 仅用于 JVM 单测的 SQLite JDBC 适配器：与 Room 共用 GraphSchemaSql DDL 与 GraphService 事务代码。 */
internal class JdbcGraphDatabase(path: String = ":memory:") : GraphDatabase, AutoCloseable {
    private val connection: Connection
    private val sqlDb = JdbcSqlDb()

    init {
        Class.forName("org.sqlite.JDBC")
        connection = DriverManager.getConnection("jdbc:sqlite:$path")
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA foreign_keys=ON")
            statement.execute("PRAGMA busy_timeout=5000")
        }
        GraphSchemaSql.createStatements.forEach { statement -> connection.createStatement().use { it.execute(statement) } }
    }

    override val readable: GraphSqlDb get() = sqlDb
    override fun writable(): GraphSqlDb = sqlDb

    override suspend fun <T> inTransaction(block: () -> T): T = synchronized(connection) {
        val ownTransaction = connection.autoCommit
        if (ownTransaction) connection.autoCommit = false
        try {
            val result = block()
            if (ownTransaction) connection.commit()
            result
        } catch (error: Throwable) {
            if (ownTransaction) connection.rollback()
            throw error
        } finally {
            if (ownTransaction) connection.autoCommit = true
        }
    }

    override fun close() = connection.close()

    private inner class JdbcSqlDb : GraphSqlDb {
        override fun execSQL(sql: String, args: Array<out Any?>) {
            connection.prepareStatement(sql).use { statement ->
                bind(statement, args)
                statement.execute()
            }
        }

        override fun update(sql: String, args: Array<out Any?>): Int =
            connection.prepareStatement(sql).use { statement ->
                bind(statement, args)
                statement.executeUpdate()
            }

        override fun queryRows(sql: String, args: Array<out Any?>): List<GraphRow> =
            connection.prepareStatement(sql).use { statement ->
                bind(statement, args)
                statement.executeQuery().use { rs ->
                    val count = rs.metaData.columnCount
                    val rows = ArrayList<GraphRow>()
                    while (rs.next()) {
                        rows.add(
                            GraphRow(
                                (1..count).map { i -> if (rs.getObject(i) == null) null else rs.getString(i) },
                            ),
                        )
                    }
                    rows
                }
            }

        private fun bind(statement: PreparedStatement, args: Array<out Any?>) {
            args.forEachIndexed { index, value ->
                when (value) {
                    is Long -> statement.setLong(index + 1, value)
                    is Int -> statement.setLong(index + 1, value.toLong())
                    is Boolean -> statement.setLong(index + 1, if (value) 1L else 0L)
                    is String -> statement.setString(index + 1, value)
                    else -> throw IllegalArgumentException("Unsupported SQL bind type")
                }
            }
        }
    }
}
