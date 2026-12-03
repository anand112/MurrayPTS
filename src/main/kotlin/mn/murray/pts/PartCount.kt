package mn.murray.pts

import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h4
import kotlinx.html.h2
import kotlinx.html.h3
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.option
import kotlinx.html.select
import kotlinx.html.small
import kotlinx.html.span
import kotlinx.html.strong
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import mn.murray.pts.repository.PartAssemblyRecord
import mn.murray.pts.repository.PartLineRecord
import mn.murray.pts.repository.PartAllocationRecord
import mn.murray.pts.repository.PartOrderRecord
import mn.murray.pts.repository.PartRejectRecord
import mn.murray.pts.repository.PartShipmentLineRecord
import mn.murray.pts.repository.PartShipmentRecord
import mn.murray.pts.domain.Project
import mn.murray.pts.service.PartBuildStatus
import mn.murray.pts.service.PartCountCalculation
import mn.murray.pts.service.PartCountOrderPart

enum class PartCountTab(val key: String, val label: String) {
    ORDERS("orders", "Orders"),
    COUNT_SHIPMENT("count-shipment", "Count shipment"),
    SHIPMENTS("shipments", "Shipments"),
    SURPLUS("surplus", "Surplus"),
    REJECTS("rejects", "Rejects"),
    ASSEMBLIES("assemblies", "Assemblies"),
    ;

    companion object {
        fun of(value: String?): PartCountTab =
            entries.firstOrNull { it.key == value?.trim() } ?: ORDERS
    }
}

enum class PartCountNotice(val key: String, val message: String) {
    SAVED("saved", "Part count changes saved."),
    DELETED("deleted", "Part count entry deleted."),
    RECEIVED("received", "Shipment marked received."),
    SHIPMENT_CREATED("shipment-created", "Shipment created."),
    OPENING_BALANCE_CREATED("opening-balance-created", "Opening balance created."),
    REJECT_RECORDED("reject-recorded", "Reject recorded."),
    REJECT_UNDONE("reject-undone", "Reject undone."),
    ;

    companion object {
        fun of(value: String?): PartCountNotice? =
            entries.firstOrNull { it.key == value?.trim() }
    }
}

enum class PartCountDraftKind { ASSEMBLY, PART_LINE }

data class PartCountFormDraft(
    val kind: PartCountDraftKind,
    val assemblyId: String = "",
    val partKey: String = "",
    val name: String = "",
    val partNo: String = "",
    val qtyPerAssembly: String = "",
    val note: String = "",
    val error: String,
)

data class PartCountShipmentDraft(
    val shipmentId: String = "",
    val label: String = "",
    val shipmentDate: String = "",
    val partNo: String = "",
    val expectedQty: String = "",
    val countedQty: String = "",
    val error: String,
)

data class PartCountOrderDraft(
    val orderId: String = "",
    val orderItemId: String = "",
    val projectId: String = "",
    val label: String = "",
    val orderDate: String = "",
    val assemblyId: String = "",
    val assemblies: String = "",
    val shipmentId: String = "",
    val partNo: String = "",
    val qty: String = "",
    val error: String,
)

data class PartCountRejectDraft(
    val shipmentId: String = "",
    val partNo: String = "",
    val qty: String = "",
    val reason: String = "",
    val description: String = "",
    val rejectDate: String = "",
    val error: String,
)

fun DIV.partCountContent(
    tab: PartCountTab,
    canManage: Boolean,
    notice: PartCountNotice? = null,
    assemblies: List<PartAssemblyRecord> = emptyList(),
    orders: List<PartOrderRecord> = emptyList(),
    projects: List<Project> = emptyList(),
    allocations: List<PartAllocationRecord> = emptyList(),
    calculation: PartCountCalculation? = null,
    rejects: List<PartRejectRecord> = emptyList(),
    shipments: List<PartShipmentRecord> = emptyList(),
    draft: PartCountFormDraft? = null,
    orderDraft: PartCountOrderDraft? = null,
    rejectDraft: PartCountRejectDraft? = null,
    shipmentDraft: PartCountShipmentDraft? = null,
    selectedShipmentId: String = "",
    errorMessage: String? = null,
) {
    div("filter-tabs part-count-tabs") {
        PartCountTab.entries.forEach { option ->
            a(classes = if (option == tab) "ftab active" else "ftab") {
                href = "/app/part-count?tab=${option.key}"
                +option.label
            }
        }
    }
    div("card-panel part-count-panel") {
        id = "part-count-panel"
        notice?.let {
            div("flash ok") {
                attributes["role"] = "status"
                +it.message
            }
        }
        errorMessage?.let {
            div("flash err") {
                attributes["role"] = "alert"
                +it
            }
        }
        h2 { +tab.label }
        if (!canManage) {
            p("muted") { +"Read-only access. Part count changes are restricted to managers." }
        }
        if (tab == PartCountTab.ASSEMBLIES) {
            partAssemblies(assemblies, canManage, draft)
        } else if (tab == PartCountTab.SHIPMENTS) {
            partShipments(shipments, canManage, shipmentDraft)
        } else if (tab == PartCountTab.COUNT_SHIPMENT) {
            partShipmentCount(shipments, canManage, selectedShipmentId, shipmentDraft)
        } else if (tab == PartCountTab.ORDERS) {
            partOrders(orders, assemblies, projects, shipments, allocations, calculation, canManage, orderDraft)
        } else if (tab == PartCountTab.SURPLUS) {
            partSurplus(calculation)
        } else if (tab == PartCountTab.REJECTS) {
            partRejects(rejects, shipments, canManage, rejectDraft)
        } else {
            p("muted") { +"No part count records yet." }
        }
    }
}

