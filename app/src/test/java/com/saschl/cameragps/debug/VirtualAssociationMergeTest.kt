package com.saschl.cameragps.debug

import com.saschl.cameragps.VirtualAssociation
import com.saschl.cameragps.service.CompanionAssociation
import com.saschl.cameragps.service.mergeCompanionAssociations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class VirtualAssociationMergeTest {
    @Test
    fun preservesTheOriginalSystemListWhenThereAreNoVirtualCameras() {
        val system = listOf(CompanionAssociation(4, "AA:BB:00:00:00:00", "Physical camera"))
        assertSame(system, mergeCompanionAssociations(system, emptyList()))
    }

    @Test
    fun mergesVirtualRowsAndResolvesCaseInsensitiveAddressCollisions() {
        val physical = CompanionAssociation(4, "AA:BB:00:00:00:00", "Physical camera")
        val duplicate = CompanionAssociation(5, "02:a1:fa:00:00:01", "Conflicting name")
        val virtual = VirtualAssociation(0x60000001, "02:A1:FA:00:00:01", "Virtual camera")
        val expected = CompanionAssociation(virtual.id, virtual.address, virtual.displayName)
        assertEquals(listOf(physical, expected), mergeCompanionAssociations(
            listOf(physical, duplicate),
            listOf(virtual.copy(address = virtual.address.lowercase()), virtual),
        ))
        assertEquals(listOf(expected), mergeCompanionAssociations(emptyList(), listOf(virtual)))
    }
}
