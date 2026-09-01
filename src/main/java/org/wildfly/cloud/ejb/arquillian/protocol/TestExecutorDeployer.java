package org.wildfly.cloud.ejb.arquillian.protocol;

import java.util.logging.Level;
import java.util.logging.Logger;

import org.jboss.arquillian.container.spi.Container;
import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.spi.event.container.AfterDeploy;
import org.jboss.arquillian.core.api.annotation.Observes;
import org.jboss.shrinkwrap.api.Archive;
import org.wildfly.cloud.ejb.arquillian.CloudWildFlyContainer;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;

public class TestExecutorDeployer {

    private static final Logger log = Logger.getLogger(CloudWildFlyContainer.class.getName());

    public synchronized void doServiceDeploy(@Observes(precedence = 1) AfterDeploy event, Container container) {
        try {
            DeployableContainer<?> deployableContainer = container.getDeployableContainer();
            CloudWildFlyContainer wosc = (CloudWildFlyContainer) deployableContainer;
            Archive<?> archive;
            int replicas;
            if (event.getDeployment().getArchive() != null) {
                archive = event.getDeployment().getArchive();
                replicas = 1;
            } else {
                WildFlyServerDescriptor descriptor = (WildFlyServerDescriptor) event.getDeployment().getDescriptor();
                archive = descriptor.getArchive();
                replicas = descriptor.getReplicas();
            }
            wosc.deployArquillianTestExecutor(event.getDeployment().getName(), archive.getName(), replicas);
        } catch (Throwable t) {
            log.log(Level.WARNING, "Unable do deploy Arquillian Test Executor", t);
        }
    }
}
