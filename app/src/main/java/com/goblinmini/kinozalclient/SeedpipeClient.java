package com.goblinmini.kinozalclient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** HTTP client for an already-installed Seedpipe daemon on the same device. */
final class SeedpipeClient {
    private SeedpipeClient() { }

    static JSONObject status(String base, String token) throws Exception {
        return request(base, token, "GET", "/api/v1/status", null, 12000);
    }

    /** Starts the TV's built-in approval flow; no management token is sent. */
    static JSONObject askForAccess(String base) throws Exception {
        JSONObject body = new JSONObject();
        body.put("name", "Кинозал ТВ");
        return request(base, "", "POST", "/api/v1/access/ask", body, 12000);
    }

    /** Polls the TV's approval decision and returns a token when allowed. */
    static JSONObject claimAccess(String base, String secret) throws Exception {
        JSONObject body = new JSONObject();
        body.put("secret", secret);
        return request(base, "", "POST", "/api/v1/access/claim", body, 12000);
    }

    static JSONObject updateTorrent(String base, String token, String infoHash,
                                      String title, String posterUrl) throws Exception {
        JSONObject body = new JSONObject();
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (posterUrl != null && posterUrl.startsWith("http://") || posterUrl != null && posterUrl.startsWith("https://"))
            body.put("poster_url", posterUrl);
        return request(base, token, "PATCH", "/api/v1/torrents/" + infoHash, body, 20000);
    }

    static JSONArray files(String base, String token, String infoHash) throws Exception {
        return new JSONArray(requestText(base, token, "GET",
                "/api/v1/torrents/" + infoHash + "/files", null, 20000));
    }

    static JSONObject play(String base, String token, String magnet, int fileIndex) throws Exception {
        JSONObject body = new JSONObject();
        body.put("link", magnet);
        body.put("wait_seconds", 120);
        body.put("prebuffer_seconds", 0);
        if (fileIndex >= 0) body.put("file", fileIndex);
        return request(base, token, "POST", "/api/v1/play", body, 135000);
    }

    private static JSONObject request(String base, String token, String method,
                                      String path, JSONObject body, int timeout) throws Exception {
        return new JSONObject(requestText(base, token, method, path, body, timeout));
    }

    private static String requestText(String base, String token, String method,
                                      String path, JSONObject body, int timeout) throws Exception {
        if (base == null || !(base.startsWith("http://") || base.startsWith("https://")))
            throw new IllegalArgumentException("Некорректный адрес Seedpipe.");
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(base.replaceAll("/+$", "") + path).openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(timeout);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            if (token != null && !token.trim().isEmpty())
                connection.setRequestProperty("X-Seedpipe-Token", token.trim());
            if (body != null) {
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setFixedLengthStreamingMode(payload.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
            }
            int code = connection.getResponseCode();
            InputStream input = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            StringBuilder result = new StringBuilder();
            if (input != null) try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) result.append(line);
            }
            if (code < 200 || code >= 300) {
                String detail = result.toString();
                throw new java.io.IOException("Seedpipe HTTP " + code
                        + (detail.isEmpty() ? "" : ": " + detail.substring(0, Math.min(240, detail.length()))));
            }
            return result.toString();
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
