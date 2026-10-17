package org.wildfly.cloud.ejb.arquillian;

import static org.wildfly.cloud.ejb.arquillian.api.Constants.DEFAULT_MAVEN_REPO_PATH;
import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_NAMESPACE;
import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_PASSWORD;
import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_PRINCIPAL;
import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_REGISTRY_URL;
import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_REGISTRY_USERNAME;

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
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.arquillian.protocol.TestExecutorApplication;
import org.wildfly.cloud.ejb.arquillian.protocol.TestExecutorEndpoint;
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

public class CloudWildFlyContainer implements DeployableContainer<WildFlyOpenShiftArquillianConfiguration> {

    private static final Logger log = Logger.getLogger(CloudWildFlyContainer.class.getName());

    /** Path to the wildfly-strict-proxy Helm chart (relative to the project root). */
    private static final String PROXY_CHART_PATH = "helm/wildfly-strict-proxy";

    private static final Set<String> pushedImages = ConcurrentHashMap.newKeySet();
    private static final Set<String> usersConfigured = ConcurrentHashMap.newKeySet();
    private static final Set<String> executorDeployed = ConcurrentHashMap.newKeySet();
    private static final Set<String> routeTimeoutSet = ConcurrentHashMap.newKeySet();
    private static final Set<String> yamlGenerated = ConcurrentHashMap.newKeySet();
    /** Proxy releases installed by this JVM; used to guard against double-installs and leak-free teardown. */
    private static final Set<String> proxyInstalled = ConcurrentHashMap.newKeySet();
    private static volatile boolean rbacConfigured = false;

    private final GalleonBuilder galleonBuilder;
    private final DockerClientConfig dockerClientConfig;
    private final Yaml yaml;
    private final Config openShiftConfig;

