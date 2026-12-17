package mn.murray.pts

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mn.murray.pts.config.AppConfig
import mn.murray.pts.domain.Permission
import mn.murray.pts.domain.Project
import mn.murray.pts.domain.STATUS_COMPLETED
import mn.murray.pts.domain.TaskItem
import mn.murray.pts.repository.UserRepository
import mn.murray.pts.security.Authorization
import mn.murray.pts.service.ProjectService
import mn.murray.pts.service.TaskService
import mn.murray.pts.service.UserService
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

internal const val JARVIS_API_PREFIX = "/api/v1/jarvis"

private const val DEFAULT_PAGE_SIZE = 50
private const val MAX_PAGE_SIZE = 100
private const val MIN_API_TOKEN_LENGTH = 32

private val apiJson = Json { explicitNulls = false }

@Serializable
private data class ApiError(val error: String, val message: String)

@Serializable
private data class Page<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val total: Int,
)

@Serializable
private data class ProjectResponse(
    val id: Int,
    val code: String,
    val name: String,
    val status: String,
    val progress: Int,
    val type: String,
    val startDate: String,
    val dueDate: String,
)

@Serializable
private data class TaskResponse(
    val id: Int,
    val title: String,
    val board: String,
    val projectId: Int?,
    val projectCode: String?,
    val projectName: String?,
    val status: String,
    val priority: String,
    val dueDate: String,
)

@Serializable
private data class TeamMemberResponse(
    val name: String,
    val department: String,
    val position: String,
)

@Serializable
private data class SummaryResponse(
    val projectCount: Int,
    val taskCount: Int,
    val openTaskCount: Int,
    val completedTaskCount: Int,
    val overdueTaskCount: Int,
)

private data class Pagination(val page: Int, val pageSize: Int)

/**
 * Read-only JSON integration routes. The employee identity is resolved from configuration and then
 * authorized through the same role catalogue used by the browser routes.
 */
internal fun Route.jarvisApiRoute() {
    route(JARVIS_API_PREFIX) {
        get("/projects") {
            call.jarvisEmployeeNumber() ?: return@get
            val pagination = call.pagination() ?: return@get
            call.respondPage(ProjectService.all().map(Project::toJarvisResponse), pagination)
        }

        get("/projects/{id}") {
            call.jarvisEmployeeNumber() ?: return@get
            val id = call.parameters["id"]?.toIntOrNull()?.takeIf { it > 0 }
                ?: return@get call.respondJarvisError(
                    HttpStatusCode.BadRequest,
                    "invalid_project_id",
                    "A positive project id is required.",
                )
            val project = ProjectService.byId(id)
                ?: return@get call.respondJarvisError(
                    HttpStatusCode.NotFound,
                    "project_not_found",
                    "The requested project was not found.",
                )
            call.respondJson(project.toJarvisResponse())
        }

        get("/tasks") {
            val employeeNumber = call.jarvisEmployeeNumber() ?: return@get
            val pagination = call.pagination() ?: return@get
            val projectId = call.request.queryParameters["projectId"]?.let { raw ->
                raw.toIntOrNull()?.takeIf { it > 0 }
                    ?: return@get call.respondJarvisError(
                        HttpStatusCode.BadRequest,
                        "invalid_project_id",
                        "projectId must be a positive integer.",
                    )
            }
            if (projectId != null && ProjectService.byId(projectId) == null) {
                return@get call.respondJarvisError(
                    HttpStatusCode.NotFound,
                    "project_not_found",
                    "The requested project was not found.",
                )
            }
            val tasks = employeeNumber.visibleTasks(projectId)
            call.respondPage(tasks.map(TaskItem::toJarvisResponse), pagination)
        }

        get("/tasks/overdue") {
            val employeeNumber = call.jarvisEmployeeNumber() ?: return@get
            val pagination = call.pagination() ?: return@get
            val projectId = call.request.queryParameters["projectId"]?.let { raw ->
                raw.toIntOrNull()?.takeIf { it > 0 }
                    ?: return@get call.respondJarvisError(
                        HttpStatusCode.BadRequest,
                        "invalid_project_id",
                        "projectId must be a positive integer.",
                    )
            }
            if (projectId != null && ProjectService.byId(projectId) == null) {
                return@get call.respondJarvisError(
                    HttpStatusCode.NotFound,
                    "project_not_found",
                    "The requested project was not found.",
                )
            }
            val today = LocalDate.now(ZoneOffset.UTC)
            val overdue = employeeNumber.visibleTasks(projectId)
                .asSequence()
                .filter { it.status != STATUS_COMPLETED }
                .filter { it.due.toLocalDateOrNull()?.isBefore(today) == true }
                .toList()
            call.respondPage(overdue.map(TaskItem::toJarvisResponse), pagination)
        }

        get("/team") {
            val employeeNumber = call.jarvisEmployeeNumber() ?: return@get
            if (!Authorization.canDo(employeeNumber, Permission.VIEW_TEAMMATES_TASKS)) {
                return@get call.respondJarvisError(
                    HttpStatusCode.Forbidden,
                    "forbidden",
                    "The configured service account is not authorized to view team information.",
                )
            }
            val pagination = call.pagination() ?: return@get
            val members = UserService.team().map {
                TeamMemberResponse(it.name, it.department, it.position)
            }
            call.respondPage(members, pagination)
        }

        get("/summary") {
            val employeeNumber = call.jarvisEmployeeNumber() ?: return@get
            val tasks = employeeNumber.visibleTasks()
            val today = LocalDate.now(ZoneOffset.UTC)
            val overdueCount = tasks.count { task ->
                task.status != STATUS_COMPLETED && task.due.toLocalDateOrNull()?.isBefore(today) == true
            }
            call.respondJson(
                SummaryResponse(
                    projectCount = ProjectService.all().size,
                    taskCount = tasks.size,
                    openTaskCount = tasks.count { it.status != STATUS_COMPLETED },
                    completedTaskCount = tasks.count { it.status == STATUS_COMPLETED },
                    overdueTaskCount = overdueCount,
                )
            )
        }
    }
}

