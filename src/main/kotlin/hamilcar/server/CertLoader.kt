package hamilcar.server

import org.eclipse.milo.opcua.stack.core.security.DefaultCertificateGroup
import org.eclipse.milo.opcua.stack.core.security.DefaultCertificateManager
import org.eclipse.milo.opcua.stack.core.security.DefaultServerCertificateValidator
import org.eclipse.milo.opcua.stack.core.security.FileBasedCertificateQuarantine
import org.eclipse.milo.opcua.stack.core.security.FileBasedTrustListManager
import org.eclipse.milo.opcua.stack.core.security.KeyStoreCertificateStore
import org.eclipse.milo.opcua.stack.core.util.CertificateUtil
import org.eclipse.milo.opcua.stack.core.util.SelfSignedCertificateBuilder
import org.eclipse.milo.opcua.stack.core.util.SelfSignedCertificateGenerator
import org.eclipse.milo.opcua.sdk.server.util.HostnameUtil
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.KeyPair
import java.security.KeyStore
import java.security.PrivateKey
import java.util.UUID
import java.util.regex.Pattern

data class CertBundle(
    val certificate: java.security.cert.X509Certificate,
    val certificateManager: DefaultCertificateManager
)

object CertLoader {
    private val IP_ADDR_PATTERN = Pattern.compile("^(([01]?\\d\\d?|2[0-4]\\d|25[0-5])\\.){3}([01]?\\d\\d?|2[0-4]\\d|25[0-5])$")
    private const val SERVER_ALIAS = "server-ai"
    private val PASSWORD = "password".toCharArray()

    fun load(certDir: String): CertBundle {
        val baseDir = Paths.get(certDir)
        Files.createDirectories(baseDir)
        val pkiDir = baseDir.resolve("pki")
        Files.createDirectories(pkiDir)
        val keyStoreFile = baseDir.resolve("server.pfx")

        val keyStore = KeyStore.getInstance("PKCS12")

        if (!Files.exists(keyStoreFile)) {
            keyStore.load(null, PASSWORD)
            val keyPair = SelfSignedCertificateGenerator.generateRsaKeyPair(2048)
            val applicationUri = "urn:eclipse:milo:hamilcar:server:" + UUID.randomUUID()

            val builder = SelfSignedCertificateBuilder(keyPair)
                .setCommonName("Hamilcar OPC UA Server")
                .setOrganization("hamilcar")
                .setOrganizationalUnit("dev")
                .setLocalityName("local")
                .setStateName("NA")
                .setCountryCode("US")
                .setApplicationUri(applicationUri)

            val hostnames = (setOf(HostnameUtil.getHostname()) + HostnameUtil.getHostnames("0.0.0.0", false))
            for (hostname in hostnames) {
                if (IP_ADDR_PATTERN.matcher(hostname).matches()) builder.addIpAddress(hostname)
                else builder.addDnsName(hostname)
            }

            val certificate = builder.build()

            keyStore.setKeyEntry(SERVER_ALIAS, keyPair.private, PASSWORD, arrayOf(certificate))
            Files.newOutputStream(keyStoreFile).use { keyStore.store(it, PASSWORD) }
        } else {
            Files.newInputStream(keyStoreFile).use { keyStore.load(it, PASSWORD) }
        }

        val serverPrivateKey = keyStore.getKey(SERVER_ALIAS, PASSWORD) as PrivateKey
        val serverCertificate = keyStore.getCertificate(SERVER_ALIAS) as java.security.cert.X509Certificate

        val trustListManager = FileBasedTrustListManager.createAndInitialize(pkiDir)
        val certificateQuarantine = FileBasedCertificateQuarantine.create(pkiDir.resolve("rejected").resolve("certs"))
        val certificateValidator = DefaultServerCertificateValidator(trustListManager, certificateQuarantine)
        val certificateStore = KeyStoreCertificateStore.createAndInitialize(
            KeyStoreCertificateStore.Settings(keyStoreFile, { PASSWORD }, { PASSWORD })
        )
        val defaultGroup = DefaultCertificateGroup(trustListManager, certificateStore, certificateQuarantine, certificateValidator)
        val certificateManager = DefaultCertificateManager(defaultGroup)

        return CertBundle(serverCertificate, certificateManager)
    }
}