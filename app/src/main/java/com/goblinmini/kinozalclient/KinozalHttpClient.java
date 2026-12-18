package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Native HTTP session for Kinozal. No WebView, JavaScript or browser cookie jar.
 * Credentials are sent only to the selected HTTPS mirror. Session cookies are
 * encrypted with an Android Keystore AES-GCM key before being persisted.
 */
public final class KinozalHttpClient {
    public static final String DEFAULT_MIRROR = "https://kinozal.me";
    private static final String PREFS = "kinozal_native_session";
    private static final String COOKIE_KEY = "encrypted_cookie_jar";
    private static final String USER_AGENT_KEY = "native_http_user_agent";
    private static final String KEY_ALIAS = "kinozal_session_aes";
    private final Context context;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private String baseUrl;
    private volatile String userAgent;
    private volatile java.net.Proxy networkProxy = java.net.Proxy.NO_PROXY;
    private final CloudflareChallengeController cloudflareChallengeController =
            new CloudflareChallengeController();

    public KinozalHttpClient(Context context, String mirror) {
        this.context = context.getApplicationContext();
        setMirror(mirror);
        userAgent = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(USER_AGENT_KEY, android.webkit.WebSettings.getDefaultUserAgent(this.context));
        restoreCookies();
    }

    public synchronized void setMirror(String mirror) {
        String value = mirror == null ? DEFAULT_MIRROR : mirror.trim();
        if (!value.matches("(?i)^https://[^/]+/?$")) {
            throw new IllegalArgumentException("Зеркало должно быть HTTPS-адресом");
        }
        baseUrl = value.replaceAll("/+$", "");
    }

    public synchronized String getMirror() { return baseUrl; }

    /** Keep native requests on the exact UA used to obtain the browser clearance cookie. */
    public void setUserAgent(String value) {
        if (value == null || value.trim().isEmpty()) return;
        userAgent = value.trim();
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(USER_AGENT_KEY, userAgent).apply();
    }

    public String getUserAgent() { return userAgent; }

    /** Register the UI callback for native HTTP Cloudflare challenges. */
    public void setCloudflareChallengeListener(CloudflareChallengeController.Listener listener) {
        cloudflareChallengeController.setListener(listener);
    }

    public CloudflareChallengeController getCloudflareChallengeController() {
        return cloudflareChallengeController;
    }

    /** Route native HTTP requests through the app-owned local SOCKS5 bridge. */
    public void setProxy(java.net.Proxy proxy) {
        networkProxy = proxy == null ? java.net.Proxy.NO_PROXY : proxy;
    }

    public boolean isAuthenticated() {
        try {
            String html = request(baseUrl + "/browse.php", "GET", null, false);
            return hasAuthenticatedMarker(html);
        } catch (Exception e) {
            return false;
        }
    }

    public void login(String username, String password) throws Exception {
        if (username == null || username.trim().isEmpty() || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Введите логин и пароль");
        }
        // Keep Cloudflare clearance cookies imported from the browser check.
        // Clearing the whole jar here removes cf_clearance and causes HTTP 403.
        String loginUrl = baseUrl + "/login.php?m=5";
        String loginHtml = request(loginUrl, "GET", null, false);
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(loginHtml, loginUrl);
        org.jsoup.nodes.Element form = doc.select("form").stream()
                .filter(f -> !f.select("input[type=password]").isEmpty())
                .findFirst().orElseThrow(() -> new SecurityException("Не найдена форма входа на выбранном зеркале"));
        java.util.LinkedHashMap<String, String> fields = new java.util.LinkedHashMap<>();
        for (org.jsoup.nodes.Element input : form.select("input[name]")) {
            String type = input.attr("type").toLowerCase(java.util.Locale.ROOT);
            if (type.equals("submit") || type.equals("button") || type.equals("file")) continue;
            fields.put(input.attr("name"), input.hasAttr("value") ? input.attr("value") : "");
        }
        org.jsoup.nodes.Element userField = form.select("input[type=text],input[type=email],input:not([type])").stream()
                .filter(e -> !e.attr("name").isEmpty()).findFirst()
                .orElseThrow(() -> new SecurityException("Не найдено поле логина"));
        org.jsoup.nodes.Element passField = form.select("input[type=password][name]").first();
        if (passField == null) throw new SecurityException("Не найдено поле пароля");
        fields.put(userField.attr("name"), username.trim());
        fields.put(passField.attr("name"), password);
        StringBuilder body = new StringBuilder();
        for (java.util.Map.Entry<String, String> entry : fields.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(enc(entry.getKey())).append('=').append(enc(entry.getValue()));
        }
        String action = form.hasAttr("action") ? form.absUrl("action") : loginUrl;
        if (action.isEmpty()) action = loginUrl;
        String response = request(action, "POST", body.toString(), true);
        String probe = request(baseUrl + "/browse.php", "GET", null, false);
        if (!hasAuthenticatedMarker(probe)) {
            // Do not clear the cookie jar here: it also contains Cloudflare
            // clearance cookies and a failed login must not discard them.
            throw new SecurityException("Вход не подтверждён сайтом. Не найден признак onclick=\"return mess_out\"; проверьте логин и пароль.");
        }
        persistCookies();
    }

