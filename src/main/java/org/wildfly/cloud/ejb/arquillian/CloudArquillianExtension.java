package org.wildfly.cloud.ejb.arquillian;

import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.test.spi.client.protocol.Protocol;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.wildfly.cloud.ejb.arquillian.protocol.TestExecutorDeployer;
import org.wildfly.cloud.ejb.arquillian.protocol.HttpProtocol;

public class CloudArquillianExtension implements LoadableExtension {

    public void register(ExtensionBuilder builder) {
        builder.service(DeployableContainer.class, CloudWildFlyContainer.class);
        builder.service(Protocol.class, HttpProtocol.class);
        builder.observer(TestExecutorDeployer.class);
    }
}
