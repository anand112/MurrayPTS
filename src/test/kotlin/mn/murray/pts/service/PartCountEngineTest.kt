package mn.murray.pts.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PartCountEngineTest {

    @Test
    fun `only received stock contributes to availability and buildability`() {
        val result = PartCountEngine.calculate(
            assemblies = listOf(
                PartCountAssembly(
                    id = "assembly-a",
                    requirements = listOf(
                        PartCountRequirement("BOLT-M8", "bolt-m8", 2),
                        PartCountRequirement("PLATE-1", "plate-1", 1),
                    ),
                ),
            ),
            shipments = listOf(
                PartCountShipment(
                    id = "received",
                    status = PartShipmentStatus.RECEIVED,
                    countedQuantities = mapOf("BOLT-M8" to 10, "PLATE-1" to 3),
                    expectedQuantities = mapOf("BOLT-M8" to 12, "PLATE-1" to 3),
                ),
                PartCountShipment(
                    id = "expected",
                    status = PartShipmentStatus.EXPECTED,
                    expectedQuantities = mapOf("BOLT-M8" to 5),
                    countedQuantities = mapOf("BOLT-M8" to 4),
                ),
            ),
            orderItems = listOf(PartCountOrderItem("item-a", "assembly-a", 3)),
            allocations = listOf(
                PartCountAllocation("received", "item-a", "BOLT-M8", 3),
                PartCountAllocation("received", "item-a", "PLATE-1", 1),
            ),
            rejects = listOf(PartCountReject("received", "BOLT-M8", "bolt-m8", 2)),
        )

        assertEquals(5L, result.parts.getValue("BOLT-M8").expectedQty)
        assertEquals(10L, result.parts.getValue("BOLT-M8").receivedQty)
        assertEquals(0L, result.shipments.getValue("expected").getValue("BOLT-M8").receivedQty)
        assertEquals(2L, result.parts.getValue("BOLT-M8").rejectedQty)
        assertEquals(3L, result.parts.getValue("BOLT-M8").allocatedQty)
        assertEquals(5L, result.surplus.getValue("BOLT-M8"))
        assertEquals(12L, result.shipments.getValue("received").getValue("BOLT-M8").expectedQty)
        assertEquals(0L, result.shipments.getValue("expected").getValue("BOLT-M8").availableQty)

        val order = result.orders.getValue("item-a")
        assertEquals(1, order.buildableAssemblies)
        assertEquals(2, order.remainingAssemblies)
        assertEquals(PartBuildStatus.PARTIALLY_BUILDABLE, order.status)
        assertEquals(6L, order.parts.first { it.partKey == "BOLT-M8" }.requiredQty)
        assertEquals(3L, order.parts.first { it.partKey == "BOLT-M8" }.shortfallQty)
    }

    @Test
    fun `calculation refuses allocations beyond received usable stock`() {
        assertThrows(IllegalArgumentException::class.java) {
            PartCountEngine.calculate(
                assemblies = listOf(
                    PartCountAssembly("assembly-a", listOf(PartCountRequirement("P-1", "P-1", 1))),
                ),
                shipments = listOf(
                    PartCountShipment(
                        "shipment-a",
                        PartShipmentStatus.RECEIVED,
                        countedQuantities = mapOf("P-1" to 4),
                    ),
                ),
                orderItems = listOf(PartCountOrderItem("item-a", "assembly-a", 4)),
                allocations = listOf(PartCountAllocation("shipment-a", "item-a", "P-1", 3)),
                rejects = listOf(PartCountReject("shipment-a", "P-1", "P-1", 2)),
            )
        }
    }

    @Test
    fun `duplicate normalized part keys in an assembly are rejected`() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            PartCountEngine.calculate(
                assemblies = listOf(
                    PartCountAssembly(
                        "assembly-a",
                        listOf(
                            PartCountRequirement("P-1", "P-1", 1),
                            PartCountRequirement("p-1", "p-1", 2),
                        ),
                    ),
                ),
                shipments = emptyList(),
                orderItems = emptyList(),
                allocations = emptyList(),
                rejects = emptyList(),
            )
        }
        assertTrue(failure.message.orEmpty().contains("duplicate part"))
    }
}
