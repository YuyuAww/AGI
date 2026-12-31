package com.yuyua.agi.data.db

/** 图谱建表 DDL 的纯 Kotlin 来源；Room 迁移与 JVM SQLite 契约测试共用同一组语句。 */
internal object GraphSchemaSql {
    val createStatements: List<String> = listOf(
        """CREATE TABLE IF NOT EXISTS graph_space (owner TEXT NOT NULL, project TEXT NOT NULL, epoch INTEGER NOT NULL, rev INTEGER NOT NULL, PRIMARY KEY(owner, project))""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_node (owner TEXT NOT NULL, project TEXT NOT NULL, nid TEXT NOT NULL, kind TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY(owner, project, nid), FOREIGN KEY(owner, project) REFERENCES graph_space(owner, project) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE UNIQUE INDEX IF NOT EXISTS index_graph_node_owner_project_nid_kind ON graph_node(owner, project, nid, kind)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_alias (owner TEXT NOT NULL, project TEXT NOT NULL, term TEXT NOT NULL, nid TEXT NOT NULL, PRIMARY KEY(owner, project, term, nid), FOREIGN KEY(owner, project, nid) REFERENCES graph_node(owner, project, nid) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_alias_owner_project_nid ON graph_alias(owner, project, nid)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_source (owner TEXT NOT NULL, project TEXT NOT NULL, sid TEXT NOT NULL, kind TEXT NOT NULL, locator TEXT NOT NULL, expires_at INTEGER NOT NULL, granted INTEGER NOT NULL, PRIMARY KEY(owner, project, sid), FOREIGN KEY(owner, project) REFERENCES graph_space(owner, project) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_fact (owner TEXT NOT NULL, project TEXT NOT NULL, fid TEXT NOT NULL, sub TEXT NOT NULL, sk TEXT NOT NULL, pred TEXT NOT NULL, obj TEXT NOT NULL, ok TEXT NOT NULL, sid TEXT NOT NULL, since INTEGER NOT NULL, until_ts INTEGER NOT NULL, closed INTEGER, slot TEXT, PRIMARY KEY(owner, project, fid), FOREIGN KEY(owner, project, sub, sk) REFERENCES graph_node(owner, project, nid, kind) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(owner, project, obj, ok) REFERENCES graph_node(owner, project, nid, kind) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(owner, project, sid) REFERENCES graph_source(owner, project, sid) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_sub_sk ON graph_fact(owner, project, sub, sk)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_obj_ok ON graph_fact(owner, project, obj, ok)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_sid ON graph_fact(owner, project, sid)""".trimIndent(),
        """CREATE UNIQUE INDEX IF NOT EXISTS index_graph_fact_owner_project_sub_pred_slot ON graph_fact(owner, project, sub, pred, slot)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_sub_pred_closed ON graph_fact(owner, project, sub, pred, closed)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_obj_pred_closed ON graph_fact(owner, project, obj, pred, closed)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_fact_owner_project_until_ts ON graph_fact(owner, project, until_ts)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_receipt (owner TEXT NOT NULL, project TEXT NOT NULL, rid TEXT NOT NULL, digest TEXT NOT NULL, fid TEXT NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(owner, project, rid), FOREIGN KEY(owner, project, fid) REFERENCES graph_fact(owner, project, fid) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_receipt_owner_project_fid ON graph_receipt(owner, project, fid)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS graph_proposal (owner TEXT NOT NULL, project TEXT NOT NULL, proposal_id TEXT NOT NULL, digest TEXT NOT NULL, rid TEXT NOT NULL, sub TEXT NOT NULL, pred TEXT NOT NULL, obj TEXT NOT NULL, sid TEXT NOT NULL, until_ts INTEGER NOT NULL, replace_existing INTEGER NOT NULL, expected_epoch INTEGER NOT NULL, expected_rev INTEGER NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, status TEXT NOT NULL, committed_fid TEXT, PRIMARY KEY(owner, project, proposal_id), FOREIGN KEY(owner, project, sid) REFERENCES graph_source(owner, project, sid) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_proposal_owner_project_sid ON graph_proposal(owner, project, sid)""".trimIndent(),
        """CREATE INDEX IF NOT EXISTS index_graph_proposal_owner_project_status ON graph_proposal(owner, project, status)""".trimIndent(),
    )
}
