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

    static String createPlaylistUrl(Context context, String magnet, String title,
                                    String posterUrl) throws Exception {
        String api = configuredBaseUrl(context);
        String token = configuredToken(context);

        JSONObject add = new JSONObject();
        add.put("link", magnet);
        add.put("title", title == null ? "" : title);
        if (posterUrl != null && posterUrl.startsWith("http")) {
            add.put("poster_url", posterUrl);
        }
        add.put("wait_seconds", 90);
        JSONObject torrent = request(api + "/torrents", "POST", token, add);
        String hash = torrent.optString("info_hash", "");
        if (hash.isEmpty()) throw new java.io.IOException(
                "Seedpipe не вернул info_hash добавленной раздачи.");

        JSONObject playback = request(api + "/torrents/" + hash + "/playback",
                "POST", token, new JSONObject());
        String path = playback.optString("path", "");
        if (path.isEmpty()) throw new java.io.IOException(
                "Seedpipe не вернул ссылку воспроизведения.");
        URL base = new URL(api);
        URL resolved = new URL(base.getProtocol(), base.getHost(), base.getPort(),
                path.startsWith("/") ? path : "/" + path);
        return resolved.toString();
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
            return body.length() == 0 ? new JSONObject() : new JSONObject(body.toString());
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
