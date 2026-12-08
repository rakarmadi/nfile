package dev.raka.nfile.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpsTest {
    @Test
    fun folderMergePolicyDoesNotOverwriteFiles() {
        val policies = ConflictPolicies()
        policies.set(merge = true, Resolution.Overwrite)
        assertEquals(Resolution.Overwrite, policies.get(merge = true))
        assertNull(policies.get(merge = false))

        policies.set(merge = false, Resolution.Rename)
        assertEquals(Resolution.Overwrite, policies.get(merge = true))
        assertEquals(Resolution.Rename, policies.get(merge = false))
    }
}
