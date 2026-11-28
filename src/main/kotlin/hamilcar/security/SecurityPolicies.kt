package hamilcar.security

import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy

/**
 * Config-name -> Milo [SecurityPolicy] mapping for the policies Hamilcar can serve
 * with its generated RSA certificate.
 *
 * Unknown names are rejected instead of silently falling back to [SecurityPolicy.None]:
 * a typo in a security-testing tool must never downgrade an endpoint to plaintext.
 */
object SecurityPolicies {
    private val byName: Map<String, SecurityPolicy> = linkedMapOf(
        "None" to SecurityPolicy.None,
        "Basic128Rsa15" to SecurityPolicy.Basic128Rsa15,
        "Basic256" to SecurityPolicy.Basic256,
        "Basic256Sha256" to SecurityPolicy.Basic256Sha256,
        "Aes128Sha256" to SecurityPolicy.Aes128_Sha256_RsaOaep,
        "Aes256Sha256" to SecurityPolicy.Aes256_Sha256_RsaPss
    )

    val supported: List<String> = byName.keys.toList()

    fun parse(name: String): SecurityPolicy = byName[name]
        ?: throw IllegalArgumentException(
            "unsupported security policy '$name'; supported: ${supported.joinToString(", ")}"
        )
}
