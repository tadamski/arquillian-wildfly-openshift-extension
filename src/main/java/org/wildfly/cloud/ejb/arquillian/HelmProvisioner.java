package org.wildfly.cloud.ejb.arquillian;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import io.fabric8.openshift.client.OpenShiftClient;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;

/**
 * Helm-based provisioner: installs the WildFly server as a Helm release instead of creating a
 * {@code WildFlyServer} CR.
 * <p>
 * <strong>This is a stub.</strong>  Task 05 fills in the real implementation.  The stub exists
 * so that the {@code provisioner-helm} Maven profile and the {@code -Dwildfly.provisioner=helm}
 * system property are both selectable from this commit forward, which keeps the build wiring
 * continuously verifiable even before the implementation is complete.
 * <p>
 * Attempting to use this provisioner before task 05 is done will throw
 * {@link UnsupportedOperationException} with a clear message.
 * <p>
 * Selected via {@code -Dwildfly.provisioner=helm} / {@code -Pprovisioner-helm}.
 */
class HelmProvisioner implements Provisioner {

    HelmProvisioner() {}

    @Override
    public boolean deployServer(OpenShiftClient client, WildFlyServerDescriptor serverDescriptor,
            boolean alreadyRunning)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        throw new UnsupportedOperationException(
                "HelmProvisioner.deployServer is not yet implemented — see task 05");
    }

    @Override
    public void tearDownDeployment(OpenShiftClient client, String deploymentName, int replicas,
            boolean deleteHashFiles) {
        throw new UnsupportedOperationException(
                "HelmProvisioner.tearDownDeployment is not yet implemented — see task 05");
    }

    @Override
    public void scaleDownDeployment(OpenShiftClient client, String deploymentName, int replicas) {
        throw new UnsupportedOperationException(
                "HelmProvisioner.scaleDownDeployment is not yet implemented — see task 05");
    }
}