private suspend fun ApplicationCall.jarvisEmployeeNumber(): String? {
    val credential = AppConfig.jarvisApiToken
    val configuredEmployeeNumber = AppConfig.jarvisApiEmployeeNumber.trim().uppercase()
    if (credential.length < MIN_API_TOKEN_LENGTH || configuredEmployeeNumber.isBlank()) {
        respondJarvisError(
            HttpStatusCode.ServiceUnavailable,
            "api_not_configured",
            "The integration API is not configured.",
        )
        return null
    }

    val authorization = request.headers[HttpHeaders.Authorization].orEmpty()
    val scheme = authorization.substringBefore(' ', "")
    val supplied = authorization.substringAfter(' ', "")
    if (!scheme.equals("Bearer", ignoreCase = true) ||
        supplied.isBlank() ||
        !MessageDigest.isEqual(
            credential.toByteArray(StandardCharsets.UTF_8),
            supplied.toByteArray(StandardCharsets.UTF_8),
        )
    ) {
        response.header(HttpHeaders.WWWAuthenticate, "Bearer")
        respondJarvisError(HttpStatusCode.Unauthorized, "unauthorized", "Valid bearer authentication is required.")
        return null
    }

    val user = UserRepository.findByEmpNo(configuredEmployeeNumber)
    val permissions = user?.let { Authorization.permissionsOf(it.employeeNumber) }.orEmpty()
    if (user == null || user.isSuperAdmin ||
        permissions != setOf(Permission.VIEW_TEAMMATES_TASKS)
    ) {
        respondJarvisError(
            HttpStatusCode.Forbidden,
            "forbidden",
            "The API requires a non-super-admin account with read-only permissions.",
        )
        return null
    }
    return user.employeeNumber
}

private suspend fun ApplicationCall.pagination(): Pagination? {
    val rawPage = request.queryParameters["page"]
    val rawPageSize = request.queryParameters["pageSize"]
    val page = rawPage?.toIntOrNull() ?: if (rawPage == null) 1 else null
    val pageSize = rawPageSize?.toIntOrNull() ?: if (rawPageSize == null) DEFAULT_PAGE_SIZE else null
    if (page == null || page < 1 || pageSize == null || pageSize !in 1..MAX_PAGE_SIZE) {
        respondJarvisError(
            HttpStatusCode.BadRequest,
            "invalid_pagination",
            "page must be a positive integer and pageSize must be between 1 and $MAX_PAGE_SIZE.",
        )
        return null
    }
    return Pagination(page, pageSize)
}

private fun String.toLocalDateOrNull(): LocalDate? =
    try {
        LocalDate.parse(this)
    } catch (_: DateTimeParseException) {
        null
    }

private fun String.visibleTasks(projectId: Int? = null): List<TaskItem> {
    if (projectId != null) {
        return TaskService.assigned().filter { it.projectId == projectId }
    }
    val assigned = TaskService.assignedFor(this, canManage = false)
    val backlog = TaskService.assignedOtherFor(this)
    return (assigned + backlog).distinctBy(TaskItem::id).sortedBy(TaskItem::id)
}

private fun Project.toJarvisResponse() = ProjectResponse(
    id = id,
    code = code,
    name = name,
    status = status,
    progress = progress,
    type = type,
    startDate = start,
    dueDate = due,
)

private fun TaskItem.toJarvisResponse() = TaskResponse(
    id = id,
    title = title,
    board = if (isBacklog) "backlog" else "project",
    projectId = projectId.takeIf { it > 0 },
    projectCode = projectCode.takeIf { it.isNotBlank() },
    projectName = project.takeIf { it.isNotBlank() },
    status = status,
    priority = priority,
    dueDate = due,
)

private suspend inline fun <reified T> ApplicationCall.respondPage(items: List<T>, pagination: Pagination) {
    val offset = (pagination.page.toLong() - 1L) * pagination.pageSize
    val start = minOf(offset, items.size.toLong()).toInt()
    val end = minOf(start.toLong() + pagination.pageSize, items.size.toLong()).toInt()
    respondJson(Page(items.subList(start, end), pagination.page, pagination.pageSize, items.size))
}

private suspend inline fun <reified T> ApplicationCall.respondJson(
    value: T,
    status: HttpStatusCode = HttpStatusCode.OK,
) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(apiJson.encodeToString(value), ContentType.Application.Json, status)
}

internal suspend fun ApplicationCall.respondJarvisError(
    status: HttpStatusCode,
    error: String,
    message: String,
) {
    response.header(HttpHeaders.CacheControl, "no-store")
    if (status == HttpStatusCode.MethodNotAllowed) {
        response.header(HttpHeaders.Allow, "GET")
    }
    respondText(
        apiJson.encodeToString(ApiError(error, message)),
        ContentType.Application.Json,
        status,
    )
}
