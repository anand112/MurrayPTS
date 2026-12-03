package mn.murray.pts.service

import mn.murray.pts.domain.PartCountKey
import mn.murray.pts.domain.Permission
import mn.murray.pts.repository.PartAllocationRecord
import mn.murray.pts.repository.PartAssemblyRecord
import mn.murray.pts.repository.PartCountRepository
import mn.murray.pts.repository.PartOrderRecord
import mn.murray.pts.repository.PartRejectRecord
import mn.murray.pts.repository.PartShipmentRecord
import mn.murray.pts.security.Authorization
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.Instant
import java.util.UUID

data class PartCountWriteResult(
    val saved: Boolean,
    val error: String? = null,
    val assemblyId: String? = null,
    val partKey: String? = null,
    val shipmentId: String? = null,
    val orderId: String? = null,
    val orderItemId: String? = null,
    val rejectId: String? = null,
)

object PartCountService {

    fun assemblies(): List<PartAssemblyRecord> = PartCountRepository.assemblies()

    fun assembly(id: String): PartAssemblyRecord? = PartCountRepository.assembly(id)

    fun shipments(): List<PartShipmentRecord> = PartCountRepository.shipments()

    fun orders(): List<PartOrderRecord> = PartCountRepository.orders()

    fun allocations(): List<PartAllocationRecord> = PartCountRepository.allocations()

    fun rejects(): List<PartRejectRecord> = PartCountRepository.rejects()

    fun calculation(): PartCountCalculation = transaction {
        calculate(
            allocations = PartCountRepository.allocations(),
            rejects = PartCountRepository.rejects(),
        )
    }

    fun createOrder(
        employeeNumber: String,
        rawProjectId: String,
        rawLabel: String,
        rawOrderDate: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        val label = rawLabel.trim()
        if (label.isEmpty()) return refused("Enter an order name.")
        val orderDate = parseDate(rawOrderDate) ?: return refused("Choose a valid order date.")
        val projectId = rawProjectId.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            ?: if (rawProjectId.isBlank()) null else return refused("Choose a valid project.")
        if (projectId != null && ProjectService.byId(projectId) == null) {
            return refused("That project is no longer available.")
        }
        val id = UUID.randomUUID().toString()
        PartCountRepository.insertOrder(id, projectId, label, orderDate, Instant.now().toString())
        return PartCountWriteResult(saved = true, orderId = id)
    }

