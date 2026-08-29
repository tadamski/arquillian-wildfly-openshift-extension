package org.wildfly.arquillian.openshift;

import static org.wildfly.arquillian.openshift.api.Constants.DEFAULT_MAVEN_REPO_PATH;
import static org.wildfly.arquillian.openshift.api.Constants.HAPROXY_CHART;
import static org.wildfly.arquillian.openshift.api.Constants.OPENSHIFT_NAMESPACE;
import static org.wildfly.arquillian.openshift.api.Constants.OPENSHIFT_PASSWORD;
import static org.wildfly.arquillian.openshift.api.Constants.OPENSHIFT_PRINCIPAL;
import static org.wildfly.arquillian.openshift.api.Constants.OPENSHIFT_REGISTRY_URL;
import static org.wildfly.arquillian.openshift.api.Constants.OPENSHIFT_REGISTRY_USERNAME;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.impl.DefaultServiceLocator;
import org.eclipse.aether.internal.impl.EnhancedLocalRepositoryManagerFactory;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.LocalRepositoryManager;
import org.eclipse.aether.repository.NoLocalRepositoryManagerException;
import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.arquillian.container.spi.client.protocol.ProtocolDescription;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.galleon.ProvisioningException;
import org.jboss.galleon.api.GalleonBuilder;
import org.jboss.galleon.api.GalleonFeaturePack;
import org.jboss.galleon.api.Provisioning;
import org.jboss.galleon.api.ProvisioningBuilder;
import org.jboss.galleon.api.config.GalleonProvisioningConfig;
import org.jboss.galleon.maven.plugin.util.MavenArtifactRepositoryManager;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.exporter.ZipExporter;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.jboss.shrinkwrap.descriptor.api.Descriptor;
import org.slf4j.simple.SimpleLogger;
import org.w3c.dom.Document;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.protocol.TestExecutorApplication;
import org.wildfly.arquillian.openshift.protocol.TestExecutorEndpoint;
import org.wildfly.plugin.tools.GalleonUtils;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.BuildImageResultCallback;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientBuilder;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.command.PushImageResultCallback;
import com.marcnuri.helm.Helm;
import com.marcnuri.helm.InstallCommand;

import io.fabric8.kubernetes.api.model.rbac.PolicyRuleBuilder;
import io.fabric8.kubernetes.api.model.rbac.Role;
import io.fabric8.kubernetes.api.model.rbac.RoleBinding;
import io.fabric8.kubernetes.api.model.rbac.RoleBindingBuilder;
import io.fabric8.kubernetes.api.model.rbac.RoleBuilder;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.openshift.client.OpenShiftClient;

import org.apache.maven.repository.internal.MavenRepositorySystemUtils;

public class WildFlyOpenShiftContainer implements DeployableContainer<WildFlyOpenShiftArquillianConfiguration> {

    private static final Logger log = Logger.getLogger(WildFlyOpenShiftContainer.class.getName());

    private static final Set<String> pushedImages = ConcurrentHashMap.newKeySet();
    private static final Set<String> usersConfigured = ConcurrentHashMap.newKeySet();
    private static final Set<String> executorDeployed = ConcurrentHashMap.newKeySet();
    private static final Set<String> routeTimeoutSet = ConcurrentHashMap.newKeySet();
    private static final Set<String> yamlGenerated = ConcurrentHashMap.newKeySet();
    private static volatile boolean rbacConfigured = false;

    private final GalleonBuilder galleonBuilder;
    private final DockerClientConfig dockerClientConfig;
    private final Yaml yaml;
    private final Config openShiftConfig;

    public WildFlyOpenShiftContainer() throws Exception {
        this.galleonBuilder = configureGalleonBuilder();
        this.dockerClientConfig = createDockerClientConfig();
        this.yaml = createYaml();
        this.openShiftConfig = createOpenShiftConfig();
    }

    private GalleonBuilder configureGalleonBuilder() throws NoLocalRepositoryManagerException, ProvisioningException {

        DefaultServiceLocator locator = MavenRepositorySystemUtils.newServiceLocator();
        RepositorySystem system = locator.getService(RepositorySystem.class);

        DefaultRepositorySystemSession session = MavenRepositorySystemUtils.newSession();

        LocalRepository localRepository = new LocalRepository(
                System.getenv("HOME") + Constants.DEFAULT_MAVEN_REPO_PATH);
        LocalRepositoryManager localRepositoryManager = new EnhancedLocalRepositoryManagerFactory().newInstance(session,
                localRepository);
        session.setLocalRepositoryManager(localRepositoryManager);

        GalleonBuilder galleonBuilder = new GalleonBuilder();
        galleonBuilder.addArtifactResolver(new MavenArtifactRepositoryManager(system, session));
        return galleonBuilder;
    }

    private DockerClientConfig createDockerClientConfig() {
        return DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerTlsVerify(false)
                .withRegistryUsername(OPENSHIFT_REGISTRY_USERNAME)
                .withRegistryPassword(getOpenShiftBearerToken())
                .withRegistryUrl(OPENSHIFT_REGISTRY_URL)
                .build();
    }

