package org.wildfly.cloud.ejb.arquillian;

import static org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_NAMESPACE;

import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Logger;

import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.openshift.api.model.Route;
import io.fabric8.openshift.api.model.RouteBuilder;
import io.fabric8.openshift.client.OpenShiftClient;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.yaml.snakeyaml.Yaml;

/**
 * Helm-based provisioner: installs the WildFly server as a {@code helm/wildfly-app} release instead
 * of creating a {@code WildFlyServer} CR. No operator is involved, so a conformance run can be done
 * on a cluster that has never had one installed.
 * <p>
 * One release per deployment, named after the deployment ({@code service}, {@code backend}, …).
 * The chart bundles the strict-routing proxy as a sub-chart, so the release also owns the
 * {@code <name>-proxy} Deployment/Service/ConfigMap — hence {@link #managesProxy()} is {@code true}
 * and {@link CloudWildFlyContainer} does not install a second one. The readiness gating
 * ({@code waitForProxyReady} / {@code waitForProxyDataPath}) is shared and unchanged.
 *
 * <h2>What the chart does not render, and this class therefore does</h2>
 * <ul>
 *   <li><b>The Route.</b> The operator created {@code <name>-route}; the chart is
 *       platform-neutral and renders none (Route→Ingress is task 09). It is created here, pointed
 *       at {@code <name>-proxy} (README §3, task 01 step 6), or at the app Service for the
 *       {@code client} deployment whose executor must stay reachable without a proxy.</li>
 *   <li><b>PVC cleanup.</b> {@code helm uninstall} leaves StatefulSet PVCs behind (task 04
 *       residual). Teardown deletes them by label once the pods are gone.</li>
 * </ul>
 *
 * <h2>{@code deactivateTransactionRecovery}</h2>
 * See {@link #writeValues}. In short: the operator-side meaning (skip scale-down recovery) is moot
 * without an operator; the descriptor field is still forwarded to {@code deploy.deactivateTransactionRecovery}
 * so the chart keeps the operator's other effect (no {@code -Djboss.tx.node.id}).
 * <p>
 * Selected via {@code -Dwildfly.provisioner=helm} / {@code -Pprovisioner-helm}.
 */
class HelmProvisioner implements Provisioner {

    private static final Logger log = Logger.getLogger(HelmProvisioner.class.getName());

    /** Path to the wildfly-app chart (relative to the project root). */
    private static final String APP_CHART_PATH = "helm/wildfly-app";

    /** In-cluster registry endpoint; the external route used for pushing is not resolvable from pods. */
    private static final String INTERNAL_REGISTRY = "image-registry.openshift-image-registry.svc:5000";

    private static boolean chartDependenciesBuilt = false;

    private final Yaml yaml;

    /** Deployments installed by this JVM → highest replica count seen; drives {@link #cleanup}. */
    private final Map<String, Integer> deployed = new ConcurrentHashMap<>();

    HelmProvisioner(Yaml yaml) {
        this.yaml = yaml;
    }

    @Override
    public boolean managesProxy() {
        return true;
    }