    public CloudWildFlyContainer() throws Exception {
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
            if (serverDescriptor.isFatImage()) {
                Path deployDir = Path.of(serverDescriptor.getServerName(), "standalone", "deployments");
                Files.createDirectories(deployDir);
                Files.copy(Path.of("target", archive.getName()), deployDir.resolve(archive.getName()),
                        StandardCopyOption.REPLACE_EXISTING);
                log.info("Fat image: baked " + archive.getName() + " into " + serverDescriptor.getServerName());
            }
            if ((provisioned || serverDescriptor.isFatImage()) && pushedImages.add(serverDescriptor.getServerName())) {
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
        // The client-side jars (common, naming, ejb, transaction) are all at the snapshot version,
        // so the server must run the same version of every one of them. Replacing only "common"
        // leaves a mixed-version server whose naming handler cannot load classes from common.
        for (String artifact : new String[] {"common", "naming", "ejb", "transaction"}) {
            fixHttpClientModule(serverName, artifact);
        }
    }

    private void fixHttpClientModule(String serverName, String artifact) throws IOException {
        Path moduleDir = Path.of(serverName, "modules", "system", "layers", "base",
                "org", "wildfly", "http-client", artifact, "main");
        if (!Files.exists(moduleDir)) {
            return;
        }
        String prefix = "wildfly-http-" + (artifact.equals("common") ? "client-common" : artifact + "-client");
        Path moduleXml = moduleDir.resolve("module.xml");
        String xml = Files.readString(moduleXml, StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(prefix) + "-([^\"]+)\\.jar").matcher(xml);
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
        String newJarName = prefix + "-" + snapshotVersion + ".jar";
        if (oldJarName.equals(newJarName)) {
            return;
        }
        Path snapshotJar = Path.of(System.getProperty("user.home"), ".m2", "repository",
                "org", "wildfly", "wildfly-http-client", prefix,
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
        // NOTE: the node-identifier is NOT rewritten here. The image ships the
        // expression node-identifier="${jboss.tx.node.id:1}" and the operator injects
        // -Djboss.tx.node.id=$(POD_NAME) (whenever recovery is not deactivated), so it
        // resolves per-pod to the pod name — the customer path we want to exercise.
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
        log.info("Configured transaction timeout, recovery listener, and fast recovery scan for " + serverName);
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

            String archiveName = serverDescriptor.getArchive().getName();
            Path localArchive = Path.of("target", archiveName);
            String cmName = deploymentName + "-archive";

            // Fat image: archive is baked into the Docker image — no ConfigMap needed
            if (!serverDescriptor.isFatImage() && Files.exists(localArchive) && Files.size(localArchive) < 900_000) {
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
                // Fix replica count if a previous test left it wrong.
                var ss = client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                        .withName(deploymentName).get();
                if (ss != null && ss.getSpec().getReplicas() != serverDescriptor.getReplicas()) {
                    log.info("StatefulSet " + deploymentName + " has replicas="
                            + ss.getSpec().getReplicas() + " but descriptor wants "
                            + serverDescriptor.getReplicas() + " — re-applying CR and scaling");
                    client.load(
                            new FileInputStream(new File(
                                    String.format("target/%s-operator.yaml",
                                            deploymentName))))
                            .inNamespace(OPENSHIFT_NAMESPACE).createOrReplace();
                    client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                            .withName(deploymentName).scale(serverDescriptor.getReplicas());
                }

                boolean allPodsPresent = true;
                for (int i = 0; i < serverDescriptor.getReplicas(); i++) {
                    if (client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                            .withName(deploymentName + "-" + i).get() == null) {
                        allPodsPresent = false;
                        break;
                    }
                }
                if (allPodsPresent) {
                    log.info("Pods already running for deployment " + deploymentName + " — reusing");
                } else {
                    log.info("Not all replicas present for " + deploymentName + " — re-applying CR");
                    client.load(
                            new FileInputStream(new File(
                                    String.format("target/%s-operator.yaml",
                                            deploymentName))))
                            .inNamespace(OPENSHIFT_NAMESPACE).createOrReplace();
                    client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                            .withName(deploymentName).scale(serverDescriptor.getReplicas());
                }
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

                // Fat image: archive is in the Docker image, no per-pod upload needed
                if (!serverDescriptor.isFatImage()) {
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
                    if (!needsUpload) {
                        // Hash matched and file exists, but verify the deployment is
                        // actually active — a previous test may have left it in a failed
                        // state or a pod restart may have cleared scanner markers.
                        try {
                            ByteArrayOutputStream markerOut = new ByteArrayOutputStream();
                            String deployedMarker = remotePath + ".deployed";
                            try (var exec = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                                    .writingOutput(markerOut).writingError(markerOut)
                                    .exec("test", "-f", deployedMarker)) {
                                int exitCode = exec.exitCode().get(10, TimeUnit.SECONDS);
                                if (exitCode != 0) {
                                    log.info("Archive present but .deployed marker missing on " + podName
                                            + " — forcing re-upload");
                                    needsUpload = true;
                                }
                            }
                        } catch (Exception e) {
                            log.info("Could not check deployment marker on " + podName + ": " + e.getMessage());
                            needsUpload = true;
                        }
                    }
                    if (needsUpload) {
                        client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                                .file(remotePath)
                                .upload(localArchive);
                        waitForDeploymentScanner(client, podName, archiveName);
                    }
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
                // The operator-provisioned strict-routing proxy re-resolves backend pod IPs via
                // kube_dns (hold valid 10s), so a recycled pod is picked up automatically. Restart
                // the proxy pods anyway so the new IPs are in effect deterministically before tests
                // reconnect, rather than waiting out the DNS hold window.
                log.info("Restarting Helm proxy to pick up new pod IP addresses");
                client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                        .withLabel("app.kubernetes.io/name", deploymentName + "-proxy")
                        .withLabel("wildfly.org/component", "strict-routing-proxy")
                        .delete();
                waitForProxyReady(client, deploymentName);
            }

            // ConfigMap with archive binaryData is created earlier (before CR creation)
            // to support volume mounting in the StatefulSet
        }

        // The "client" deployment is the Arquillian test executor — it does not need a strict-routing
        // proxy, and its Route must stay pointing at the application Service so the harness can reach it.
        // All other deployments (service, backend, sessionsync, …) get a Helm-managed proxy.
        if (!"client".equals(deploymentName)) {
            // Install the Helm-managed strict-routing proxy before waiting for it to be ready.
            // The operator no longer provisions the proxy (spec.proxy.enabled: false in operator-template.yaml).
            // deployProxy is idempotent: a second call for the same release name is a no-op.
            deployProxy(deploymentName, serverDescriptor.getReplicas());

            try (OpenShiftClient proxyClient = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                    .adapt(OpenShiftClient.class)) {
                waitForProxyReady(proxyClient, deploymentName);
            }
        }
        setRouteTimeout(deploymentName);
        // Verify the data path from the client pod to this service's proxy.
        // waitForProxyDataPath runs from the backend pod, but EJB calls originate
        // from client-0 — its DNS cache and HTTP connection pool are independent.
        if (!"client".equals(deploymentName)) {
            try (OpenShiftClient clientPodCheck = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                    .adapt(OpenShiftClient.class)) {
                verifyClientPodToProxy(clientPodCheck, deploymentName);
            }
        }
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
        tearDownDeployment(client, deploymentName, replicas, true);
    }

    private void tearDownDeployment(OpenShiftClient client, String deploymentName, int replicas,
            boolean deleteHashFiles) {
        // Uninstall the Helm-managed proxy before tearing down the WildFly pods.  The operator no
        // longer garbage-collects the proxy via CR deletion, so an explicit uninstall is required.
        // A leaked release would be picked up by the next test run and produce baffling results.
        undeployProxy(deploymentName);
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
            client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName + "-route").delete();
        } catch (Exception ignored) {}
        if (deleteHashFiles) {
            try {
                Path hashDir = Path.of("target");
                Files.list(hashDir)
                        .filter(p -> p.getFileName().toString().startsWith("." + deploymentName))
                        .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
        // Wait for pods to actually terminate so resources are freed
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            for (int wait = 0; wait < 60; wait++) {
                if (client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).get() == null) {
                    break;
                }
                try { Thread.sleep(2_000); } catch (InterruptedException e) { break; }
            }
        }
        log.info("Teardown complete for deployment " + deploymentName);
    }

