package hamilcar.security

import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SecurityPoliciesTest {
    @Test
    fun `every supported name resolves to a policy`() {
        assertEquals(SecurityPolicy.None, SecurityPolicies.parse("None"))
        assertEquals(SecurityPolicy.Basic256Sha256, SecurityPolicies.parse("Basic256Sha256"))
        assertEquals(SecurityPolicy.Aes128_Sha256_RsaOaep, SecurityPolicies.parse("Aes128Sha256"))
        assertEquals(SecurityPolicy.Aes256_Sha256_RsaPss, SecurityPolicies.parse("Aes256Sha256"))
    }

    @Test
    fun `unknown policy is rejected, never downgraded to None`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            SecurityPolicies.parse("Basic999")
        }
        assertTrue(e.message!!.contains("unsupported security policy"))
        assertTrue(e.message!!.contains("supported"))
    }
}