    @Override
    public boolean deployServer(OpenShiftClient client, WildFlyServerDescriptor serverDescriptor,
            boolean alreadyRunning)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {

        String deploymentName = serverDescriptor.getDeploymentName();
        int replicas = serverDescriptor.getReplicas();
        buildChartDependencies();
        Path valuesFile = writeValues(client, serverDescriptor);
        deployed.merge(deploymentName, replicas, Math::max);

        boolean upgrade = true;
        if (alreadyRunning) {
            var ss = client.apps().statefulSets().inNamespace(OPENSHIFT_NAMESPACE)
                    .withName(deploymentName).get();
            boolean replicasMatch = ss != null && ss.getSpec().getReplicas() == replicas;
            boolean allPodsPresent = true;
            for (int i = 0; i < replicas; i++) {
                if (client.pods().inNamespace(OPENSHIFT_NAMESPACE)
                        .withName(deploymentName + "-" + i).get() == null) {
                    allPodsPresent = false;
                    break;
                }
            }
            if (replicasMatch && allPodsPresent) {
                log.info("Pods already running for deployment " + deploymentName + " — reusing");
                upgrade = false;
            } else {
                log.info("Replica count or pods differ for " + deploymentName + " — helm upgrade");
            }
        } else {
            log.info("Installing Helm release for deployment " + deploymentName);
        }
        if (upgrade) {
            // upgrade --install is idempotent: it adopts a release left by an aborted run rather
            // than failing with "cannot reuse a name that is still in use". No --wait: pod and proxy
            // readiness are gated below and by the shared waitForProxyReady, as on the operator path.
            CloudWildFlyContainer.runHelm("upgrade", "--install", deploymentName, APP_CHART_PATH,
                    "--namespace", OPENSHIFT_NAMESPACE,
                    "-f", valuesFile.toString());
        }
        ensureRoute(client, deploymentName);

        // Wait for all pods to be Ready and detect recycled pods via UID tracking
        // (same contract as OperatorProvisioner).
        boolean anyPodRecycled = false;
        for (int i = 0; i < replicas; i++) {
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
        // The release owns the StatefulSet, Services, ConfigMaps and (via the sub-chart) the proxy.
        try {
            CloudWildFlyContainer.runHelm("uninstall", "--namespace", OPENSHIFT_NAMESPACE,
                    "--ignore-not-found", deploymentName);
            log.info("Uninstalled Helm release: " + deploymentName);
        } catch (Exception e) {
            log.warning("Could not uninstall release " + deploymentName + ": " + e.getMessage());
        }
        deleteRoute(client, deploymentName);
        for (int i = 0; i < replicas; i++) {
            try { Files.deleteIfExists(Path.of("target", "." + deploymentName + "-" + i + ".uid")); }
            catch (Exception ignored) {}
        }
        if (deleteHashFiles) {
            try (var files = Files.list(Path.of("target"))) {
                files.filter(p -> p.getFileName().toString().startsWith("." + deploymentName))
                        .forEach(p -> { try { Files.delete(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
        awaitPodsGone(client, deploymentName, replicas);
        // helm uninstall leaves StatefulSet PVCs behind. They must go too: a leaked PVC carries the
        // previous run's object store into the next one, which reads as a recovery defect.
        // The PVC protection finalizer holds a claim until its pod is gone, hence after the wait above.
        deletePvcs(client, deploymentName);
        log.info("Teardown complete for deployment " + deploymentName);
    }

    @Override
    public void scaleDownDeployment(OpenShiftClient client, String deploymentName, int replicas) {
        try {
            // Scale through Helm, not by patching the StatefulSet: a directly-scaled StatefulSet
            // leaves the release believing it still wants N replicas, and the next upgrade with an
            // unchanged chart value does not restore them.
            // Keeps the release, its Services (and the proxy ClusterIP clients have cached) and PVCs.
            CloudWildFlyContainer.runHelm("upgrade", deploymentName, APP_CHART_PATH,
                    "--namespace", OPENSHIFT_NAMESPACE,
                    "--reuse-values", "--set", "deploy.replicas=0");
            log.info("Scaled Helm release " + deploymentName + " to 0 replicas");
        } catch (Exception e) {
            log.warning("Could not scale release (falling back to full teardown): " + e.getMessage());
            tearDownDeployment(client, deploymentName, replicas, false);
            return;
        }
        deleteRoute(client, deploymentName);
        for (int i = 0; i < replicas; i++) {
            try { Files.deleteIfExists(Path.of("target", "." + deploymentName + "-" + i + ".uid")); }
            catch (Exception ignored) {}
        }
        awaitPodsGone(client, deploymentName, replicas);
        log.info("Scale-down complete for deployment " + deploymentName);
    }

    /**
     * Removes everything this JVM installed: releases (with their proxies), Routes, PVCs and the
     * archive ConfigMap. The operator path deliberately leaves deployments scaled-to-zero in place
     * between runs; here a second consecutive run must find a clean namespace.
     */
    @Override
    public void cleanup(OpenShiftClient client) {
        for (Map.Entry<String, Integer> e : deployed.entrySet()) {
            String name = e.getKey();
            log.info("Cleaning up Helm deployment " + name);
            tearDownDeployment(client, name, e.getValue(), true);
            try {
                client.configMaps().inNamespace(OPENSHIFT_NAMESPACE).withName(name + "-archive").delete();
            } catch (Exception ignored) {}
        }
        deployed.clear();
    }

    // ------------------------------------------------------------------------------------------

    /**
     * {@code helm/wildfly-app/charts/} holds a packaged copy of the proxy sub-chart. It is
     * git-ignored and goes stale silently whenever {@code helm/wildfly-strict-proxy} changes —
     * installing it would measure a proxy nobody is looking at. Rebuild it once per JVM
     * ({@code --skip-refresh}: the dependency is a {@code file://} path, no network needed).
     */
    private static synchronized void buildChartDependencies() {
        if (chartDependenciesBuilt) {
            return;
        }
        CloudWildFlyContainer.runHelm("dependency", "build", "--skip-refresh", APP_CHART_PATH);
        chartDependenciesBuilt = true;
    }

    /**
     * Builds {@code target/<name>-helm-values.yaml}: the Helm counterpart of the operator's
     * generated {@code <name>-operator.yaml}.
     * <p>
     * Parity decisions, each checked against what the operator actually produced on the cluster:
     * <ul>
     *   <li>{@code podManagementPolicy: Parallel} — the operator's StatefulSets use it; the chart
     *       default ({@code OrderedReady}) would serialise pod startup and change timing.</li>
     *   <li>{@code clustering.enabled = replicas > 1} — the operator's gate. It cannot be
     *       unconditionally {@code true}: the chart's KUBE_PING boot script fails loudly on a server
     *       without a jgroups subsystem, and single-replica descriptors do not get the
     *       {@code ejb-dist-cache} layer. (Task 04 said the suite "needs clustering"; it needs it
     *       exactly where it asks for more than one replica.)</li>
     *   <li>{@code JAVA_OPTS_APPEND} — owned by the chart (it injects
     *       {@code -Djboss.node.name=$(POD_NAME)}); a duplicate env entry would silently override
     *       it, so descriptor-supplied values are folded into {@code deploy.javaOptsAppend}.</li>
     *   <li>{@code deactivateTransactionRecovery} — forwarded. The operator used it to (a) skip its
     *       scale-down transaction recovery, so a pod holding an intentionally unrecoverable XA
     *       branch (JpaCrashRecovery, FileStoreRecoveryLimitation) could still be scaled down, and
     *       (b) omit {@code -Djboss.tx.node.id}. (a) has no Helm equivalent because nothing
     *       performs scale-down recovery without the operator, so scaling to 0 is never held —
     *       the knob is moot there. (b) is kept by the chart's own handling of the same value.
     *       Note the chart additionally sets {@code RECOVER=false}; no consumer of that variable
     *       exists in the server image, so it is inert.</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    private Path writeValues(OpenShiftClient client, WildFlyServerDescriptor d) throws IOException {
        String name = d.getDeploymentName();
        int replicas = d.getReplicas();
        log.info("Generating Helm values for deployment " + name);

        List<Map<String, Object>> env = new ArrayList<>();
        List<String> javaOpts = new ArrayList<>();
        for (Map<String, String> sp : d.getSystemProperties()) {
            if ("JAVA_OPTS_APPEND".equals(sp.get("name"))) {
                javaOpts.add(sp.get("value"));
            } else {
                env.add(new LinkedHashMap<>((Map<String, Object>) (Map<?, ?>) sp));
            }
        }
        // Point the JVM default Elytron authentication context at the server-level
        // wildfly-config.xml so the global Narayana recovery thread has an outbound identity.
        if (d.getPrincipal() != null && d.getPassword() != null) {
            javaOpts.add("-Dwildfly.config.url=file:/opt/wildfly/standalone/configuration/wildfly-config.xml");
        }

        List<String> configMaps = new ArrayList<>();
        // Hollow image: mount the archive ConfigMap; fat image: archive is baked in.
        if (!d.isFatImage()) {
            Path localArchive = Path.of("target", d.getArchive().getName());
            if (Files.exists(localArchive) && Files.size(localArchive) < 900_000) {
                String cmName = name + "-archive";
                configMaps.add(cmName);
                Map<String, Object> archiveDirEnv = new LinkedHashMap<>();
                archiveDirEnv.put("name", "CONFIGMAP_ARCHIVE_DIR");
                archiveDirEnv.put("value", "/etc/configmaps/" + cmName);
                env.add(archiveDirEnv);
            }
        }

        Map<String, Object> image = new LinkedHashMap<>();
        image.put("repository", resolveImage(client, d.getServerName()));
        image.put("tag", "");
        image.put("pullPolicy", "Always");

        Map<String, Object> deploy = new LinkedHashMap<>();
        deploy.put("replicas", replicas);
        deploy.put("podManagementPolicy", "Parallel");
        deploy.put("deactivateTransactionRecovery", d.isDeactivateTransactionRecovery());
        deploy.put("env", env);
        deploy.put("configMaps", configMaps);
        deploy.put("javaOptsAppend", String.join(" ", javaOpts));

        Map<String, Object> clustering = new LinkedHashMap<>();
        clustering.put("enabled", replicas > 1);

        // The "client" deployment is the Arquillian test executor; it has no proxy (same rule as
        // CloudWildFlyContainer#deployWildFlyServer).
        Map<String, Object> proxy = new LinkedHashMap<>();
        proxy.put("enabled", !"client".equals(name));
        Map<String, Object> proxyChart = new LinkedHashMap<>();
        proxyChart.put("maxReplicas", Math.max(10, replicas));

        Map<String, Object> values = new LinkedHashMap<>();
        values.put("image", image);
        values.put("deploy", deploy);
        values.put("clustering", clustering);
        values.put("proxy", proxy);
        values.put("wildfly-strict-proxy", proxyChart);

        Path file = Path.of("target", name + "-helm-values.yaml");
        try (FileWriter writer = new FileWriter(file.toFile())) {
            yaml.dump(values, writer);
        }
        return file;
    }

    /**
     * Resolves the image to a digest reference through the ImageStream, as the operator's
     * image-trigger annotation did. A digest changes whenever the image is rebuilt, so the
     * StatefulSet rolls; a bare {@code :latest} would not. Falls back to the tag if the stream has
     * no resolved entry yet.
     */
    private String resolveImage(OpenShiftClient client, String serverName) {
        try {
            var is = client.imageStreams().inNamespace(OPENSHIFT_NAMESPACE).withName(serverName).get();
            if (is != null && is.getStatus() != null && is.getStatus().getTags() != null) {
                for (var tag : is.getStatus().getTags()) {
                    if ("latest".equals(tag.getTag()) && tag.getItems() != null && !tag.getItems().isEmpty()) {
                        String ref = tag.getItems().get(0).getDockerImageReference();
                        if (ref != null && !ref.isBlank()) {
                            return ref;
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warning("Could not resolve ImageStream " + serverName + ": " + e.getMessage());
        }
        log.warning("No resolved digest for " + serverName + " — falling back to :latest");
        return INTERNAL_REGISTRY + "/" + OPENSHIFT_NAMESPACE + "/" + serverName + ":latest";
    }

    /**
     * Creates {@code <name>-route} when absent or pointing at the wrong Service. Targets
     * {@code <name>-proxy} so outside-cluster traffic traverses the strict-routing proxy; a Route on
     * the app Service would be a silent B2 hole (outside-cluster tests passing for the wrong
     * reason). The {@code client} deployment has no proxy and keeps its Route on the app Service.
     * The {@code wildfly.org/deployment} label is what the proxy chart's route admission policy keys on.
     */
    private void ensureRoute(OpenShiftClient client, String deploymentName) {
        String routeName = deploymentName + "-route";
        String target = "client".equals(deploymentName) ? deploymentName : deploymentName + "-proxy";
        Route existing = client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(routeName).get();
        if (existing != null && existing.getSpec() != null && existing.getSpec().getTo() != null
                && target.equals(existing.getSpec().getTo().getName())) {
            return;
        }
        Route route = new RouteBuilder()
                .withNewMetadata()
                    .withName(routeName)
                    .withNamespace(OPENSHIFT_NAMESPACE)
                    .addToLabels("wildfly.org/deployment", deploymentName)
                    .addToAnnotations("haproxy.router.openshift.io/timeout", "300s")
                .endMetadata()
                .withNewSpec()
                    .withNewTo().withKind("Service").withName(target).withWeight(100).endTo()
                    .withNewPort().withTargetPort(new IntOrString("http")).endPort()
                .endSpec()
                .build();
        client.routes().inNamespace(OPENSHIFT_NAMESPACE).resource(route).createOrReplace();
        log.info("Route " + routeName + " → " + target);
    }

    private void deleteRoute(OpenShiftClient client, String deploymentName) {
        try {
            client.routes().inNamespace(OPENSHIFT_NAMESPACE).withName(deploymentName + "-route").delete();
        } catch (Exception ignored) {}
    }

    private void awaitPodsGone(OpenShiftClient client, String deploymentName, int replicas) {
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            for (int wait = 0; wait < 60; wait++) {
                if (client.pods().inNamespace(OPENSHIFT_NAMESPACE).withName(podName).get() == null) {
                    break;
                }
                try { Thread.sleep(2_000); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** The StatefulSet controller labels each claim with the StatefulSet's selector labels. */
    private void deletePvcs(OpenShiftClient client, String deploymentName) {
        try {
            var pvcs = client.persistentVolumeClaims().inNamespace(OPENSHIFT_NAMESPACE)
                    .withLabel("app.kubernetes.io/name", deploymentName)
                    .withLabel("app.kubernetes.io/instance", deploymentName);
            pvcs.delete();
            for (int wait = 0; wait < 30; wait++) {
                if (pvcs.list().getItems().isEmpty()) {
                    return;
                }
                Thread.sleep(2_000);
            }
            log.warning("PVCs for " + deploymentName + " still present after delete");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warning("Could not delete PVCs for " + deploymentName + ": " + e.getMessage());
        }
    }
}
