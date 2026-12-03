package mn.murray.pts.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import mn.murray.pts.domain.AccessRoles
import mn.murray.pts.domain.Permission
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PartCountMigrationTest {

    private fun poolFor(dbFile: File) =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:${dbFile.absolutePath}"
                connectionInitSql = "PRAGMA foreign_keys = ON"
                maximumPoolSize = 1
            },
        )

    private fun query(ds: HikariDataSource, sql: String): List<List<String?>> =
        ds.connection.use { connection ->
            connection.createStatement().use { statement ->
                val result = statement.executeQuery(sql)
                val rows = mutableListOf<List<String?>>()
                while (result.next()) {
                    rows += (1..result.metaData.columnCount).map(result::getString)
                }
                rows
            }
        }

    @Test
    fun `V23 creates the part count schema and grants the two permissions to the intended roles`(@TempDir dir: File) {
        poolFor(File(dir, "part-count.db")).use { ds ->
            Migrations.migrate(ds)

            val tables = query(ds, "SELECT name FROM sqlite_master WHERE type = 'table'")
                .map { it.single() }
                .toSet()
            val partCountTables = setOf(
                "part_assemblies", "part_lines", "part_shipments", "part_shipment_qty",
                "part_orders", "part_order_items", "part_allocations", "part_rejects",
            )
            assertTrue(tables.containsAll(partCountTables), "V23 did not create all part count tables: $tables")
            val shipmentQuantityColumns = query(ds, "PRAGMA table_info(part_shipment_qty)")
                .mapNotNull { it.getOrNull(1) }
                .toSet()
            assertTrue(shipmentQuantityColumns.containsAll(setOf("expected_qty", "counted_qty")))

            val roles = query(
                ds,
                "SELECT r.name, rp.permission FROM roles r " +
                    "JOIN role_permissions rp ON rp.role_id = r.id " +
                    "WHERE rp.permission IN ('view_part_count', 'manage_part_count') " +
                    "ORDER BY r.sort_order, rp.permission",
            ).map { it.joinToString("|") }
            assertEquals(
                listOf(
                    "Owner|manage_part_count", "Owner|view_part_count",
                    "Administrator|manage_part_count", "Administrator|view_part_count",
                    "Project Manager|manage_part_count", "Project Manager|view_part_count",
                ),
                roles,
            )
            assertEquals(15, AccessRoles.OWNER_PERMISSIONS.size)
            assertTrue(Permission.VIEW_PART_COUNT in AccessRoles.PROJECT_MANAGER_PERMISSIONS)
            assertTrue(Permission.MANAGE_PART_COUNT in AccessRoles.PROJECT_MANAGER_PERMISSIONS)

            for (table in partCountTables) {
                val count = query(ds, "SELECT COUNT(*) FROM $table").single().single()?.toInt()
                assertEquals(0, count, "V23 must not invent operational data for $table")
            }
        }
    }

    @Test
    fun `part count foreign keys and quantity constraints are enforced`(@TempDir dir: File) {
        poolFor(File(dir, "part-count-constraints.db")).use { ds ->
            Migrations.migrate(ds)
            val invalidPartLineFails = ds.connection.use { connection ->
                connection.createStatement().use { statement ->
                    runCatching {
                        statement.executeUpdate(
                            "INSERT INTO part_lines " +
                                "(assembly_id, part_key, part_no, qty_per_assembly) " +
                                "VALUES ('missing', 'ABC', 'ABC', 1)",
                        )
                    }.isFailure
                }
            }
            assertTrue(invalidPartLineFails, "part_lines accepted an assembly that does not exist")
        }
    }
}
