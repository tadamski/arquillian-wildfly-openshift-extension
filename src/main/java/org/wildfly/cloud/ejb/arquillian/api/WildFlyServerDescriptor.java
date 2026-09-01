package org.wildfly.cloud.ejb.arquillian.api;

import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.descriptor.api.Descriptor;
import org.jboss.shrinkwrap.descriptor.api.DescriptorExportException;

public class WildFlyServerDescriptor implements Descriptor {

    private final Archive<?> archive;
    private String deploymentName;
    private final Set<String> layers = new TreeSet<>();
    private final Set<String> excludedLayers = new TreeSet<>();
    private final List<Map<String, String>> systemProperties = new ArrayList<>();
    private String configHash;
    private int replicas;
    private String principal;
    private String password;
    private boolean jdbcTxStore;
    private boolean xaDatasource;
    private boolean fatImage;
    private boolean deactivateTransactionRecovery;

    public WildFlyServerDescriptor(Archive<?> archive) {
        this.archive = archive;
        layers.add("cloud-server");
        layers.add("naming");
        layers.add("ejb");
        replicas = 1;
    }

    public Archive<?> getArchive() {
        return archive;
    }

    public String getDeploymentName() {
        if (deploymentName == null) {
            deploymentName = archive.getName().substring(0, archive.getName().lastIndexOf("."));
        }
        return deploymentName;
    }

    public WildFlyServerDescriptor addLayers(String... layers) {
        this.layers.addAll(Arrays.asList(layers));
        return this;
    }

    public Set<String> getLayers() {
        return layers;
    }

    public Set<String> getExcludedLayers() {
        return excludedLayers;
    }

    public WildFlyServerDescriptor addSystemProperty(String name, String value) {
        Map<String, String> map = new HashMap<>();
        map.put("name", name);
        map.put("value", value);
        systemProperties.add(map);
        return this;
    }

    public List<Map<String, String>> getSystemProperties() {
        return systemProperties;
    }

    public String getServerName() {
        if (configHash == null) {
            configHash = calculateConfigHash();
        }
        return "server-" + configHash;
    }

    private String calculateConfigHash() {
        StringBuilder sb = new StringBuilder();
        sb.append(getDeploymentName());
        for (String l : layers) {
            sb.append(l);
        }
        if (!excludedLayers.isEmpty()) {
            sb.append("-excluded-");
            for (String l : excludedLayers) {
                sb.append(l);
            }
        }
        if (jdbcTxStore) {
            sb.append("-jdbctxstore");
        }
        if (xaDatasource) {
            sb.append("-xads");
        }
        if (fatImage) {
            sb.append("-fat");
        }
        String result = "";
        try {
            result = encodeSHA256(
                    MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ignored) {
        }
        return result;
    }

    private String encodeSHA256(byte[] bytes) {
        return new BigInteger(1, bytes).toString(16).substring(0, 10);
    }

    public WildFlyServerDescriptor setReplicas(int replicas) {
        this.replicas = replicas;
        if (replicas > 1) {
            layers.add("ejb-dist-cache");
            excludedLayers.add("ejb-local-cache");
        }
        return this;
    }

    public int getReplicas() {
        return replicas;
    }

    public WildFlyServerDescriptor setPrincipal(String principal) {
        this.principal = principal;
        return this;
    }

    public String getPrincipal() {
        return principal;
    }

    public WildFlyServerDescriptor setPassword(String password) {
        this.password = password;
        return this;
    }

    public String getPassword() {
        return password;
    }

    public WildFlyServerDescriptor setJdbcTxStore(boolean jdbcTxStore) {
        this.jdbcTxStore = jdbcTxStore;
        return this;
    }

    public boolean isJdbcTxStore() {
        return jdbcTxStore;
    }

    public WildFlyServerDescriptor setXaDatasource(boolean xaDatasource) {
        this.xaDatasource = xaDatasource;
        return this;
    }

    public boolean isXaDatasource() {
        return xaDatasource;
    }

    public WildFlyServerDescriptor setFatImage(boolean fatImage) {
        this.fatImage = fatImage;
        return this;
    }

    public boolean isFatImage() {
        return fatImage;
    }

    /**
     * Disables the WildFly Operator's scale-down transaction recovery. When active (the operator
     * default), the operator refuses to remove a pod on scale-down until Narayana reports its
     * object store clean. Crash-recovery tests deliberately leave an unrecoverable branch
     * (see {@code CrashXAResource#recover} returning empty), which never clears — so the operator
     * would hold the pod in recovery indefinitely and the StatefulSet never returns to full
     * replicas. These tests verify recovery themselves (periodic recovery + {@code xaRecoveryNodes=*}),
     * so the operator's scale-down recovery is redundant here and must be deactivated.
     */
    public WildFlyServerDescriptor setDeactivateTransactionRecovery(boolean deactivateTransactionRecovery) {
        this.deactivateTransactionRecovery = deactivateTransactionRecovery;
        return this;
    }

    public boolean isDeactivateTransactionRecovery() {
        return deactivateTransactionRecovery;
    }

    @Override
    public String getDescriptorName() {
        return archive.getName();
    }

    @Override
    public String exportAsString() throws DescriptorExportException {
        return archive.toString();
    }

    @Override
    public void exportTo(OutputStream output) throws DescriptorExportException, IllegalArgumentException {
        archive.writeTo(output, null);
    }
}
