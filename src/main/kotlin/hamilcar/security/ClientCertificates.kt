package hamilcar.security

import hamilcar.Config
import org.eclipse.milo.opcua.stack.core.util.SelfSignedCertificateBuilder
import org.eclipse.milo.opcua.stack.core.util.SelfSignedCertificateGenerator
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyPair
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Hamilcar's OPC-UA client identity, generated once into the data directory.
 *
 * Every embedded client uses this certificate, so secured endpoints see a stable
 * application identity. The embedded server adds it to its trust list, which makes
 * the managed server client work on `Basic*`/`Aes*` endpoints without user setup.
 */
object ClientCertificates {
    /** Must match the client ApplicationUri: Milo rejects a URI that is not in the SAN. */
    const val APPLICATION_URI = "urn:hamilcar:client"

    private const val ALIAS = "client-ai"
    private val PASSWORD = "password".toCharArray()

    @Volatile private var cached: Pair<KeyPair, X509Certificate>? = null

    fun load(): Pair<KeyPair, X509Certificate> {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val dir = Paths.get(Config.certsDir(), "client")
            Files.createDirectories(dir)
            val file = dir.resolve("client.pfx")
            val keyStore = KeyStore.getInstance("PKCS12")

            if (!Files.exists(file)) {
                keyStore.load(null, PASSWORD)
                val keyPair = SelfSignedCertificateGenerator.generateRsaKeyPair(2048)
                val certificate = SelfSignedCertificateBuilder(keyPair)
                    .setCommonName("Hamilcar OPC UA Client")
                    .setOrganization("hamilcar")
                    .setOrganizationalUnit("dev")
                    .setLocalityName("local")
                    .setStateName("NA")
                    .setCountryCode("US")
                    .setApplicationUri(APPLICATION_URI)
                    .addDnsName("localhost")
                    .addIpAddress("127.0.0.1")
                    .build()
                keyStore.setKeyEntry(ALIAS, keyPair.private, PASSWORD, arrayOf(certificate))
                Files.newOutputStream(file).use { keyStore.store(it, PASSWORD) }
            } else {
                Files.newInputStream(file).use { keyStore.load(it, PASSWORD) }
            }

            val privateKey = keyStore.getKey(ALIAS, PASSWORD) as PrivateKey
            val certificate = keyStore.getCertificate(ALIAS) as X509Certificate
            val loaded = KeyPair(certificate.publicKey, privateKey) to certificate
            cached = loaded
            return loaded
        }
    }
}
