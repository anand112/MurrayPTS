package mn.murray.pts.service

import mn.murray.pts.domain.PartCountKey

enum class PartShipmentStatus { EXPECTED, RECEIVED }

data class PartCountRequirement(
    val partKey: String,
    val partNo: String,
    val qtyPerAssembly: Int,
)

data class PartCountAssembly(
    val id: String,
    val requirements: List<PartCountRequirement>,
)

data class PartCountShipment(
    val id: String,
    val status: PartShipmentStatus,
    val expectedQuantities: Map<String, Int> = emptyMap(),
    val countedQuantities: Map<String, Int> = emptyMap(),
)

data class PartCountOrderItem(
    val id: String,
    val assemblyId: String,
    val assemblies: Int,
)

data class PartCountAllocation(
    val shipmentId: String,
    val orderItemId: String,
    val partKey: String,
    val qty: Int,
)

data class PartCountReject(
    val shipmentId: String,
    val partKey: String,
    val partNo: String,
    val qty: Int,
)

data class PartCountShipmentBalance(
    val expectedQty: Long,
    val receivedQty: Long,
    val rejectedQty: Long,
    val allocatedQty: Long,
    val availableQty: Long,
)

data class PartCountPartBalance(
    val partKey: String,
    val partNo: String,
    val expectedQty: Long,
    val receivedQty: Long,
    val rejectedQty: Long,
    val allocatedQty: Long,
    val availableQty: Long,
)

data class PartCountOrderPart(
    val partKey: String,
    val partNo: String,
    val qtyPerAssembly: Int,
    val requiredQty: Long,
    val allocatedQty: Long,
    val shortfallQty: Long,
    val availableQty: Long,
)

enum class PartBuildStatus { WAITING_FOR_PARTS, PARTIALLY_BUILDABLE, BUILDABLE }

data class PartCountOrderBuildability(
    val orderItemId: String,
    val assemblies: Int,
    val buildableAssemblies: Int,
    val remainingAssemblies: Int,
    val status: PartBuildStatus,
    val parts: List<PartCountOrderPart>,
)

data class PartCountCalculation(
    val parts: Map<String, PartCountPartBalance>,
    val shipments: Map<String, Map<String, PartCountShipmentBalance>>,
    val orders: Map<String, PartCountOrderBuildability>,
) {
    val surplus: Map<String, Long> get() = parts.mapValues { it.value.availableQty }
}

object PartCountEngine {

