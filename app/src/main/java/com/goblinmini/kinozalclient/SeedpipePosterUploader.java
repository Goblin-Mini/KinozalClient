package com.goblinmini.kinozalclient;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fetches a Kinozal poster with the user's first-party session, then uploads
 * only the image bytes to Catbox so Seedpipe can fetch a public poster_url.
 * Kinozal cookies and Referer are never sent to the image host.
 */
final class SeedpipePosterUploader {
    private static final String CATBOX_API = "https://catbox.moe/user/api.php";
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;

    private SeedpipePosterUploader() { }

    static String upload(List<String> candidates, String primaryPoster, String referer,
                         String cookies, String userAgent) throws Exception {
        Set<String> urls = new LinkedHashSet<>();
        if (primaryPoster != null && !primaryPoster.trim().isEmpty()) urls.add(primaryPoster.trim());
        if (candidates != null) {
            for (String candidate : candidates) {
                if (candidate != null && !candidate.trim().isEmpty()) urls.add(candidate.trim());
            }
        }
        if (urls.isEmpty()) return "";

        Exception lastError = null;
        for (String candidate : urls) {
            try {
                ImagePayload image = download(candidate, referer, cookies, userAgent);
                String uploaded = uploadToCatbox(image);
                Log.i("SeedpipePoster", "Catbox poster uploaded: mime=" + image.mime
                        + ", bytes=" + image.bytes.length);
                return uploaded;
            } catch (Exception e) {
                lastError = e;
                Log.w("SeedpipePoster", "Poster candidate failed: "
                        + safeHost(candidate) + ", " + e.getClass().getSimpleName()
                        + ": " + e.getMessage());
            }
        }
        if (lastError != null) throw lastError;
        return "";
    }

    private static ImagePayload download(String address, String referer,
                                         String cookies, String userAgent) throws Exception {
        URL url = new URL(address);
        if (!"http".equalsIgnoreCase(url.getProtocol())
                && !"https".equalsIgnoreCase(url.getProtocol()))
            throw new java.io.IOException("Unsupported poster URL scheme");

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(9000);
            connection.setReadTimeout(15000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
            if (userAgent != null && !userAgent.trim().isEmpty())
                connection.setRequestProperty("User-Agent", userAgent);
            if (referer != null && !referer.trim().isEmpty())
                connection.setRequestProperty("Referer", referer);
            if (cookies != null && !cookies.trim().isEmpty())
                connection.setRequestProperty("Cookie", cookies);

            int code = connection.getResponseCode();
            if (code < 200 || code >= 300)
                throw new java.io.IOException("Poster HTTP " + code);
            int declaredLength = connection.getContentLength();
            if (declaredLength > MAX_IMAGE_BYTES)
                throw new java.io.IOException("Poster exceeds 8 MB limit");

            ByteArrayOutputStream bytes = new ByteArrayOutputStream(
                    declaredLength > 0 ? declaredLength : 32768);
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > MAX_IMAGE_BYTES)
                        throw new java.io.IOException("Poster exceeds 8 MB limit");
                    bytes.write(buffer, 0, count);
                }
            }
            byte[] data = bytes.toByteArray();
            String mime = detectMime(data);
            if (mime == null) throw new java.io.IOException("Response is not a supported image");
            return new ImagePayload(data, mime);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String detectMime(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8
                && (b[2] & 0xff) == 0xff) return "image/jpeg";
        if ((b[0] & 0xff) == 0x89 && b[1] == 0x50 && b[2] == 0x4e
                && b[3] == 0x47 && b[4] == 0x0d && b[5] == 0x0a
                && b[6] == 0x1a && b[7] == 0x0a) return "image/png";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P')
            return "image/webp";
        return null;
    }

    private static String uploadToCatbox(ImagePayload image) throws Exception {
        String boundary = "----KinozalSeedpipe" + Long.toHexString(System.nanoTime());
        String filename = image.mime.equals("image/png") ? "kinozal-poster.png"
                : image.mime.equals("image/webp") ? "kinozal-poster.webp" : "kinozal-poster.jpg";
        ByteArrayOutputStream body = new ByteArrayOutputStream(image.bytes.length + 512);
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"reqtype\"\r\n\r\n");
        write(body, "fileupload\r\n");
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"fileToUpload\"; filename=\"" + filename + "\"\r\n");
        write(body, "Content-Type: " + image.mime + "\r\n\r\n");
        body.write(image.bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(CATBOX_API).openConnection();
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(30000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Accept", "text/plain");
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setFixedLengthStreamingMode(body.size());
            try (OutputStream output = connection.getOutputStream()) {
                body.writeTo(output);
                output.flush();
            }
            int code = connection.getResponseCode();
            InputStream response = code >= 200 && code < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            StringBuilder text = new StringBuilder();
            if (response != null) {
                try (InputStream input = response) {
                    byte[] buffer = new byte[1024];
                    int count;
                    while ((count = input.read(buffer)) != -1 && text.length() < 2048)
                        text.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
                }
            }
            String result = text.toString().trim();
            if (code < 200 || code >= 300)
                throw new java.io.IOException("Catbox HTTP " + code + ": " + result);
            if (!result.startsWith("https://files.catbox.moe/"))
                throw new java.io.IOException("Unexpected Catbox response: "
                        + result.substring(0, Math.min(160, result.length())));
            return result;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void write(ByteArrayOutputStream output, String value) throws Exception {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String safeHost(String address) {
        try { return new URL(address).getHost(); }
        catch (Exception ignored) { return "invalid-url"; }
    }

    private static String safe(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n]+", " ");
    }

    private static final class ImagePayload {
        final byte[] bytes;
        final String mime;
        ImagePayload(byte[] bytes, String mime) {
            this.bytes = bytes;
            this.mime = mime;
        }
    }
}