    private static final String BROWSER_COOKIE_KEY = "encrypted_browser_cookie_header";
    private static final String SAVED_LOGIN_KEY = "encrypted_saved_login";
    private static final String SAVED_PASSWORD_KEY = "encrypted_saved_password";

    /** Save credentials encrypted with the same Android Keystore AES-GCM key. */
    public synchronized void saveCredentials(String username, String password) throws Exception {
        if (username == null || username.trim().isEmpty() || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Логин и пароль не могут быть пустыми");
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String login = Base64.encodeToString(encrypt(username.trim().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        String pass = Base64.encodeToString(encrypt(password.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        prefs.edit().putString(SAVED_LOGIN_KEY, login).putString(SAVED_PASSWORD_KEY, pass).apply();
    }

    /** Persist the WebView cookie header encrypted with Android Keystore AES-GCM. */
    public synchronized void saveBrowserCookies(String cookieHeader) throws Exception {
        if (cookieHeader == null || cookieHeader.trim().isEmpty()) return;
        String encoded = Base64.encodeToString(
                encrypt(cookieHeader.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(BROWSER_COOKIE_KEY, encoded).commit();
    }

    /** Return the encrypted WebView cookie header, or null if no browser session was saved. */
    public synchronized String getSavedBrowserCookies() {
        try {
            String encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(BROWSER_COOKIE_KEY, null);
            if (encoded == null) return null;
            String value = new String(decrypt(Base64.decode(encoded, Base64.NO_WRAP)),
                    StandardCharsets.UTF_8);
            return value.trim().isEmpty() ? null : value;
        } catch (Exception e) {
            return null;
        }
    }

    /** Returns decrypted saved credentials, or null when none were saved. */
    public synchronized String[] getSavedCredentials() {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String login = prefs.getString(SAVED_LOGIN_KEY, null);
            String pass = prefs.getString(SAVED_PASSWORD_KEY, null);
            if (login == null || pass == null) return null;
            String username = new String(decrypt(Base64.decode(login, Base64.NO_WRAP)), StandardCharsets.UTF_8);
            String password = new String(decrypt(Base64.decode(pass, Base64.NO_WRAP)), StandardCharsets.UTF_8);
            if (username.isEmpty() || password.isEmpty()) return null;
            return new String[]{username, password};
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void clearSavedCredentials() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(SAVED_LOGIN_KEY).remove(SAVED_PASSWORD_KEY).apply();
    }

    public synchronized void logout() {
        cookies.getCookieStore().removeAll();
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(COOKIE_KEY).remove(BROWSER_COOKIE_KEY).apply();
    }

    /** Download a protected image or torrent using the same authenticated HTTP cookie jar. */
    public byte[] fetchBytes(String target, String accept) throws Exception {
        return fetchBytes(target, accept, baseUrl + "/");
    }

    /** Download a protected file with the details page as Referer (Kinozal checks hotlink origin). */
    public byte[] fetchBytes(String target, String accept, String referer) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return fetchBytesOnce(target, accept, referer);
            } catch (StaleCloudflareResponseException stale) {
                if (attempt >= 1) throw stale;
            } catch (CloudflareChallengeException challenge) {
                if (attempt >= 2 || !cloudflareChallengeController.awaitClearance(180000L)) throw challenge;
            } catch (Exception failure) {
                // A generic 403/503 is not logout and is not a challenge.
                // Only explicit cf-mitigated: challenge or recognized challenge
                // markup is allowed to start the clearance flow.
                throw failure;
            }
        }
    }

    private byte[] fetchBytesOnce(String target, String accept, String referer) throws Exception {
        String current = target.startsWith("http") ? target : baseUrl + "/" + target.replaceFirst("^/+", "");
        for (int redirect = 0; redirect < 9; redirect++) {
            URL url = new URL(current);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection(networkProxy);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(25000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Accept", accept == null ? "*/*" : accept);
            connection.setRequestProperty("Referer",
                    referer == null || referer.trim().isEmpty() ? baseUrl + "/" : referer);
            URI uri = URI.create(current);
            String cookieHeader = getCookieHeaderForRequest(uri);
            if (cookieHeader != null && !cookieHeader.isEmpty()) {
                connection.setRequestProperty("Cookie", cookieHeader);
            }
            int code = connection.getResponseCode();
            cookies.put(uri, connection.getHeaderFields());
            String cfMitigated = connection.getHeaderField("cf-mitigated");
            String serverHeader = connection.getHeaderField("Server");
            String cfRay = connection.getHeaderField("cf-ray");
            String location = connection.getHeaderField("Location");
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                connection.disconnect();
                if (location == null || redirect == 8) throw new java.io.IOException("Слишком много перенаправлений");
                current = new URL(url, location).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                InputStream error = connection.getErrorStream();
                String errorBody = error == null ? "" : readAll(error, connection.getContentType());
                connection.disconnect();
                if (reportCloudflareChallenge(current, code, cfMitigated, serverHeader, cfRay, errorBody, cookieHeader)) {
                    throw new CloudflareChallengeException(current, code);
                }
                throw new java.io.IOException("HTTP " + code + " при загрузке файла");
            }
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                byte[] payload = out.toByteArray();
                String contentType = connection.getContentType();
                boolean torrentRequest = accept != null
                        && (accept.toLowerCase(java.util.Locale.ROOT).contains("bittorrent")
                            || accept.toLowerCase(java.util.Locale.ROOT).contains("octet-stream"));
                if (contentType != null
                        && contentType.toLowerCase(java.util.Locale.ROOT).contains("text/html")) {
                    String html = new String(payload, StandardCharsets.ISO_8859_1);
                    if (reportCloudflareChallenge(current, code, cfMitigated, serverHeader, cfRay, html, cookieHeader)) {
                        throw new CloudflareChallengeException(current, code);
                    }
                    if (torrentRequest && isLoginPage(html)) {
                        throw new SecurityException("Для скачивания торрент-файла необходимо войти в Kinozal.");
                    }
                }
                return payload;
            } finally {
                connection.disconnect();
            }
        }
        throw new java.io.IOException("Не удалось загрузить файл");
    }

    /** Public catalogue/home GET. Does not require or import a browser login session. */
    public String fetchPublic(String pathOrUrl) throws Exception {
        String mirror = getMirror();
        String target = pathOrUrl.startsWith("http") ? pathOrUrl
                : mirror + "/" + pathOrUrl.replaceFirst("^/+", "");
        String html = request(target, "GET", null, false);
        if (isLoginPage(html)) {
            throw new SecurityException("Это зеркало требует авторизацию для доступа к страницам сайта.");
        }
        return html;
    }

    public String fetch(String pathOrUrl) throws Exception {
        String target = pathOrUrl.startsWith("http") ? pathOrUrl : baseUrl + "/" + pathOrUrl.replaceFirst("^/+", "");
        String html = request(target, "GET", null, false);
        if (isLoginPage(html)) throw new SecurityException("Сессия Kinozal завершилась. Войдите снова.");
        return html;
    }


    /**
     * Fetch a text endpoint using the native authenticated cookie jar.
     * The details page is sent as Referer, matching Kinozal TV's native
     * request flow while avoiding WebView fetch stalls.
     */
    public String fetchTextWithReferer(String target, String referer) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return fetchTextWithRefererOnce(target, referer);
            } catch (StaleCloudflareResponseException stale) {
                if (attempt >= 1) throw stale;
            } catch (CloudflareChallengeException challenge) {
                if (attempt >= 2 || !cloudflareChallengeController.awaitClearance(180000L)) throw challenge;
            } catch (Exception failure) {
                // A generic 403/503 is not logout and is not a challenge.
                // Only explicit cf-mitigated: challenge or recognized challenge
                // markup is allowed to start the clearance flow.
                throw failure;
            }
        }
    }

    private String fetchTextWithRefererOnce(String target, String referer) throws Exception {
        String current = target.startsWith("http") ? target
                : baseUrl + "/" + target.replaceFirst("^/+", "");
        for (int redirect = 0; redirect < 9; redirect++) {
            URL url = new URL(current);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection(networkProxy);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            connection.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Referer",
                    referer == null || referer.trim().isEmpty() ? baseUrl + "/" : referer);
            URI uri = URI.create(current);
            String cookieHeader = getCookieHeaderForRequest(uri);
            if (cookieHeader != null && !cookieHeader.isEmpty()) {
                connection.setRequestProperty("Cookie", cookieHeader);
            }
            int code = connection.getResponseCode();
            cookies.put(uri, connection.getHeaderFields());
            String cfMitigated = connection.getHeaderField("cf-mitigated");
            String serverHeader = connection.getHeaderField("Server");
            String cfRay = connection.getHeaderField("cf-ray");
            String location = connection.getHeaderField("Location");
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                connection.disconnect();
                if (location == null || redirect == 8) {
                    throw new java.io.IOException("Слишком много перенаправлений");
                }
                current = new URL(url, location).toString();
                continue;
            }
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String body = input == null ? "" : readAll(input, connection.getContentType());
            connection.disconnect();
            if (reportCloudflareChallenge(current, code, cfMitigated, serverHeader, cfRay, body, cookieHeader)) {
                throw new CloudflareChallengeException(current, code);
            }
            if (code >= 200 && code < 300 && isLoginPage(body)) {
                throw new SecurityException("Это зеркало требует авторизацию для доступа к страницам сайта.");
            }
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code + ": "
                        + body.replaceAll("\\s+", " ").trim().substring(0,
                        Math.min(160, body.replaceAll("\\s+", " ").trim().length())));
            }
            return body;
        }
        throw new java.io.IOException("Не удалось выполнить запрос к Kinozal");
    }