    fun calculate(
        assemblies: List<PartCountAssembly>,
        shipments: List<PartCountShipment>,
        orderItems: List<PartCountOrderItem>,
        allocations: List<PartCountAllocation>,
        rejects: List<PartCountReject>,
    ): PartCountCalculation {
        val assemblyById = uniqueById(assemblies, PartCountAssembly::id, "assembly")
        val shipmentById = uniqueById(shipments, PartCountShipment::id, "shipment")
        val orderItemById = uniqueById(orderItems, PartCountOrderItem::id, "order item")

        val requirementsByAssembly = assemblyById.mapValues { (_, assembly) ->
            require(assembly.requirements.map { canonicalPartKey(it.partKey, it.partNo) }.distinct().size ==
                assembly.requirements.size) {
                "Assembly ${assembly.id} contains a duplicate part."
            }
            assembly.requirements.associateBy { canonicalPartKey(it.partKey, it.partNo) }.also { requirements ->
                assembly.requirements.forEach {
                    require(it.qtyPerAssembly > 0) { "Quantity per assembly must be positive." }
                }
            }
        }

        orderItems.forEach { item ->
            require(item.assemblies > 0) { "Assembly quantity must be positive." }
            require(item.assemblyId in assemblyById) { "Order item ${item.id} has no assembly." }
        }

        val partNoByKey = linkedMapOf<String, String>()
        requirementsByAssembly.values.forEach { lines ->
            lines.forEach { (key, line) -> partNoByKey.putIfAbsent(key, line.partNo.trim()) }
        }

        val expectedQuantities = shipments.associate { shipment ->
            val expected = normalizeQuantities(shipment.id, shipment.expectedQuantities)
            val counted = normalizeQuantities(shipment.id, shipment.countedQuantities)
            (expected.keys + counted.keys).forEach { partNoByKey.putIfAbsent(it, it) }
            shipment.id to expected
        }
        val countedQuantities = shipments.associate { shipment ->
            shipment.id to normalizeQuantities(shipment.id, shipment.countedQuantities)
        }

        val rejectedByShipmentPart = linkedMapOf<Pair<String, String>, Long>()
        rejects.forEach { reject ->
            require(reject.qty > 0) { "Reject quantity must be positive." }
            val key = canonicalPartKey(reject.partKey, reject.partNo)
            val shipment = shipmentById[reject.shipmentId]
                ?: error("Reject ${reject.shipmentId} refers to a missing shipment.")
            require(shipment.status == PartShipmentStatus.RECEIVED) {
                "Only received shipments can have rejects."
            }
            partNoByKey.putIfAbsent(key, reject.partNo.trim())
            val bucket = reject.shipmentId to key
            rejectedByShipmentPart[bucket] = (rejectedByShipmentPart[bucket] ?: 0L) + reject.qty
        }
        rejectedByShipmentPart.forEach { (key, qty) ->
            require(qty <= (countedQuantities[key.first]?.get(key.second) ?: 0L)) {
                "Reject quantity exceeds the received quantity."
            }
        }

        val allocatedByShipmentPart = linkedMapOf<Pair<String, String>, Long>()
        val allocatedByOrderPart = linkedMapOf<Pair<String, String>, Long>()
        allocations.forEach { allocation ->
            require(allocation.qty >= 0) { "Allocation quantity cannot be negative." }
            val shipment = shipmentById[allocation.shipmentId]
                ?: error("Allocation refers to a missing shipment.")
            require(shipment.status == PartShipmentStatus.RECEIVED) {
                "Only received shipments can be allocated."
            }
            val item = orderItemById[allocation.orderItemId]
                ?: error("Allocation refers to a missing order item.")
            val key = canonicalKey(allocation.partKey)
            val requirement = requirementsByAssembly[item.assemblyId]?.get(key)
                ?: error("Allocation refers to a part not used by its order item.")
            val shipmentPart = allocation.shipmentId to key
            val orderPart = allocation.orderItemId to key
            allocatedByShipmentPart[shipmentPart] =
                (allocatedByShipmentPart[shipmentPart] ?: 0L) + allocation.qty
            allocatedByOrderPart[orderPart] =
                (allocatedByOrderPart[orderPart] ?: 0L) + allocation.qty
            partNoByKey.putIfAbsent(key, requirement.partNo.trim())
        }

        allocatedByShipmentPart.forEach { (key, qty) ->
            val count = countedQuantities[key.first]?.get(key.second) ?: 0L
            val rejected = rejectedByShipmentPart[key] ?: 0L
            require(qty <= count - rejected) { "Allocation quantity exceeds available shipment stock." }
        }
        allocatedByOrderPart.forEach { (key, qty) ->
            val item = orderItemById.getValue(key.first)
            val requirement = requirementsByAssembly.getValue(item.assemblyId).getValue(key.second)
            val required = item.assemblies.toLong() * requirement.qtyPerAssembly
            require(qty <= required) { "Allocation quantity exceeds the order item's part demand." }
        }

        val allKeys = linkedSetOf<String>().apply {
            addAll(partNoByKey.keys)
            addAll(rejectedByShipmentPart.keys.map { it.second })
            addAll(allocatedByShipmentPart.keys.map { it.second })
        }
        val balancesByKey = allKeys.associateWith { key ->
            val expected = shipments.filter { it.status == PartShipmentStatus.EXPECTED }
                .sumOf { expectedQuantities[it.id]?.get(key) ?: 0L }
            val received = shipments.filter { it.status == PartShipmentStatus.RECEIVED }
                .sumOf { countedQuantities[it.id]?.get(key) ?: 0L }
            val rejected = rejectedByShipmentPart.filterKeys { it.second == key }.values.sum()
            val allocated = allocatedByShipmentPart.filterKeys { it.second == key }.values.sum()
            PartCountPartBalance(
                partKey = key,
                partNo = partNoByKey[key] ?: key,
                expectedQty = expected,
                receivedQty = received,
                rejectedQty = rejected,
                allocatedQty = allocated,
                availableQty = (received - rejected - allocated).coerceAtLeast(0L),
            )
        }

        val shipmentBalances = shipments.associate { shipment ->
            val keys = expectedQuantities[shipment.id].orEmpty().keys +
                countedQuantities[shipment.id].orEmpty().keys +
                rejectedByShipmentPart.keys.filter { it.first == shipment.id }.map { it.second } +
                allocatedByShipmentPart.keys.filter { it.first == shipment.id }.map { it.second }
            shipment.id to keys.associateWith { key ->
                val expected = expectedQuantities[shipment.id]?.get(key) ?: 0L
                val count = countedQuantities[shipment.id]?.get(key) ?: 0L
                val rejected = rejectedByShipmentPart[shipment.id to key] ?: 0L
                val allocated = allocatedByShipmentPart[shipment.id to key] ?: 0L
                if (shipment.status == PartShipmentStatus.EXPECTED) {
                    PartCountShipmentBalance(expected, 0, 0, 0, 0)
                } else {
                    PartCountShipmentBalance(
                        expectedQty = expected,
                        receivedQty = count,
                        rejectedQty = rejected,
                        allocatedQty = allocated,
                        availableQty = count - rejected - allocated,
                    )
                }
            }
        }

        val orderBuildability = orderItems.associate { item ->
            val requirements = requirementsByAssembly.getValue(item.assemblyId)
            val details = requirements.map { (key, requirement) ->
                val required = item.assemblies.toLong() * requirement.qtyPerAssembly
                val allocated = allocatedByOrderPart[item.id to key] ?: 0L
                PartCountOrderPart(
                    partKey = key,
                    partNo = requirement.partNo,
                    qtyPerAssembly = requirement.qtyPerAssembly,
                    requiredQty = required,
                    allocatedQty = allocated,
                    shortfallQty = required - allocated,
                    availableQty = balancesByKey[key]?.availableQty ?: 0L,
                )
            }
            val buildable = if (details.isEmpty()) {
                0
            } else {
                details.minOf { it.allocatedQty / it.qtyPerAssembly }
                    .coerceAtMost(item.assemblies.toLong())
                    .toInt()
            }
            val status = when {
                buildable == item.assemblies -> PartBuildStatus.BUILDABLE
                buildable > 0 -> PartBuildStatus.PARTIALLY_BUILDABLE
                else -> PartBuildStatus.WAITING_FOR_PARTS
            }
            item.id to PartCountOrderBuildability(
                orderItemId = item.id,
                assemblies = item.assemblies,
                buildableAssemblies = buildable,
                remainingAssemblies = item.assemblies - buildable,
                status = status,
                parts = details,
            )
        }

        return PartCountCalculation(
            parts = balancesByKey,
            shipments = shipmentBalances,
            orders = orderBuildability,
        )
    }

    private fun canonicalPartKey(partKey: String, partNo: String): String {
        val key = canonicalKey(partKey)
        require(key == PartCountKey.of(partNo)) { "Part number does not match its part key." }
        return key
    }

    private fun canonicalKey(value: String): String = PartCountKey.of(value)

    private fun normalizeQuantities(shipmentId: String, source: Map<String, Int>): Map<String, Long> {
        val normalized = source.entries.associate { (rawKey, qty) ->
            require(qty >= 0) { "Shipment quantity cannot be negative." }
            canonicalKey(rawKey) to qty.toLong()
        }
        require(normalized.size == source.size) {
            "Shipment $shipmentId contains duplicate normalized part numbers."
        }
        return normalized
    }

    private fun <T> uniqueById(items: List<T>, id: (T) -> String, kind: String): Map<String, T> {
        val byId = items.associateBy(id)
        require(byId.size == items.size) { "Duplicate $kind id." }
        return byId
    }
}
