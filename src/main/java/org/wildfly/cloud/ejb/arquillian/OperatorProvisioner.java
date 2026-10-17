package org.wildfly.cloud.ejb.arquillian;

import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_NAMESPACE;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

import io.fabric8.openshift.client.OpenShiftClient;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;

/**
 * Operator-based provisioner: applies a {@code WildFlyServer} CR and relies on the WildFly
 * Operator to create and manage the StatefulSet.
 * <p>
 * This is a straight move of the CR-specific logic that previously lived in
 * {@link CloudWildFlyContainer}.  <strong>No behaviour has been changed.</strong>  Moving
 * code here without altering it is deliberate: a behaviour change would invalidate gate 02
 * as a baseline and would not be detected until gate 06.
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

    @FunctionalInterface
    interface YamlGenerator {
        void generate(WildFlyServerDescriptor descriptor) throws IOException;
    }

    private final Set<String> yamlGenerated;
    private final YamlGenerator yamlGenerator;
    private final ProxyDeployer proxyUndeployer;

    OperatorProvisioner(Set<String> yamlGeneratedSet,
                        YamlGenerator yamlGenerator,
                        ProxyDeployer proxyUndeployer) {
        this.yamlGenerated = yamlGeneratedSet;
        this.yamlGenerator = yamlGenerator;
        this.proxyUndeployer = proxyUndeployer;
    }

    /**
     * Applies (or re-applies) the {@code WildFlyServer} CR for {@code serverDescriptor}, waits
     * for all pods to be {@code Ready}, tracks UID changes, and returns {@code true} if any pod
     * was recycled since the last call.
     *
     * @param client            an authenticated OpenShift client
     * @param serverDescriptor  the deployment descriptor
     * @param alreadyRunning    {@code true} if pod-0 was already running before this call
     * @return {@code true} if any pod UID changed (i.e. a pod was recycled)
     */
    @Override
    public boolean deployServer(OpenShiftClient client, WildFlyServerDescriptor serverDescriptor,
            boolean alreadyRunning)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {

        String deploymentName = serverDescriptor.getDeploymentName();

        // Generate the WildFlyServer CR YAML (idempotent per deployment name within this JVM).
        if (yamlGenerated.add(deploymentName)) {
            yamlGenerator.generate(serverDescriptor);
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
        // Uninstall the Helm-managed proxy before tearing down the WildFly pods.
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
}