    private String getOpenShiftBearerToken() {
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            return client.getConfiguration().getAutoOAuthToken();
        }
    }

    private Yaml createYaml() {
        DumperOptions options = new DumperOptions();
        options.setIndent(2);
        options.setPrettyFlow(true);
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);

        return new Yaml(options);
    }

    private Config createOpenShiftConfig() {
        return new ConfigBuilder().withUsername(OPENSHIFT_PRINCIPAL).withPassword(OPENSHIFT_PASSWORD).build();
    }

    @Override
    public Class<WildFlyOpenShiftArquillianConfiguration> getConfigurationClass() {
        return WildFlyOpenShiftArquillianConfiguration.class;
    }

    @Override
    public ProtocolDescription getDefaultProtocol() {
        return new ProtocolDescription("OpenShiftHTTP");
    }

    @Override
    public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
        try {
            deploy(new WildFlyServerDescriptor(archive));
            return new ProtocolMetaData();
        } catch (Exception e) {
            throw new DeploymentException(e.getMessage(), e);
        }
    }

    @Override
    public void deploy(Descriptor descriptor) throws DeploymentException {
        System.setProperty(SimpleLogger.DEFAULT_LOG_LEVEL_KEY, "DEBUG");
        try {
            if (!(descriptor instanceof WildFlyServerDescriptor)) {
                throw new IllegalArgumentException("descriptor must be an instance of WildflyServerDescriptor");
            }
            WildFlyServerDescriptor serverDescriptor = (WildFlyServerDescriptor) descriptor;
            Archive<?> archive = serverDescriptor.getArchive();

            boolean provisioned = provisionServer(serverDescriptor);
            final InputStream input = archive.as(ZipExporter.class).exportAsInputStream();
            java.nio.file.Files.copy(input,
                    new File("target/" + archive.getName()).toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            if (provisioned && pushedImages.add(serverDescriptor.getServerName())) {
                installDockerImage(serverDescriptor.getServerName());
            }
            deployWildFlyServer(serverDescriptor);
        } catch (Exception e) {
            throw new DeploymentException(e.getMessage(), e);
        }
    }

    private boolean provisionServer(WildFlyServerDescriptor serverDescriptor)
            throws URISyntaxException, ProvisioningException, NoLocalRepositoryManagerException, IOException {

        GalleonProvisioningConfig config = buildGalleonConfig(galleonBuilder, serverDescriptor.getLayers(),
                serverDescriptor.getExcludedLayers());
        ProvisioningBuilder builder = galleonBuilder.newProvisioningBuilder(config);

        String serverName = serverDescriptor.getServerName();

        log.info("Provisioning of server " + serverName + " for deployment " + serverDescriptor.getDeploymentName()
                + " started");

        File serverFile = new File(serverName);
        if (serverFile.exists()) {
            log.info("Server present in cache - skipping the build");
            return false;
        } else {
            try (Provisioning pm = builder.setInstallationHome(Path.of(serverName)).build()) {
                pm.provision(config);
            }
            configureTransactionTimeout(serverName);
            if (serverDescriptor.isJdbcTxStore()) {
                configureJdbcTxStore(serverName);
            }
            if (serverDescriptor.isXaDatasource()) {
                configureXaDatasource(serverName);
            }
            configurePassivationCache(serverName);
            fixEjb3ModuleXml(serverName);
            fixHttpClientModule(serverName);
            if (serverDescriptor.getPrincipal() != null && serverDescriptor.getPassword() != null) {
                configureUsers(serverName, serverDescriptor.getPrincipal(), serverDescriptor.getPassword());
                configureRecoveryAuthentication(serverName, serverDescriptor.getPrincipal(), serverDescriptor.getPassword());
            }
            if (serverDescriptor.getReplicas() > 1) {
                configureJGroupsTcpPing(serverName);
            }
            return true;
        }
    }

    private void configurePassivationCache(String serverName) throws IOException {
        Path standaloneXml = Path.of(serverName, "standalone", "configuration", "standalone.xml");
        if (!Files.exists(standaloneXml)) {
            return;
        }
        String xml = Files.readString(standaloneXml, StandardCharsets.UTF_8);
        if (!xml.contains("max-active-beans")) {
            return;
        }
        xml = xml.replace(
                "max-active-beans=\"10000\"",
                "max-active-beans=\"5\"");
        Files.writeString(standaloneXml, xml, StandardCharsets.UTF_8);
        log.info("Configured max-active-beans to 5 for passivation testing in " + serverName);
    }

    private void fixEjb3ModuleXml(String serverName) throws IOException {
        Path moduleXml = Path.of(serverName, "modules", "system", "layers", "base",
                "org", "jboss", "ejb3", "main", "module.xml");
        if (!Files.exists(moduleXml)) {
            return;
        }
        String xml = Files.readString(moduleXml, StandardCharsets.UTF_8);
        if (xml.contains("jakarta.ejb.api")) {
            return;
        }
        xml = xml.replace(
                "</resources>",
                "</resources>\n\n    <dependencies>\n" +
                "        <module name=\"jakarta.ejb.api\"/>\n" +
                "    </dependencies>");
        Files.writeString(moduleXml, xml, StandardCharsets.UTF_8);
        log.info("Patched org.jboss.ejb3 module to depend on jakarta.ejb.api in " + serverName);
    }

    private void fixHttpClientModule(String serverName) throws IOException {
        Path moduleDir = Path.of(serverName, "modules", "system", "layers", "base",
                "org", "wildfly", "http-client", "common", "main");
        if (!Files.exists(moduleDir)) {
            return;
        }
        Path moduleXml = moduleDir.resolve("module.xml");
        String xml = Files.readString(moduleXml, StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("wildfly-http-client-common-([^\"]+)\\.jar").matcher(xml);
        if (!m.find()) {
            return;
        }
        String oldJarName = m.group(0);
        Path oldJar = moduleDir.resolve(oldJarName);
        Properties mavenProperties = new Properties();
        mavenProperties.load(new FileInputStream("target/maven.properties"));
        String snapshotVersion = mavenProperties.getProperty("version.wildfly.http.client");
        if (snapshotVersion == null) {
            return;
        }
        String newJarName = "wildfly-http-client-common-" + snapshotVersion + ".jar";
        if (oldJarName.equals(newJarName)) {
            return;
        }
        Path snapshotJar = Path.of(System.getProperty("user.home"), ".m2", "repository",
                "org", "wildfly", "wildfly-http-client", "wildfly-http-client-common",
                snapshotVersion, newJarName);
        if (!Files.exists(snapshotJar)) {
            log.warning("Cannot fix http-client module: jar not found at " + snapshotJar);
            return;
        }
        Files.copy(snapshotJar, moduleDir.resolve(newJarName), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(oldJar);
        xml = xml.replace(oldJarName, newJarName);
        Files.writeString(moduleXml, xml, StandardCharsets.UTF_8);
        log.info("Replaced " + oldJarName + " with " + newJarName + " in " + serverName);
    }

    private void configureUsers(String serverName, String principal, String password) throws IOException {
        Path configDir = Path.of(serverName, "standalone", "configuration");
        String appHash = userHash(principal, "ApplicationRealm", password);
        String mgmtHash = userHash(principal, "ManagementRealm", password);

        Path appUsers = configDir.resolve("application-users.properties");
        appendProperty(appUsers, principal, appHash);
        Path appRoles = configDir.resolve("application-roles.properties");
        appendProperty(appRoles, principal, "");
        Path mgmtUsers = configDir.resolve("mgmt-users.properties");
        appendProperty(mgmtUsers, principal, mgmtHash);
        log.info("Configured application and management users in " + serverName);
    }

    /**
     * Writes a server-level {@code wildfly-config.xml} providing a default outbound identity for the
     * Elytron authentication client.
     * <p>
     * Deployments bundle their own {@code META-INF/wildfly-config.xml}, which supplies credentials for
     * transaction outflow that runs in the deployment context (e.g. {@code beforeCompletion}). The
     * Narayana periodic recovery scan, however, runs on a server-global background thread with no
     * deployment context and no user identity, so {@code AuthenticationContext.captureCurrent()} on that
     * thread resolves no credentials. As a result {@code HttpRemoteTransactionPeer.recover()} sends an
     * anonymous request, the secured peer challenges it, and recovery fails with
     * {@code SecurityException: Authentication failed} on every cycle.
     * <p>
     * By writing this file into the server and pointing {@code wildfly.config.url} at it (see
     * {@link #generateOperatorYaml(WildFlyServerDescriptor)}), the JVM default authentication context
     * carries the same {@code jta}/{@code jboss} match rule used by the deployment configs, so the
     * recovery thread can authenticate. The credential matches the configured application user.
     */
    private void configureRecoveryAuthentication(String serverName, String principal, String password) throws IOException {
        Path wildflyConfig = Path.of(serverName, "standalone", "configuration", "wildfly-config.xml");
        String xml = ""
                + "<configuration>\n"
                + "    <authentication-client xmlns=\"urn:elytron:1.0\">\n"
                + "        <authentication-rules>\n"
                + "            <rule use-configuration=\"jta\">\n"
                + "                <match-abstract-type name=\"jta\" authority=\"jboss\"/>\n"
                + "            </rule>\n"
                + "            <rule use-configuration=\"jta\">\n"
                + "                <match-protocol name=\"http\"/>\n"
                + "            </rule>\n"
                + "        </authentication-rules>\n"
                + "        <authentication-configurations>\n"
                + "            <configuration name=\"jta\">\n"
                + "                <sasl-mechanism-selector selector=\"DIGEST-MD5\"/>\n"
                + "                <providers>\n"
                + "                    <use-service-loader/>\n"
                + "                </providers>\n"
                + "                <set-user-name name=\"" + principal + "\"/>\n"
                + "                <credentials>\n"
                + "                    <clear-password password=\"" + password + "\"/>\n"
                + "                </credentials>\n"
                + "                <set-mechanism-realm name=\"ApplicationRealm\"/>\n"
                + "            </configuration>\n"
                + "        </authentication-configurations>\n"
                + "    </authentication-client>\n"
                + "</configuration>\n";
        Files.writeString(wildflyConfig, xml, StandardCharsets.UTF_8);
        log.info("Configured server-level wildfly-config.xml for transaction recovery authentication in " + serverName);
    }

    private void appendProperty(Path file, String key, String value) throws IOException {
        String line = key + "=" + value + "\n";
        if (Files.exists(file)) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            if (content.contains(key + "=")) {
                return;
            }
            Files.writeString(file, content + line, StandardCharsets.UTF_8);
        } else {
            Files.writeString(file, line, StandardCharsets.UTF_8);
        }
    }

    private String userHash(String user, String realm, String password) {
        java.security.MessageDigest md;
        try {
            md = java.security.MessageDigest.getInstance("MD5");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
        byte[] digest = md.digest((user + ":" + realm + ":" + password).getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private void configureTransactionTimeout(String serverName) throws IOException {
        Path standaloneXml = Path.of(serverName, "standalone", "configuration", "standalone.xml");
        if (!Files.exists(standaloneXml)) {
            return;
        }
        String xml = Files.readString(standaloneXml, StandardCharsets.UTF_8);
        if (!xml.contains("coordinator-environment")) {
            return;
        }
        xml = xml.replace(
                "<coordinator-environment ",
                "<coordinator-environment default-timeout=\"60\" ");
        xml = xml.replace(
                "${jboss.tx.node.id:1}",
                "${env.HOSTNAME:1}");
        xml = xml.replace(
                "transactions-recovery-graceful-shutdown=\"ignore\"",
                "recovery-listener=\"true\"");
        if (!xml.contains("periodicRecoveryPeriod")) {
            xml = xml.replace(
                    "</extensions>",
                    "</extensions>\n" +
                    "    <system-properties>\n" +
                    "        <property name=\"com.arjuna.ats.arjuna.recovery.periodicRecoveryPeriod\" value=\"10\"/>\n" +
                    "        <property name=\"com.arjuna.ats.arjuna.recovery.recoveryBackoffPeriod\" value=\"5\"/>\n" +
                    "    </system-properties>");
        }
        if (!xml.contains("configmap-scanner")) {
            xml = xml.replace(
                    "</subsystem><!--end-deployment-scanner-->",
                    "    <deployment-scanner name=\"configmap-scanner\"" +
                    " path=\"${env.CONFIGMAP_ARCHIVE_DIR:/tmp/no-configmap-archive}\"" +
                    " scan-interval=\"5000\"/>\n" +
                    "            </subsystem><!--end-deployment-scanner-->");
            if (!xml.contains("end-deployment-scanner")) {
                xml = xml.replace(
                        "scan-interval=\"5000\" runtime-failure-causes-rollback=\"${jboss.deployment.scanner.rollback.on.failure:false}\"/>",
                        "scan-interval=\"5000\" runtime-failure-causes-rollback=\"${jboss.deployment.scanner.rollback.on.failure:false}\"/>\n" +
                        "                <deployment-scanner name=\"configmap-scanner\"" +
                        " path=\"${env.CONFIGMAP_ARCHIVE_DIR:/tmp/no-configmap-archive}\"" +
                        " scan-interval=\"5000\"/>");
            }
        }
        Files.writeString(standaloneXml, xml, StandardCharsets.UTF_8);
        log.info("Configured transaction timeout, unique node-identifier, recovery listener, and fast recovery scan for " + serverName);
    }

    private void configureJdbcTxStore(String serverName) throws IOException {
        Path standaloneXml = Path.of(serverName, "standalone", "configuration", "standalone.xml");
        if (!Files.exists(standaloneXml)) {
            return;
        }
        String xml = Files.readString(standaloneXml, StandardCharsets.UTF_8);
        xml = xml.replace(
                "<object-store path=\"tx-object-store\" relative-to=\"jboss.server.data.dir\"/>",
                "<object-store path=\"tx-object-store\" relative-to=\"jboss.server.data.dir\"/>\n" +
                "                    <jdbc-store datasource-jndi-name=\"java:jboss/datasources/TxStoreDS\"/>");
        xml = xml.replace(
                "<drivers>",
                "<datasource jta=\"false\" jndi-name=\"java:jboss/datasources/TxStoreDS\"" +
                " pool-name=\"TxStoreDS\" enabled=\"true\">\n" +
                "                        <connection-url>jdbc:postgresql://" +
                "${env.POSTGRESQL_HOST:localhost}:${env.POSTGRESQL_PORT:5432}/" +
                "${env.POSTGRESQL_DATABASE}</connection-url>\n" +
                "                        <driver>postgresql</driver>\n" +
                "                        <security user-name=\"${env.POSTGRESQL_USER}\"" +
                " password=\"${env.POSTGRESQL_PASSWORD}\"/>\n" +
                "                    </datasource>\n" +
                "                <drivers>");
        // Enable cross-node recovery: the orphan filter checks xaRecoveryNodes
        // to decide whether to recover XA resources created by other nodes.
        // "*" means recover all nodes' orphaned resources from the shared JDBC store.
        if (!xml.contains("xaRecoveryNodes")) {
            if (xml.contains("<system-properties>")) {
                xml = xml.replace(
                        "</system-properties>",
                        "        <property name=\"com.arjuna.ats.jta.xaRecoveryNodes\" value=\"*\"/>\n" +
                        "    </system-properties>");
            } else {
                xml = xml.replace(
                        "</extensions>",
                        "</extensions>\n" +
                        "    <system-properties>\n" +
                        "        <property name=\"com.arjuna.ats.jta.xaRecoveryNodes\" value=\"*\"/>\n" +
                        "    </system-properties>");
            }
        }
        Files.writeString(standaloneXml, xml, StandardCharsets.UTF_8);
        log.info("Configured JDBC TX object store with non-JTA TxStoreDS and cross-node recovery for " + serverName);
    }

    /**
     * Replaces the Galleon-provisioned non-XA {@code PostgreSQLDS} datasource with an XA variant
     * using {@code org.postgresql.xa.PGXADataSource}.
     * <p>
     * Without this, WildFly uses LRCO (Last Resource Commit Optimization) for the non-XA
     * datasource: {@code connection.commit()} runs BEFORE XA resources commit. This means
     * data is already visible in PostgreSQL before a crash — no XA-prepared state exists
     * for the recovery manager to complete. With an XA datasource, PostgreSQL participates
     * in real 2PC: data stays in {@code XA PREPARE} state until the recovery manager issues
     * {@code XA COMMIT} after restart.
     * <p>
     * <b>Prerequisite:</b> PostgreSQL must have {@code max_prepared_transactions > 0}
     * (default is 0, which disables XA). Set it in {@code postgresql.conf} or via
     * {@code ALTER SYSTEM SET max_prepared_transactions = 10; SELECT pg_reload_conf();}.
     */
    private void configureXaDatasource(String serverName) throws IOException {
        Path standaloneXml = Path.of(serverName, "standalone", "configuration", "standalone.xml");
        if (!Files.exists(standaloneXml)) {
            return;
        }
        String xml = Files.readString(standaloneXml, StandardCharsets.UTF_8);
        xml = xml.replaceAll(
                "(?s)<datasource[^>]*pool-name=\"PostgreSQLDS\"[^>]*>.*?</datasource>\\s*",
                "");
        String xaDs =
                "<xa-datasource jndi-name=\"java:jboss/datasources/PostgreSQLDS\"" +
                " pool-name=\"PostgreSQLDS\" enabled=\"true\">\n" +
                "                        <xa-datasource-property name=\"ServerName\">" +
                "${env.POSTGRESQL_HOST:localhost}</xa-datasource-property>\n" +
                "                        <xa-datasource-property name=\"PortNumber\">" +
                "${env.POSTGRESQL_PORT:5432}</xa-datasource-property>\n" +
                "                        <xa-datasource-property name=\"DatabaseName\">" +
                "${env.POSTGRESQL_DATABASE}</xa-datasource-property>\n" +
                "                        <xa-datasource-class>" +
                "org.postgresql.xa.PGXADataSource</xa-datasource-class>\n" +
                "                        <driver>postgresql</driver>\n" +
                "                        <xa-pool>\n" +
                "                            <min-pool-size>0</min-pool-size>\n" +
                "                            <max-pool-size>20</max-pool-size>\n" +
                "                        </xa-pool>\n" +
                "                        <security user-name=\"${env.POSTGRESQL_USER}\"" +
                " password=\"${env.POSTGRESQL_PASSWORD}\"/>\n" +
                "                        <recovery>\n" +
                "                            <recover-credential user-name=\"${env.POSTGRESQL_USER}\"" +
                " password=\"${env.POSTGRESQL_PASSWORD}\"/>\n" +
                "                        </recovery>\n" +
                "                        <validation>\n" +
                "                            <valid-connection-checker class-name=\"" +
                "org.jboss.jca.adapters.jdbc.extensions.postgres.PostgreSQLValidConnectionChecker\"/>\n" +
                "                            <exception-sorter class-name=\"" +
                "org.jboss.jca.adapters.jdbc.extensions.postgres.PostgreSQLExceptionSorter\"/>\n" +
                "                        </validation>\n" +
                "                    </xa-datasource>\n" +
                "                    ";
        xml = xml.replace("<drivers>", xaDs + "<drivers>");
        Files.writeString(standaloneXml, xml, StandardCharsets.UTF_8);
        log.info("Replaced non-XA PostgreSQLDS with XA datasource (PGXADataSource) in " + serverName);
    }

    private void configureJGroupsTcpPing(String serverName) throws IOException {
        Path standaloneXml = Path.of(serverName, "standalone", "configuration", "standalone.xml");
        if (!Files.exists(standaloneXml)) {
            return;
        }
        String xml = Files.readString(standaloneXml, StandardCharsets.UTF_8);
        if (!xml.contains("jgroups")) {
            return;
        }
        xml = xml.replace(
                "<channel name=\"ee\" stack=\"udp\"",
                "<channel name=\"ee\" stack=\"tcp\"");
        xml = xml.replace(
                "<socket-protocol type=\"MPING\" socket-binding=\"jgroups-mping\"/>",
                "<protocol type=\"TCPPING\">\n" +
                "                    <property name=\"initial_hosts\">${env.JGROUPS_INITIAL_HOSTS}</property>\n" +
                "                    <property name=\"port_range\">0</property>\n" +
                "                </protocol>");
        xml = xml.replace(
                "${jboss.bind.address.private:127.0.0.1}",
                "${jboss.bind.address.private:${jboss.bind.address:0.0.0.0}}");
        Files.writeString(standaloneXml, xml, StandardCharsets.UTF_8);
        log.info("Configured JGroups TCP stack with TCPPING for Kubernetes discovery");
    }

    private GalleonProvisioningConfig buildGalleonConfig(GalleonBuilder galleonBuilder, Set<String> layersSet,
            Set<String> excludedLayersSet) throws ProvisioningException, IOException {

        // ugly hack - but wasn't able to find any point of integrating with surefire mojo/repository
        Properties mavenProperties = new Properties();
        mavenProperties.load(new FileInputStream("target/maven.properties"));

        List<GalleonFeaturePack> featurePacks = new ArrayList<>();

        GalleonFeaturePack wildflyPack = new GalleonFeaturePack();
        String wildflyVersion = mavenProperties.getProperty("version.wildfly");
        wildflyPack.setLocation(String.format("org.wildfly:wildfly-galleon-pack:%s", wildflyVersion));
        featurePacks.add(wildflyPack);

        GalleonFeaturePack datasourcesPack = new GalleonFeaturePack();
        String datasourcesPackVersion = mavenProperties.getProperty("version.wildfly.datasources.pack");
        datasourcesPack.setLocation(String.format("org.wildfly:wildfly-datasources-galleon-pack:%s", datasourcesPackVersion));
        featurePacks.add(datasourcesPack);

        List<String> layers = new ArrayList<>(layersSet);

        List<String> excludedLayers = new ArrayList<>(excludedLayersSet);

        Map<String, String> galleonOptions = new HashMap<>();
        galleonOptions.put("jboss-fork-embedded", "true");

        GalleonProvisioningConfig config = GalleonUtils.buildConfig(galleonBuilder, featurePacks, layers,
                excludedLayers, galleonOptions,
                "standalone.xml");
        return config;
    }

    private void installDockerImage(String serverName) throws InterruptedException {
        DockerClient client = DockerClientBuilder.getInstance(dockerClientConfig).build();

        String imageTag = String.format("%s/%s/%s:latest", dockerClientConfig.getRegistryUrl(), OPENSHIFT_NAMESPACE,
                serverName);

        log.info("Building Docker image for server " + serverName);
        // Dockerfile declaration doesn't work normally (new File("Dockerfile")) because
        // of some docker-java bug
        client.buildImageCmd().withDockerfile(new File(new File("Dockerfile").getAbsolutePath()))
                .withBuildArg("server_dir", serverName)
                .withNoCache(true)
                .withTag(imageTag).exec(new BuildImageResultCallback()).awaitCompletion();

        log.info("Pushing Docker image for deployment " + serverName);
        client.pushImageCmd(imageTag)
                .withAuthConfig(new AuthConfig().withUsername(dockerClientConfig.getRegistryUsername())
                        .withPassword(dockerClientConfig.getRegistryPassword())
                        .withRegistryAddress(dockerClientConfig.getRegistryUrl()))
                .exec(new PushImageResultCallback()).awaitCompletion();

    }

    private void deployWildFlyServer(WildFlyServerDescriptor serverDescriptor)
            throws FileNotFoundException, IOException, InterruptedException, ExecutionException, TimeoutException {
        String deploymentName = serverDescriptor.getDeploymentName();
        String serverName = serverDescriptor.getServerName();
        Path serverHashFile = Path.of("target", "." + deploymentName + ".server-hash");
        generateOperatorYaml(serverDescriptor);
        boolean freshDeployment = false;
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            setupPodRbac(client);
            boolean stale = false;
            if (Files.exists(serverHashFile)) {
                String lastHash = Files.readString(serverHashFile).trim();
                if (!serverName.equals(lastHash)) {
                    log.info("Server image changed (" + lastHash + " → " + serverName + ") — tearing down stale deployment " + deploymentName);
                    stale = true;
                    tearDownDeployment(client, deploymentName, serverDescriptor.getReplicas());
                }
            }

            boolean alreadyRunning = !stale && client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName + "-0").get() != null;

            // Create ConfigMap with archive binary data before pods start,
            // so it can be mounted as a volume in the StatefulSet
            String archiveName = serverDescriptor.getArchive().getName();
            Path localArchive = Path.of("target", archiveName);
            String cmName = deploymentName + "-archive";
            if (Files.exists(localArchive) && Files.size(localArchive) < 900_000) {
                Map<String, String> binaryData = new HashMap<>();
                binaryData.put(archiveName, java.util.Base64.getEncoder()
                        .encodeToString(Files.readAllBytes(localArchive)));
                io.fabric8.kubernetes.api.model.ConfigMap cm = new io.fabric8.kubernetes.api.model.ConfigMapBuilder()
                        .withNewMetadata()
                            .withName(cmName)
                            .withNamespace(OPENSHIFT_NAMESPACE)
                        .endMetadata()
                        .withBinaryData(binaryData)
                        .build();
                client.configMaps().inNamespace(OPENSHIFT_NAMESPACE).resource(cm).createOrReplace();
                log.info("Stored " + archiveName + " in ConfigMap " + cmName + " (binaryData)");
            }

            if (alreadyRunning) {
                log.info("Pods already running for deployment " + deploymentName + " — reusing");
            } else {
                freshDeployment = true;
                log.info("Deploying WildFlyServer for deployment " + deploymentName);
                client.load(
                        new FileInputStream(new File(
                                String.format("target/%s-operator.yaml",
                                        deploymentName))))
                        .inNamespace(OPENSHIFT_NAMESPACE).createOrReplace();

            }

            boolean anyPodRecycled = false;

            for (int i = 0; i < serverDescriptor.getReplicas(); i++) {
                String podName = deploymentName + "-" + i;
                log.info("Waiting for pod " + podName);
                client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                        .waitUntilReady(300, TimeUnit.SECONDS);

                // Track pod UID to detect recycling by StatefulSet after failover tests
                var pod = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).get();
                String currentUid = pod.getMetadata().getUid();
                Path uidFile = Path.of("target", "." + podName + ".uid");
                if (alreadyRunning && Files.exists(uidFile)) {
                    String lastUid = Files.readString(uidFile).trim();
                    if (!currentUid.equals(lastUid)) {
                        log.info("Pod " + podName + " was recycled (UID changed) — HAProxy DNS is stale");
                        anyPodRecycled = true;
                    }
                }
                Files.writeString(uidFile, currentUid);

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                String remotePath = "/opt/wildfly/standalone/deployments/" + archiveName;

                boolean needsUpload = true;
                if (alreadyRunning) {
                    try {
                        ByteArrayOutputStream checkOut = new ByteArrayOutputStream();
                        try (var execWatch = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                                .writingOutput(checkOut).writingError(checkOut)
                                .exec("ls", remotePath)) {
                            int exitCode = execWatch.exitCode().get(10, TimeUnit.SECONDS);
                            if (exitCode != 0) {
                                log.info("Archive " + archiveName + " missing on " + podName + " — will upload");
                            } else {
                                String localHash = computeContentHash(localArchive);
                                Path hashFile = Path.of("target", "." + archiveName + "." + podName + ".deployed.hash");
                                if (Files.exists(hashFile)) {
                                    String lastHash = Files.readString(hashFile).trim();
                                    if (localHash.equals(lastHash)) {
                                        log.info("Archive " + archiveName + " unchanged on " + podName + " — skipping upload");
                                        needsUpload = false;
                                    }
                                }
                                if (needsUpload) {
                                    Files.writeString(hashFile, localHash);
                                }
                            }
                        }
                    } catch (Exception e) {
                        log.info("Could not check content hash for " + podName + ": " + e.getMessage());
                    }
                }
                if (needsUpload) {
                    client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                            .file(remotePath)
                            .upload(localArchive);
                    waitForDeploymentScanner(client, podName, archiveName);
                }
                if ((serverDescriptor.getPrincipal() != null) && (serverDescriptor.getPassword() != null)
                        && usersConfigured.add(podName)) {
                    log.info("Adding application user for pod " + podName);
                    try (var execWatch = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                            .writingOutput(baos).writingError(baos)
                            .exec(String.format("/opt/wildfly/bin/add-user.sh -a %s %s",
                                    serverDescriptor.getPrincipal(), serverDescriptor.getPassword()).split(" "))) {
                        int exitCode = execWatch.exitCode().get(30, TimeUnit.SECONDS);
                        log.info("add-user.sh exit code for " + podName + ": " + exitCode);
                    }
                    log.info("Adding management user for pod " + podName);
                    try (var execWatch = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                            .writingOutput(baos).writingError(baos)
                            .exec(String.format("/opt/wildfly/bin/add-user.sh %s %s",
                                    serverDescriptor.getPrincipal(), serverDescriptor.getPassword()).split(" "))) {
                        int exitCode = execWatch.exitCode().get(30, TimeUnit.SECONDS);
                        log.info("add-user.sh (management) exit code for " + podName + ": " + exitCode);
                    }
                }
            }

            if (anyPodRecycled) {
                log.info("Restarting HAProxy to pick up new pod IP addresses");
                client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                        .withLabel("app.kubernetes.io/instance", deploymentName)
                        .withLabel("app.kubernetes.io/name", "haproxy")
                        .delete();
                waitForHAProxyReady(client, deploymentName);
            }

            // ConfigMap with archive binaryData is created earlier (before CR creation)
            // to support volume mounting in the StatefulSet
        }

        boolean freshProxy = deployProxy(deploymentName, serverDescriptor.getReplicas());
        if (freshProxy) {
            try (OpenShiftClient proxyClient = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                    .adapt(OpenShiftClient.class)) {
                waitForHAProxyReady(proxyClient, deploymentName);
            }
        }
        setRouteTimeout(deploymentName);
        Files.writeString(serverHashFile, serverName);
    }

    private void waitForDeploymentScanner(OpenShiftClient client, String podName, String archiveName)
            throws InterruptedException {
        String deployedMarker = "/opt/wildfly/standalone/deployments/" + archiveName + ".deployed";
        long deadline = System.currentTimeMillis() + 30_000;

        while (System.currentTimeMillis() < deadline) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (var exec = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                        .writingOutput(out).writingError(out)
                        .exec("test", "-f", deployedMarker)) {
                    int exitCode = exec.exitCode().get(10, TimeUnit.SECONDS);
                    if (exitCode == 0) {
                        log.info("Deployment " + archiveName + " confirmed on " + podName);
                        return;
                    }
                }
            } catch (Exception e) {
                // ignore and retry
            }
            Thread.sleep(500);
        }
        log.warning("Timed out waiting for " + archiveName + " on " + podName + " (30s) — proceeding");
    }

    private void tearDownDeployment(OpenShiftClient client, String deploymentName, int replicas) {
        try {
            client.genericKubernetesResources("wildfly.org/v1alpha1", "WildFlyServer")
                    .inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName).delete();
            log.info("Deleted WildFlyServer CR: " + deploymentName);
        } catch (Exception e) {
            log.info("No WildFlyServer CR to delete: " + e.getMessage());
        }
        try {
            client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName).delete();
        } catch (Exception ignored) {}
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            try {
                client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).delete();
            } catch (Exception ignored) {}
            try { Files.deleteIfExists(Path.of("target", "." + podName + ".uid")); } catch (Exception ignored) {}
        }
        try {
            client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                    .withLabel("app.kubernetes.io/instance", deploymentName)
                    .withLabel("app.kubernetes.io/name", "haproxy")
                    .delete();
        } catch (Exception ignored) {}
        try {
            client.services().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName + "-haproxy").delete();
            client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName + "-route").delete();
        } catch (Exception ignored) {}
        try {
            Helm.uninstall(deploymentName).call();
            log.info("Uninstalled Helm release: " + deploymentName);
        } catch (Exception ignored) {}
        try {
            Path hashDir = Path.of("target");
            Files.list(hashDir)
                    .filter(p -> p.getFileName().toString().startsWith("." + deploymentName))
                    .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
        } catch (Exception ignored) {}
        log.info("Teardown complete for deployment " + deploymentName + " — will recreate with new image");
    }

    private void setRouteTimeout(String deploymentName) {
        if (!routeTimeoutSet.add(deploymentName)) {
            return;
        }
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            String routeName = deploymentName + "-route";
            for (int i = 0; i < 30; i++) {
                var route = client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(routeName).get();
                if (route != null) {
                    route.getMetadata().getAnnotations()
                            .put("haproxy.router.openshift.io/timeout", "300s");
                    client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(routeName)
                            .patch(route);
                    log.info("Set route timeout to 300s for " + routeName);
                    return;
                }
                Thread.sleep(1000);
            }
            log.warning("Route " + routeName + " not found — timeout not set");
        } catch (Exception e) {
            log.warning("Could not set route timeout: " + e.getMessage());
        }
    }

    private void waitForHAProxyReady(OpenShiftClient client, String deploymentName) throws InterruptedException {
        log.info("Waiting for new HAProxy pod to become ready...");
        for (int attempt = 0; attempt < 60; attempt++) {
            Thread.sleep(2000);
            var haproxyPods = client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                    .withLabel("app.kubernetes.io/instance", deploymentName)
                    .withLabel("app.kubernetes.io/name", "haproxy")
                    .list().getItems();
            for (var pod : haproxyPods) {
                if (pod.getMetadata().getDeletionTimestamp() != null) {
                    continue;
                }
                var conditions = pod.getStatus().getConditions();
                boolean ready = conditions != null && conditions.stream()
                        .anyMatch(c -> "Ready".equals(c.getType()) && "True".equals(c.getStatus()));
                if (ready) {
                    log.info("HAProxy pod " + pod.getMetadata().getName() + " is ready — waiting for backend health checks");
                    Thread.sleep(5000);
                    log.info("HAProxy restarted with fresh DNS resolution");
                    return;
                }
            }
        }
        log.warning("HAProxy pod did not become ready in 120 seconds — proceeding anyway");
    }

    public void deployArquillianTestExecutor(String deploymentName, String archiveName, int replicas)
            throws IOException {
        if (!executorDeployed.add(deploymentName)) {
            log.info("Test executor already deployed for " + deploymentName + " — skipping");
            return;
        }
        WebArchive serviceArchive = ShrinkWrap.create(WebArchive.class, "arquillian-test-executor.war");
        serviceArchive.addClass(TestExecutorApplication.class);
        serviceArchive.addClass(TestExecutorEndpoint.class);
        serviceArchive.addAsManifestResource(createDeploymentStructure(archiveName), "jboss-deployment-structure.xml");
        final InputStream input = serviceArchive.as(ZipExporter.class).exportAsInputStream();
        java.nio.file.Files.copy(input,
                new File("target/" + serviceArchive.getName()).toPath(),
                StandardCopyOption.REPLACE_EXISTING);
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            log.info("Adding arquillian service for deployment " + deploymentName);
            for (int i = 0; i < replicas; i++) {
                log.info("Waiting for pod " + deploymentName + "-" + i);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName + "-" + i)
                        .file("/opt/wildfly/standalone/deployments/" + serviceArchive.getName())
                        .upload(Path.of("target", serviceArchive.getName()));
            }
        }
    }

    private static String computeContentHash(Path archivePath) throws Exception {
        TreeMap<String, byte[]> entries = new TreeMap<>();
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(Files.newInputStream(archivePath))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), zis.readAllBytes());
                }
            }
        }
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        for (var e : entries.entrySet()) {
            md.update(e.getKey().getBytes(StandardCharsets.UTF_8));
            md.update(e.getValue());
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private StringAsset createDeploymentStructure(String deploymentName) {
        return new StringAsset(String.format(
                "<jboss-deployment-structure xmlns=\"urn:jboss:deployment-structure:1.2\">\n" + //
                        "    <deployment>\n" + //
                        "        <dependencies>\n" + //
                        "            <module name=\"deployment.%s\"/>\n" + //
                        "        </dependencies>\n" + //
                        "    </deployment>\n" + //
                        "</jboss-deployment-structure>",
                deploymentName));

    }

    @SuppressWarnings("unchecked")
    private void generateOperatorYaml(WildFlyServerDescriptor serverDescriptor)
            throws FileNotFoundException, IOException {
        String deploymentName = serverDescriptor.getDeploymentName();
        if (!yamlGenerated.add(deploymentName)) {
            return;
        }
        log.info("Generating WildFlyServer Yaml for deployment " + deploymentName);

        Map<String, Object> data = yaml.load(new FileInputStream("operator-template.yaml"));
        ((Map<String, Object>) data.get("metadata")).put("name", deploymentName);
        Map<String, Object> specMap = (Map<String, Object>) data.get("spec");
        specMap.put("applicationImage",
                String.format("%s/%s/%s:latest", dockerClientConfig.getRegistryUrl(), OPENSHIFT_NAMESPACE,
                        serverDescriptor.getServerName()));
        specMap.put("replicas", serverDescriptor.getReplicas());

        List<Map<String, String>> envVars = new ArrayList<>(serverDescriptor.getSystemProperties());
        if (serverDescriptor.getReplicas() > 1) {
            StringBuilder initialHosts = new StringBuilder();
            for (int i = 0; i < serverDescriptor.getReplicas(); i++) {
                if (i > 0) initialHosts.append(",");
                initialHosts.append(String.format("%s-%d.%s-headless.%s.svc.cluster.local[7600]",
                        deploymentName, i, deploymentName, OPENSHIFT_NAMESPACE));
            }
            Map<String, String> jgroupsHosts = new HashMap<>();
            jgroupsHosts.put("name", "JGROUPS_INITIAL_HOSTS");
            jgroupsHosts.put("value", initialHosts.toString());
            envVars.add(jgroupsHosts);
        }
        // Point the JVM default Elytron authentication context at the server-level wildfly-config.xml
        // (written by configureRecoveryAuthentication) so the global Narayana recovery thread has an
        // outbound identity. Only relevant when the server configures users.
        if (serverDescriptor.getPrincipal() != null && serverDescriptor.getPassword() != null) {
            String configUrlOpt = "-Dwildfly.config.url=file:/opt/wildfly/standalone/configuration/wildfly-config.xml";
            Map<String, String> existing = envVars.stream()
                    .filter(e -> "JAVA_OPTS_APPEND".equals(e.get("name")))
                    .findFirst().orElse(null);
            if (existing != null) {
                existing.put("value", (existing.get("value") + " " + configUrlOpt).trim());
            } else {
                Map<String, String> javaOpts = new HashMap<>();
                javaOpts.put("name", "JAVA_OPTS_APPEND");
                javaOpts.put("value", configUrlOpt);
                envVars.add(javaOpts);
            }
        }
        // Mount the archive ConfigMap so the deployment scanner picks it up on every pod (re)start
        String archiveName = serverDescriptor.getArchive().getName();
        Path localArchive = Path.of("target", archiveName);
        if (Files.exists(localArchive) && Files.size(localArchive) < 900_000) {
            String cmName = deploymentName + "-archive";
            specMap.put("configMaps", List.of(cmName));
            Map<String, String> archiveDirEnv = new HashMap<>();
            archiveDirEnv.put("name", "CONFIGMAP_ARCHIVE_DIR");
            archiveDirEnv.put("value", "/etc/configmaps/" + cmName);
            envVars.add(archiveDirEnv);
        }

        if (!envVars.isEmpty()) {
            specMap.put("env", envVars);
        }
        FileWriter writer = new FileWriter(
                String.format("target/%s-operator.yaml", deploymentName));
        yaml.dump(data, writer);
    }

    private boolean deployProxy(String deploymentName, int replicas) throws FileNotFoundException, IOException {
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            if (client.services().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName + "-haproxy").get() != null) {
                log.info("HAProxy already deployed for " + deploymentName + " — skipping");
                return false;
            }
        }
        generateProxyYaml(deploymentName, replicas);
        log.info("Installing HAProxy for deployment " + deploymentName);
        InstallCommand ic = Helm.install(HAPROXY_CHART);
        ic.withName(deploymentName).withValuesFile(Path.of("target", deploymentName + "-proxy.yaml"));
        ic.call();
        return true;
    }

    private void setupPodRbac(OpenShiftClient client) {
        if (rbacConfigured) {
            return;
        }
        String roleName = "test-pod-manager";
        Role role = new RoleBuilder()
                .withNewMetadata().withName(roleName).withNamespace(OPENSHIFT_NAMESPACE).endMetadata()
                .withRules(
                        new PolicyRuleBuilder()
                                .withApiGroups("")
                                .withResources("pods")
                                .withVerbs("get", "list", "delete")
                                .build(),
                        new PolicyRuleBuilder()
                                .withApiGroups("")
                                .withResources("configmaps")
                                .withVerbs("get")
                                .build(),
                        new PolicyRuleBuilder()
                                .withApiGroups("apps")
                                .withResources("statefulsets", "statefulsets/scale")
                                .withVerbs("get", "update", "patch")
                                .build(),
                        new PolicyRuleBuilder()
                                .withApiGroups("wildfly.org")
                                .withResources("wildflyservers")
                                .withVerbs("get", "update", "patch")
                                .build())
                .build();
        client.rbac().roles().inNamespace(OPENSHIFT_NAMESPACE).createOrReplace(role);

        RoleBinding binding = new RoleBindingBuilder()
                .withNewMetadata().withName(roleName + "-binding").withNamespace(OPENSHIFT_NAMESPACE).endMetadata()
                .withNewRoleRef().withApiGroup("rbac.authorization.k8s.io").withKind("Role").withName(roleName).endRoleRef()
                .addNewSubject().withKind("ServiceAccount").withName("default").withNamespace(OPENSHIFT_NAMESPACE).endSubject()
                .build();
        client.rbac().roleBindings().inNamespace(OPENSHIFT_NAMESPACE).createOrReplace(binding);
        log.info("Created RBAC role and binding for pod management in namespace " + OPENSHIFT_NAMESPACE);
        rbacConfigured = true;
    }

    @SuppressWarnings("unchecked")
    private void generateProxyYaml(String deploymentName, int replicas) throws FileNotFoundException, IOException {
        log.info("Generating HAProxy Yaml for deployment " + deploymentName);
        Map<String, Object> data = yaml.load(new FileInputStream(
                "proxy-template.yaml"));
        StringBuilder csb = new StringBuilder((String) data.get("config"));
        for (int i = 0; i < replicas; i++) {
            csb.append(String.format(
                    "  server node%d {{ .Release.Name }}-%d.{{ .Release.Name }}-headless.%s.svc.cluster.local:8080 check resolvers kube_dns init-addr last,libc\n", i, i,
                    OPENSHIFT_NAMESPACE));
        }
        data.put("config", csb.toString());
        FileWriter writer = new FileWriter(
                String.format("target/%s-proxy.yaml", deploymentName));
        yaml.dump(data, writer);
    }

    @Override
    public void undeploy(Archive<?> archive) throws DeploymentException {
    }
}
