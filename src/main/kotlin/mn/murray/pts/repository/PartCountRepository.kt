package mn.murray.pts.repository

import mn.murray.pts.db.PartAssemblies
import mn.murray.pts.db.PartLines
import mn.murray.pts.db.PartAllocations
import mn.murray.pts.db.PartOrderItems
import mn.murray.pts.db.PartOrders
import mn.murray.pts.db.PartRejects
import mn.murray.pts.db.PartShipmentQty
import mn.murray.pts.db.PartShipments
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update

data class PartLineRecord(
    val partKey: String,
    val partNo: String,
    val qtyPerAssembly: Int,
    val note: String,
    val sortOrder: Int,
)

data class PartAssemblyRecord(
    val id: String,
    val name: String,
    val createdAt: String,
    val lines: List<PartLineRecord>,
)

data class PartShipmentLineRecord(
    val partKey: String,
    val expectedQty: Int,
    val countedQty: Int,
)

data class PartShipmentRecord(
    val id: String,
    val label: String,
    val shipmentDate: String,
    val status: String,
    val isOpeningBalance: Boolean,
    val createdAt: String,
    val lines: List<PartShipmentLineRecord>,
)

data class PartOrderItemRecord(
    val id: String,
    val assemblyId: String,
    val assemblies: Int,
)

data class PartOrderRecord(
    val id: String,
    val projectId: Int?,
    val label: String,
    val orderDate: String,
    val createdAt: String,
    val items: List<PartOrderItemRecord>,
)

data class PartAllocationRecord(
    val shipmentId: String,
    val orderItemId: String,
    val partKey: String,
    val qty: Int,
)

data class PartRejectRecord(
    val id: String,
    val partKey: String,
    val partNo: String,
    val description: String,
    val shipmentId: String,
    val qty: Int,
    val reason: String,
    val rejectDate: String,
)

object PartCountRepository {

    fun assemblies(): List<PartAssemblyRecord> = transaction {
        val linesByAssembly = PartLines.selectAll()
            .orderBy(PartLines.sortOrder to SortOrder.ASC, PartLines.partKey to SortOrder.ASC)
            .groupBy { it[PartLines.assemblyId] }
            .mapValues { (_, rows) -> rows.map(::lineOf) }
        PartAssemblies.selectAll()
            .orderBy(PartAssemblies.name to SortOrder.ASC, PartAssemblies.id to SortOrder.ASC)
            .map { row ->
                val id = row[PartAssemblies.id]
                PartAssemblyRecord(
                    id = id,
                    name = row[PartAssemblies.name],
                    createdAt = row[PartAssemblies.createdAt],
                    lines = linesByAssembly[id].orEmpty(),
                )
            }
    }

    fun assembly(id: String): PartAssemblyRecord? = transaction {
        val row = PartAssemblies.selectAll().where { PartAssemblies.id eq id }.firstOrNull()
            ?: return@transaction null
        val lines = PartLines.selectAll()
            .where { PartLines.assemblyId eq id }
            .orderBy(PartLines.sortOrder to SortOrder.ASC, PartLines.partKey to SortOrder.ASC)
            .map(::lineOf)
        PartAssemblyRecord(
            id = row[PartAssemblies.id],
            name = row[PartAssemblies.name],
            createdAt = row[PartAssemblies.createdAt],
            lines = lines,
        )
    }

    fun assemblyNameTaken(name: String, exceptId: String? = null): Boolean = transaction {
        PartAssemblies.selectAll().any { row ->
            row[PartAssemblies.name].equals(name, ignoreCase = true) &&
                row[PartAssemblies.id] != exceptId
        }
    }

    fun insertAssembly(id: String, name: String, createdAt: String) = transaction {
        PartAssemblies.insert {
            it[PartAssemblies.id] = id
            it[PartAssemblies.name] = name
            it[PartAssemblies.createdAt] = createdAt
        }
    }

    fun renameAssembly(id: String, name: String): Boolean = transaction {
        PartAssemblies.update({ PartAssemblies.id eq id }) {
            it[PartAssemblies.name] = name
        } > 0
    }

