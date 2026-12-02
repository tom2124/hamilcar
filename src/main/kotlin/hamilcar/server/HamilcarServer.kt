package hamilcar.server

import hamilcar.security.SecurityPolicies
import org.eclipse.milo.opcua.sdk.server.OpcUaServer
import org.eclipse.milo.opcua.sdk.server.OpcUaServerConfig
import org.eclipse.milo.opcua.sdk.server.identity.AnonymousIdentityValidator
import org.eclipse.milo.opcua.sdk.server.identity.CompositeValidator
import org.eclipse.milo.opcua.sdk.server.identity.UsernameIdentityValidator
import org.eclipse.milo.opcua.sdk.server.identity.X509IdentityValidator
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy
import org.eclipse.milo.opcua.stack.core.types.builtin.DateTime
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText
import org.eclipse.milo.opcua.stack.core.types.enumerated.MessageSecurityMode
import org.eclipse.milo.opcua.stack.core.types.structured.BuildInfo
import org.eclipse.milo.opcua.stack.core.util.NonceUtil
import org.eclipse.milo.opcua.stack.transport.server.tcp.OpcTcpServerTransport
import org.eclipse.milo.opcua.stack.transport.server.tcp.OpcTcpServerTransportConfig
import java.util.concurrent.TimeUnit

data class UaUser(val name: String, val password: String, val roles: List<String> = emptyList())

class HamilcarServer(
    val port: Int,
    val serverName: String,
    val securityPolicies: List<String>,
    val users: List<UaUser>,
    val certDir: String,
    val modelJson: String,
    val alarmsJson: String,
    val onValueWritten: (String, String) -> Unit,
    /** Client certificates trusted on secured endpoints (Hamilcar's own client identity). */
    trustedClientCertificates: List<java.security.cert.X509Certificate> = emptyList()
) {
    private val bundle = CertLoader.load(certDir).also { bundle ->
        trustedClientCertificates.forEach { bundle.trustListManager.addTrustedCertificate(it) }
    }
    private val namespaceUri = "urn:hamilcar:server"
    private val serverPath = "/" + serverName
    private lateinit var server: OpcUaServer
    private lateinit var namespace: HamilcarNamespace

    init {
        // Seed secure random
        try { NonceUtil.blockUntilSecureRandomSeeded(10, TimeUnit.SECONDS) } catch (_: Exception) {}

        val certificate = bundle.certificate

        // Endpoint configs
        val endpoints = mutableSetOf<org.eclipse.milo.opcua.sdk.server.EndpointConfig>()
        val bindAddresses = listOf("0.0.0.0")
        val hostnames = (setOf(org.eclipse.milo.opcua.sdk.server.util.HostnameUtil.getHostname()) +
            org.eclipse.milo.opcua.sdk.server.util.HostnameUtil.getHostnames("0.0.0.0", true, false))

        val policies = securityPolicies.ifEmpty { listOf("None") }

        for (bindAddress in bindAddresses) {
            for (hostname in hostnames) {
                for (policyName in policies) {
                    val sp = SecurityPolicies.parse(policyName)
                    val mode = if (sp == SecurityPolicy.None) MessageSecurityMode.None else MessageSecurityMode.SignAndEncrypt
                    val builder = org.eclipse.milo.opcua.sdk.server.EndpointConfig.newBuilder()
                        .setBindAddress(bindAddress)
                        .setHostname(hostname)
                        .setPath(serverPath)
                        .setCertificate(certificate)
                        .setSecurityPolicy(sp)
                        .setSecurityMode(mode)
                        .addTokenPolicies(
                            org.eclipse.milo.opcua.sdk.server.OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS,
                            org.eclipse.milo.opcua.sdk.server.OpcUaServerConfig.USER_TOKEN_POLICY_USERNAME
                        )
                    endpoints.add(builder.copy().setTransportProfile(org.eclipse.milo.opcua.stack.core.transport.TransportProfile.TCP_UASC_UABINARY).setBindPort(port).build())
                }
                // Discovery endpoint (no security). Server-wide and conventional: Milo advertises
                // endpoints whose path ends with "/discovery" in the ApplicationDescription.
                val disc = org.eclipse.milo.opcua.sdk.server.EndpointConfig.newBuilder()
                    .setBindAddress(bindAddress)
                    .setHostname(hostname)
                    .setPath("/discovery")
                    .setCertificate(certificate)
                    .setSecurityPolicy(SecurityPolicy.None)
                    .setSecurityMode(MessageSecurityMode.None)
                    .addTokenPolicies(org.eclipse.milo.opcua.sdk.server.OpcUaServerConfig.USER_TOKEN_POLICY_ANONYMOUS)
                endpoints.add(disc.copy().setTransportProfile(org.eclipse.milo.opcua.stack.core.transport.TransportProfile.TCP_UASC_UABINARY).setBindPort(port).build())
            }
        }

        val identityValidator = CompositeValidator(
            AnonymousIdentityValidator.INSTANCE,
            UsernameIdentityValidator { challenge ->
                val u = challenge.username
                val p = challenge.password
                users.any { it.name == u && it.password == p }
            },
            X509IdentityValidator { true }
        )

        val serverConfigBuilder = OpcUaServerConfig.builder()
            .setApplicationUri(bundle.certificate.let { org.eclipse.milo.opcua.stack.core.util.CertificateUtil.getSanUri(it).orElse("urn:hamilcar:server") })
            .setApplicationName(LocalizedText.english("Hamilcar OPC UA Server"))
            .setEndpoints(endpoints)
            .setBuildInfo(BuildInfo("urn:hamilcar:server", "hamilcar", "hamilcar", OpcUaServer.SDK_VERSION, "", DateTime.now()))
            .setCertificateManager(bundle.certificateManager)
            .setIdentityValidator(identityValidator)
            .setProductUri("urn:hamilcar:server")

        val serverConfig = serverConfigBuilder.build()

        server = OpcUaServer(
            serverConfig,
            { transportProfile ->
                val tc = OpcTcpServerTransportConfig.newBuilder().build()
                OpcTcpServerTransport(tc)
            }
        )

        namespace = HamilcarNamespace(server, namespaceUri, modelJson, alarmsJson, onValueWritten)
        namespace.startup()
    }

    fun getServer(): OpcUaServer = server
    fun getNamespace(): HamilcarNamespace = namespace

    fun endpoints(): List<hamilcar.model.EndpointInfo> = runCatching {
        server.boundEndpoints.map {
            hamilcar.model.EndpointInfo(it.endpointUrl, it.securityPolicy.uri, it.securityMode.name)
        }
    }.getOrElse { emptyList() }

    fun endpointsAsStrings(): List<String> = endpoints().map { it.endpointUrl }

    fun startup(): java.util.concurrent.CompletableFuture<OpcUaServer> = server.startup()

    fun shutdown(): java.util.concurrent.CompletableFuture<OpcUaServer> {
        namespace.shutdown()
        return server.shutdown()
    }

}