private fun DIV.partSurplus(calculation: PartCountCalculation?) {
    val balances = calculation?.parts?.values.orEmpty().sortedBy { it.partNo.lowercase() }
    if (balances.isEmpty()) {
        p("muted") { +"No part balances yet." }
        return
    }
    table("pc-table") {
        thead {
            tr {
                th { +"Part number" }
                th { +"Expected" }
                th { +"Received" }
                th { +"Rejected" }
                th { +"Allocated" }
                th { +"Available" }
            }
        }
        tbody {
            balances.forEach { part ->
                tr {
                    id = "part-surplus-${part.partKey}"
                    td { +part.partNo }
                    td { +part.expectedQty.toString() }
                    td { +part.receivedQty.toString() }
                    td { +part.rejectedQty.toString() }
                    td { +part.allocatedQty.toString() }
                    td("pc-available") { +part.availableQty.toString() }
                }
            }
        }
    }
}

private fun DIV.partRejects(
    rejects: List<PartRejectRecord>,
    shipments: List<PartShipmentRecord>,
    canManage: Boolean,
    draft: PartCountRejectDraft?,
) {
    val received = shipments.filter { it.status == "Received" }
    if (canManage) {
        form(action = "/app/part-count/rejects/create", method = FormMethod.post, classes = "pc-reject-form") {
            attributes["data-live-target"] = "#part-count-panel"
            attributes["data-live-focus"] = "#pc-reject-part-no"
            label("field") {
                +"Received shipment"
                select {
                    name = "shipmentId"
                    id = "pc-reject-shipment"
                    option {
                        value = ""
                        +"Choose a shipment"
                    }
                    received.forEach { shipment ->
                        option {
                            value = shipment.id
                            selected = draft?.shipmentId == shipment.id
                            +"${shipment.label} · ${shipment.shipmentDate}"
                        }
                    }
                }
            }
            label("field") {
                +"Part number"
                input(type = InputType.text, name = "partNo") {
                    id = "pc-reject-part-no"
                    value = draft?.partNo.orEmpty()
                    autoComplete = "off"
                }
            }
            label("field") {
                +"Quantity"
                input(type = InputType.number, name = "qty") {
                    attributes["min"] = "1"
                    attributes["step"] = "1"
                    value = draft?.qty.orEmpty()
                }
            }
            label("field") {
                +"Reason"
                input(type = InputType.text, name = "reason") {
                    value = draft?.reason.orEmpty()
                }
            }
            label("field") {
                +"Description (optional)"
                input(type = InputType.text, name = "description") {
                    value = draft?.description.orEmpty()
                }
            }
            label("field") {
                +"Reject date"
                input(type = InputType.date, name = "rejectDate") {
                    value = draft?.rejectDate.orEmpty()
                }
            }
            button(type = ButtonType.submit, classes = "submit btn-sm") { +"Record reject" }
        }
        draft?.let { p("field-err") { +it.error } }
    }
    if (rejects.isEmpty()) {
        p("muted") { +"No rejects recorded." }
        return
    }
    val shipmentById = shipments.associateBy { it.id }
    table("pc-table") {
        thead {
            tr {
                th { +"Date" }
                th { +"Shipment" }
                th { +"Part" }
                th { +"Quantity" }
                th { +"Reason" }
                th { +"Description" }
                if (canManage) th { +"Actions" }
            }
        }
        tbody {
            rejects.forEach { reject ->
                tr {
                    id = "part-reject-${reject.id}"
                    td { +reject.rejectDate }
                    td { +shipmentById[reject.shipmentId]?.label.orEmpty() }
                    td { +reject.partNo }
                    td { +reject.qty.toString() }
                    td { +reject.reason }
                    td { +reject.description.ifEmpty { "—" } }
                    if (canManage) {
                        td("pc-actions") {
                            form(action = "/app/part-count/rejects/delete", method = FormMethod.post) {
                                attributes["data-live-target"] = "#part-count-panel"
                                input(type = InputType.hidden, name = "rejectId") { value = reject.id }
                                button(type = ButtonType.submit, classes = "ghost-btn btn-sm") {
                                    attributes["data-confirm"] = "Undo this reject and return ${reject.qty} ${reject.partNo} to stock?"
                                    +"Undo"
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DIV.partShipmentCount(
    shipments: List<PartShipmentRecord>,
    canManage: Boolean,
    selectedShipmentId: String,
    draft: PartCountShipmentDraft?,
) {
    if (shipments.isEmpty()) {
        p("muted") { +"Create a shipment or opening balance before counting." }
        return
    }
    val selected = shipments.firstOrNull { it.id == selectedShipmentId } ?: shipments.first()
    div("pc-shipment-picker") {
        shipments.forEach { shipment ->
            a(classes = if (shipment.id == selected.id) "pc-shipment-option active" else "pc-shipment-option") {
                href = "/app/part-count?tab=count-shipment&shipment=${shipment.id}"
                strong { +shipment.label }
                span { +"${shipment.status} · ${shipment.shipmentDate}" }
            }
        }
    }
    div("pc-shipment-count") {
        div("pc-shipment-head") {
            div {
                h3 { +"Count ${selected.label}" }
                p("muted") {
                    +"${if (selected.isOpeningBalance) "Opening balance" else selected.shipmentDate} · ${selected.status}"
                }
            }
            if (canManage && selected.status == "Expected" && !selected.isOpeningBalance) {
                form(action = "/app/part-count/shipments/receive", method = FormMethod.post) {
                    attributes["data-live-target"] = "#part-count-panel"
                    attributes["data-live-focus"] = "#pc-counted-add-part-${selected.id}"
                    input(type = InputType.hidden, name = "shipmentId") { value = selected.id }
                    button(type = ButtonType.submit, classes = "submit btn-sm") {
                        attributes["data-confirm"] = "Mark ${selected.label} as received? This makes counted stock available."
                        +"Mark received"
                    }
                }
            }
        }
        table("pc-table") {
            thead {
                tr {
                    th { +"Part number" }
                    th { +"Expected" }
                    th { +"Counted" }
                    if (canManage) th { +"Actions" }
                }
            }
            tbody {
                selected.lines.forEach { line ->
                    shipmentCountLineRow(selected, line, canManage, draft)
                }
                if (canManage) shipmentCountAddRow(selected, draft)
            }
        }
        draft?.takeIf { it.shipmentId == selected.id && it.partNo.isEmpty() }?.let {
            p("field-err") { +it.error }
        }
    }
}

private fun kotlinx.html.TBODY.shipmentCountLineRow(
    shipment: PartShipmentRecord,
    line: PartShipmentLineRecord,
    canManage: Boolean,
    draft: PartCountShipmentDraft?,
) {
    val shipmentId = shipment.id
    val lineDraft = draft?.takeIf {
        it.shipmentId == shipmentId && it.partNo.equals(line.partKey, ignoreCase = true)
    }
    val formId = "pc-counted-form-$shipmentId-${line.partKey}"
    tr {
        id = "part-count-line-$shipmentId-${line.partKey}"
        td { +line.partKey }
        td { +line.expectedQty.toString() }
        if (canManage) {
            td {
                input(type = InputType.number, name = "countedQty") {
                    id = "pc-counted-qty-$shipmentId-${line.partKey}"
                    attributes["form"] = formId
                    attributes["data-autosubmit"] = "true"
                    attributes["min"] = "0"
                    attributes["step"] = "1"
                    value = lineDraft?.countedQty ?: line.countedQty.toString()
                }
                lineDraft?.let { p("field-err") { +it.error } }
            }
            td("pc-actions") {
                form(action = "/app/part-count/shipments/counted-quantity", method = FormMethod.post) {
                    id = formId
                    attributes["data-live-target"] = "#part-count-panel"
                    input(type = InputType.hidden, name = "shipmentId") { value = shipmentId }
                    input(type = InputType.hidden, name = "partNo") { value = line.partKey }
                }
            }
        } else {
            td { +line.countedQty.toString() }
        }
    }
}

private fun kotlinx.html.TBODY.shipmentCountAddRow(
    shipment: PartShipmentRecord,
    draft: PartCountShipmentDraft?,
) {
    val shipmentId = shipment.id
    val addedDraft = draft?.takeIf {
        it.shipmentId == shipmentId &&
            shipment.lines.none { line -> line.partKey.equals(it.partNo, ignoreCase = true) }
    }
    val formId = "pc-counted-add-$shipmentId"
    tr("pc-new-line") {
        td {
            input(type = InputType.text, name = "partNo") {
                id = "pc-counted-add-part-$shipmentId"
                attributes["form"] = formId
                value = addedDraft?.partNo.orEmpty()
                placeholder = "Part number"
                autoComplete = "off"
            }
        }
        td { +"—" }
        td {
            input(type = InputType.number, name = "countedQty") {
                attributes["form"] = formId
                attributes["min"] = "0"
                attributes["step"] = "1"
                value = addedDraft?.countedQty.orEmpty()
            }
            addedDraft?.let { p("field-err") { +it.error } }
        }
        td("pc-actions") {
            form(action = "/app/part-count/shipments/counted-quantity", method = FormMethod.post) {
                id = formId
                attributes["data-live-target"] = "#part-count-panel"
                attributes["data-live-focus"] = "#pc-counted-add-part-$shipmentId"
                input(type = InputType.hidden, name = "shipmentId") { value = shipmentId }
                button(type = ButtonType.submit, classes = "submit btn-sm") { +"Add counted part" }
            }
        }
    }
}

private fun DIV.partOrders(
    orders: List<PartOrderRecord>,
    assemblies: List<PartAssemblyRecord>,
    projects: List<Project>,
    shipments: List<PartShipmentRecord>,
    allocations: List<PartAllocationRecord>,
    calculation: PartCountCalculation?,
    canManage: Boolean,
    draft: PartCountOrderDraft?,
) {
    if (canManage) {
        form(action = "/app/part-count/orders/create", method = FormMethod.post, classes = "pc-add-assembly") {
            attributes["data-live-target"] = "#part-count-panel"
            attributes["data-live-focus"] = "#pc-new-order-label"
            label("field") {
                +"Order name"
                input(type = InputType.text, name = "label") {
                    id = "pc-new-order-label"
                    value = draft?.takeIf { it.orderId.isEmpty() && it.orderItemId.isEmpty() }?.label.orEmpty()
                    placeholder = "e.g. Pump order"
                    autoComplete = "off"
                }
            }
            label("field") {
                +"Order date"
                input(type = InputType.date, name = "orderDate") {
                    value = draft?.takeIf { it.orderId.isEmpty() && it.orderItemId.isEmpty() }?.orderDate.orEmpty()
                }
            }
            label("field") {
                +"Project (optional)"
                select {
                    name = "projectId"
                    id = "pc-new-order-project"
                    option {
                        value = ""
                        +"No project"
                    }
                    projects.forEach { project ->
                        option {
                            value = project.id.toString()
                            selected = draft?.projectId == project.id.toString()
                            +"${project.code} — ${project.name}"
                        }
                    }
                }
            }
            button(type = ButtonType.submit, classes = "submit btn-sm") { +"Create order" }
        }
        draft?.takeIf { it.orderId.isEmpty() && it.orderItemId.isEmpty() }?.let {
            p("field-err") { +it.error }
        }
    }

    if (orders.isEmpty()) {
        p("muted") { +"No orders yet." }
        return
    }
    val projectById = projects.associateBy { it.id }
    val assemblyById = assemblies.associateBy { it.id }
    div("pc-order-list") {
        orders.forEach { order ->
            div("pc-order") {
                id = "part-order-${order.id}"
                div("pc-order-head") {
                    div {
                        h3 { +order.label }
                        p("muted") {
                            val project = order.projectId?.let(projectById::get)
                            +if (project == null) order.orderDate else "${order.orderDate} · ${project.code} — ${project.name}"
                        }
                    }
                    if (canManage) {
                        form(action = "/app/part-count/orders/delete", method = FormMethod.post) {
                            attributes["data-live-target"] = "#part-count-panel"
                            input(type = InputType.hidden, name = "orderId") { value = order.id }
                            button(type = ButtonType.submit, classes = "delete-btn") {
                                attributes["data-confirm"] = "Delete order “${order.label}” and its items?"
                                +"Delete"
                            }
                        }
                    }
                }
                if (order.items.isEmpty()) p("muted") { +"No assemblies added to this order." }
                order.items.forEach { item ->
                    val assembly = assemblyById[item.assemblyId]
                    val build = calculation?.orders?.get(item.id)
                    div("pc-order-item") {
                        div("pc-order-item-head") {
                            div {
                                h4 { +(assembly?.name ?: "Assembly unavailable") }
                                p("muted") { +"${item.assemblies} assemblies" }
                            }
                            if (build != null) {
                                span("pc-build-status") {
                                    +"${build.buildableAssemblies} of ${build.assemblies} buildable"
                                }
                            }
                            if (canManage) {
                                form(action = "/app/part-count/orders/item/delete", method = FormMethod.post) {
                                    attributes["data-live-target"] = "#part-count-panel"
                                    input(type = InputType.hidden, name = "orderItemId") { value = item.id }
                                    button(type = ButtonType.submit, classes = "delete-btn") {
                                        attributes["data-confirm"] = "Remove ${assembly?.name ?: "this assembly"} from the order?"
                                        +"Remove"
                                    }
                                }
                            }
                        }
                        if (build != null) {
                            table("pc-table pc-order-parts") {
                                thead {
                                    tr {
                                        th { +"Part" }
                                        th { +"Required" }
                                        th { +"Allocated" }
                                        th { +"Shortfall" }
                                        th { +"Available" }
                                        if (canManage) th { +"Allocation" }
                                    }
                                }
                                tbody {
                                    build.parts.forEach { part ->
                                        orderPartRow(
                                            item.id,
                                            part,
                                            shipments,
                                            allocations,
                                            calculation,
                                            canManage,
                                            draft,
                                        )
                                    }
                                }
                            }
                        } else {
                            p("muted") { +"Add part lines to this assembly to calculate buildability." }
                        }
                    }
                }
                if (canManage) {
                    form(action = "/app/part-count/orders/item/create", method = FormMethod.post, classes = "pc-add-order-item") {
                        attributes["data-live-target"] = "#part-count-panel"
                        attributes["data-live-focus"] = "#pc-add-order-assembly-${order.id}"
                        input(type = InputType.hidden, name = "orderId") { value = order.id }
                        label("field") {
                            +"Assembly"
                            select {
                                name = "assemblyId"
                                id = "pc-add-order-assembly-${order.id}"
                                option {
                                    value = ""
                                    +"Choose an assembly"
                                }
                                assemblies.forEach { assembly ->
                                    option {
                                        value = assembly.id
                                        selected = draft?.orderId == order.id && draft.assemblyId == assembly.id
                                        +assembly.name
                                    }
                                }
                            }
                        }
                        label("field") {
                            +"Quantity"
                            input(type = InputType.number, name = "assemblies") {
                                attributes["min"] = "1"
                                attributes["step"] = "1"
                                value = draft?.takeIf { it.orderId == order.id }?.assemblies.orEmpty()
                                placeholder = "1"
                            }
                        }
                        button(type = ButtonType.submit, classes = "submit btn-sm") { +"Add assembly" }
                    }
                    draft?.takeIf { it.orderId == order.id && it.orderItemId.isEmpty() }?.let {
                        p("field-err") { +it.error }
                    }
                }
            }
        }
    }
}

private fun kotlinx.html.TBODY.orderPartRow(
    orderItemId: String,
    part: PartCountOrderPart,
    shipments: List<PartShipmentRecord>,
    allocations: List<PartAllocationRecord>,
    calculation: PartCountCalculation?,
    canManage: Boolean,
    draft: PartCountOrderDraft?,
) {
    val matchingAllocations = allocations.filter {
        it.orderItemId == orderItemId && it.partKey == part.partKey
    }
    val rowDraft = draft?.takeIf {
        it.orderItemId == orderItemId && it.partNo.equals(part.partKey, ignoreCase = true)
    }
    tr {
        id = "part-order-requirement-$orderItemId-${part.partKey}"
        td { +part.partNo }
        td { +part.requiredQty.toString() }
        td { +part.allocatedQty.toString() }
        td { +part.shortfallQty.toString() }
        td { +part.availableQty.toString() }
        if (canManage) {
            td {
                div("pc-allocation-list") {
                    matchingAllocations.forEach { allocation ->
                        val shipment = shipments.firstOrNull { it.id == allocation.shipmentId }
                        form(action = "/app/part-count/allocations/save", method = FormMethod.post, classes = "pc-allocation-form") {
                            attributes["data-live-target"] = "#part-count-panel"
                            input(type = InputType.hidden, name = "shipmentId") { value = allocation.shipmentId }
                            input(type = InputType.hidden, name = "orderItemId") { value = orderItemId }
                            input(type = InputType.hidden, name = "partNo") { value = part.partKey }
                            span { +"${shipment?.label ?: "Shipment"} · " }
                            input(type = InputType.number, name = "qty") {
                                attributes["min"] = "0"
                                attributes["step"] = "1"
                                value = if (rowDraft?.shipmentId == allocation.shipmentId) rowDraft.qty else allocation.qty.toString()
                                attributes["aria-label"] = "Allocated quantity from ${shipment?.label ?: "shipment"}"
                            }
                            button(type = ButtonType.submit, classes = "ghost-btn btn-sm") { +"Save" }
                        }
                    }
                    val sources = shipments.filter { shipment ->
                        shipment.status == "Received" &&
                            (calculation?.shipments?.get(shipment.id)?.get(part.partKey)?.availableQty ?: 0L) > 0
                    }
                    if (sources.isNotEmpty()) {
                        form(action = "/app/part-count/allocations/save", method = FormMethod.post, classes = "pc-allocation-form") {
                            attributes["data-live-target"] = "#part-count-panel"
                            input(type = InputType.hidden, name = "orderItemId") { value = orderItemId }
                            input(type = InputType.hidden, name = "partNo") { value = part.partKey }
                            select {
                                name = "shipmentId"
                                attributes["aria-label"] = "Shipment to allocate"
                                sources.forEach { shipment ->
                                    option {
                                        value = shipment.id
                                        selected = rowDraft?.shipmentId == shipment.id
                                        +"${shipment.label} (${calculation?.shipments?.get(shipment.id)?.get(part.partKey)?.availableQty ?: 0} available)"
                                    }
                                }
                            }
                            input(type = InputType.number, name = "qty") {
                                attributes["min"] = "1"
                                attributes["step"] = "1"
                                value = rowDraft?.takeIf { draft ->
                                    matchingAllocations.none { it.shipmentId == draft.shipmentId }
                                }?.qty.orEmpty()
                                placeholder = "Qty"
                                attributes["aria-label"] = "Quantity to allocate"
                            }
                            button(type = ButtonType.submit, classes = "submit btn-sm") { +"Allocate" }
                        }
                    } else {
                        p("muted") { +"No received stock available." }
                    }
                    rowDraft?.let { p("field-err") { +it.error } }
                }
            }
        }
    }
}

private fun DIV.partShipments(
    shipments: List<PartShipmentRecord>,
    canManage: Boolean,
    draft: PartCountShipmentDraft?,
) {
    val expectedShipments = shipments.filter { it.status == "Expected" }
    val receivedShipments = shipments.filter { it.status == "Received" }
    div("pc-summary-grid") {
        div("pc-summary") {
            span("pc-summary-label") { +"Expected shipments" }
            strong { +"${expectedShipments.size}" }
            span("pc-summary-detail") {
                +"${expectedShipments.sumOf { it.lines.sumOf { line -> line.expectedQty } }} expected units"
            }
        }
        div("pc-summary") {
            span("pc-summary-label") { +"Received shipments" }
            strong { +"${receivedShipments.size}" }
            span("pc-summary-detail") {
                +"${receivedShipments.sumOf { it.lines.sumOf { line -> line.countedQty } }} counted units"
            }
        }
    }

    if (canManage) {
        form(action = "/app/part-count/shipments/create", method = FormMethod.post, classes = "pc-add-assembly") {
            attributes["data-live-target"] = "#part-count-panel"
            attributes["data-live-focus"] = "#pc-new-shipment-label"
            label("field") {
                +"Shipment name"
                input(type = InputType.text, name = "label") {
                    id = "pc-new-shipment-label"
                    value = draft?.takeIf { it.shipmentId.isEmpty() }?.label.orEmpty()
                    placeholder = "e.g. Delivery 001"
                    autoComplete = "off"
                }
                draft?.takeIf { it.shipmentId.isEmpty() }?.let { p("field-err") { +it.error } }
            }
            label("field") {
                +"Expected date"
                input(type = InputType.date, name = "shipmentDate") {
                    id = "pc-new-shipment-date"
                    value = draft?.takeIf { it.shipmentId.isEmpty() }?.shipmentDate.orEmpty()
                }
            }
            button(type = ButtonType.submit, classes = "submit btn-sm") { +"Create shipment" }
        }
        if (shipments.none { it.isOpeningBalance }) {
            form(
                action = "/app/part-count/shipments/opening-balance",
                method = FormMethod.post,
                classes = "pc-opening-balance-form",
            ) {
                attributes["data-live-target"] = "#part-count-panel"
                attributes["data-live-focus"] = "#pc-new-shipment-label"
                button(type = ButtonType.submit, classes = "ghost-btn btn-sm") {
                    +"Create opening balance"
                }
            }
        }
    }

    if (shipments.isEmpty()) {
        p("muted") { +"No shipments yet." }
        return
    }
    div("pc-shipment-list") {
        shipments.forEach { shipment ->
            partShipmentCard(shipment, canManage, draft)
        }
    }
}

private fun DIV.partShipmentCard(
    shipment: PartShipmentRecord,
    canManage: Boolean,
    draft: PartCountShipmentDraft?,
) {
    val shipmentId = shipment.id
    val isExpected = shipment.status == "Expected"
    div("pc-shipment") {
        id = "part-shipment-$shipmentId"
        div("pc-shipment-head") {
            div {
                h3 { +shipment.label }
                p("muted") {
                    +"${if (shipment.isOpeningBalance) "Opening balance" else shipment.shipmentDate} · ${shipment.status}"
                }
            }
            a(classes = "ghost-btn btn-sm") {
                href = "/app/part-count?tab=count-shipment&shipment=$shipmentId"
                +"Count shipment"
            }
        }
        div("pc-shipment-summary") {
            span { +"${shipment.lines.size} part numbers" }
            span {
                +"Expected: ${shipment.lines.sumOf { it.expectedQty }} · Counted: ${shipment.lines.sumOf { it.countedQty }}"
            }
        }
        table("pc-table") {
            thead {
                tr {
                    th { +"Part number" }
                    th { +"Expected" }
                    th { +"Counted" }
                    if (canManage && isExpected) th { +"Actions" }
                }
            }
            tbody {
                shipment.lines.forEach { line ->
                    shipmentLineRow(shipment, line, canManage, draft)
                }
                if (canManage && isExpected) shipmentLineAddRow(shipment, draft)
            }
        }
    }
}

private fun kotlinx.html.TBODY.shipmentLineRow(
    shipment: PartShipmentRecord,
    line: PartShipmentLineRecord,
    canManage: Boolean,
    draft: PartCountShipmentDraft?,
) {
    val shipmentId = shipment.id
    val lineDraft = draft?.takeIf {
        it.shipmentId == shipmentId && it.partNo.equals(line.partKey, ignoreCase = true)
    }
    val formId = "pc-expected-form-$shipmentId-${line.partKey}"
    tr {
        id = "part-shipment-line-$shipmentId-${line.partKey}"
        td { +line.partKey }
        if (canManage && shipment.status == "Expected" && !shipment.isOpeningBalance) {
            td {
                input(type = InputType.number, name = "expectedQty") {
                    id = "pc-expected-qty-$shipmentId-${line.partKey}"
                    attributes["form"] = formId
                    attributes["data-autosubmit"] = "true"
                    attributes["min"] = "0"
                    attributes["step"] = "1"
                    value = lineDraft?.expectedQty ?: line.expectedQty.toString()
                }
                lineDraft?.let { p("field-err") { +it.error } }
            }
            td { +line.countedQty.toString() }
            td("pc-actions") {
                form(action = "/app/part-count/shipments/expected-quantity", method = FormMethod.post) {
                    id = formId
                    attributes["data-live-target"] = "#part-count-panel"
                    input(type = InputType.hidden, name = "shipmentId") { value = shipmentId }
                    input(type = InputType.hidden, name = "partNo") { value = line.partKey }
                }
            }
        } else {
            td { +line.expectedQty.toString() }
            td { +line.countedQty.toString() }
            if (canManage && shipment.status == "Expected") td { }
        }
    }
}

private fun kotlinx.html.TBODY.shipmentLineAddRow(
    shipment: PartShipmentRecord,
    draft: PartCountShipmentDraft?,
) {
    val shipmentId = shipment.id
    val addedDraft = draft?.takeIf {
        it.shipmentId == shipmentId &&
            shipment.lines.none { line -> line.partKey.equals(it.partNo, ignoreCase = true) }
    }
    val formId = "pc-expected-add-$shipmentId"
    tr("pc-new-line") {
        td {
            input(type = InputType.text, name = "partNo") {
                id = "pc-new-expected-part-$shipmentId"
                attributes["form"] = formId
                value = addedDraft?.partNo.orEmpty()
                placeholder = "Part number"
                autoComplete = "off"
            }
            addedDraft?.let { p("field-err") { +it.error } }
        }
        td {
            input(type = InputType.number, name = "expectedQty") {
                attributes["form"] = formId
                attributes["min"] = "0"
                attributes["step"] = "1"
                value = addedDraft?.expectedQty.orEmpty()
            }
        }
        td { +"—" }
        td("pc-actions") {
            form(action = "/app/part-count/shipments/expected-quantity", method = FormMethod.post) {
                id = formId
                attributes["data-live-target"] = "#part-count-panel"
                attributes["data-live-focus"] = "#pc-new-expected-part-$shipmentId"
                input(type = InputType.hidden, name = "shipmentId") { value = shipmentId }
                button(type = ButtonType.submit, classes = "submit btn-sm") { +"Add expected part" }
            }
        }
    }
}

private fun DIV.partAssemblies(
    assemblies: List<PartAssemblyRecord>,
    canManage: Boolean,
    draft: PartCountFormDraft?,
) {
    if (canManage) {
        form(action = "/app/part-count/assemblies/save", method = FormMethod.post, classes = "pc-add-assembly") {
            attributes["data-live-target"] = "#part-count-panel"
            attributes["data-live-focus"] = "#pc-new-assembly-name"
            label("field") {
                +"Assembly name"
                input(type = InputType.text, name = "name") {
                    id = "pc-new-assembly-name"
                    value = draft?.takeIf { it.kind == PartCountDraftKind.ASSEMBLY && it.assemblyId.isEmpty() }?.name.orEmpty()
                    placeholder = "e.g. Pump assembly"
                    autoComplete = "off"
                }
                draft?.takeIf { it.kind == PartCountDraftKind.ASSEMBLY && it.assemblyId.isEmpty() }?.let {
                    p("field-err") { +it.error }
                }
            }
            button(type = ButtonType.submit, classes = "submit btn-sm") { +"Add assembly" }
        }
    }

    if (assemblies.isEmpty()) {
        p("muted") { +"No assemblies yet." }
        return
    }
    div("pc-assembly-list") {
        assemblies.forEach { assembly ->
            partAssemblyCard(assembly, canManage, draft)
        }
    }
}

private fun DIV.partAssemblyCard(
    assembly: PartAssemblyRecord,
    canManage: Boolean,
    draft: PartCountFormDraft?,
) {
    val assemblyId = assembly.id
    val headerDraft = draft?.takeIf {
        it.kind == PartCountDraftKind.ASSEMBLY && it.assemblyId == assemblyId
    }
    div("pc-assembly") {
        id = "part-assembly-$assemblyId"
        div("pc-assembly-head") {
            if (canManage) {
                form(
                    action = "/app/part-count/assemblies/save",
                    method = FormMethod.post,
                    classes = "pc-assembly-name-form",
                ) {
                    id = "pc-assembly-name-form-$assemblyId"
                    attributes["data-live-target"] = "#part-count-panel"
                    input(type = InputType.hidden, name = "assemblyId") { value = assemblyId }
                    input(type = InputType.text, name = "name") {
                        id = "pc-assembly-name-$assemblyId"
                        value = headerDraft?.name ?: assembly.name
                        attributes["aria-label"] = "Assembly name"
                        attributes["data-autosubmit"] = "true"
                        autoComplete = "off"
                    }
                }
                form(action = "/app/part-count/assemblies/delete", method = FormMethod.post, classes = "pc-actions") {
                    attributes["data-live-target"] = "#part-count-panel"
                    attributes["data-live-focus"] = "#pc-new-assembly-name"
                    input(type = InputType.hidden, name = "assemblyId") { value = assemblyId }
                    button(type = ButtonType.submit, classes = "delete-btn") {
                        attributes["data-confirm"] = "Delete assembly “${assembly.name}” and its part lines?"
                        +"Delete"
                    }
                }
            } else {
                h3 { +assembly.name }
            }
        }
        headerDraft?.let {
            p("field-err") { +it.error }
        }
        table("pc-table") {
            thead {
                tr {
                    th { +"Part number" }
                    th { +"Qty / assembly" }
                    th { +"Notes" }
                    if (canManage) th { +"Actions" }
                }
            }
            tbody {
                assembly.lines.forEach { line ->
                    partLineRow(assembly, line, canManage, draft)
                }
                if (canManage) partLineAddRow(assembly, draft)
            }
        }
    }
}

private fun kotlinx.html.TBODY.partLineRow(
    assembly: PartAssemblyRecord,
    line: PartLineRecord,
    canManage: Boolean,
    draft: PartCountFormDraft?,
) {
    val assemblyId = assembly.id
    val rowDraft = draft?.takeIf {
        it.kind == PartCountDraftKind.PART_LINE &&
            it.assemblyId == assemblyId &&
            it.partKey == line.partKey
    }
    val formId = "pc-line-form-$assemblyId-${line.sortOrder}"
    val focusId = "pc-line-part-no-$assemblyId-${line.sortOrder}"
    tr {
        id = "part-line-$assemblyId-${line.sortOrder}"
        if (canManage) {
            td {
                input(type = InputType.text, name = "partNo") {
                    id = focusId
                    attributes["form"] = formId
                    attributes["data-autosubmit"] = "true"
                    value = rowDraft?.partNo ?: line.partNo
                    autoComplete = "off"
                }
                rowDraft?.let { p("field-err") { +it.error } }
            }
            td {
                input(type = InputType.number, name = "qtyPerAssembly") {
                    id = "pc-line-qty-$assemblyId-${line.sortOrder}"
                    attributes["form"] = formId
                    attributes["data-autosubmit"] = "true"
                    attributes["min"] = "1"
                    attributes["step"] = "1"
                    value = rowDraft?.qtyPerAssembly ?: line.qtyPerAssembly.toString()
                }
            }
            td {
                input(type = InputType.text, name = "note") {
                    id = "pc-line-note-$assemblyId-${line.sortOrder}"
                    attributes["form"] = formId
                    attributes["data-autosubmit"] = "true"
                    value = rowDraft?.note ?: line.note
                    autoComplete = "off"
                }
            }
            td("pc-actions") {
                form(action = "/app/part-count/assemblies/line/save", method = FormMethod.post) {
                    id = formId
                    attributes["data-live-target"] = "#part-count-panel"
                    input(type = InputType.hidden, name = "assemblyId") { value = assemblyId }
                    input(type = InputType.hidden, name = "oldPartKey") { value = line.partKey }
                }
                form(
                    action = "/app/part-count/assemblies/line/delete",
                    method = FormMethod.post,
                    classes = "pc-delete-form",
                ) {
                    attributes["data-live-target"] = "#part-count-panel"
                    attributes["data-live-focus"] = "#pc-new-part-no-$assemblyId"
                    input(type = InputType.hidden, name = "assemblyId") { value = assemblyId }
                    input(type = InputType.hidden, name = "partKey") { value = line.partKey }
                    button(type = ButtonType.submit, classes = "delete-btn") {
                        attributes["data-confirm"] = "Remove ${line.partNo} from ${assembly.name}?"
                        attributes["aria-label"] = "Remove ${line.partNo}"
                        +"Remove"
                    }
                }
            }
        } else {
            td { +line.partNo }
            td { +line.qtyPerAssembly.toString() }
            td { +line.note.ifEmpty { "—" } }
        }
    }
}

private fun kotlinx.html.TBODY.partLineAddRow(
    assembly: PartAssemblyRecord,
    draft: PartCountFormDraft?,
) {
    val assemblyId = assembly.id
    val rowDraft = draft?.takeIf {
        it.kind == PartCountDraftKind.PART_LINE && it.assemblyId == assemblyId && it.partKey.isEmpty()
    }
    val formId = "pc-new-line-form-$assemblyId"
    tr("pc-new-line") {
        id = "part-line-new-$assemblyId"
        td {
            input(type = InputType.text, name = "partNo") {
                id = "pc-new-part-no-$assemblyId"
                attributes["form"] = formId
                value = rowDraft?.partNo.orEmpty()
                placeholder = "Part number"
                autoComplete = "off"
            }
            rowDraft?.let { p("field-err") { +it.error } }
        }
        td {
            input(type = InputType.number, name = "qtyPerAssembly") {
                attributes["form"] = formId
                attributes["min"] = "1"
                attributes["step"] = "1"
                value = rowDraft?.qtyPerAssembly?.ifEmpty { "1" } ?: "1"
            }
        }
        td {
            input(type = InputType.text, name = "note") {
                attributes["form"] = formId
                value = rowDraft?.note.orEmpty()
                autoComplete = "off"
            }
        }
        td("pc-actions") {
            form(action = "/app/part-count/assemblies/line/save", method = FormMethod.post) {
                id = formId
                attributes["data-live-target"] = "#part-count-panel"
                attributes["data-live-focus"] = "#pc-new-part-no-$assemblyId"
                input(type = InputType.hidden, name = "assemblyId") { value = assemblyId }
                input(type = InputType.hidden, name = "oldPartKey") { value = "" }
                button(type = ButtonType.submit, classes = "submit btn-sm") { +"Add part" }
            }
        }
    }
}
