package com.goblinmini.kinozalclient;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Thin REST client for an already running local or remote Seedpipe daemon. */
final class SeedpipeClient {
    private static final String PREFS = "kinozal_settings";
    private static final String DEFAULT_URL = "http://127.0.0.1:7373";

    private SeedpipeClient() { }

    static String configuredBaseUrl(Context context) {
        String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("seedpipe_url", DEFAULT_URL);
        if (value == null || value.trim().isEmpty()) value = DEFAULT_URL;
        value = value.trim().replaceAll("/+$", "");
        if (!value.endsWith("/api/v1")) value += "/api/v1";
        return value;
    }

    static String configuredToken(Context context) {
        String token = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("seedpipe_token", "");
        return token == null ? "" : token.trim();
    }

    static JSONObject addTorrent(Context context, String magnet, String title,
                                 String posterUrl, String descriptionUrl) throws Exception {
        JSONObject body = new JSONObject();
        body.put("link", magnet);
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (isHttpUrl(posterUrl)) body.put("poster_url", posterUrl);
        if (isHttpUrl(descriptionUrl)) body.put("description_url", descriptionUrl);
        // Seedpipe keeps a 503 magnet add running in the background. Re-submit
        // the same magnet to join that job until metadata is ready.
        body.put("wait_seconds", 18);
        String endpoint = configuredBaseUrl(context) + "/torrents";
        String token = configuredToken(context);
        Exception last = null;
        for (int attempt = 0; attempt < 7; attempt++) {
            try {
                return request(endpoint, "POST", token, body);
            } catch (Exception error) {
                last = error;
                String message = error.getMessage() == null ? "" : error.getMessage();
                if (!message.contains("Seedpipe HTTP 503")) throw error;
                if (attempt < 6) {
                    try { Thread.sleep(2500L); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException("Ожидание Seedpipe прервано.", interrupted);
                    }
                }
            }
        }
        throw new java.io.IOException("Seedpipe ещё получает метаданные раздачи. "
                + "Повторите запуск через несколько секунд.", last);
    }

    static void updateTorrent(Context context, String infoHash, String title,
                              String posterUrl, String descriptionUrl) throws Exception {
        JSONObject body = new JSONObject();
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (isHttpUrl(posterUrl)) body.put("poster_url", posterUrl);
        if (isHttpUrl(descriptionUrl)) body.put("description_url", descriptionUrl);
        if (body.length() == 0) return;
        request(configuredBaseUrl(context) + "/torrents/" + infoHash, "PATCH",
                configuredToken(context), body);
    }

    private static boolean isHttpUrl(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        try {
            java.net.URL url = new java.net.URL(value.trim());
            return ("http".equalsIgnoreCase(url.getProtocol())
                    || "https".equalsIgnoreCase(url.getProtocol()))
                    && url.getHost() != null && !url.getHost().isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    static org.json.JSONArray files(Context context, String infoHash) throws Exception {
        String response = requestText(configuredBaseUrl(context) + "/torrents/"
                + infoHash + "/files", "GET", configuredToken(context), null);
        return new org.json.JSONArray(response);
    }

    static JSONObject torrent(Context context, String infoHash) throws Exception {
        return request(configuredBaseUrl(context) + "/torrents/" + infoHash,
                "GET", configuredToken(context), null);
    }

    static JSONObject startPrebuffer(Context context, String infoHash, int fileIndex) throws Exception {
        JSONObject body = new JSONObject();
        body.put("seconds", "auto");
        body.put("new_session", true);
        String url = configuredBaseUrl(context) + "/torrents/" + infoHash
                + "/files/" + fileIndex + "/prebuffer";
        return request(url, "POST", configuredToken(context), body);
    }

    static JSONObject prebufferStatus(Context context, String infoHash,
                                      int fileIndex, long sessionId) throws Exception {
        String url = configuredBaseUrl(context) + "/torrents/" + infoHash
                + "/files/" + fileIndex + "/prebuffer/" + sessionId;
        return request(url, "GET", configuredToken(context), null);
    }

    static void stopPrebuffer(Context context, String infoHash,
                              int fileIndex, long sessionId) throws Exception {
        String url = configuredBaseUrl(context) + "/torrents/" + infoHash
                + "/files/" + fileIndex + "/prebuffer/" + sessionId;
        requestText(url, "DELETE", configuredToken(context), null);
    }

    static String playFile(Context context, String magnet, int fileIndex) throws Exception {
        JSONObject body = new JSONObject();
        body.put("link", magnet);
        body.put("file", fileIndex);
        body.put("wait_seconds", 120);
        JSONObject playback = request(configuredBaseUrl(context).replace("/api/v1", "")
                + "/api/v1/play", "POST", configuredToken(context), body);
        // Use the torrent M3U playlist, not the single-file URL. Seedpipe's
        // playlist lets compatible players advance through the remaining episodes.
        String path = playback.optString("playlist", "");
        if (path.isEmpty()) {
            throw new java.io.IOException(
                    "Seedpipe не вернул плейлист серий. Обновите Seedpipe до версии с поддержкой плейлистов.");
        }
        return new URL(new URL(configuredBaseUrl(context).replace("/api/v1", "") + "/"),
                path).toString();
    }

    static JSONObject status(Context context) throws Exception {
        return request(configuredBaseUrl(context) + "/status", "GET",
                configuredToken(context), null);
    }

    /** Starts Seedpipe's native approval flow without asking the user to copy a token. */
    static JSONObject askForAccess(Context context) throws Exception {
        JSONObject body = new JSONObject();
        body.put("name", "Кинозал ТВ");
        return request(configuredBaseUrl(context) + "/access/ask", "POST", "", body);
    }

    /** Polls the approval request; Seedpipe returns the management token after approval. */
    static JSONObject claimAccess(Context context, String secret) throws Exception {
        JSONObject body = new JSONObject();
        body.put("secret", secret);
        return request(configuredBaseUrl(context) + "/access/claim", "POST", "", body);
    }

    private static JSONObject request(String url, String method, String token,
                                      JSONObject payload) throws Exception {
        String body = requestText(url, method, token, payload);
        return body.isEmpty() ? new JSONObject() : new JSONObject(body);
    }

    private static String requestText(String url, String method, String token,
                                       JSONObject payload) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(100000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            if (token != null && !token.isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (payload != null) {
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            StringBuilder body = new StringBuilder();
            if (stream != null) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) body.append(line);
                }
            }
            if (code < 200 || code >= 300) {
                String detail = body.toString();
                throw new java.io.IOException("Seedpipe HTTP " + code
                        + (detail.isEmpty() ? "" : ": "
                        + detail.substring(0, Math.min(220, detail.length()))));
            }
            return body.toString();
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
