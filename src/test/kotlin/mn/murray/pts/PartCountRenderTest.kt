package mn.murray.pts

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.html.DIV
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import mn.murray.pts.config.AppConfig
import mn.murray.pts.db.Migrations
import mn.murray.pts.domain.AccessRoles
import mn.murray.pts.domain.Member
import mn.murray.pts.repository.RoleRepository
import mn.murray.pts.repository.PartAssemblyRecord
import mn.murray.pts.repository.PartAllocationRecord
import mn.murray.pts.repository.PartLineRecord
import mn.murray.pts.repository.PartOrderItemRecord
import mn.murray.pts.repository.PartOrderRecord
import mn.murray.pts.repository.PartRejectRecord
import mn.murray.pts.repository.PartShipmentLineRecord
import mn.murray.pts.repository.PartShipmentRecord
import mn.murray.pts.repository.SessionRepository
import mn.murray.pts.repository.TeamRepository
import mn.murray.pts.repository.UserRepository
import mn.murray.pts.service.PartCountAllocation
import mn.murray.pts.service.PartCountAssembly
import mn.murray.pts.service.PartCountEngine
import mn.murray.pts.service.PartCountOrderItem
import mn.murray.pts.service.PartCountRequirement
import mn.murray.pts.service.PartCountReject
import mn.murray.pts.service.PartCountShipment
import mn.murray.pts.service.PartShipmentStatus
import org.jetbrains.exposed.sql.Database
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PartCountRenderTest {

    private lateinit var ds: HikariDataSource

    @BeforeEach
    fun setUp(@TempDir dir: File) {
        ds = HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:${File(dir, "part-count-render.db").absolutePath}"
                connectionInitSql = "PRAGMA foreign_keys = ON"
                maximumPoolSize = 1
            },
        )
        Migrations.migrate(ds)
        Database.connect(ds)
        TeamRepository.upsert(Member("EMP0001", "Manager", "Operations", "Project Manager"))
        TeamRepository.upsert(Member("EMP0002", "Employee", "Workshop", "Engineer"))
        UserRepository.insert(
            employeeNumber = "EMP0001", name = "Manager", passwordHash = "x", access = "Manager",
            email = "", positionId = null, isSuperAdmin = false, mustChangePassword = false,
            roleId = RoleRepository.findByName(AccessRoles.PROJECT_MANAGER)!!.id,
        )
        UserRepository.insert(
            employeeNumber = "EMP0002", name = "Employee", passwordHash = "x", access = "Viewer",
            email = "", positionId = null, isSuperAdmin = false, mustChangePassword = false,
            roleId = RoleRepository.findByName(AccessRoles.EMPLOYEE)!!.id,
        )
    }

    @AfterEach
    fun tearDown() = ds.close()

    private fun render(block: DIV.() -> Unit): String = createHTML().div(block = block)

    private fun cookie(employeeNumber: String): String =
        "${AppConfig.sessionCookieName}=${SessionRepository.create(employeeNumber, ttlHours = 12)}"

    @Test
    fun `page prints all six tabs and a safe status message`() {
        val html = render {
            partCountContent(
                tab = PartCountTab.SHIPMENTS,
                canManage = false,
                notice = PartCountNotice.RECEIVED,
            )
        }

        assertEquals(6, Regex("class=\"ftab").findAll(html).count())
        PartCountTab.entries.forEach { tab ->
            assertTrue(html.contains("href=\"/app/part-count?tab=${tab.key}\""), "missing ${tab.label} tab")
        }
        assertTrue(Regex("""class="ftab active"[^>]*>Shipments</a>""").containsMatchIn(html))
        assertTrue(html.contains("Shipment marked received."))
        assertTrue(html.contains("Read-only access."))
        assertFalse(html.contains("<form"), "a read-only shell offered a write form")
    }

    @Test
    fun `route allows the project manager and redirects an employee without the permission`() = testApplication {
        application { routing { partCountRoute() } }

        val manager = client.get("/app/part-count?tab=assemblies&notice=saved") {
            header(HttpHeaders.Cookie, cookie("EMP0001"))
        }
        val employee = createClient { followRedirects = false }.use { noRedirectClient ->
            noRedirectClient.get("/app/part-count") {
                header(HttpHeaders.Cookie, cookie("EMP0002"))
            }
        }

        assertEquals(HttpStatusCode.OK, manager.status)
        assertTrue(manager.bodyAsText().contains("<h2>Assemblies</h2>"))
        assertTrue(manager.bodyAsText().contains("Part count changes saved."))
        assertEquals(HttpStatusCode.Found, employee.status)
        assertEquals("/app/projects", employee.headers[HttpHeaders.Location])
    }

    @Test
    fun `assembly rows offer live editable cells and confirmed deletes only to managers`() {
        val assembly = PartAssemblyRecord(
            id = "assembly-a",
            name = "Pump",
            createdAt = "",
            lines = listOf(PartLineRecord("P-100", "P-100", 2, "Housing", 0)),
        )
        val managerHtml = render {
            partCountContent(PartCountTab.ASSEMBLIES, canManage = true, assemblies = listOf(assembly))
        }
        val employeeHtml = render {
            partCountContent(PartCountTab.ASSEMBLIES, canManage = false, assemblies = listOf(assembly))
        }

        assertTrue(managerHtml.contains("data-live-target=\"#part-count-panel\""))
        assertTrue(managerHtml.contains("data-autosubmit=\"true\""))
        assertTrue(managerHtml.contains("data-confirm=\"Delete assembly"))
        assertTrue(managerHtml.contains("data-confirm=\"Remove P-100"))
        assertTrue(managerHtml.contains("id=\"pc-line-part-no-assembly-a-0\""))
        assertFalse(employeeHtml.contains("<form"), "a read-only assembly view offered mutation forms")
        assertFalse(employeeHtml.contains("data-confirm"), "a read-only assembly view offered delete controls")
    }

    @Test
    fun `shipment cards expose expected edits and receipt only to managers`() {
        val shipment = PartShipmentRecord(
            id = "shipment-a",
            label = "Delivery A",
            shipmentDate = "2026-04-03",
            status = "Expected",
            isOpeningBalance = false,
            createdAt = "",
            lines = listOf(PartShipmentLineRecord("BOLT-M8", 12, 0)),
        )
        val managerHtml = render {
            partCountContent(PartCountTab.SHIPMENTS, canManage = true, shipments = listOf(shipment))
        }
        val employeeHtml = render {
            partCountContent(PartCountTab.SHIPMENTS, canManage = false, shipments = listOf(shipment))
        }

        assertTrue(managerHtml.contains("Delivery A"))
        assertTrue(managerHtml.contains("name=\"expectedQty\""))
        assertTrue(managerHtml.contains("data-autosubmit=\"true\""))
        assertTrue(managerHtml.contains("href=\"/app/part-count?tab=count-shipment&amp;shipment=shipment-a\""))
        assertTrue(managerHtml.contains("/app/part-count/shipments/expected-quantity"))
        assertFalse(employeeHtml.contains("<form"), "a read-only shipment view offered mutation forms")
        assertTrue(employeeHtml.contains("BOLT-M8"))
    }

    @Test
    fun `count shipment page edits counts and only offers receipt to managers`() {
        val shipment = PartShipmentRecord(
            id = "shipment-a",
            label = "Delivery A",
            shipmentDate = "2026-04-03",
            status = "Expected",
            isOpeningBalance = false,
            createdAt = "",
            lines = listOf(PartShipmentLineRecord("BOLT-M8", 12, 8)),
        )
        val managerHtml = render {
            partCountContent(
                PartCountTab.COUNT_SHIPMENT,
                canManage = true,
                shipments = listOf(shipment),
                selectedShipmentId = shipment.id,
            )
        }
        val employeeHtml = render {
            partCountContent(
                PartCountTab.COUNT_SHIPMENT,
                canManage = false,
                shipments = listOf(shipment),
                selectedShipmentId = shipment.id,
            )
        }

        assertTrue(managerHtml.contains("name=\"countedQty\""))
        assertTrue(managerHtml.contains("/app/part-count/shipments/counted-quantity"))
        assertTrue(managerHtml.contains("data-confirm=\"Mark Delivery A as received?"))
        assertFalse(employeeHtml.contains("<form"), "a read-only count view offered mutation forms")
        assertTrue(employeeHtml.contains("8"))
    }

    @Test
    fun `orders show buildability and allocation controls only to managers`() {
        val assembly = PartAssemblyRecord(
            id = "assembly-a",
            name = "Pump",
            createdAt = "",
            lines = listOf(PartLineRecord("P-100", "P-100", 2, "", 0)),
        )
        val shipment = PartShipmentRecord(
            id = "shipment-a",
            label = "Delivery A",
            shipmentDate = "2026-04-03",
            status = "Received",
            isOpeningBalance = false,
            createdAt = "",
            lines = listOf(PartShipmentLineRecord("P-100", 10, 10)),
        )
        val item = PartOrderItemRecord("item-a", assembly.id, 3)
        val order = PartOrderRecord("order-a", null, "Pump order", "2026-04-04", "", listOf(item))
        val allocation = PartAllocationRecord(shipment.id, item.id, "P-100", 4)
        val calculation = PartCountEngine.calculate(
            assemblies = listOf(PartCountAssembly(assembly.id, listOf(PartCountRequirement("P-100", "P-100", 2)))),
            shipments = listOf(
                PartCountShipment(shipment.id, PartShipmentStatus.RECEIVED, countedQuantities = mapOf("P-100" to 10)),
            ),
            orderItems = listOf(PartCountOrderItem(item.id, assembly.id, 3)),
            allocations = listOf(PartCountAllocation(shipment.id, item.id, "P-100", 4)),
            rejects = emptyList(),
        )
        val managerHtml = render {
            partCountContent(
                PartCountTab.ORDERS,
                canManage = true,
                orders = listOf(order),
                assemblies = listOf(assembly),
                shipments = listOf(shipment),
                allocations = listOf(allocation),
                calculation = calculation,
            )
        }
        val employeeHtml = render {
            partCountContent(
                PartCountTab.ORDERS,
                canManage = false,
                orders = listOf(order),
                assemblies = listOf(assembly),
                shipments = listOf(shipment),
                allocations = listOf(allocation),
                calculation = calculation,
            )
        }

        assertTrue(managerHtml.contains("2 of 3 buildable"))
        assertTrue(managerHtml.contains("/app/part-count/allocations/save"))
        assertTrue(managerHtml.contains("Delete order"))
        assertFalse(employeeHtml.contains("<form"), "a read-only orders view offered mutation forms")
        assertTrue(employeeHtml.contains("Pump order"))
    }

    @Test
    fun `surplus reports available stock and rejects can only be undone by managers`() {
        val calculation = PartCountEngine.calculate(
            assemblies = emptyList(),
            shipments = listOf(
                PartCountShipment("shipment-a", PartShipmentStatus.RECEIVED, countedQuantities = mapOf("P-100" to 10)),
            ),
            orderItems = emptyList(),
            allocations = emptyList(),
            rejects = listOf(PartCountReject("shipment-a", "P-100", "P-100", 4)),
        )
        val surplusHtml = render {
            partCountContent(PartCountTab.SURPLUS, canManage = false, calculation = calculation)
        }
        val reject = PartRejectRecord(
            id = "reject-a",
            partKey = "P-100",
            partNo = "P-100",
            description = "Bent edges",
            shipmentId = "shipment-a",
            qty = 4,
            reason = "Damaged",
            rejectDate = "2026-04-04",
        )
        val shipment = PartShipmentRecord(
            id = "shipment-a",
            label = "Delivery A",
            shipmentDate = "2026-04-03",
            status = "Received",
            isOpeningBalance = false,
            createdAt = "",
            lines = listOf(PartShipmentLineRecord("P-100", 10, 10)),
        )
        val managerHtml = render {
            partCountContent(PartCountTab.REJECTS, true, rejects = listOf(reject), shipments = listOf(shipment))
        }
        val employeeHtml = render {
            partCountContent(PartCountTab.REJECTS, false, rejects = listOf(reject), shipments = listOf(shipment))
        }

        assertTrue(surplusHtml.contains("P-100"))
        assertTrue(surplusHtml.contains("6"))
        assertTrue(managerHtml.contains("/app/part-count/rejects/create"))
        assertTrue(managerHtml.contains("data-confirm=\"Undo this reject"))
        assertFalse(employeeHtml.contains("<form"), "a read-only rejects view offered mutation forms")
        assertTrue(employeeHtml.contains("Bent edges"))
    }
}
