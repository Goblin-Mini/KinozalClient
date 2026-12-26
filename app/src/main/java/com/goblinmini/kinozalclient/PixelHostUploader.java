package com.goblinmini.kinozalclient;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.UUID;

/** Anonymous PixelHost image uploader used for Seedpipe poster URLs. */
final class PixelHostUploader {
    private static final String UPLOAD_URL = "https://www.pixelhost.fun/api/upload";
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    private PixelHostUploader() { }

    static String upload(List<String> candidates, String cookies, String referer) throws Exception {
        if (candidates == null || candidates.isEmpty()) return "";
        for (String candidate : candidates) {
            if (candidate == null || candidate.trim().isEmpty()) continue;
            byte[] image = download(candidate.trim(), cookies, referer);
            if (image == null || image.length == 0) continue;
            String direct = uploadBytes(image, extension(candidate));
            if (!direct.isEmpty()) return direct;
        }
        return "";
    }

    private static byte[] download(String source, String cookies, String referer) throws Exception {
        HttpURLConnection c = null;
        try {
            URL url = new URL(source);
            String protocol = url.getProtocol();
            if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) return null;
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
            if (cookies != null && !cookies.trim().isEmpty()) c.setRequestProperty("Cookie", cookies);
            if (referer != null && !referer.trim().isEmpty()) c.setRequestProperty("Referer", referer);
            int status = c.getResponseCode();
            String type = c.getContentType();
            if (status < 200 || status >= 300 || type == null
                    || !type.toLowerCase(java.util.Locale.ROOT).startsWith("image/")) return null;
            int length = c.getContentLength();
            if (length > MAX_IMAGE_BYTES) return null;
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > MAX_IMAGE_BYTES) return null;
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String uploadBytes(byte[] image, String ext) throws Exception {
        String boundary = "----KinozalPixelHost" + UUID.randomUUID().toString().replace("-", "");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(UPLOAD_URL).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            try (OutputStream out = c.getOutputStream()) {
                write(out, "--" + boundary + "\r\n");
                write(out, "Content-Disposition: form-data; name=\"files\"; filename=\"poster." + ext + "\"\r\n");
                write(out, "Content-Type: image/" + ("jpg".equals(ext) ? "jpeg" : ext) + "\r\n\r\n");
                out.write(image);
                write(out, "\r\n--" + boundary + "--\r\n");
            }
            int status = c.getResponseCode();
            InputStream stream = status >= 200 && status < 300 ? c.getInputStream() : c.getErrorStream();
            StringBuilder body = new StringBuilder();
            if (stream != null) try (InputStream in = stream) {
                byte[] b = new byte[2048]; int n;
                while ((n = in.read(b)) != -1) body.append(new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8));
            }
            if (status < 200 || status >= 300) throw new java.io.IOException("PixelHost HTTP " + status);
            JSONObject json = new JSONObject(body.toString());
            if (!json.optBoolean("success", false)) throw new java.io.IOException("PixelHost rejected upload");
            String direct = json.optString("direct", json.optString("url", ""));
            if (!(direct.startsWith("https://www.pixelhost.fun/") || direct.startsWith("https://pixelhost.fun/")))
                throw new java.io.IOException("PixelHost returned an invalid direct URL");
            return direct;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String extension(String source) {
        try {
            String path = new URL(source).getPath().toLowerCase(java.util.Locale.ROOT);
            if (path.endsWith(".png")) return "png";
            if (path.endsWith(".gif")) return "gif";
            if (path.endsWith(".webp")) return "webp";
            if (path.endsWith(".avif")) return "avif";
        } catch (Exception ignored) { }
        return "jpg";
    }

    private static void write(OutputStream out, String value) throws Exception {
        out.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