    fun partLine(assemblyId: String, partKey: String): PartLineRecord? = transaction {
        PartLines.selectAll().where {
            (PartLines.assemblyId eq assemblyId) and (PartLines.partKey eq partKey)
        }.firstOrNull()?.let(::lineOf)
    }

    fun partKeyTaken(assemblyId: String, partKey: String, exceptKey: String? = null): Boolean = transaction {
        PartLines.selectAll().where { PartLines.assemblyId eq assemblyId }.any {
            it[PartLines.partKey] == partKey && it[PartLines.partKey] != exceptKey
        }
    }

    fun savePartLine(
        assemblyId: String,
        oldPartKey: String?,
        partKey: String,
        partNo: String,
        qtyPerAssembly: Int,
        note: String,
    ): Boolean = transaction {
        val currentKey = oldPartKey?.takeIf { it.isNotBlank() }
        val existing = currentKey?.let { oldKey ->
            PartLines.selectAll().where {
                (PartLines.assemblyId eq assemblyId) and (PartLines.partKey eq oldKey)
            }.firstOrNull()
        }
        if (currentKey != null && existing == null) return@transaction false

        if (existing != null) {
            val updateKey = currentKey ?: return@transaction false
            PartLines.update({
                (PartLines.assemblyId eq assemblyId) and (PartLines.partKey eq updateKey)
            }) {
                it[PartLines.partKey] = partKey
                it[PartLines.partNo] = partNo
                it[PartLines.qtyPerAssembly] = qtyPerAssembly
                it[PartLines.note] = note
            } > 0
        } else {
            val position = PartLines.selectAll().where { PartLines.assemblyId eq assemblyId }
                .maxOfOrNull { it[PartLines.sortOrder] }
                ?.plus(1) ?: 0
            PartLines.insert {
                it[PartLines.assemblyId] = assemblyId
                it[PartLines.partKey] = partKey
                it[PartLines.partNo] = partNo
                it[PartLines.qtyPerAssembly] = qtyPerAssembly
                it[PartLines.note] = note
                it[PartLines.sortOrder] = position
            }
            true
        }
    }

    fun deletePartLine(assemblyId: String, partKey: String): Boolean = transaction {
        PartLines.deleteWhere {
            (PartLines.assemblyId eq assemblyId) and (PartLines.partKey eq partKey)
        } > 0
    }

    fun assemblyUsedByOrder(id: String): Boolean = transaction {
        PartOrderItems.selectAll().where { PartOrderItems.assemblyId eq id }.any()
    }

    fun deleteAssembly(id: String): Boolean = transaction {
        PartAssemblies.deleteWhere { PartAssemblies.id eq id } > 0
    }

    fun shipments(): List<PartShipmentRecord> = transaction {
        val linesByShipment = PartShipmentQty.selectAll()
            .orderBy(PartShipmentQty.partKey to SortOrder.ASC)
            .groupBy { it[PartShipmentQty.shipmentId] }
            .mapValues { (_, rows) -> rows.map(::shipmentLineOf) }
        PartShipments.selectAll()
            .orderBy(PartShipments.shipmentDate to SortOrder.DESC, PartShipments.createdAt to SortOrder.DESC)
            .map { row -> shipmentOf(row, linesByShipment[row[PartShipments.id]].orEmpty()) }
    }

    fun shipment(id: String): PartShipmentRecord? = transaction {
        val row = PartShipments.selectAll().where { PartShipments.id eq id }.firstOrNull()
            ?: return@transaction null
        val lines = PartShipmentQty.selectAll()
            .where { PartShipmentQty.shipmentId eq id }
            .orderBy(PartShipmentQty.partKey to SortOrder.ASC)
            .map(::shipmentLineOf)
        shipmentOf(row, lines)
    }

    fun insertShipment(
        id: String,
        label: String,
        shipmentDate: String,
        status: String,
        isOpeningBalance: Boolean,
        createdAt: String,
    ) = transaction {
        PartShipments.insert {
            it[PartShipments.id] = id
            it[PartShipments.label] = label
            it[PartShipments.shipmentDate] = shipmentDate
            it[PartShipments.status] = status
            it[PartShipments.isOpeningBalance] = isOpeningBalance
            it[PartShipments.createdAt] = createdAt
        }
    }

