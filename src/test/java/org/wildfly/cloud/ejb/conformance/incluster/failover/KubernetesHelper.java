package org.wildfly.cloud.ejb.conformance.incluster.failover;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.logging.Logger;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

public class KubernetesHelper {

    private static final Logger log = Logger.getLogger(KubernetesHelper.class.getName());

    private static final String API_SERVER = "https://kubernetes.default.svc";
    private static final String TOKEN_PATH = "/var/run/secrets/kubernetes.io/serviceaccount/token";

    private static String readToken() throws Exception {
        return new String(Files.readAllBytes(Paths.get(TOKEN_PATH))).trim();
    }

    private static SSLContext createTrustAllContext() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{
                new X509TrustManager() {
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                    public void checkClientTrusted(X509Certificate[] certs, String authType) {}
                    public void checkServerTrusted(X509Certificate[] certs, String authType) {}
                }
        }, new SecureRandom());
        return ctx;
    }

    private static HttpsURLConnection openConnection(String method, String path) throws Exception {
        URL url = new URL(API_SERVER + path);
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + readToken());
        conn.setSSLSocketFactory(createTrustAllContext().getSocketFactory());
        conn.setHostnameVerifier((h, s) -> true);
        return conn;
    }

    private static String readResponseBody(HttpsURLConnection conn) throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        }
    }

    public static void deletePod(String namespace, String podName) throws Exception {
        String path = String.format("/api/v1/namespaces/%s/pods/%s", namespace, podName);
        log.info("Deleting pod " + podName + " in namespace " + namespace);
        HttpsURLConnection conn = openConnection("DELETE", path);
        int code = conn.getResponseCode();
        log.info("Delete pod response: " + code);
        if (code >= 400 && code != 404) {
            throw new RuntimeException("Failed to delete pod " + podName + ": HTTP " + code
                    + " " + readResponseBody(conn));
        }
    }

    public static void waitForPodTermination(String namespace, String podName, long timeoutMs) throws Exception {
        log.info("Waiting for pod " + podName + " to terminate");

        String originalUid = null;
        String path = String.format("/api/v1/namespaces/%s/pods/%s", namespace, podName);
        HttpsURLConnection conn = openConnection("GET", path);
        if (conn.getResponseCode() == 200) {
            String body = readResponseBody(conn);
            originalUid = extractJsonField(body, "uid");
            log.info("Original pod " + podName + " UID: " + originalUid);
        }

        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            conn = openConnection("GET", path);
            int code = conn.getResponseCode();
            if (code == 404) {
                log.info("Pod " + podName + " terminated (404)");
                return;
            }
            String body = readResponseBody(conn);
            if (originalUid != null) {
                String currentUid = extractJsonField(body, "uid");
                if (currentUid != null && !originalUid.equals(currentUid)) {
                    log.info("Pod " + podName + " replaced by StatefulSet (new UID: " + currentUid + ")");
                    return;
                }
            }
            if (body.contains("\"phase\":\"Succeeded\"") || body.contains("\"phase\":\"Failed\"")) {
                log.info("Pod " + podName + " terminated (phase terminal)");
                return;
            }
            Thread.sleep(1000);
        }
        log.warning("Timed out waiting for pod " + podName + " to terminate");
    }

    private static String extractJsonField(String json, String field) {
        String marker = "\"" + field + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        int end = json.indexOf("\"", start);
        return end > start ? json.substring(start, end) : null;
    }

    private static String extractJsonNumber(String json, String field) {
        String marker = field.startsWith("\"") ? field + ":" : "\"" + field + "\":";
        int start = json.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        while (start < json.length() && json.charAt(start) == ' ') start++;
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        return end > start ? json.substring(start, end) : null;
    }

    private static String extractJsonString(String json, String field) {
        String marker = "\"" + field + "\":";
        int start = json.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        while (start < json.length() && json.charAt(start) == ' ') start++;
        if (start < json.length() && json.charAt(start) == '"') {
            int begin = start + 1;
            int end = json.indexOf('"', begin);
            return end > begin ? json.substring(begin, end) : null;
        }
        return null;
    }

    public static void waitForPodReady(String namespace, String podName, long timeoutMs) throws Exception {
        log.info("Waiting for pod " + podName + " to become ready");
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String path = String.format("/api/v1/namespaces/%s/pods/%s", namespace, podName);
            HttpsURLConnection conn = openConnection("GET", path);
            int code = conn.getResponseCode();
            if (code == 200) {
                String body = readResponseBody(conn);
                if (body.contains("\"Ready\"") && body.contains("\"status\":\"True\"")) {
                    log.info("Pod " + podName + " is ready");
                    return;
                }
            }
            Thread.sleep(2000);
        }
        throw new RuntimeException("Timed out waiting for pod " + podName + " to become ready");
    }

    public static void scaleStatefulSet(String namespace, String name, int replicas) throws Exception {
        String scalePath = String.format("/apis/apps/v1/namespaces/%s/statefulsets/%s/scale", namespace, name);
        log.info("Scaling StatefulSet " + name + " to " + replicas + " replicas");
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpsURLConnection getConn = openConnection("GET", scalePath);
            if (getConn.getResponseCode() != 200) {
                throw new RuntimeException("Failed to get scale for " + name + ": HTTP " + getConn.getResponseCode());
            }
            String scaleBody = readResponseBody(getConn);
            scaleBody = scaleBody.replaceFirst("\"spec\":\\{[^}]*\\}", "\"spec\":{\"replicas\":" + replicas + "}");
            HttpsURLConnection putConn = openConnection("PUT", scalePath);
            putConn.setRequestProperty("Content-Type", "application/json");
            putConn.setDoOutput(true);
            try (OutputStream os = putConn.getOutputStream()) {
                os.write(scaleBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = putConn.getResponseCode();
            if (code == 409 && attempt < 2) {
                log.info("Scale StatefulSet conflict (attempt " + attempt + "), retrying");
                Thread.sleep(1_000);
                continue;
            }
            if (code >= 400) {
                throw new RuntimeException("Failed to scale " + name + ": HTTP " + code + " " + readResponseBody(putConn));
            }
            log.info("Scaled " + name + " via StatefulSet (HTTP " + code + ")");
            return;
        }
    }

    public static void scaleDeployment(String namespace, String name, int replicas) throws Exception {
        String path = String.format("/apis/wildfly.org/v1alpha1/namespaces/%s/wildflyservers/%s", namespace, name);
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpsURLConnection getConn = openConnection("GET", path);
            int getCode = getConn.getResponseCode();
            if (getCode == 404) {
                log.info("No WildFlyServer CR for " + name + " (HTTP 404), scaling via StatefulSet");
                scaleStatefulSet(namespace, name, replicas);
                return;
            }
            if (getCode != 200) {
                throw new RuntimeException("Failed to get WildFlyServer " + name + ": HTTP " + getCode);
            }
            log.info("Scaling " + name + " via WildFlyServer CR to " + replicas + " replicas");
            String body = readResponseBody(getConn);
            body = body.replaceFirst("\"replicas\":\\d+", "\"replicas\":" + replicas);
            HttpsURLConnection putConn = openConnection("PUT", path);
            putConn.setRequestProperty("Content-Type", "application/json");
            putConn.setDoOutput(true);
            try (OutputStream os = putConn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = putConn.getResponseCode();
            if (code == 409 && attempt < 2) {
                log.info("Scale WildFlyServer conflict (attempt " + attempt + "), retrying");
                Thread.sleep(1_000);
                continue;
            }
            if (code >= 400) {
                throw new RuntimeException("Failed to scale WildFlyServer " + name + ": HTTP " + code + " " + readResponseBody(putConn));
            }
            log.info("Scaled " + name + " via WildFlyServer CR (HTTP " + code + ")");
            return;
        }
    }

    public static void waitForStatefulSetReady(String namespace, String name, int expectedReplicas, long timeoutMs) throws Exception {
        log.info("Waiting for StatefulSet " + name + " to have " + expectedReplicas + " ready replicas");
        long deadline = System.currentTimeMillis() + timeoutMs;
        long lastLog = 0;
        int lastReady = -1;
        while (System.currentTimeMillis() < deadline) {
            String path = String.format("/apis/apps/v1/namespaces/%s/statefulsets/%s", namespace, name);
            HttpsURLConnection conn = openConnection("GET", path);
            if (conn.getResponseCode() == 200) {
                String body = readResponseBody(conn);
                String readyStr = extractJsonNumber(body, "readyReplicas");
                int ready = readyStr != null ? Integer.parseInt(readyStr) : 0;
                String replicasStr = extractJsonNumber(body, "\"replicas\"");
                if (ready >= expectedReplicas) {
                    log.info("StatefulSet " + name + " has " + ready + " ready replicas");
                    return;
                }
                long now = System.currentTimeMillis();
                if (ready != lastReady || now - lastLog > 15_000) {
                    long elapsed = (now - (deadline - timeoutMs)) / 1000;
                    log.info("StatefulSet " + name + ": ready=" + ready
                            + " spec.replicas=" + replicasStr
                            + " (waiting for " + expectedReplicas + ", " + elapsed + "s elapsed)");
                    // Check individual pod status for diagnostics
                    for (int i = 0; i < expectedReplicas; i++) {
                        String podPath = String.format("/api/v1/namespaces/%s/pods/%s-%d", namespace, name, i);
                        try {
                            HttpsURLConnection podConn = openConnection("GET", podPath);
                            if (podConn.getResponseCode() == 200) {
                                String podBody = readResponseBody(podConn);
                                String phase = extractJsonString(podBody, "phase");
                                String restartCount = extractJsonNumber(podBody, "restartCount");
                                log.info("  " + name + "-" + i + ": phase=" + phase
                                        + " restarts=" + restartCount);
                            } else if (podConn.getResponseCode() == 404) {
                                log.info("  " + name + "-" + i + ": not found (404)");
                            }
                        } catch (Exception e) {
                            // ignore pod status check failures
                        }
                    }
                    lastReady = ready;
                    lastLog = now;
                }
            }
            Thread.sleep(3000);
        }
        throw new RuntimeException("Timed out waiting for StatefulSet " + name + " to reach " + expectedReplicas + " replicas");
    }

    public static void waitForStatefulSetScaledDown(String namespace, String name, int targetReplicas, long timeoutMs) throws Exception {
        log.info("Waiting for StatefulSet " + name + " to scale down to " + targetReplicas);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String path = String.format("/apis/apps/v1/namespaces/%s/statefulsets/%s", namespace, name);
            HttpsURLConnection conn = openConnection("GET", path);
            if (conn.getResponseCode() == 200) {
                String body = readResponseBody(conn);
                String currentStr = extractJsonNumber(body, "currentReplicas");
                int current = currentStr != null ? Integer.parseInt(currentStr) : -1;
                String readyStr = extractJsonNumber(body, "readyReplicas");
                int ready = readyStr != null ? Integer.parseInt(readyStr) : 0;
                if (current <= targetReplicas && ready <= targetReplicas) {
                    log.info("StatefulSet " + name + " scaled down to " + current + " (ready: " + ready + ")");
                    return;
                }
            }
            Thread.sleep(3000);
        }
        throw new RuntimeException("Timed out waiting for StatefulSet " + name + " to scale down");
    }

    /**
     * Single-shot read of a StatefulSet's {@code status.readyReplicas}.
     * Returns 0 when the field is absent (no ready pods). Used to witness
     * cross-pod recovery: while a crashed pod is restarting, readyReplicas
     * drops below the spec size, so observing recovered data during that
     * window attributes the recovery to a surviving peer.
     */
    public static int getReadyReplicas(String namespace, String name) throws Exception {
        String path = String.format("/apis/apps/v1/namespaces/%s/statefulsets/%s", namespace, name);
        HttpsURLConnection conn = openConnection("GET", path);
        if (conn.getResponseCode() != 200) {
            throw new RuntimeException("Failed to get StatefulSet " + name + ": HTTP " + conn.getResponseCode());
        }
        String body = readResponseBody(conn);
        String readyStr = extractJsonNumber(body, "readyReplicas");
        return readyStr != null ? Integer.parseInt(readyStr) : 0;
    }

    public static String getPodIp(String namespace, String podName) throws Exception {
        String path = String.format("/api/v1/namespaces/%s/pods/%s", namespace, podName);
        HttpsURLConnection conn = openConnection("GET", path);
        if (conn.getResponseCode() != 200) {
            throw new RuntimeException("Failed to get pod " + podName + ": HTTP " + conn.getResponseCode());
        }
        String body = readResponseBody(conn);
        return extractJsonField(body, "podIP");
    }

    public static void managementOp(String podIp, String operation, String username, String password) throws Exception {
        String mgmtUrl = "http://" + podIp + ":9990/management";
        String jsonBody = "{\"operation\":\"" + operation + "\"}";
        if ("suspend".equals(operation)) {
            jsonBody = "{\"operation\":\"suspend\",\"suspend-timeout\":0}";
        }

        HttpURLConnection initial = (HttpURLConnection) new URL(mgmtUrl).openConnection();
        initial.setRequestMethod("POST");
        initial.setRequestProperty("Content-Type", "application/json");
        initial.setDoOutput(true);
        try (OutputStream os = initial.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int code = initial.getResponseCode();
        if (code != 401) {
            log.info("Management op " + operation + " returned " + code + " (no auth needed)");
            return;
        }

        String wwwAuth = initial.getHeaderField("WWW-Authenticate");
        if (wwwAuth == null || !wwwAuth.startsWith("Digest")) {
            throw new RuntimeException("Expected Digest auth challenge, got: " + wwwAuth);
        }

        String realm = extractAuthParam(wwwAuth, "realm");
        String nonce = extractAuthParam(wwwAuth, "nonce");
        String opaque = extractAuthParam(wwwAuth, "opaque");

        String ha1 = md5Hex(username + ":" + realm + ":" + password);
        String ha2 = md5Hex("POST:/management");
        String nc = "00000001";
        String cnonce = Long.toHexString(System.nanoTime());
        String response = md5Hex(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2);

        String authHeader = String.format(
                "Digest username=\"%s\", realm=\"%s\", nonce=\"%s\", uri=\"/management\", " +
                "qop=auth, nc=%s, cnonce=\"%s\", response=\"%s\"",
                username, realm, nonce, nc, cnonce, response);
        if (opaque != null) {
            authHeader += ", opaque=\"" + opaque + "\"";
        }

        HttpURLConnection authed = (HttpURLConnection) new URL(mgmtUrl).openConnection();
        authed.setRequestMethod("POST");
        authed.setRequestProperty("Content-Type", "application/json");
        authed.setRequestProperty("Authorization", authHeader);
        authed.setDoOutput(true);
        try (OutputStream os = authed.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int authCode = authed.getResponseCode();
        log.info("Management op " + operation + " on " + podIp + " returned " + authCode);
        if (authCode >= 400) {
            String errBody = readPlainResponseBody(authed);
            throw new RuntimeException("Management op " + operation + " failed: HTTP " + authCode + " " + errBody);
        }
    }

    public static String managementQuery(String podIp, String jsonBody, String username, String password) throws Exception {
        String mgmtUrl = "http://" + podIp + ":9990/management";

        HttpURLConnection initial = (HttpURLConnection) new URL(mgmtUrl).openConnection();
        initial.setRequestMethod("POST");
        initial.setRequestProperty("Content-Type", "application/json");
        initial.setDoOutput(true);
        try (OutputStream os = initial.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int code = initial.getResponseCode();
        if (code != 401) {
            return readPlainResponseBody(initial);
        }

        String wwwAuth = initial.getHeaderField("WWW-Authenticate");
        if (wwwAuth == null || !wwwAuth.startsWith("Digest")) {
            throw new RuntimeException("Expected Digest auth challenge, got: " + wwwAuth);
        }

        String realm = extractAuthParam(wwwAuth, "realm");
        String nonce = extractAuthParam(wwwAuth, "nonce");
        String opaque = extractAuthParam(wwwAuth, "opaque");

        String ha1 = md5Hex(username + ":" + realm + ":" + password);
        String ha2 = md5Hex("POST:/management");
        String nc = "00000001";
        String cnonce = Long.toHexString(System.nanoTime());
        String response = md5Hex(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2);

        String authHeader = String.format(
                "Digest username=\"%s\", realm=\"%s\", nonce=\"%s\", uri=\"/management\", " +
                "qop=auth, nc=%s, cnonce=\"%s\", response=\"%s\"",
                username, realm, nonce, nc, cnonce, response);
        if (opaque != null) {
            authHeader += ", opaque=\"" + opaque + "\"";
        }

        HttpURLConnection authed = (HttpURLConnection) new URL(mgmtUrl).openConnection();
        authed.setRequestMethod("POST");
        authed.setRequestProperty("Content-Type", "application/json");
        authed.setRequestProperty("Authorization", authHeader);
        authed.setDoOutput(true);
        try (OutputStream os = authed.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        int authCode = authed.getResponseCode();
        if (authCode >= 400) {
            String errBody = readPlainResponseBody(authed);
            throw new RuntimeException("Management query failed: HTTP " + authCode + " " + errBody);
        }
        return readPlainResponseBody(authed);
    }

    private static String extractAuthParam(String header, String param) {
        String marker = param + "=\"";
        int start = header.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        int end = header.indexOf("\"", start);
        return end > start ? header.substring(start, end) : null;
    }

    private static String md5Hex(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static void redeployArchiveOnPod(String namespace, String deploymentName, String archiveName,
            String podName, String username, String password) throws Exception {
        String archiveBase64 = readArchiveFromConfigMap(namespace, deploymentName, archiveName);
        deployArchiveOnPod(podName, archiveName, archiveBase64, namespace, username, password);
    }

    public static void redeployArchive(String namespace, String deploymentName, String archiveName,
            int replicas, String username, String password) throws Exception {
        String archiveBase64 = readArchiveFromConfigMap(namespace, deploymentName, archiveName);
        for (int i = 0; i < replicas; i++) {
            String podName = deploymentName + "-" + i;
            deployArchiveOnPod(podName, archiveName, archiveBase64, namespace, username, password);
        }
    }

    private static void deployArchiveOnPod(String podName, String archiveName, String archiveBase64,
            String namespace, String username, String password) throws Exception {
        String deployJson = "{\"operation\":\"composite\",\"address\":[],\"steps\":["
                + "{\"operation\":\"add\","
                + "\"address\":[{\"deployment\":\"" + archiveName + "\"}],"
                + "\"content\":[{\"bytes\":{\"BYTES_VALUE\":\"" + archiveBase64 + "\"}}],"
                + "\"enabled\":true}"
                + "]}";
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                String podIp = getPodIp(namespace, podName);
                if (podIp == null) {
                    throw new java.net.ConnectException("Pod IP not yet assigned for " + podName);
                }
                String result = managementQuery(podIp, deployJson, username, password);
                log.info("Deployed " + archiveName + " on " + podName + ": " + result);
                return;
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().contains("Duplicate resource")) {
                    log.info(archiveName + " already deployed on " + podName);
                    return;
                } else if (e instanceof java.net.ConnectException
                        || e instanceof java.net.UnknownHostException
                        || (e.getMessage() != null && (e.getMessage().contains("Connection refused")
                                || e.getMessage().contains("503")
                                || e.getMessage().contains("Service Unavailable")))) {
                    log.info("Management port not ready on " + podName + " (attempt " + attempt + "): " + e.getMessage());
                    Thread.sleep(5_000);
                } else {
                    throw e;
                }
            }
        }
        throw new RuntimeException("Management port on " + podName + " not reachable after 10 attempts");
    }

    private static String readArchiveFromConfigMap(String namespace, String deploymentName,
            String archiveName) throws Exception {
        String cmName = deploymentName + "-archive";
        String path = String.format("/api/v1/namespaces/%s/configmaps/%s", namespace, cmName);
        HttpsURLConnection conn = openConnection("GET", path);
        if (conn.getResponseCode() != 200) {
            throw new RuntimeException("Failed to read ConfigMap " + cmName + ": HTTP " + conn.getResponseCode());
        }
        String body = readResponseBody(conn);
        String key = "\"" + archiveName + "\":\"";
        int start = body.indexOf(key);
        if (start < 0) {
            throw new RuntimeException("ConfigMap " + cmName + " does not contain key " + archiveName);
        }
        start += key.length();
        int end = body.indexOf("\"", start);
        return body.substring(start, end);
    }

    private static String readPlainResponseBody(HttpURLConnection conn) throws Exception {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        conn.getResponseCode() < 400 ? conn.getInputStream() : conn.getErrorStream()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            return sb.toString();
        }
    }
}