    fun addOrderItem(
        employeeNumber: String,
        orderId: String,
        assemblyId: String,
        rawAssemblies: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", orderId = orderId)
        }
        val order = PartCountRepository.orders().firstOrNull { it.id == orderId.trim() }
            ?: return refused("That order is no longer available.", orderId = orderId)
        val assembly = PartCountRepository.assembly(assemblyId.trim())
            ?: return refused("Choose an available assembly.", orderId = order.id)
        val assemblies = rawAssemblies.trim().toIntOrNull()
            ?: return refused("Enter a whole assembly quantity.", orderId = order.id)
        if (assemblies <= 0) return refused("Assembly quantity must be greater than zero.", orderId = order.id)
        val itemId = UUID.randomUUID().toString()
        if (!PartCountRepository.addOrderItem(itemId, order.id, assembly.id, assemblies)) {
            return refused("The order or assembly is no longer available.", orderId = order.id)
        }
        return PartCountWriteResult(saved = true, orderId = order.id, orderItemId = itemId)
    }

    fun deleteOrder(employeeNumber: String, orderId: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", orderId = orderId)
        }
        if (!PartCountRepository.deleteOrder(orderId.trim())) {
            return refused("That order is no longer available.", orderId = orderId)
        }
        return PartCountWriteResult(saved = true, orderId = orderId)
    }

    fun deleteOrderItem(employeeNumber: String, orderItemId: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", orderItemId = orderItemId)
        }
        val order = PartCountRepository.orders().firstOrNull { order ->
            order.items.any { it.id == orderItemId.trim() }
        } ?: return refused("That order item is no longer available.", orderItemId = orderItemId)
        if (!PartCountRepository.deleteOrderItem(orderItemId.trim())) {
            return refused("That order item is no longer available.", orderId = order.id, orderItemId = orderItemId)
        }
        return PartCountWriteResult(saved = true, orderId = order.id, orderItemId = orderItemId)
    }

    fun createShipment(
        employeeNumber: String,
        rawLabel: String,
        rawShipmentDate: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        val label = rawLabel.trim()
        if (label.isEmpty()) return refused("Enter a shipment name.")
        val shipmentDate = parseDate(rawShipmentDate)
            ?: return refused("Choose a valid shipment date.")
        val id = UUID.randomUUID().toString()
        PartCountRepository.insertShipment(
            id = id,
            label = label,
            shipmentDate = shipmentDate,
            status = "Expected",
            isOpeningBalance = false,
            createdAt = Instant.now().toString(),
        )
        return PartCountWriteResult(saved = true, shipmentId = id)
    }

    fun createOpeningBalance(employeeNumber: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        val id = UUID.randomUUID().toString()
        if (!PartCountRepository.insertOpeningBalance(
            id = id,
            shipmentDate = LocalDate.now().toString(),
            createdAt = Instant.now().toString(),
        )) return refused("An opening balance already exists.")
        return PartCountWriteResult(saved = true, shipmentId = id)
    }

    fun saveExpectedQuantity(
        employeeNumber: String,
        shipmentId: String,
        rawPartNo: String,
        rawExpectedQty: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", shipmentId = shipmentId)
        }
        val shipment = PartCountRepository.shipment(shipmentId.trim())
            ?: return refused("That shipment is no longer available.", shipmentId = shipmentId)
        if (shipment.status != "Expected" || shipment.isOpeningBalance) {
            return refused("Expected quantities can only be changed on an expected shipment.", shipmentId = shipment.id)
        }
        val partKey = try {
            PartCountKey.of(rawPartNo)
        } catch (_: IllegalArgumentException) {
            return refused("Enter a part number.", shipmentId = shipment.id)
        }
        val expectedQty = rawExpectedQty.trim().toIntOrNull()
            ?: return refused("Enter a whole expected quantity.", shipmentId = shipment.id, partKey = partKey)
        if (expectedQty < 0) {
            return refused("Expected quantity cannot be negative.", shipmentId = shipment.id, partKey = partKey)
        }
        val current = shipment.lines.firstOrNull { it.partKey == partKey }
        if (!PartCountRepository.saveShipmentQuantity(
                shipmentId = shipment.id,
                partKey = partKey,
                expectedQty = expectedQty,
                countedQty = current?.countedQty ?: 0,
            )
        ) {
            return refused("That shipment line is no longer available.", shipmentId = shipment.id, partKey = partKey)
        }
        return PartCountWriteResult(saved = true, shipmentId = shipment.id, partKey = partKey)
    }

    fun saveCountedQuantity(
        employeeNumber: String,
        shipmentId: String,
        rawPartNo: String,
        rawCountedQty: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", shipmentId = shipmentId)
        }
        val shipment = PartCountRepository.shipment(shipmentId.trim())
            ?: return refused("That shipment is no longer available.", shipmentId = shipmentId)
        val partKey = try {
            PartCountKey.of(rawPartNo)
        } catch (_: IllegalArgumentException) {
            return refused("Enter a part number.", shipmentId = shipment.id)
        }
        val countedQty = rawCountedQty.trim().toIntOrNull()
            ?: return refused("Enter a whole counted quantity.", shipmentId = shipment.id, partKey = partKey)
        if (countedQty < 0) {
            return refused("Counted quantity cannot be negative.", shipmentId = shipment.id, partKey = partKey)
        }
        val current = shipment.lines.firstOrNull { it.partKey == partKey }
        if (!PartCountRepository.saveShipmentQuantity(
                shipmentId = shipment.id,
                partKey = partKey,
                expectedQty = current?.expectedQty ?: 0,
                countedQty = countedQty,
            )
        ) {
            return refused("That shipment line is no longer available.", shipmentId = shipment.id, partKey = partKey)
        }
        return PartCountWriteResult(saved = true, shipmentId = shipment.id, partKey = partKey)
    }

    fun markShipmentReceived(employeeNumber: String, shipmentId: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", shipmentId = shipmentId)
        }
        val shipment = PartCountRepository.shipment(shipmentId.trim())
            ?: return refused("That shipment is no longer available.", shipmentId = shipmentId)
        if (shipment.isOpeningBalance || shipment.status != "Expected") {
            return refused("Only expected shipments can be marked received.", shipmentId = shipment.id)
        }
        if (!PartCountRepository.markShipmentReceived(shipment.id)) {
            return refused("That shipment is no longer expected.", shipmentId = shipment.id)
        }
        return PartCountWriteResult(saved = true, shipmentId = shipment.id)
    }

    fun saveAllocation(
        employeeNumber: String,
        shipmentId: String,
        orderItemId: String,
        rawPartNo: String,
        rawQty: String,
    ): PartCountWriteResult = transaction {
        saveAllocationWithinTransaction(employeeNumber, shipmentId, orderItemId, rawPartNo, rawQty)
    }

    private fun saveAllocationWithinTransaction(
        employeeNumber: String,
        shipmentId: String,
        orderItemId: String,
        rawPartNo: String,
        rawQty: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused(
                "You do not have permission to manage part count.",
                shipmentId = shipmentId,
                orderItemId = orderItemId,
            )
        }
        val shipment = PartCountRepository.shipment(shipmentId.trim())
            ?: return refused("That shipment is no longer available.", shipmentId = shipmentId, orderItemId = orderItemId)
        if (shipment.status != "Received") {
            return refused("Parts can only be allocated from a received shipment.", shipmentId = shipment.id, orderItemId = orderItemId)
        }
        val orderItem = PartCountRepository.orders().asSequence()
            .flatMap { it.items.asSequence() }
            .firstOrNull { it.id == orderItemId.trim() }
            ?: return refused("That order item is no longer available.", shipmentId = shipment.id, orderItemId = orderItemId)
        val partKey = try {
            PartCountKey.of(rawPartNo)
        } catch (_: IllegalArgumentException) {
            return refused("Choose a part used by this order item.", shipmentId = shipment.id, orderItemId = orderItem.id)
        }
        val assembly = PartCountRepository.assembly(orderItem.assemblyId)
            ?: return refused("That assembly is no longer available.", shipmentId = shipment.id, orderItemId = orderItem.id)
        val requirement = assembly.lines.firstOrNull { it.partKey == partKey }
            ?: return refused("That part is not required by this order item.", shipmentId = shipment.id, orderItemId = orderItem.id)
        val qty = rawQty.trim().toIntOrNull()
            ?: return refused("Enter a whole allocation quantity.", shipmentId = shipment.id, orderItemId = orderItem.id, partKey = partKey)
        if (qty < 0) {
            return refused("Allocation quantity cannot be negative.", shipmentId = shipment.id, orderItemId = orderItem.id, partKey = partKey)
        }
        val current = PartCountRepository.allocations().filterNot {
            it.shipmentId == shipment.id && it.orderItemId == orderItem.id && it.partKey == partKey
        }
        val candidate = if (qty == 0) current else current + PartAllocationRecord(shipment.id, orderItem.id, partKey, qty)
        try {
            calculate(allocations = candidate, rejects = PartCountRepository.rejects())
        } catch (failure: IllegalArgumentException) {
            return refused(
                failure.message ?: "Allocation exceeds available stock or order demand.",
                shipmentId = shipment.id,
                orderItemId = orderItem.id,
                partKey = requirement.partKey,
            )
        }
        if (!PartCountRepository.saveAllocation(shipment.id, orderItem.id, partKey, qty)) {
            return refused("That allocation could not be saved.", shipmentId = shipment.id, orderItemId = orderItem.id, partKey = partKey)
        }
        return PartCountWriteResult(saved = true, shipmentId = shipment.id, orderItemId = orderItem.id, partKey = partKey)
    }

    fun createReject(
        employeeNumber: String,
        shipmentId: String,
        rawPartNo: String,
        rawQty: String,
        rawReason: String,
        rawDescription: String,
        rawRejectDate: String,
    ): PartCountWriteResult = transaction {
        createRejectWithinTransaction(
            employeeNumber,
            shipmentId,
            rawPartNo,
            rawQty,
            rawReason,
            rawDescription,
            rawRejectDate,
        )
    }

    private fun createRejectWithinTransaction(
        employeeNumber: String,
        shipmentId: String,
        rawPartNo: String,
        rawQty: String,
        rawReason: String,
        rawDescription: String,
        rawRejectDate: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", shipmentId = shipmentId)
        }
        val shipment = PartCountRepository.shipment(shipmentId.trim())
            ?: return refused("That shipment is no longer available.", shipmentId = shipmentId)
        if (shipment.status != "Received") {
            return refused("Rejects can only be recorded against a received shipment.", shipmentId = shipment.id)
        }
        val partNo = rawPartNo.trim()
        val partKey = try {
            PartCountKey.of(partNo)
        } catch (_: IllegalArgumentException) {
            return refused("Enter a part number.", shipmentId = shipment.id)
        }
        val qty = rawQty.trim().toIntOrNull()
            ?: return refused("Enter a whole reject quantity.", shipmentId = shipment.id, partKey = partKey)
        if (qty <= 0) return refused("Reject quantity must be greater than zero.", shipmentId = shipment.id, partKey = partKey)
        val reason = rawReason.trim()
        if (reason.isEmpty()) return refused("Enter a reason for the reject.", shipmentId = shipment.id, partKey = partKey)
        val rejectDate = parseDate(rawRejectDate)
            ?: return refused("Choose a valid reject date.", shipmentId = shipment.id, partKey = partKey)
        val reject = PartCountReject(
            shipmentId = shipment.id,
            partKey = partKey,
            partNo = partNo,
            qty = qty,
        )
        try {
            calculate(
                allocations = PartCountRepository.allocations(),
                rejects = PartCountRepository.rejects() + PartRejectRecord(
                    id = "",
                    partKey = reject.partKey,
                    partNo = reject.partNo,
                    description = rawDescription.trim(),
                    shipmentId = reject.shipmentId,
                    qty = reject.qty,
                    reason = reason,
                    rejectDate = rejectDate,
                ),
            )
        } catch (failure: IllegalArgumentException) {
            return refused(failure.message ?: "Reject quantity exceeds available stock.", shipmentId = shipment.id, partKey = partKey)
        }
        val id = UUID.randomUUID().toString()
        PartCountRepository.insertReject(
            id = id,
            partKey = partKey,
            partNo = partNo,
            description = rawDescription.trim(),
            shipmentId = shipment.id,
            qty = qty,
            reason = reason,
            rejectDate = rejectDate,
            createdAt = Instant.now().toString(),
        )
        return PartCountWriteResult(saved = true, shipmentId = shipment.id, partKey = partKey, rejectId = id)
    }

    fun deleteReject(employeeNumber: String, rejectId: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        if (!PartCountRepository.deleteReject(rejectId.trim())) return refused("That reject is no longer available.")
        return PartCountWriteResult(saved = true, rejectId = rejectId)
    }

    fun saveAssembly(employeeNumber: String, id: String, rawName: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        val name = rawName.trim()
        if (name.isEmpty()) return refused("Enter an assembly name.", assemblyId = id)
        val existingId = id.trim()
        if (existingId.isNotEmpty() && PartCountRepository.assembly(existingId) == null) {
            return refused("That assembly is no longer available.", assemblyId = existingId)
        }
        if (PartCountRepository.assemblyNameTaken(name, existingId.ifEmpty { null })) {
            return refused("An assembly with that name already exists.", assemblyId = existingId)
        }
        if (existingId.isEmpty()) {
            val newId = UUID.randomUUID().toString()
            PartCountRepository.insertAssembly(newId, name, Instant.now().toString())
            return PartCountWriteResult(saved = true, assemblyId = newId)
        }
        if (!PartCountRepository.renameAssembly(existingId, name)) {
            return refused("That assembly is no longer available.", assemblyId = existingId)
        }
        return PartCountWriteResult(saved = true, assemblyId = existingId)
    }

    fun savePartLine(
        employeeNumber: String,
        assemblyId: String,
        oldPartKey: String,
        rawPartNo: String,
        rawQtyPerAssembly: String,
        rawNote: String,
    ): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused(
                "You do not have permission to manage part count.",
                assemblyId = assemblyId,
                partKey = oldPartKey,
            )
        }
        val assembly = PartCountRepository.assembly(assemblyId.trim())
            ?: return refused("That assembly is no longer available.", assemblyId = assemblyId)
        val partNo = rawPartNo.trim()
        val partKey = try {
            PartCountKey.of(partNo)
        } catch (_: IllegalArgumentException) {
            return refused("Enter a part number.", assembly.id, oldPartKey)
        }
        val qtyPerAssembly = rawQtyPerAssembly.trim().toIntOrNull()
            ?: return refused("Enter a whole quantity per assembly.", assembly.id, oldPartKey)
        if (qtyPerAssembly <= 0) {
            return refused("Quantity per assembly must be greater than zero.", assembly.id, oldPartKey)
        }
        val oldKey = oldPartKey.trim()
        if (oldKey.isNotEmpty() && PartCountRepository.partLine(assembly.id, oldKey) == null) {
            return refused("That part line is no longer available.", assembly.id, oldKey)
        }
        if (PartCountRepository.partKeyTaken(assembly.id, partKey, oldKey.ifEmpty { null })) {
            return refused("That part number is already listed in this assembly.", assembly.id, oldKey)
        }
        if (!PartCountRepository.savePartLine(
                assemblyId = assembly.id,
                oldPartKey = oldKey.ifEmpty { null },
                partKey = partKey,
                partNo = partNo,
                qtyPerAssembly = qtyPerAssembly,
                note = rawNote.trim(),
            )
        ) {
            return refused("That part line is no longer available.", assembly.id, oldKey)
        }
        return PartCountWriteResult(saved = true, assemblyId = assembly.id, partKey = partKey)
    }

    fun deletePartLine(employeeNumber: String, assemblyId: String, partKey: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) {
            return refused("You do not have permission to manage part count.", assemblyId, partKey)
        }
        val assembly = PartCountRepository.assembly(assemblyId.trim())
            ?: return refused("That assembly is no longer available.", assemblyId, partKey)
        if (!PartCountRepository.deletePartLine(assembly.id, partKey.trim())) {
            return refused("That part line is no longer available.", assembly.id, partKey)
        }
        return PartCountWriteResult(saved = true, assemblyId = assembly.id, partKey = partKey)
    }

    fun deleteAssembly(employeeNumber: String, id: String): PartCountWriteResult {
        if (!canManage(employeeNumber)) return refused("You do not have permission to manage part count.")
        val assemblyId = id.trim()
        if (PartCountRepository.assembly(assemblyId) == null) {
            return refused("That assembly is no longer available.", assemblyId)
        }
        if (PartCountRepository.assemblyUsedByOrder(assemblyId)) {
            return refused("This assembly is used by an order and cannot be deleted.", assemblyId)
        }
        if (!PartCountRepository.deleteAssembly(assemblyId)) {
            return refused("That assembly is no longer available.", assemblyId)
        }
        return PartCountWriteResult(saved = true, assemblyId = assemblyId)
    }

    private fun canManage(employeeNumber: String): Boolean =
        Authorization.canDo(employeeNumber, Permission.MANAGE_PART_COUNT)

    private fun parseDate(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        return try {
            LocalDate.parse(value).toString()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun calculate(
        allocations: List<PartAllocationRecord>,
        rejects: List<PartRejectRecord>,
    ): PartCountCalculation = PartCountEngine.calculate(
        assemblies = PartCountRepository.assemblies().map { assembly ->
            PartCountAssembly(
                id = assembly.id,
                requirements = assembly.lines.map { PartCountRequirement(it.partKey, it.partNo, it.qtyPerAssembly) },
            )
        },
        shipments = engineShipments(),
        orderItems = engineOrderItems(),
        allocations = allocations.map { PartCountAllocation(it.shipmentId, it.orderItemId, it.partKey, it.qty) },
        rejects = rejects.map { PartCountReject(it.shipmentId, it.partKey, it.partNo, it.qty) },
    )

    private fun engineShipments(): List<PartCountShipment> = PartCountRepository.shipments().map { shipment ->
        PartCountShipment(
            id = shipment.id,
            status = if (shipment.status == "Received") PartShipmentStatus.RECEIVED else PartShipmentStatus.EXPECTED,
            expectedQuantities = shipment.lines.associate { it.partKey to it.expectedQty },
            countedQuantities = shipment.lines.associate { it.partKey to it.countedQty },
        )
    }

    private fun engineOrderItems(): List<PartCountOrderItem> =
        PartCountRepository.orders().flatMap { order ->
            order.items.map { PartCountOrderItem(it.id, it.assemblyId, it.assemblies) }
        }

    private fun refused(
        error: String,
        assemblyId: String? = null,
        partKey: String? = null,
        shipmentId: String? = null,
        orderId: String? = null,
        orderItemId: String? = null,
    ) = PartCountWriteResult(
        saved = false,
        error = error,
        assemblyId = assemblyId,
        partKey = partKey,
        shipmentId = shipmentId,
        orderId = orderId,
        orderItemId = orderItemId,
    )
}
