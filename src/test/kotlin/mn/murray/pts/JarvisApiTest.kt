package mn.murray.pts

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import mn.murray.pts.config.AppConfig
import mn.murray.pts.db.Migrations
import mn.murray.pts.domain.AccessRoles
import mn.murray.pts.domain.Member
import mn.murray.pts.domain.Permission
import mn.murray.pts.repository.ProjectRepository
import mn.murray.pts.repository.RoleRepository
import mn.murray.pts.repository.SessionRepository
import mn.murray.pts.repository.TaskRepository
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
import java.time.LocalDate
import java.time.ZoneOffset

class JarvisApiTest {

    private lateinit var dataSource: HikariDataSource
    private val token = "test-jarvis-token-with-more-than-32-characters"
    private val serviceEmployee = "EMP9100"
    private val teammate = "EMP9101"
    private val superAdmin = "EMP9102"

    @BeforeEach
    fun setUp(@TempDir dir: File) {
        dataSource = HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = "jdbc:sqlite:${File(dir, "jarvis-api.db").absolutePath}"
                connectionInitSql = "PRAGMA foreign_keys = ON"
                maximumPoolSize = 1
            }
        )
        Migrations.migrate(dataSource)
        Database.connect(dataSource)

        TeamRepository.upsert(Member(serviceEmployee, "Service Account", "Operations", "Coordinator"))
        TeamRepository.upsert(Member(teammate, "Teammate", "Engineering", "Engineer"))
        TeamRepository.upsert(Member(superAdmin, "Admin", "IT", "Administrator"))

        val employeeRole = RoleRepository.findByName(AccessRoles.EMPLOYEE)!!
        UserRepository.insert(
            employeeNumber = serviceEmployee,
            name = "Service Account",
            passwordHash = "not-for-api",
            access = "Viewer",
            email = "service@example.invalid",
            positionId = null,
            isSuperAdmin = false,
            mustChangePassword = false,
            roleId = employeeRole.id,
        )
        UserRepository.insert(
            employeeNumber = teammate,
            name = "Teammate",
            passwordHash = "not-for-api",
            access = "Viewer",
            email = "teammate@example.invalid",
            positionId = null,
            isSuperAdmin = false,
            mustChangePassword = false,
            roleId = employeeRole.id,
        )
        UserRepository.insert(
            employeeNumber = superAdmin,
            name = "Admin",
            passwordHash = "not-for-api",
            access = "Admin",
            email = "admin@example.invalid",
            positionId = null,
            isSuperAdmin = true,
            mustChangePassword = false,
            roleId = RoleRepository.findByName(AccessRoles.OWNER)!!.id,
        )

        System.setProperty("pts.jarvis.api.token", token)
        System.setProperty("pts.jarvis.api.employee", serviceEmployee)
    }

    @AfterEach
    fun tearDown() {
        System.clearProperty("pts.jarvis.api.token")
        System.clearProperty("pts.jarvis.api.employee")
        dataSource.close()
    }

    private fun io.ktor.client.request.HttpRequestBuilder.withBearer() {
        header(HttpHeaders.Authorization, "Bearer $token")
    }

    @Test
    fun `bearer authentication is required and a PTS session cookie is not accepted`() = testApplication {
        application { routing { jarvisApiRoute() } }

        val anonymous = client.get("$JARVIS_API_PREFIX/projects")
        val cookieOnly = client.get("$JARVIS_API_PREFIX/projects") {
            header(HttpHeaders.Cookie, "${AppConfig.sessionCookieName}=${SessionRepository.create(serviceEmployee, 12)}")
        }

        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
        assertEquals(HttpStatusCode.Unauthorized, cookieOnly.status)
        assertTrue(anonymous.bodyAsText().contains("\"error\":\"unauthorized\""))
    }

    @Test
    fun `invalid bearer token and over-privileged service identities are refused`() = testApplication {
        application { routing { jarvisApiRoute() } }

        val invalid = client.get("$JARVIS_API_PREFIX/projects") {
            header(HttpHeaders.Authorization, "Bearer incorrect")
        }
        RoleRepository.setRole(serviceEmployee, RoleRepository.findByName(AccessRoles.OWNER)!!.id)
        val overPrivileged = client.get("$JARVIS_API_PREFIX/projects") { withBearer() }
        System.setProperty("pts.jarvis.api.employee", superAdmin)
        val adminIdentity = client.get("$JARVIS_API_PREFIX/projects") { withBearer() }

        assertEquals(HttpStatusCode.Unauthorized, invalid.status)
        assertEquals(HttpStatusCode.Forbidden, overPrivileged.status)
        assertEquals(HttpStatusCode.Forbidden, adminIdentity.status)
    }

    @Test
    fun `project and task feeds paginate while returning only allowlisted fields`() = testApplication {
        application { routing { jarvisApiRoute() } }
        val firstProjectId = ProjectRepository.insert(
            code = "S-91",
            name = "First Project",
            status = "In progress",
            progress = 25,
            managerEmpNo = serviceEmployee,
            due = "2027-01-01",
            type = "Site projects",
            client = "Confidential Client",
            revenue = 900000.0,
        )
        ProjectRepository.insert(
            code = "S-92",
            name = "Second Project",
            status = "Not started",
            progress = 0,
            managerEmpNo = serviceEmployee,
            due = "2027-02-01",
            type = "Site projects",
        )
        TaskRepository.insert(
            kind = "ASSIGNED",
            title = "Service task",
            projectId = firstProjectId,
            due = "2027-01-01",
            priority = "High",
            assigneeEmpNo = serviceEmployee,
            status = "In progress",
            bucketId = null,
            started = "",
        )
        TaskRepository.insert(
            kind = "ASSIGNED",
            title = "Teammate-only task",
            projectId = firstProjectId,
            due = "2027-01-02",
            priority = "Low",
            assigneeEmpNo = teammate,
            status = "Not started",
            bucketId = null,
            started = "",
        )

        val projectPage = client.get("$JARVIS_API_PREFIX/projects?page=2&pageSize=1") { withBearer() }
        val projectDetail = client.get("$JARVIS_API_PREFIX/projects/$firstProjectId") { withBearer() }
        val missingProject = client.get("$JARVIS_API_PREFIX/projects/99999") { withBearer() }
        val tasks = client.get("$JARVIS_API_PREFIX/tasks?pageSize=1") { withBearer() }
        val projectTasks = client.get("$JARVIS_API_PREFIX/tasks?projectId=$firstProjectId") { withBearer() }
        val invalidPagination = client.get("$JARVIS_API_PREFIX/projects?page=0") { withBearer() }

        assertEquals(HttpStatusCode.OK, projectPage.status)
        assertTrue(projectPage.headers[HttpHeaders.ContentType].orEmpty().contains("application/json"))
        assertTrue(projectPage.bodyAsText().contains("\"total\":2"))
        assertTrue(projectPage.bodyAsText().contains("\"name\":\"Second Project\""))
        assertEquals(HttpStatusCode.OK, projectDetail.status)
        assertTrue(projectDetail.bodyAsText().contains("\"id\":$firstProjectId"))
        assertFalse(projectDetail.bodyAsText().contains("Confidential Client"))
        assertEquals(HttpStatusCode.NotFound, missingProject.status)
        assertTrue(missingProject.bodyAsText().contains("\"error\":\"project_not_found\""))
        assertFalse(projectPage.bodyAsText().contains("Confidential Client"))
        assertFalse(projectPage.bodyAsText().contains("revenue"))
        assertEquals(HttpStatusCode.OK, tasks.status)
        assertTrue(tasks.bodyAsText().contains("\"total\":1"))
        assertTrue(tasks.bodyAsText().contains("Service task"))
        assertFalse(tasks.bodyAsText().contains("Teammate-only task"))
        assertFalse(tasks.bodyAsText().contains("assignee"))
        assertFalse(tasks.bodyAsText().contains("not-for-api"))
        assertTrue(tasks.headers[HttpHeaders.CacheControl].orEmpty().contains("no-store"))
        assertTrue(projectTasks.bodyAsText().contains("\"total\":2"))
        assertTrue(projectTasks.bodyAsText().contains("Teammate-only task"))
        assertTrue(projectPage.bodyAsText().contains("\"page\":2"))
        assertTrue(projectPage.bodyAsText().contains("\"pageSize\":1"))
        assertEquals(HttpStatusCode.BadRequest, invalidPagination.status)
    }

    @Test
    fun `team endpoint enforces the team permission and exposes no account fields`() = testApplication {
        application { routing { jarvisApiRoute() } }
        val noTeamRole = RoleRepository.create("Jarvis without team access", emptySet())!!
        RoleRepository.setRole(serviceEmployee, noTeamRole.id)

        val forbidden = client.get("$JARVIS_API_PREFIX/team") { withBearer() }
        RoleRepository.setRole(serviceEmployee, RoleRepository.findByName(AccessRoles.EMPLOYEE)!!.id)
        val allowed = client.get("$JARVIS_API_PREFIX/team?pageSize=1") { withBearer() }

        assertEquals(HttpStatusCode.Forbidden, forbidden.status)
        assertEquals(HttpStatusCode.OK, allowed.status)
        assertTrue(allowed.bodyAsText().contains("\"name\":\"Service Account\""))
        assertFalse(allowed.bodyAsText().contains(serviceEmployee))
        assertFalse(allowed.bodyAsText().contains("password"))
        assertFalse(allowed.bodyAsText().contains("email"))
        assertTrue(allowed.bodyAsText().contains("\"total\":3"))
    }

    @Test
    fun `overdue tasks and summaries use the service account task scope and GET routes cannot write`() = testApplication {
        application {
            install(StatusPages) {
                status(HttpStatusCode.MethodNotAllowed) { call, _ ->
                    call.respondJarvisError(
                        HttpStatusCode.MethodNotAllowed,
                        "method_not_allowed",
                        "This API is read-only.",
                    )
                }
            }
            routing { jarvisApiRoute() }
        }
        val projectId = ProjectRepository.insert(
            code = "S-93",
            name = "Due project",
            status = "In progress",
            progress = 10,
            managerEmpNo = serviceEmployee,
            due = "2027-01-01",
            type = "Site projects",
        )
        val today = LocalDate.now(ZoneOffset.UTC)
        val yesterday = today.minusDays(1).toString()
        val tomorrow = today.plusDays(1).toString()
        TaskRepository.insert("ASSIGNED", "Overdue task", projectId, yesterday, "High", serviceEmployee, "In progress", null, "")
        TaskRepository.insert("ASSIGNED", "Completed task", projectId, yesterday, "Medium", serviceEmployee, "Completed", null, "")
        TaskRepository.insert("ASSIGNED", "Teammate overdue task", projectId, yesterday, "High", teammate, "Blocked", null, "")
        TaskRepository.insert("OTHER", "Future backlog task", null, tomorrow, "Low", serviceEmployee, "Not started", null, "")

        val overdue = client.get("$JARVIS_API_PREFIX/tasks/overdue") { withBearer() }
        val projectOverdue = client.get("$JARVIS_API_PREFIX/tasks/overdue?projectId=$projectId") { withBearer() }
        val summary = client.get("$JARVIS_API_PREFIX/summary") { withBearer() }
        val post = client.post("$JARVIS_API_PREFIX/projects") { withBearer() }

        assertEquals(HttpStatusCode.OK, overdue.status)
        assertTrue(overdue.bodyAsText().contains("Overdue task"))
        assertFalse(overdue.bodyAsText().contains("Completed task"))
        assertFalse(overdue.bodyAsText().contains("Teammate overdue task"))
        assertTrue(projectOverdue.bodyAsText().contains("Teammate overdue task"))
        assertEquals(HttpStatusCode.OK, summary.status)
        assertTrue(summary.bodyAsText().contains("\"projectCount\":1"))
        assertTrue(summary.bodyAsText().contains("\"taskCount\":3"))
        assertTrue(summary.bodyAsText().contains("\"completedTaskCount\":1"))
        assertTrue(summary.bodyAsText().contains("\"overdueTaskCount\":1"))
        assertEquals(HttpStatusCode.MethodNotAllowed, post.status)
        assertEquals("GET", post.headers[HttpHeaders.Allow])
        assertTrue(post.bodyAsText().contains("\"error\":\"method_not_allowed\""))
    }

    @Test
    fun `unconfigured API fails closed`() = testApplication {
        application { routing { jarvisApiRoute() } }
        System.setProperty("pts.jarvis.api.token", "")

        val response = client.get("$JARVIS_API_PREFIX/projects")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertTrue(response.bodyAsText().contains("\"error\":\"api_not_configured\""))
    }
}