    fun insertOpeningBalance(id: String, shipmentDate: String, createdAt: String): Boolean = transaction {
        if (PartShipments.selectAll().where { PartShipments.isOpeningBalance eq true }.any()) {
            return@transaction false
        }
        PartShipments.insert {
            it[PartShipments.id] = id
            it[PartShipments.label] = "Opening balance"
            it[PartShipments.shipmentDate] = shipmentDate
            it[PartShipments.status] = "Received"
            it[PartShipments.isOpeningBalance] = true
            it[PartShipments.createdAt] = createdAt
        }
        true
    }

    fun saveShipmentQuantity(
        shipmentId: String,
        partKey: String,
        expectedQty: Int,
        countedQty: Int,
    ): Boolean = transaction {
        val key = (PartShipmentQty.shipmentId eq shipmentId) and (PartShipmentQty.partKey eq partKey)
        if (PartShipmentQty.selectAll().where { key }.any()) {
            PartShipmentQty.update({ key }) {
                it[PartShipmentQty.expectedQty] = expectedQty
                it[PartShipmentQty.countedQty] = countedQty
            } > 0
        } else {
            PartShipmentQty.insert {
                it[PartShipmentQty.shipmentId] = shipmentId
                it[PartShipmentQty.partKey] = partKey
                it[PartShipmentQty.expectedQty] = expectedQty
                it[PartShipmentQty.countedQty] = countedQty
            }
            true
        }
    }

    fun markShipmentReceived(id: String): Boolean = transaction {
        PartShipments.update({
            (PartShipments.id eq id) and (PartShipments.status eq "Expected")
        }) {
            it[PartShipments.status] = "Received"
        } > 0
    }

    fun orders(): List<PartOrderRecord> = transaction {
        val itemsByOrder = PartOrderItems.selectAll()
            .orderBy(PartOrderItems.id to SortOrder.ASC)
            .groupBy { it[PartOrderItems.orderId] }
            .mapValues { (_, rows) -> rows.map(::orderItemOf) }
        PartOrders.selectAll()
            .orderBy(PartOrders.orderDate to SortOrder.DESC, PartOrders.createdAt to SortOrder.DESC)
            .map { row -> orderOf(row, itemsByOrder[row[PartOrders.id]].orEmpty()) }
    }

    fun insertOrder(
        id: String,
        projectId: Int?,
        label: String,
        orderDate: String,
        createdAt: String,
    ) = transaction {
        PartOrders.insert {
            it[PartOrders.id] = id
            it[PartOrders.projectId] = projectId
            it[PartOrders.label] = label
            it[PartOrders.orderDate] = orderDate
            it[PartOrders.createdAt] = createdAt
        }
    }

    fun addOrderItem(id: String, orderId: String, assemblyId: String, assemblies: Int): Boolean = transaction {
        if (!PartOrders.selectAll().where { PartOrders.id eq orderId }.any() ||
            !PartAssemblies.selectAll().where { PartAssemblies.id eq assemblyId }.any()
        ) {
            return@transaction false
        }
        PartOrderItems.insert {
            it[PartOrderItems.id] = id
            it[PartOrderItems.orderId] = orderId
            it[PartOrderItems.assemblyId] = assemblyId
            it[PartOrderItems.assemblies] = assemblies
        }
        true
    }

    fun deleteOrder(id: String): Boolean = transaction {
        PartOrders.deleteWhere { PartOrders.id eq id } > 0
    }

    fun deleteOrderItem(id: String): Boolean = transaction {
        PartOrderItems.deleteWhere { PartOrderItems.id eq id } > 0
    }

    fun allocations(): List<PartAllocationRecord> = transaction {
        PartAllocations.selectAll()
            .orderBy(PartAllocations.shipmentId to SortOrder.ASC, PartAllocations.orderItemId to SortOrder.ASC)
            .map { row ->
                PartAllocationRecord(
                    shipmentId = row[PartAllocations.shipmentId],
                    orderItemId = row[PartAllocations.orderItemId],
                    partKey = row[PartAllocations.partKey],
                    qty = row[PartAllocations.qty],
                )
            }
    }

