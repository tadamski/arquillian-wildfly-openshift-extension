package org.wildfly.cloud.ejb.arquillian;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import io.fabric8.openshift.client.OpenShiftClient;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;

/**
 * Provisioning strategy for a WildFly server deployment.
 *
 * <h2>Design rationale — why one branch, not two</h2>
 * Both provisioning paths (operator and Helm) are maintained indefinitely on the same branch so
 * that the conformance suite they run against is <em>the same file</em>.  This is not a tidiness
 * choice; it is a measurement-integrity requirement:
 * <ul>
 *   <li>Gate 06 compares the Helm path against gate 02.  That comparison is only meaningful if the
 *       suite is identical, and the only way to guarantee that is for it to be the same source.</li>
 *   <li>The suite is under active review — every fix would have to land twice in a two-branch
 *       world, and the branches diverge immediately.</li>
 *   <li>Both paths stay continuously buildable, so a break in either is visible on the day it
 *       happens rather than at merge time.</li>
 *   <li>Retiring the operator path later (task 07, DEFERRED) becomes "delete one class", not
 *       "reconcile six months of drift".</li>
 * </ul>
 *
 * <h2>Interface contract</h2>
 * Implementations are responsible only for cluster-side lifecycle: creating the WildFly pods,
 * scaling them, and tearing them down.  Everything shared — Galleon provisioning, Docker image
 * build/push, archive upload, proxy deployment, RBAC — stays in
 * {@link CloudWildFlyContainer} and is called before/after these methods.
 *
 * <h2>Selection</h2>
 * The active implementation is chosen by the system property {@code wildfly.provisioner}:
 * <ul>
 *   <li>{@code operator} (default) — {@link OperatorProvisioner}</li>
 *   <li>{@code helm} — {@link HelmProvisioner}</li>
 * </ul>
 * Maven profiles {@code provisioner-operator} and {@code provisioner-helm} set this property so
 * callers can write {@code mvn test -Pprovisioner-helm} instead of spelling out {@code -D}.
 */
public interface Provisioner {

    /**
     * Deploy (or re-use) the WildFly pods described by {@code serverDescriptor}.
     * <p>
     * Called after the Docker image has been pushed and the ConfigMap (if any) has been created.
     * The implementation is responsible for ensuring that the StatefulSet and all expected pods
     * exist and are {@code Ready} before returning.
     *
     * @param client           an OpenShift client authenticated to the test namespace
     * @param serverDescriptor the descriptor for this deployment
     * @param alreadyRunning   {@code true} if pod-0 was already running before this call
     *                         (detected by the caller via the server-hash file and pod presence)
     * @return {@code true} if any pod was recycled (UID changed) since the last call
     */
    boolean deployServer(OpenShiftClient client, WildFlyServerDescriptor serverDescriptor,
            boolean alreadyRunning)
            throws IOException, InterruptedException, ExecutionException, TimeoutException;

    /**
     * Tear down the deployment entirely — delete the StatefulSet, pods, any operator CR, and any
     * implementation-specific resources (e.g. PVCs for Helm).  Called when the server image has
     * changed and a clean re-deploy is needed.
     *
     * @param client         an OpenShift client
     * @param deploymentName the name of the deployment to tear down
     * @param replicas       number of pods to wait for termination
     * @param deleteHashFiles whether to delete the {@code target/.deploymentName.*} hash files
     */
    void tearDownDeployment(OpenShiftClient client, String deploymentName, int replicas,
            boolean deleteHashFiles);

    /**
     * Scale the deployment to zero replicas without deleting the StatefulSet or its service.
     * Used during {@code undeploy} to free cluster resources between tests while preserving
     * the service for subsequent re-use.  Falls back to {@link #tearDownDeployment} if scaling
     * is not supported.
     *
     * @param client         an OpenShift client
     * @param deploymentName the name of the deployment
     * @param replicas       current replica count (needed to await pod termination)
     */
    void scaleDownDeployment(OpenShiftClient client, String deploymentName, int replicas);

    /**
     * Whether this provisioner already installs the strict-routing proxy as part of
     * {@link #deployServer}. When {@code true}, {@link CloudWildFlyContainer} skips its own
     * standalone proxy install (installing both would collide on the {@code <name>-proxy} Service)
     * but still runs the shared readiness gating.
     * <p>
     * Default {@code false}: the operator path leaves the proxy to the container.
     */
    default boolean managesProxy() {
        return false;
    }

    /**
     * Called once when the container stops (end of the Arquillian suite in this JVM). Remove
     * everything this provisioner created so a run leaves nothing behind.
     * <p>
     * Default is a no-op: the operator path deliberately leaves scaled-down deployments in place
     * between runs and its behaviour must not change.
     *
     * @param client an OpenShift client authenticated to the test namespace
     */
    default void cleanup(OpenShiftClient client) {
    }
}