    /**
     * Patches the OpenShift Route for {@code deploymentName} so that it:
     * <ol>
     *   <li>Targets the <em>proxy</em> Service ({@code <name>-proxy}) rather than the application
     *       Service. With {@code spec.proxy.enabled: false} the operator points the Route at the
     *       application Service, which bypasses the strict-routing proxy entirely — that is a silent
     *       B2 hole where outside-cluster tests pass for the wrong reason.</li>
     *   <li>Sets {@code haproxy.router.openshift.io/timeout} to match {@code idleTimeoutSeconds}
     *       (300 s) so long-running transactions are not severed mid-flight by the OpenShift router.</li>
     * </ol>
     */
    private void setRouteTimeout(String deploymentName) {
        if (!routeTimeoutSet.add(deploymentName)) {
            return;
        }
        // The "client" deployment is the Arquillian test executor — its Route must stay pointing at
        // the application Service (client-loadbalancer) so the harness HTTP executor can reach it.
        // Only repoint non-client deployments to their strict-routing proxy Service.
        boolean repoint = !"client".equals(deploymentName);
        String proxyServiceName = deploymentName + "-proxy";
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            String routeName = deploymentName + "-route";
            for (int i = 0; i < 30; i++) {
                var route = client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(routeName).get();
                if (route != null) {
                    if (repoint) {
                        // Repoint to the proxy Service — the operator leaves it on the app Service when
                        // proxy.enabled: false, which would bypass strict routing for outside-cluster tests.
                        route.getSpec().getTo().setName(proxyServiceName);
                    }
                    route.getMetadata().getAnnotations()
                            .put("haproxy.router.openshift.io/timeout", "300s");
                    client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(routeName)
                            .patch(route);
                    log.info("Route " + routeName + (repoint ? " repointed to " + proxyServiceName : "") + " timeout=300s");
                    return;
                }
                Thread.sleep(1000);
            }
            log.warning("Route " + routeName + " not found — timeout and repoint not applied");
        } catch (Exception e) {
            log.warning("Could not set route timeout/repoint: " + e.getMessage());
        }
    }

    /**
     * Installs the wildfly-strict-proxy Helm chart for {@code deploymentName}.
     * <p>
     * The release name equals the proxy Service name ({@code <deploymentName>-proxy}) so a
     * plain {@code helm uninstall} in teardown is sufficient. Using {@code helm} as a subprocess
     * rather than re-adding a {@code helm-java} dependency keeps the build graph simple — the old
     * code that motivated the dependency was removed in commit 31a107a and the subprocess is a
     * one-liner that maps exactly to what a human would type.
     * <p>
     * {@code --set maxReplicas} is at least the descriptor's replica count and at least 10, giving
     * room for future scale-up within a test run without needing a chart re-install.
     *
     * @param deploymentName the WildFly deployment name (e.g. {@code service}, {@code backend})
     * @param replicas       the current replica count (used to floor-cap maxReplicas)
     */
    private void deployProxy(String deploymentName, int replicas) {
        String releaseName = deploymentName + "-proxy";
        if (!proxyInstalled.add(releaseName)) {
            log.info("Proxy release " + releaseName + " already installed — skipping");
            return;
        }
        int maxReplicas = Math.max(10, replicas);
        String headlessService = deploymentName + "-headless";
        log.info("Installing proxy chart for " + deploymentName + " (maxReplicas=" + maxReplicas + ")");
        // upgrade --install is idempotent: installs on first call, upgrades if a stale release from
        // a previous aborted run is already present.  This eliminates the uninstall/install race that
        // caused "cannot reuse a name that is still in use" when a prior run left a deployed release.
        runHelm("upgrade", "--install", releaseName, PROXY_CHART_PATH,
                "--namespace", OPENSHIFT_NAMESPACE,
                "--set", "deploymentName=" + deploymentName,
                "--set", "headlessService=" + headlessService,
                "--set", "maxReplicas=" + maxReplicas,
                "--set", "namespace=" + OPENSHIFT_NAMESPACE,
                "--wait", "--timeout", "120s");
        log.info("Proxy chart installed for " + deploymentName);
    }

    /**
     * Uninstalls the wildfly-strict-proxy Helm release for {@code deploymentName}.
     * The operator no longer garbage-collects the proxy via CR deletion, so explicit uninstall
     * is required to prevent a leaked release from being picked up by the next test run.
     */
    private void undeployProxy(String deploymentName) {
        String releaseName = deploymentName + "-proxy";
        if (!proxyInstalled.remove(releaseName)) {
            // Not installed by us in this JVM — nothing to do
            return;
        }
        log.info("Uninstalling proxy chart release " + releaseName);
        try {
            runHelm("uninstall", "--namespace", OPENSHIFT_NAMESPACE, "--ignore-not-found", releaseName);
        } catch (Exception e) {
            log.warning("Could not uninstall proxy release " + releaseName + ": " + e.getMessage());
        }
    }

    /**
     * Runs {@code helm} with the given arguments. Throws {@link RuntimeException} if helm exits
     * non-zero or cannot be invoked.
     */
    private void runHelm(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "helm";
        System.arraycopy(args, 0, cmd, 1, args.length);
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.inheritIO();
            Process p = pb.start();
            int exit = p.waitFor();
            if (exit != 0) {
                throw new RuntimeException("helm exited " + exit);
            }
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException("helm invocation failed: " + e.getMessage(), e);
        }
    }

    private void waitForProxyReady(OpenShiftClient client, String deploymentName) throws InterruptedException {
        log.info("Waiting for operator proxy pod to become ready...");
        for (int attempt = 0; attempt < 60; attempt++) {
            Thread.sleep(2000);
            var proxyPods = client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                    .withLabel("app.kubernetes.io/name", deploymentName + "-proxy")
                    .withLabel("wildfly.org/component", "strict-routing-proxy")
                    .list().getItems();
            for (var pod : proxyPods) {
                if (pod.getMetadata().getDeletionTimestamp() != null) {
                    continue;
                }
                var conditions = pod.getStatus().getConditions();
                boolean ready = conditions != null && conditions.stream()
                        .anyMatch(c -> "Ready".equals(c.getType()) && "True".equals(c.getStatus()));
                if (ready) {
                    log.info("Proxy pod " + pod.getMetadata().getName() + " is ready — probing backend data path");
                    if (waitForProxyDataPath(client, deploymentName)) {
                        log.info("Proxy ready — backend data path confirmed routable");
                    } else {
                        log.warning("Proxy pod ready but backend data path not confirmed routable — proceeding anyway");
                    }
                    return;
                }
            }
        }
        log.warning("Proxy pod did not become ready in 120 seconds — proceeding anyway");
    }

    /**
     * Confirms the strict-routing proxy can actually route to a live backend before releasing the
     * deployment to tests. The proxy pod being {@code Ready} only means HAProxy loaded its config; the
     * backends may still be marked DOWN (Layer4 health-check timeouts after a pod/IP change), in which
     * case HAProxy answers valid requests with a 503 "no server available". Probing from inside a
     * backend pod (in-cluster; the proxy ClusterIP is not routable from the test JVM) we wait until the
     * proxy returns a genuinely routed HTTP status (WildFly's 401 on the unauthenticated /wildfly-services
     * endpoint) rather than a connection failure (000) or HAProxy's 503.
     */
    private boolean waitForProxyDataPath(OpenShiftClient client, String deploymentName) throws InterruptedException {
        String backendPod = deploymentName + "-0";
        String proxyUrl = "http://" + deploymentName + "-proxy." + OPENSHIFT_NAMESPACE
                + ".svc.cluster.local:8080/wildfly-services";
        long deadline = System.currentTimeMillis() + 60_000;
        String lastCode = "none";
        while (System.currentTimeMillis() < deadline) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (var exec = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(backendPod)
                        .writingOutput(out).writingError(out)
                        .exec("curl", "-s", "-o", "/dev/null", "-w", "%{http_code}",
                                "--max-time", "5", proxyUrl)) {
                    exec.exitCode().get(10, TimeUnit.SECONDS);
                    lastCode = out.toString(StandardCharsets.UTF_8).trim();
                    // A routed response (any status the backend produced, e.g. 401) means the proxy
                    // reached a live pod. 000 = connection failure/timeout; 503 = no server available.
                    if (!lastCode.isEmpty() && !"000".equals(lastCode) && !"503".equals(lastCode)) {
                        return true;
                    }
                }
            } catch (Exception e) {
                lastCode = "probe-error: " + e.getMessage();
            }
            Thread.sleep(2000);
        }
        log.warning("Proxy data path probe for " + deploymentName + " did not become routable in 60s (last="
                + lastCode + ")");
        return false;
    }

    private void verifyClientPodToProxy(OpenShiftClient client, String deploymentName) {
        if (client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName("client-0").get() == null) {
            return;
        }
        String proxyUrl = "http://" + deploymentName + "-proxy." + OPENSHIFT_NAMESPACE
                + ".svc.cluster.local:8080/wildfly-services";
        log.info("Verifying data path from client-0 to " + deploymentName + "-proxy");
        long deadline = System.currentTimeMillis() + 60_000;
        String lastCode = "none";
        while (System.currentTimeMillis() < deadline) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (var exec = client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName("client-0")
                        .writingOutput(out).writingError(out)
                        .exec("curl", "-s", "-o", "/dev/null", "-w", "%{http_code}",
                                "--connect-timeout", "5", "--max-time", "10", proxyUrl)) {
                    exec.exitCode().get(15, TimeUnit.SECONDS);
                    lastCode = out.toString(StandardCharsets.UTF_8).trim();
                    if (!lastCode.isEmpty() && !"000".equals(lastCode) && !"503".equals(lastCode)) {
                        log.info("Client-0 → " + deploymentName + "-proxy data path confirmed (HTTP " + lastCode + ")");
                        return;
                    }
                }
            } catch (Exception e) {
                lastCode = "probe-error: " + e.getMessage();
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
        }
        log.warning("Client-0 → " + deploymentName + "-proxy data path not confirmed in 60s (last=" + lastCode + ")");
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
        if (serverDescriptor.isDeactivateTransactionRecovery()) {
            // Crash-recovery tests leave an intentionally-unrecoverable XA branch; the operator's
            // scale-down transaction recovery would otherwise hold the pod forever. See
            // WildFlyServerDescriptor#setDeactivateTransactionRecovery.
            specMap.put("deactivateTransactionRecovery", true);
        }

        // envVars is typed as List<Map<String,String>> for the common case but SnakeYAML only sees
        // Map at runtime, so the downward-API entry (which needs nested maps) is safe to add as a
        // raw Map<String,Object> via the unchecked cast — the type parameter is erased at runtime.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> envVars = (List<Map<String, Object>>) (List<?>) new ArrayList<>(serverDescriptor.getSystemProperties());

        // Inject POD_NAME from the downward API so the node-name option below can reference it.
        // The operator previously did this automatically when spec.proxy.enabled: true; task 01
        // takes it over explicitly because proxy.enabled is now false (Helm installs the proxy).
        Map<String, Object> podNameEnv = new HashMap<>();
        podNameEnv.put("name", "POD_NAME");
        Map<String, Object> valueFrom = new HashMap<>();
        Map<String, Object> fieldRef = new HashMap<>();
        fieldRef.put("fieldPath", "metadata.name");
        valueFrom.put("fieldRef", fieldRef);
        podNameEnv.put("valueFrom", valueFrom);
        envVars.add(podNameEnv);

        // Append -Djboss.node.name=$(POD_NAME) to JAVA_OPTS_APPEND, merging with any existing value
        // so descriptors that already set JAVA_OPTS_APPEND (e.g. recovery authentication) keep theirs.
        // The affinity token in EJB-over-HTTP equals jboss.node.name, so every pod must report a
        // distinct name — without this injection all pods default to node.name=1 and routing breaks.
        String nodeNameOpt = "-Djboss.node.name=$(POD_NAME)";
        @SuppressWarnings("unchecked")
        Map<String, Object> existingNodeName = (Map<String, Object>) (Map<?,?>) envVars.stream()
                .filter(e -> "JAVA_OPTS_APPEND".equals(e.get("name")))
                .findFirst().orElse(null);
        if (existingNodeName != null) {
            existingNodeName.put("value", (existingNodeName.get("value") + " " + nodeNameOpt).trim());
        } else {
            Map<String, Object> javaOpts = new HashMap<>();
            javaOpts.put("name", "JAVA_OPTS_APPEND");
            javaOpts.put("value", nodeNameOpt);
            envVars.add(javaOpts);
        }

        // Point the JVM default Elytron authentication context at the server-level wildfly-config.xml
        // (written by configureRecoveryAuthentication) so the global Narayana recovery thread has an
        // outbound identity. Only relevant when the server configures users.
        if (serverDescriptor.getPrincipal() != null && serverDescriptor.getPassword() != null) {
            String configUrlOpt = "-Dwildfly.config.url=file:/opt/wildfly/standalone/configuration/wildfly-config.xml";
            @SuppressWarnings("unchecked")
            Map<String, Object> existing = (Map<String, Object>) (Map<?,?>) envVars.stream()
                    .filter(e -> "JAVA_OPTS_APPEND".equals(e.get("name")))
                    .findFirst().orElse(null);
            if (existing != null) {
                existing.put("value", (existing.get("value") + " " + configUrlOpt).trim());
            } else {
                Map<String, Object> javaOpts = new HashMap<>();
                javaOpts.put("name", "JAVA_OPTS_APPEND");
                javaOpts.put("value", configUrlOpt);
                envVars.add(javaOpts);
            }
        }
        // Hollow image: mount the archive ConfigMap so the deployment scanner picks it up on every pod (re)start
        // Fat image: archive is baked into the Docker image — no ConfigMap needed
        if (!serverDescriptor.isFatImage()) {
            String archiveName = serverDescriptor.getArchive().getName();
            Path localArchive = Path.of("target", archiveName);
            if (Files.exists(localArchive) && Files.size(localArchive) < 900_000) {
                String cmName = deploymentName + "-archive";
                specMap.put("configMaps", List.of(cmName));
                Map<String, Object> archiveDirEnv = new HashMap<>();
                archiveDirEnv.put("name", "CONFIGMAP_ARCHIVE_DIR");
                archiveDirEnv.put("value", "/etc/configmaps/" + cmName);
                envVars.add(archiveDirEnv);
            }
        }

        if (!envVars.isEmpty()) {
            specMap.put("env", envVars);
        }
        FileWriter writer = new FileWriter(
                String.format("target/%s-operator.yaml", deploymentName));
        yaml.dump(data, writer);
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

    @Override
    public void undeploy(Archive<?> archive) throws DeploymentException {
    }

    @Override
    public void undeploy(Descriptor descriptor) throws DeploymentException {
        if (!(descriptor instanceof WildFlyServerDescriptor)) {
            return;
        }
        WildFlyServerDescriptor serverDescriptor = (WildFlyServerDescriptor) descriptor;
        String deploymentName = serverDescriptor.getDeploymentName();
        if ("service".equals(deploymentName)) {
            return;
        }
        log.info("Scaling down " + deploymentName + " to free cluster resources (preserving Services)");
        // Uninstall the proxy before scaling down so no stale release leaks into the next test.
        undeployProxy(deploymentName);
        try (OpenShiftClient client = new KubernetesClientBuilder().withConfig(openShiftConfig).build()
                .adapt(OpenShiftClient.class)) {
            scaleDownDeployment(client, deploymentName, serverDescriptor.getReplicas());
        } catch (Exception e) {
            log.warning("Scale-down of " + deploymentName + " failed: " + e.getMessage());
        }
        executorDeployed.remove(deploymentName);
        for (int i = 0; i < serverDescriptor.getReplicas(); i++) {
            usersConfigured.remove(deploymentName + "-" + i);
        }
        routeTimeoutSet.remove(deploymentName);
    }

    private void scaleDownDeployment(OpenShiftClient client, String deploymentName, int replicas) {
        try {
            client.genericKubernetesResources("wildfly.org/v1alpha1", "WildFlyServer")
                    .inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName)
                    .edit(cr -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> spec = (Map<String, Object>) cr.getAdditionalProperties().get("spec");
                        if (spec != null) {
                            spec.put("replicas", 0);
                        }
                        return cr;
                    });
            log.info("Scaled WildFlyServer CR " + deploymentName + " to 0 replicas");
        } catch (Exception e) {
            log.warning("Could not scale CR (falling back to full teardown): " + e.getMessage());
            tearDownDeployment(client, deploymentName, replicas, false);
            return;
        }
        try {
            client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName).scale(0);
        } catch (Exception ignored) {}
        try {
            client.routes().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName + "-route").delete();
        } catch (Exception ignored) {}
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            try { Files.deleteIfExists(Path.of("target", "." + podName + ".uid")); } catch (Exception ignored) {}
            for (int wait = 0; wait < 60; wait++) {
                if (client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).get() == null) {
                    break;
                }
                try { Thread.sleep(2_000); } catch (InterruptedException e) { break; }
            }
        }
        log.info("Scale-down complete for deployment " + deploymentName);
    }
}
