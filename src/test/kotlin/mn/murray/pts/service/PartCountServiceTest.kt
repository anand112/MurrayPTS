package mn.murray.pts.service

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import mn.murray.pts.db.Migrations
import mn.murray.pts.domain.AccessRoles
import mn.murray.pts.domain.Member
import mn.murray.pts.repository.PartCountRepository
import mn.murray.pts.repository.RoleRepository
import mn.murray.pts.repository.TeamRepository
import mn.murray.pts.repository.UserRepository
import org.jetbrains.exposed.sql.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PartCountServiceTest {

    private lateinit var ds: HikariDataSource

    @BeforeEach
    fun setUp(@TempDir dir: File) {
        ds = HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:${File(dir, "part-count-service.db").absolutePath}"
                connectionInitSql = "PRAGMA foreign_keys = ON"
                maximumPoolSize = 1
            },
        )
        Migrations.migrate(ds)
        Database.connect(ds)
        TeamRepository.upsert(Member("EMP0001", "Manager", "Operations", "Project Manager"))
        TeamRepository.upsert(Member("EMP0002", "Employee", "Workshop", "Engineer"))
        UserRepository.insert(
            employeeNumber = "EMP0001", name = "Manager", passwordHash = "x", access = "Admin",
            email = "", positionId = null, isSuperAdmin = false, mustChangePassword = false,
            roleId = RoleRepository.findByName(AccessRoles.OWNER)!!.id,
        )
        UserRepository.insert(
            employeeNumber = "EMP0002", name = "Employee", passwordHash = "x", access = "Viewer",
            email = "", positionId = null, isSuperAdmin = false, mustChangePassword = false,
            roleId = RoleRepository.findByName(AccessRoles.EMPLOYEE)!!.id,
        )
    }

    @AfterEach
    fun tearDown() = ds.close()

    @Test
    fun `only a manager may create or change assemblies and part lines`() {
        val deniedAssembly = PartCountService.saveAssembly("EMP0002", "", "Denied")
        assertFalse(deniedAssembly.saved)
        assertTrue(deniedAssembly.error.orEmpty().contains("permission"))
        assertTrue(PartCountService.assemblies().isEmpty())

        val assembly = PartCountService.saveAssembly("EMP0001", "", "Pump")
        assertTrue(assembly.saved)
        val id = assembly.assemblyId!!
        val line = PartCountService.savePartLine("EMP0001", id, "", "p-100", "2", "Housing")
        assertTrue(line.saved)
        assertEquals("P-100", line.partKey)
        val before = PartCountRepository.assembly(id)!!.lines.single()

        val deniedLine = PartCountService.savePartLine("EMP0002", id, "P-100", "P-200", "9", "changed")
        assertFalse(deniedLine.saved)
        assertEquals(before, PartCountRepository.assembly(id)!!.lines.single())
    }

    @Test
    fun `part lines normalize keys update in place and reject invalid or duplicate values`() {
        val assemblyId = PartCountService.saveAssembly("EMP0001", "", "Pump").assemblyId!!
        assertTrue(PartCountService.savePartLine("EMP0001", assemblyId, "", "p-100", "2", "Housing").saved)

        val updated = PartCountService.savePartLine("EMP0001", assemblyId, "P-100", "P-200", "3", "New")
        assertTrue(updated.saved)
        assertEquals("P-200", updated.partKey)
        val line = PartCountRepository.assembly(assemblyId)!!.lines.single()
        assertEquals("P-200", line.partKey)
        assertEquals(3, line.qtyPerAssembly)
        assertEquals("New", line.note)

        val invalid = PartCountService.savePartLine("EMP0001", assemblyId, "P-200", "P-200", "0", "ignored")
        assertFalse(invalid.saved)
        assertEquals(3, PartCountRepository.assembly(assemblyId)!!.lines.single().qtyPerAssembly)

        assertTrue(PartCountService.savePartLine("EMP0001", assemblyId, "", "P-300", "1", "").saved)
        val duplicate = PartCountService.savePartLine("EMP0001", assemblyId, "P-200", "p-300", "1", "")
        assertFalse(duplicate.saved)
        assertTrue(duplicate.error.orEmpty().contains("already listed"))
        assertEquals(2, PartCountRepository.assembly(assemblyId)!!.lines.size)
    }

    @Test
    fun `an unused assembly and its lines can be removed`() {
        val assemblyId = PartCountService.saveAssembly("EMP0001", "", "Pump").assemblyId!!
        assertTrue(PartCountService.savePartLine("EMP0001", assemblyId, "", "P-100", "1", "").saved)

        assertTrue(PartCountService.deletePartLine("EMP0001", assemblyId, "P-100").saved)
        assertTrue(PartCountService.deleteAssembly("EMP0001", assemblyId).saved)
        assertTrue(PartCountService.assemblies().isEmpty())
    }

    @Test
    fun `shipment management is permission checked and tracks expected quantities and receipt`() {
        val denied = PartCountService.createShipment("EMP0002", "Delivery", "2026-04-03")
        assertFalse(denied.saved)
        assertTrue(PartCountService.shipments().isEmpty())

        val invalidDate = PartCountService.createShipment("EMP0001", "Delivery", "not-a-date")
        assertFalse(invalidDate.saved)
        assertTrue(PartCountService.shipments().isEmpty())

        val created = PartCountService.createShipment("EMP0001", " Delivery A ", "2026-04-03")
        assertTrue(created.saved)
        val shipmentId = created.shipmentId!!
        assertTrue(PartCountService.saveExpectedQuantity("EMP0001", shipmentId, "bolt-m8", "12").saved)
        assertEquals(
            12,
            PartCountService.shipments().single().lines.single { it.partKey == "BOLT-M8" }.expectedQty,
        )
        assertTrue(PartCountService.saveCountedQuantity("EMP0001", shipmentId, "BOLT-M8", "10").saved)
        assertEquals(
            10,
            PartCountService.shipments().single().lines.single { it.partKey == "BOLT-M8" }.countedQty,
        )
        assertEquals(0L, PartCountService.calculation().parts.getValue("BOLT-M8").receivedQty)

        val negative = PartCountService.saveExpectedQuantity("EMP0001", shipmentId, "BOLT-M8", "-1")
        assertFalse(negative.saved)
        assertTrue(PartCountService.markShipmentReceived("EMP0002", shipmentId).error.orEmpty().contains("permission"))
        assertTrue(PartCountService.markShipmentReceived("EMP0001", shipmentId).saved)
        assertEquals("Received", PartCountRepository.shipment(shipmentId)!!.status)
        assertEquals(10L, PartCountService.calculation().parts.getValue("BOLT-M8").receivedQty)
        assertFalse(PartCountService.saveExpectedQuantity("EMP0001", shipmentId, "BOLT-M8", "5").saved)
    }

    @Test
    fun `only one received opening balance may be created`() {
        val first = PartCountService.createOpeningBalance("EMP0001")
        val second = PartCountService.createOpeningBalance("EMP0001")
        val denied = PartCountService.createOpeningBalance("EMP0002")

        assertTrue(first.saved)
        assertFalse(second.saved)
        assertFalse(denied.saved)
        val opening = PartCountService.shipments().single()
        assertTrue(opening.isOpeningBalance)
        assertEquals("Received", opening.status)
        assertEquals("Opening balance", opening.label)
    }

    @Test
    fun `orders calculate buildability and reject allocations beyond demand`() {
        val assemblyId = PartCountService.saveAssembly("EMP0001", "", "Pump").assemblyId!!
        assertTrue(PartCountService.savePartLine("EMP0001", assemblyId, "", "P-100", "2", "").saved)
        val orderId = PartCountService.createOrder("EMP0001", "", "Pump order", "2026-04-04").orderId!!
        val itemId = PartCountService.addOrderItem("EMP0001", orderId, assemblyId, "3").orderItemId!!
        val shipmentId = PartCountService.createShipment("EMP0001", "Delivery", "2026-04-03").shipmentId!!
        assertTrue(PartCountService.saveExpectedQuantity("EMP0001", shipmentId, "P-100", "10").saved)
        assertTrue(PartCountService.saveCountedQuantity("EMP0001", shipmentId, "P-100", "10").saved)
        assertTrue(PartCountService.markShipmentReceived("EMP0001", shipmentId).saved)

        assertTrue(PartCountService.saveAllocation("EMP0001", shipmentId, itemId, "P-100", "4").saved)
        val build = PartCountService.calculation().orders.getValue(itemId)
        assertEquals(2, build.buildableAssemblies)
        assertEquals(2L, build.parts.single().shortfallQty)

        val excessive = PartCountService.saveAllocation("EMP0001", shipmentId, itemId, "P-100", "7")
        assertFalse(excessive.saved)
        assertTrue(excessive.error.orEmpty().contains("demand"))
        assertEquals(4, PartCountService.allocations().single().qty)
        assertTrue(PartCountService.saveAllocation("EMP0001", shipmentId, itemId, "P-100", "0").saved)
        assertTrue(PartCountService.allocations().isEmpty())
    }

    @Test
    fun `rejects reduce available stock and undo restores it`() {
        val shipmentId = PartCountService.createShipment("EMP0001", "Delivery", "2026-04-03").shipmentId!!
        assertTrue(PartCountService.saveExpectedQuantity("EMP0001", shipmentId, "P-100", "10").saved)
        assertTrue(PartCountService.saveCountedQuantity("EMP0001", shipmentId, "P-100", "10").saved)
        assertTrue(PartCountService.markShipmentReceived("EMP0001", shipmentId).saved)

        assertFalse(
            PartCountService.createReject("EMP0002", shipmentId, "P-100", "2", "Damaged", "", "2026-04-04").saved,
        )
        val rejected = PartCountService.createReject(
            "EMP0001",
            shipmentId,
            "P-100",
            "4",
            "Damaged",
            "Bent edges",
            "2026-04-04",
        )
        assertTrue(rejected.saved)
        assertEquals(6L, PartCountService.calculation().surplus.getValue("P-100"))

        val excessive = PartCountService.createReject("EMP0001", shipmentId, "P-100", "7", "Damaged", "", "2026-04-04")
        assertFalse(excessive.saved)
        assertEquals(6L, PartCountService.calculation().surplus.getValue("P-100"))

        assertTrue(PartCountService.deleteReject("EMP0001", rejected.rejectId!!).saved)
        assertEquals(10L, PartCountService.calculation().surplus.getValue("P-100"))
    }
}