    /** Submit a site category/filter form while preserving its original fields. */
    public String fetchPost(String url, String body) throws Exception {
        String target = url.startsWith("http") ? url : baseUrl + "/" + url.replaceFirst("^/+", "");
        String html = request(target, "POST", body, true);
        if (isLoginPage(html)) throw new SecurityException("Сессия Kinozal завершилась. Войдите снова.");
        return html;
    }

    private String request(String target, String method, String body, boolean formPost) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return requestOnce(target, method, body, formPost);
            } catch (StaleCloudflareResponseException stale) {
                if (attempt >= 1) throw stale;
            } catch (CloudflareChallengeException challenge) {
                if (attempt >= 2 || !cloudflareChallengeController.awaitClearance(180000L)) throw challenge;
            } catch (Exception failure) {
                // A generic 403/503 is not logout and is not a challenge.
                // Only explicit cf-mitigated: challenge or recognized challenge
                // markup is allowed to start the clearance flow.
                throw failure;
            }
        }
    }

    private String requestOnce(String target, String method, String body, boolean formPost) throws Exception {
        String current = target;
        String currentMethod = method;
        String currentBody = body;
        for (int redirect = 0; redirect < 9; redirect++) {
            URL url = new URL(current);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection(networkProxy);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(currentMethod);
            connection.setRequestProperty("User-Agent", userAgent);
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            connection.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7");
            URI uri = URI.create(current);
            String cookieHeader = getCookieHeaderForRequest(uri);
            if (cookieHeader != null && !cookieHeader.isEmpty()) {
                connection.setRequestProperty("Cookie", cookieHeader);
            }
            if ("POST".equals(currentMethod) && currentBody != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] data = currentBody.getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = connection.getOutputStream()) { out.write(data); }
            }
            int code = connection.getResponseCode();
            cookies.put(uri, connection.getHeaderFields());
            // Persist rotated session/Cloudflare cookies for background workers.
            try { persistCookies(); } catch (Exception ignored) { }
            String location = connection.getHeaderField("Location");
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                connection.disconnect();
                if (location == null || redirect == 8) throw new java.io.IOException("Слишком много перенаправлений");
                current = new URL(url, location).toString();
                if (code == 303 || ((code == 301 || code == 302) && "POST".equals(currentMethod))) {
                    currentMethod = "GET";
                    currentBody = null;
                }
                continue;
            }
            String retryAfterHeader = connection.getHeaderField("Retry-After");
            String cfMitigated = connection.getHeaderField("cf-mitigated");
            String serverHeader = connection.getHeaderField("Server");
            String cfRay = connection.getHeaderField("cf-ray");
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String result = input == null ? "" : readAll(input, connection.getContentType());
            connection.disconnect();
            if (reportCloudflareChallenge(current, code, cfMitigated, serverHeader, cfRay, result, cookieHeader)) {
                throw new CloudflareChallengeException(current, code);
            }
            if (code == 429) {
                String retryAfter = retryAfterHeader;
                String wait = (retryAfter == null || retryAfter.trim().isEmpty())
                        ? "Подожди несколько минут и не повторяй вход подряд."
                        : "Повтори не раньше чем через " + retryAfter.trim() + " сек.";
                throw new java.io.IOException("Kinozal временно ограничил запросы (HTTP 429). " + wait);
            }
            if (code >= 400) {
                org.jsoup.nodes.Document errorDoc = org.jsoup.Jsoup.parse(result == null ? "" : result);
                String errorTitle = errorDoc.title();
                String errorText = errorDoc.text();
                if (errorText.length() > 220) errorText = errorText.substring(0, 220);
                String diagnostic = "";
                if (code == 403) {
                    String lower = (errorTitle + " " + errorText).toLowerCase(java.util.Locale.ROOT);
                    if (lower.contains("cloudflare") || lower.contains("attention required")
                            || lower.contains("checking your browser") || lower.contains("ray id")) {
                        diagnostic = " (страница блокировки Cloudflare)";
                    } else if (lower.contains("access denied") || lower.contains("forbidden")) {
                        diagnostic = " (сервер запретил доступ; проверьте сессию/зеркало)";
                    } else {
                        diagnostic = " (тип ответа: " + (errorTitle.isEmpty() ? "неизвестная страница" : errorTitle) + ")";
                    }
                }
                throw new java.io.IOException("HTTP " + code + diagnostic + " при запросе Kinozal"
                        + (errorText.isEmpty() ? "" : ": " + errorText));
            }
            return result;
        }
        throw new java.io.IOException("Не удалось выполнить запрос к Kinozal");
    }

    /**
     * TrackScout-style response gate for native requests. Do not classify an
     * ordinary 403 as Cloudflare: require Cloudflare's challenge header or
     * its server marker together with known challenge-page content.
     */
    private boolean looksLikeCloudflareFailure(Exception failure) {
        if (failure == null) return false;
        String message = failure.getMessage();
        if (message == null) return false;
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("cloudflare")
                || lower.contains("attention required")
                || lower.contains("checking your browser")
                || lower.contains("just a moment")
                || lower.contains("cf-ray");
    }

    private boolean reportCloudflareChallenge(String url, int statusCode,
            String mitigated, String server, String ray, String body, String sentCookieHeader)
            throws StaleCloudflareResponseException {
        String lower = body == null ? "" : body.toLowerCase(java.util.Locale.ROOT);
        boolean explicitChallenge = "challenge".equalsIgnoreCase(mitigated);
        boolean challengeMarkup = lower.contains("_cf_chl_opt")
                || lower.contains("cf-chl-")
                || lower.contains("challenge-platform")
                || lower.contains("cf-turnstile")
                || lower.contains("cf_chl_")
                || lower.contains("challenge-form")
                || lower.contains("just a moment")
                || lower.contains("checking your browser")
                || lower.contains("verify you are human")
                || lower.contains("performing security verification")
                || lower.contains("enable javascript and cookies");
        boolean cloudflareServer = server != null
                && server.toLowerCase(java.util.Locale.ROOT).contains("cloudflare");
        // cf-mitigated is authoritative. Some mirrors omit the Server header,
        // so known challenge markup must also be sufficient on its own.
        // Do not classify a generic 403/503 or a Kinozal login page as a CF challenge.
        boolean detected = explicitChallenge || (challengeMarkup
                && (cloudflareServer || statusCode == 200 || statusCode == 403 || statusCode == 503));
        if (!detected) return false;

        String sentClearanceForLog = cookieValue(sentCookieHeader, "cf_clearance");
        android.util.Log.w("KinozalCloudflare", "challenge_response at="
                + System.currentTimeMillis() + " url=" + safeHost(url) + safePath(url)
                + " status=" + statusCode + " cf_mitigated="
                + (mitigated == null ? "none" : mitigated)
                + " sent_cf_clearance=" + cookieFingerprint(sentClearanceForLog));

        // A request may have left with an older clearance while another WebView
        // request already completed the challenge. Retry that stale response once
        // with the current browser cookie instead of starting another challenge.
        String currentBrowserCookie = "";
        try {
            String header = android.webkit.CookieManager.getInstance().getCookie(url);
            currentBrowserCookie = cookieValue(header, "cf_clearance");
        } catch (Exception ignored) { }
        String sentClearance = cookieValue(sentCookieHeader, "cf_clearance");
        if (!currentBrowserCookie.isEmpty()
                && !currentBrowserCookie.equals(sentClearance)) {
            android.util.Log.i("KinozalCloudflare", "stale_response_retry host="
                    + safeHost(url) + " sentClearance=" + cookieFingerprint(sentClearance)
                    + " currentClearance=" + cookieFingerprint(currentBrowserCookie));
            throw new StaleCloudflareResponseException(url);
        }

        boolean accepted = cloudflareChallengeController.report(url, statusCode, ray);
        if (!accepted && cloudflareChallengeController.isInPostSuccessGracePeriod()) {
            android.util.Log.i("KinozalCloudflare", "post_clearance_stale_response_retry host="
                    + safeHost(url) + " clearance=" + cookieFingerprint(currentBrowserCookie));
            throw new StaleCloudflareResponseException(url);
        }
        return true;
    }

    private static String cookieValue(String header, String wantedName) {
        if (header == null) return "";
        for (String part : header.split(";")) {
            String item = part.trim();
            int equals = item.indexOf('=');
            if (equals > 0 && wantedName.equalsIgnoreCase(item.substring(0, equals).trim())) {
                return item.substring(equals + 1).trim();
            }
        }
        return "";
    }

    private static String safeHost(String url) {
        try { return URI.create(url).getHost(); } catch (Exception ignored) { return "unknown"; }
    }

    private static String safePath(String url) {
        try {
            String path = URI.create(url).getPath();
            return path == null || path.isEmpty() ? "/" : path;
        } catch (Exception ignored) { return "/"; }
    }

    /** Log only a one-way fingerprint; never write bearer cookie values to logs. */
    private static String cookieFingerprint(String value) {
        if (value == null || value.isEmpty()) return "absent";
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 4; i++) out.append(String.format(java.util.Locale.ROOT, "%02x", digest[i]));
            return out.toString();
        } catch (Exception ignored) { return "present"; }
    }

    private static final class StaleCloudflareResponseException extends java.io.IOException {
        StaleCloudflareResponseException(String url) {
            super("Stale Cloudflare response; retry once with refreshed clearance: " + safeHost(url));
        }
    }

    /** Cloudflare and Kinozal authentication are independent session states. */
    public boolean hasCloudflareClearance() {
        String header = getCookieHeaderForRequest(URI.create(getMirror() + "/"));
        if (header == null) return false;
        for (String pair : header.split(";")) {
            String name = pair.trim();
            int equals = name.indexOf('=');
            if (equals > 0 && "cf_clearance".equalsIgnoreCase(name.substring(0, equals).trim())) {
                return !name.substring(equals + 1).trim().isEmpty();
            }
        }
        return false;
    }

    /** Kinozal's authenticated-page marker; guest pages do not contain this handler. */
    private boolean hasAuthenticatedMarker(String html) {
        if (html == null || html.isEmpty()) return false;
        org.jsoup.nodes.Document document = org.jsoup.Jsoup.parse(html);
        for (org.jsoup.nodes.Element element : document.select("[onclick]")) {
            String handler = element.attr("onclick").replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
            if (handler.contains("returnmess_out")) return true;
        }
        return false;
    }

    private boolean isLoginPage(String html) {
        if (html == null || html.isEmpty()) return false;
        org.jsoup.nodes.Document document = org.jsoup.Jsoup.parse(html);
        // A link to takelogin.php can appear in ordinary page navigation.
        // Only classify a page as a login screen when an actual password form exists.
        org.jsoup.select.Elements passwordForms = document.select("form:has(input[type=password])");
        if (passwordForms.isEmpty()) return false;
        for (org.jsoup.nodes.Element form : passwordForms) {
            String action = form.attr("action").toLowerCase(java.util.Locale.ROOT);
            String text = form.text().toLowerCase(java.util.Locale.ROOT);
            if (action.contains("login") || text.contains("войти") || text.contains("вход")
                    || text.contains("login")) return true;
        }
        return false;
    }

    /**
     * Prefer cookies selected by WebView for the exact request URL. This keeps
     * domain, path, Secure, SameSite and expiry decisions in Chromium instead of
     * flattening browser cookies into java.net.HttpCookie objects. Merge native
     * cookies only when WebView does not currently expose a cookie with that name.
     */
    private String getCookieHeaderForRequest(URI uri) {
        java.util.LinkedHashMap<String, String> merged = new java.util.LinkedHashMap<>();
        try {
            String browserHeader = android.webkit.CookieManager.getInstance().getCookie(uri.toString());
            addCookiePairs(merged, browserHeader, true);
        } catch (Exception ignored) { }
        try {
            List<String> nativeHeaders = cookies.get(uri, new java.util.HashMap<>()).get("Cookie");
            if (nativeHeaders != null) {
                for (String header : nativeHeaders) addCookiePairs(merged, header, false);
            }
        } catch (Exception ignored) { }
        if (merged.isEmpty()) return null;
        StringBuilder result = new StringBuilder();
        for (java.util.Map.Entry<String, String> entry : merged.entrySet()) {
            if (result.length() > 0) result.append("; ");
            result.append(entry.getKey()).append("=").append(entry.getValue());
        }
        return result.toString();
    }

    private static void addCookiePairs(java.util.Map<String, String> target,
            String header, boolean replaceExisting) {
        if (header == null || header.trim().isEmpty()) return;
        for (String part : header.split(";")) {
            String item = part.trim();
            int equals = item.indexOf('=');
            if (equals <= 0) continue;
            String name = item.substring(0, equals).trim();
            String value = item.substring(equals + 1).trim();
            if (name.isEmpty()) continue;
            if (replaceExisting || !target.containsKey(name)) target.put(name, value);
        }
    }

    /** Import cookies created by the browser-based Cloudflare check. */
    public synchronized void importBrowserCookies(String cookieHeader) throws Exception {
        importBrowserCookies(cookieHeader, baseUrl + "/");
    }

    /** Import cookies for the exact challenged host (including dl.kinozal.tv mirrors). */
    public synchronized void importBrowserCookies(String cookieHeader, String cookieUrl) throws Exception {
        if (cookieHeader == null || cookieHeader.trim().isEmpty()) return;
        URI origin = URI.create(cookieUrl == null || cookieUrl.trim().isEmpty()
                ? baseUrl + "/" : cookieUrl);
        String host = origin.getHost();
        if (host == null) return;
        for (String part : cookieHeader.split(";")) {
            String item = part.trim();
            int equals = item.indexOf('=');
            if (equals <= 0) continue;
            String name = item.substring(0, equals).trim();
            String value = item.substring(equals + 1).trim();
            if (name.isEmpty()) continue;
            HttpCookie cookie = new HttpCookie(name, value);
            // CookieManager.getCookie() returns only cookies applicable to this
            // mirror URL. Give them an explicit host scope so java.net.CookieStore
            // reliably sends them on subsequent native HTTPS requests.
            cookie.setDomain(host);
            cookie.setPath("/");
            cookie.setVersion(0);
            if ("https".equalsIgnoreCase(origin.getScheme())) cookie.setSecure(true);
            cookies.getCookieStore().add(origin, cookie);
        }
        persistCookies();
    }

    /** Build a current Cookie header for synchronizing the authenticated native session into WebView. */
    public synchronized String getCookieHeader() {
        StringBuilder value = new StringBuilder();
        for (HttpCookie cookie : cookies.getCookieStore().getCookies()) {
            if (cookie == null || cookie.hasExpired()) continue;
            if (value.length() > 0) value.append("; ");
            value.append(cookie.getName()).append("=").append(cookie.getValue());
        }
        return value.toString();
    }

    private void persistCookies() throws Exception {
        StringBuilder value = new StringBuilder();
        for (HttpCookie cookie : cookies.getCookieStore().getCookies()) {
            value.append(cookie.getName()).append("\t")
                    .append(cookie.getValue()).append("\t")
                    .append(cookie.getDomain() == null ? "" : cookie.getDomain()).append("\t")
                    .append(cookie.getPath() == null ? "/" : cookie.getPath()).append("\t")
                    .append(cookie.getMaxAge()).append("\n");
        }
        byte[] encrypted = encrypt(value.toString().getBytes(StandardCharsets.UTF_8));
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(COOKIE_KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply();
    }

    private void restoreCookies() {
        try {
            String encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(COOKIE_KEY, null);
            if (encoded == null) return;
            String raw = new String(decrypt(Base64.decode(encoded, Base64.NO_WRAP)), StandardCharsets.UTF_8);
            for (String line : raw.split("\n")) {
                String[] p = line.split("\t", -1);
                if (p.length != 5) continue;
                HttpCookie cookie = new HttpCookie(p[0], p[1]);
                if (!p[2].isEmpty()) cookie.setDomain(p[2]);
                cookie.setPath(p[3].isEmpty() ? "/" : p[3]);
                try { cookie.setMaxAge(Long.parseLong(p[4])); } catch (Exception ignored) {}
                cookies.getCookieStore().add(URI.create(baseUrl), cookie);
            }
        } catch (Exception e) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(COOKIE_KEY).apply();
        }
    }

    private byte[] encrypt(byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(plain);
        byte[] result = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, result, 0, iv.length);
        System.arraycopy(encrypted, 0, result, iv.length, encrypted.length);
        return result;
    }

    private byte[] decrypt(byte[] input) throws Exception {
        byte[] iv = java.util.Arrays.copyOfRange(input, 0, 12);
        byte[] data = java.util.Arrays.copyOfRange(input, 12, input.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getKey(), new GCMParameterSpec(128, iv));
        return cipher.doFinal(data);
    }

    private SecretKey getKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return ((SecretKey) store.getKey(KEY_ALIAS, null));
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String readAll(InputStream input, String contentType) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            byte[] bytes = out.toByteArray();
            if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef
                    && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf) {
                return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
            }

            String prefix = new String(bytes, 0, Math.min(bytes.length, 8192), StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher meta = java.util.regex.Pattern
                    .compile("(?i)<meta[^>]+charset\\s*=\\s*['\\\"]?([a-z0-9._-]+)").matcher(prefix);
            String charset = meta.find() ? meta.group(1) : null;

            if (charset == null) {
                java.util.regex.Matcher declared = java.util.regex.Pattern
                        .compile("(?i)charset\\s*=\\s*['\\\"]?([a-z0-9._-]+)")
                        .matcher(contentType == null ? "" : contentType);
                if (declared.find()) charset = declared.group(1);
            }

            // Some Kinozal mirrors send a misleading UTF-8 header while the
            // page body is Windows-1251. Validate UTF-8 strictly before trusting it.
            if (charset == null || charset.equalsIgnoreCase("utf-8")
                    || charset.equalsIgnoreCase("utf8")) {
                try {
                    return StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                } catch (java.nio.charset.CharacterCodingException invalidUtf8) {
                    return new String(bytes, java.nio.charset.Charset.forName("windows-1251"));
                }
            }

            try {
                return new String(bytes, java.nio.charset.Charset.forName(charset));
            } catch (Exception unsupported) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
    }}
