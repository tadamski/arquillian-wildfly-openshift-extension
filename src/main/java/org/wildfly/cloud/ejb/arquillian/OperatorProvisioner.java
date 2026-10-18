package org.wildfly.cloud.ejb.arquillian;

import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_NAMESPACE;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

import io.fabric8.openshift.client.OpenShiftClient;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.yaml.snakeyaml.Yaml;

/**
 * Operator-based provisioner: generates a {@code WildFlyServer} CR from the template, applies it,
 * and relies on the WildFly Operator to create and manage the StatefulSet.
 * <p>
 * Everything CR-specific lives here — template loading, YAML generation, CR apply/re-apply,
 * scale-down, teardown. {@link CloudWildFlyContainer} contains only what is shared between
 * both provisioners (image build, archive upload, proxy deployment, readiness waits).
 * <p>
 * This is a straight move of code that previously lived in {@link CloudWildFlyContainer}.
 * <strong>No behaviour has been changed.</strong> Moving code without altering it is deliberate:
 * a behaviour change here would invalidate gate 02 as a baseline and would not surface until
 * gate 06.
 * <p>
 * Selected by default, or explicitly via {@code -Dwildfly.provisioner=operator} /
 * {@code -Pprovisioner-operator}.
 */
class OperatorProvisioner implements Provisioner {

    private static final Logger log = Logger.getLogger(OperatorProvisioner.class.getName());

    @FunctionalInterface
    interface ProxyDeployer {
        void undeploy(String deploymentName);
    }

    /**
     * Deployment names for which the CR YAML has already been generated in this JVM.
     * Avoids redundant template-load + file write when the same deployment appears more than once
     * (e.g. after a scale-up mid-run).
     */
    private final Set<String> yamlGenerated = ConcurrentHashMap.newKeySet();

    private final Yaml yaml;
    /** Registry URL used to form the {@code applicationImage} reference, e.g. {@code default-route-openshift-image-registry.apps-crc.testing}. */
    private final String registryUrl;
    private final ProxyDeployer proxyUndeployer;

    OperatorProvisioner(Yaml yaml, String registryUrl, ProxyDeployer proxyUndeployer) {
        this.yaml = yaml;
        this.registryUrl = registryUrl;
        this.proxyUndeployer = proxyUndeployer;
    }

    /**
     * Generates the {@code WildFlyServer} CR YAML from {@code operator-template.yaml}, then
     * applies (or re-applies) the CR, waits for all pods to be {@code Ready}, tracks UID changes,
     * and returns {@code true} if any pod was recycled since the last call.
     *
     * @param client           an authenticated OpenShift client
     * @param serverDescriptor the deployment descriptor
     * @param alreadyRunning   {@code true} if pod-0 was already present before this call
     * @return {@code true} if any pod UID changed (pod was recycled)
     */
    @Override
    public boolean deployServer(OpenShiftClient client, WildFlyServerDescriptor serverDescriptor,
            boolean alreadyRunning)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {

        String deploymentName = serverDescriptor.getDeploymentName();

        // CR YAML generation is idempotent within this JVM; skip on re-deploy of the same image.
        if (yamlGenerated.add(deploymentName)) {
            generateCrYaml(serverDescriptor);
        }

        if (alreadyRunning) {
            // Fix replica count if a previous test left it wrong.
            var ss = client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName).get();
            if (ss != null && ss.getSpec().getReplicas() != serverDescriptor.getReplicas()) {
                log.info("StatefulSet " + deploymentName + " has replicas="
                        + ss.getSpec().getReplicas() + " but descriptor wants "
                        + serverDescriptor.getReplicas() + " — re-applying CR and scaling");
                client.load(new FileInputStream(new File(
                                String.format("target/%s-operator.yaml", deploymentName))))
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
                client.load(new FileInputStream(new File(
                                String.format("target/%s-operator.yaml", deploymentName))))
                        .inNamespace(OPENSHIFT_NAMESPACE).createOrReplace();
                client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                        .withName(deploymentName).scale(serverDescriptor.getReplicas());
            }
        } else {
            log.info("Deploying WildFlyServer for deployment " + deploymentName);
            client.load(new FileInputStream(new File(
                            String.format("target/%s-operator.yaml", deploymentName))))
                    .inNamespace(OPENSHIFT_NAMESPACE).createOrReplace();
        }