    fun saveAllocation(
        shipmentId: String,
        orderItemId: String,
        partKey: String,
        qty: Int,
    ): Boolean = transaction {
        val key = (PartAllocations.shipmentId eq shipmentId) and
            (PartAllocations.orderItemId eq orderItemId) and
            (PartAllocations.partKey eq partKey)
        if (qty == 0) {
            PartAllocations.deleteWhere {
                (PartAllocations.shipmentId eq shipmentId) and
                    (PartAllocations.orderItemId eq orderItemId) and
                    (PartAllocations.partKey eq partKey)
            }
            true
        } else if (PartAllocations.selectAll().where { key }.any()) {
            PartAllocations.update({ key }) { it[PartAllocations.qty] = qty } > 0
        } else {
            PartAllocations.insert {
                it[PartAllocations.shipmentId] = shipmentId
                it[PartAllocations.orderItemId] = orderItemId
                it[PartAllocations.partKey] = partKey
                it[PartAllocations.qty] = qty
            }
            true
        }
    }

    fun rejects(): List<PartRejectRecord> = transaction {
        PartRejects.selectAll()
            .orderBy(PartRejects.rejectDate to SortOrder.DESC, PartRejects.createdAt to SortOrder.DESC)
            .map { row ->
                PartRejectRecord(
                    id = row[PartRejects.id],
                    partKey = row[PartRejects.partKey],
                    partNo = row[PartRejects.partNo],
                    description = row[PartRejects.description],
                    shipmentId = row[PartRejects.shipmentId],
                    qty = row[PartRejects.qty],
                    reason = row[PartRejects.reason],
                    rejectDate = row[PartRejects.rejectDate],
                )
            }
    }

    fun insertReject(
        id: String,
        partKey: String,
        partNo: String,
        description: String,
        shipmentId: String,
        qty: Int,
        reason: String,
        rejectDate: String,
        createdAt: String,
    ) = transaction {
        PartRejects.insert {
            it[PartRejects.id] = id
            it[PartRejects.partKey] = partKey
            it[PartRejects.partNo] = partNo
            it[PartRejects.description] = description
            it[PartRejects.shipmentId] = shipmentId
            it[PartRejects.qty] = qty
            it[PartRejects.reason] = reason
            it[PartRejects.rejectDate] = rejectDate
            it[PartRejects.createdAt] = createdAt
        }
    }

    fun deleteReject(id: String): Boolean = transaction {
        PartRejects.deleteWhere { PartRejects.id eq id } > 0
    }

    private fun lineOf(row: ResultRow) = PartLineRecord(
        partKey = row[PartLines.partKey],
        partNo = row[PartLines.partNo],
        qtyPerAssembly = row[PartLines.qtyPerAssembly],
        note = row[PartLines.note],
        sortOrder = row[PartLines.sortOrder],
    )

    private fun shipmentLineOf(row: ResultRow) = PartShipmentLineRecord(
        partKey = row[PartShipmentQty.partKey],
        expectedQty = row[PartShipmentQty.expectedQty],
        countedQty = row[PartShipmentQty.countedQty],
    )

    private fun shipmentOf(row: ResultRow, lines: List<PartShipmentLineRecord>) = PartShipmentRecord(
        id = row[PartShipments.id],
        label = row[PartShipments.label],
        shipmentDate = row[PartShipments.shipmentDate],
        status = row[PartShipments.status],
        isOpeningBalance = row[PartShipments.isOpeningBalance],
        createdAt = row[PartShipments.createdAt],
        lines = lines,
    )

    private fun orderItemOf(row: ResultRow) = PartOrderItemRecord(
        id = row[PartOrderItems.id],
        assemblyId = row[PartOrderItems.assemblyId],
        assemblies = row[PartOrderItems.assemblies],
    )

    private fun orderOf(row: ResultRow, items: List<PartOrderItemRecord>) = PartOrderRecord(
        id = row[PartOrders.id],
        projectId = row[PartOrders.projectId],
        label = row[PartOrders.label],
        orderDate = row[PartOrders.orderDate],
        createdAt = row[PartOrders.createdAt],
        items = items,
    )
}
