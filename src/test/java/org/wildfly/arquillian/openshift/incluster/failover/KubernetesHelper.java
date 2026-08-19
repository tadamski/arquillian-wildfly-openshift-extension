package org.wildfly.arquillian.openshift.incluster.failover;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Paths;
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
}