        // Wait for all pods to be Ready and detect recycled pods via UID tracking.
        boolean anyPodRecycled = false;
        for (int i = 0; i < serverDescriptor.getReplicas(); i++) {
            String podName = deploymentName + "-" + i;
            log.info("Waiting for pod " + podName);
            client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName)
                    .waitUntilReady(300, TimeUnit.SECONDS);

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
        }

        return anyPodRecycled;
    }

    @Override
    public void tearDownDeployment(OpenShiftClient client, String deploymentName, int replicas,
            boolean deleteHashFiles) {
        // Uninstall the Helm-managed proxy before tearing down the WildFly pods.  The operator no
        // longer garbage-collects the proxy via CR deletion, so an explicit uninstall is required.
        // A leaked release would be picked up by the next test run and produce baffling results.
        proxyUndeployer.undeploy(deploymentName);
        try {
            client.genericKubernetesResources("wildfly.org/v1alpha1", "WildFlyServer")
                    .inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName).delete();
            log.info("Deleted WildFlyServer CR: " + deploymentName);
        } catch (Exception e) {
            log.info("No WildFlyServer CR to delete: " + e.getMessage());
        }
        try {
            client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName).delete();
        } catch (Exception ignored) {}
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            try {
                client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).delete();
            } catch (Exception ignored) {}
            try { Files.deleteIfExists(Path.of("target", "." + podName + ".uid")); }
            catch (Exception ignored) {}
        }
        try {
            client.routes().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName + "-route").delete();
        } catch (Exception ignored) {}
        if (deleteHashFiles) {
            try {
                Path hashDir = Path.of("target");
                Files.list(hashDir)
                        .filter(p -> p.getFileName().toString().startsWith("." + deploymentName))
                        .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
        // Wait for pods to actually terminate so resources are freed.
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

    @Override
    public void scaleDownDeployment(OpenShiftClient client, String deploymentName, int replicas) {
        try {
            client.genericKubernetesResources("wildfly.org/v1alpha1", "WildFlyServer")
                    .inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName)
                    .edit(cr -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> spec =
                                (Map<String, Object>) cr.getAdditionalProperties().get("spec");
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
            try { Files.deleteIfExists(Path.of("target", "." + podName + ".uid")); }
            catch (Exception ignored) {}
            for (int wait = 0; wait < 60; wait++) {
                if (client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).get() == null) {
                    break;
                }
                try { Thread.sleep(2_000); } catch (InterruptedException e) { break; }
            }
        }
        log.info("Scale-down complete for deployment " + deploymentName);
    }

    /**
     * Generates the {@code target/<deploymentName>-operator.yaml} CR file from
     * {@code operator-template.yaml}.
     * <p>
     * <strong>Operator-specific knobs handled here:</strong>
     * <ul>
     *   <li>{@code applicationImage} — registry URL + namespace + server name hash.</li>
     *   <li>{@code replicas} — from the descriptor.</li>
     *   <li>{@code deactivateTransactionRecovery} — set to {@code true} when the descriptor
     *       requests it (crash-recovery tests; see {@link WildFlyServerDescriptor#setDeactivateTransactionRecovery}).</li>
     *   <li>{@code POD_NAME} downward-API env var — lets {@code -Djboss.node.name=$(POD_NAME)}
     *       give each pod a distinct node identity. The operator injected this automatically
     *       when {@code spec.proxy.enabled: true}; with the proxy disabled we must supply it
     *       explicitly or affinity routing silently breaks.</li>
     *   <li>{@code JAVA_OPTS_APPEND} with {@code -Djboss.node.name=$(POD_NAME)} (and optionally
     *       {@code -Dwildfly.config.url=…} for recovery authentication).</li>
     *   <li>{@code configMaps} + {@code CONFIGMAP_ARCHIVE_DIR} for hollow-image archive delivery.</li>
     * </ul>
     * This method must not be called for the same {@code deploymentName} more than once per JVM;
     * {@link #deployServer} guards that with {@link #yamlGenerated}.
     */
    @SuppressWarnings("unchecked")
    private void generateCrYaml(WildFlyServerDescriptor serverDescriptor) throws IOException {
        String deploymentName = serverDescriptor.getDeploymentName();
        log.info("Generating WildFlyServer Yaml for deployment " + deploymentName);

        Map<String, Object> data = yaml.load(new FileInputStream("operator-template.yaml"));
        ((Map<String, Object>) data.get("metadata")).put("name", deploymentName);
        Map<String, Object> specMap = (Map<String, Object>) data.get("spec");
        specMap.put("applicationImage",
                String.format("%s/%s/%s:latest", registryUrl, OPENSHIFT_NAMESPACE,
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
        List<Map<String, Object>> envVars =
                (List<Map<String, Object>>) (List<?>) new ArrayList<>(serverDescriptor.getSystemProperties());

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
        Map<String, Object> existingNodeName = (Map<String, Object>) (Map<?, ?>) envVars.stream()
                .filter(e -> "JAVA_OPTS_APPEND".equals(e.get("name")))
                .findFirst().orElse(null);
        if (existingNodeName != null) {
            existingNodeName.put("value",
                    (existingNodeName.get("value") + " " + nodeNameOpt).trim());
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
            String configUrlOpt =
                    "-Dwildfly.config.url=file:/opt/wildfly/standalone/configuration/wildfly-config.xml";
            Map<String, Object> existing = (Map<String, Object>) (Map<?, ?>) envVars.stream()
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

        // Hollow image: mount the archive ConfigMap so the deployment scanner picks it up on every
        // pod (re)start. Fat image: archive is baked into the Docker image — no ConfigMap needed.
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
        try (FileWriter writer = new FileWriter(
                String.format("target/%s-operator.yaml", deploymentName))) {
            yaml.dump(data, writer);
        }
    }
}
