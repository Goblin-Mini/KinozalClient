package com.goblinmini.kinozalclient;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.HttpsURLConnection;

/**
 * Small HTTPS client for Afisha provider requests. Provider hostnames are
 * resolved directly through Quad9 (not the Android/system resolver), then
 * connected with TLS hostname verification and SNI.
 */
final class AfishaDnsResolver {
    private static final AtomicInteger IDS = new AtomicInteger(0x4a31);
    private AfishaDnsResolver() { }

    static String get(String host, String pathAndQuery, String headerName, String headerValue,
                       int provider) throws Exception {
        return new String(requestRaw("GET", host, pathAndQuery, null, headerName, headerValue,
                provider == 0, provider == 0 ? 4 : provider), StandardCharsets.UTF_8);
    }

    static String get(String host, String pathAndQuery, String headerName, String headerValue) throws Exception {
        return new String(requestRaw("GET", host, pathAndQuery, null, headerName, headerValue, true, 4), StandardCharsets.UTF_8);
    }

    static byte[] getBytes(String host, String pathAndQuery) throws Exception {
        return requestRaw("GET", host, pathAndQuery, null, null, null, true, 4);
    }

    static byte[] getBytes(String host, String pathAndQuery, int dnsIndex) throws Exception {
        return requestRaw("GET", host, pathAndQuery, null, null, null, false, dnsIndex);
    }

    static String post(String host, String path, String jsonBody) throws Exception {
        return new String(requestRaw("POST", host, path, jsonBody, null, null, true, 4), StandardCharsets.UTF_8);
    }

    private static byte[] requestRaw(String method, String host, String path, String body,
                                     String headerName, String headerValue,
                                     boolean forceQuad9, int dnsIndex) throws Exception {
        List<InetAddress> addresses = resolve(host, forceQuad9, dnsIndex);
        Exception last = null;
        for (InetAddress address : addresses) {
            try {
                return https(address, host, method, path, body, headerName, headerValue);
            } catch (Exception e) { last = e; }
        }
        if (last != null) throw last;
        throw new java.io.IOException("Quad9 не вернул адрес для " + host);
    }

    static List<InetAddress> resolveForDiagnostics(String host, int provider) throws Exception {
        return resolve(host, false, provider);
    }

    private static List<InetAddress> resolve(String host, boolean forceQuad9, int dnsIndex) throws Exception {
        // Explicit provider selection must not silently defer to Android Private DNS:
        // the device resolver may be the source of the failure we are trying to bypass.
        if (!forceQuad9 && dnsIndex == 0) {
            List<InetAddress> system = new ArrayList<>();
            java.util.Collections.addAll(system, InetAddress.getAllByName(host));
            if (system.isEmpty()) throw new java.io.IOException("Системный DNS не вернул адрес для " + host);
            return system;
        }
        int provider = forceQuad9 ? 4 : dnsIndex;
        String[] servers;
        if (provider == 1) servers = new String[]{"8.8.8.8", "8.8.4.4"};
        else if (provider == 2) servers = new String[]{"1.1.1.1", "1.0.0.1"};
        else if (provider == 3) servers = new String[]{"77.88.8.8", "77.88.8.1"};
        else servers = new String[]{"9.9.9.9", "149.112.112.112"};
        return resolveWithServers(host, servers, provider);
    }

    private static List<InetAddress> resolveWithServers(String host, String[] servers, int provider) throws Exception {
        byte[] query = makeQuery(host);
        // DNS-over-HTTPS first: encrypted TCP/443 works on networks where UDP/53
        // is filtered and does not use the device's configured Private DNS resolver.
        Exception dohFailure = null;
        try {
            return parseAddresses(resolveOverHttps(query, provider));
        } catch (Exception e) {
            dohFailure = e;
        }
        // UDP fallback is retained for networks that block the selected DoH host.
        Exception last = null;
        for (String server : servers) {
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setSoTimeout(2500);
                DatagramPacket request = new DatagramPacket(query, query.length,
                        InetAddress.getByName(server), 53);
                socket.send(request);
                byte[] response = new byte[4096];
                DatagramPacket received = new DatagramPacket(response, response.length);
                socket.receive(received);
                byte[] answer = new byte[received.getLength()];
                System.arraycopy(response, 0, answer, 0, received.getLength());
                return parseAddresses(answer);
            } catch (Exception e) { last = e; }
        }
        if (last != null) dohFailure.addSuppressed(last);
        throw new java.io.IOException("Выбранный DNS недоступен: " + dohFailure.getMessage(), dohFailure);
    }

    private static byte[] resolveOverHttps(byte[] query, int provider) throws Exception {
        final String dohHost;
        final String bootstrapIp;
        if (provider == 1) { dohHost = "dns.google"; bootstrapIp = "8.8.8.8"; }
        else if (provider == 2) { dohHost = "cloudflare-dns.com"; bootstrapIp = "1.1.1.1"; }
        else if (provider == 3) { dohHost = "common.dot.dns.yandex.net"; bootstrapIp = "77.88.8.8"; }
        else { dohHost = "dns.quad9.net"; bootstrapIp = "9.9.9.9"; }
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(InetAddress.getByName(bootstrapIp), 443), 8000);
        raw.setSoTimeout(10000);
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(raw, dohHost, 443, true);
        ssl.setSoTimeout(10000);
        ssl.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(dohHost, ssl.getSession())) {
            ssl.close();
            throw new javax.net.ssl.SSLPeerUnverifiedException("Quad9 DoH TLS hostname verification failed");
        }
        OutputStream out = ssl.getOutputStream();
        String headers = "POST /dns-query HTTP/1.1\r\n"
                + "Host: " + dohHost + "\r\n"
                + "Accept: application/dns-message\r\n"
                + "Content-Type: application/dns-message\r\n"
                + "Content-Length: " + query.length + "\r\n"
                + "Connection: close\r\n"
                + "User-Agent: KinozalTV-Afisha/1.0\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(query);
        out.flush();

        InputStream in = ssl.getInputStream();
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) != -1) response.write(buffer, 0, n);
        ssl.close();
        byte[] rawResponse = response.toByteArray();
        int bodyStart = -1;
        for (int i = 0; i + 3 < rawResponse.length; i++) {
            if (rawResponse[i] == 13 && rawResponse[i + 1] == 10
                    && rawResponse[i + 2] == 13 && rawResponse[i + 3] == 10) {
                bodyStart = i + 4;
                break;
            }
        }
        if (bodyStart < 0) throw new java.io.IOException("Некорректный ответ Quad9 DoH");
        String responseHeaders = new String(rawResponse, 0, bodyStart, StandardCharsets.ISO_8859_1);
        if (!responseHeaders.startsWith("HTTP/1.1 200")
                && !responseHeaders.startsWith("HTTP/1.0 200")) {
            throw new java.io.IOException("Quad9 DoH " + firstLine(responseHeaders));
        }
        byte[] dns = new byte[rawResponse.length - bodyStart];
        System.arraycopy(rawResponse, bodyStart, dns, 0, dns.length);
        return dns;
    }

    private static byte[] makeQuery(String host) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int id = IDS.incrementAndGet() & 0xffff;
        out.write((id >> 8) & 255); out.write(id & 255);
        out.write(1); out.write(0); // recursion desired
        out.write(0); out.write(1); // QDCOUNT
        out.write(0); out.write(0); out.write(0); out.write(0);
        out.write(0); out.write(0); out.write(0); out.write(0);
        for (String label : host.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            if (bytes.length == 0 || bytes.length > 63) throw new IllegalArgumentException("DNS hostname");
            out.write(bytes.length); out.write(bytes);
        }
        out.write(0);
        out.write(0); out.write(1); // A
        out.write(0); out.write(1); // IN
        return out.toByteArray();
    }

    private static List<InetAddress> parseAddresses(byte[] data) throws Exception {
        if (data.length < 12 || (data[3] & 15) != 0) throw new java.io.IOException("Ошибка ответа DNS Quad9");
        int qd = u16(data, 4), an = u16(data, 6), pos = 12;
        for (int i = 0; i < qd; i++) {
            pos = skipName(data, pos);
            pos += 4;
            if (pos > data.length) throw new java.io.IOException("Повреждённый DNS ответ");
        }
        List<InetAddress> result = new ArrayList<>();
        for (int i = 0; i < an && pos < data.length; i++) {
            pos = skipName(data, pos);
            if (pos + 10 > data.length) break;
            int type = u16(data, pos), clazz = u16(data, pos + 2), len = u16(data, pos + 8);
            pos += 10;
            if (pos + len > data.length) break;
            if (type == 1 && clazz == 1 && len == 4) {
                byte[] ip = new byte[4];
                System.arraycopy(data, pos, ip, 0, 4);
                result.add(InetAddress.getByAddress(ip));
            }
            pos += len;
        }
        if (result.isEmpty()) throw new java.io.IOException("Quad9 не вернул IPv4 адрес");
        return result;
    }

    private static int skipName(byte[] data, int pos) throws Exception {
        while (pos < data.length) {
            int len = data[pos] & 255;
            if ((len & 0xc0) == 0xc0) {
                if (pos + 1 >= data.length) throw new java.io.IOException("DNS pointer");
                return pos + 2;
            }
            pos++;
            if (len == 0) return pos;
            pos += len;
        }
        throw new java.io.IOException("DNS name");
    }

    private static int u16(byte[] b, int p) { return ((b[p] & 255) << 8) | (b[p + 1] & 255); }

    private static byte[] https(InetAddress address, String host, String method, String path,
                                String body, String headerName, String headerValue) throws Exception {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(address, 443), 8000);
        raw.setSoTimeout(12000);
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(raw, host, 443, true);
        ssl.setSoTimeout(12000);
        ssl.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
            ssl.close();
            throw new javax.net.ssl.SSLPeerUnverifiedException("TLS hostname verification failed: " + host);
        }
        byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        OutputStream out = ssl.getOutputStream();
        StringBuilder request = new StringBuilder();
        request.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append("\r\n")
                .append("Accept: application/json\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
                .append("User-Agent: KinozalTV-Afisha/1.0\r\n");
        if (headerName != null && headerValue != null)
            request.append(headerName).append(": ").append(headerValue).append("\r\n");
        if (body != null) request.append("Content-Type: application/json; charset=utf-8\r\n")
                .append("Content-Length: ").append(payload.length).append("\r\n");
        request.append("\r\n");
        out.write(request.toString().getBytes(StandardCharsets.US_ASCII));
        if (payload.length > 0) out.write(payload);
        out.flush();

        InputStream in = ssl.getInputStream();
        ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
        int state = 0, value;
        while ((value = in.read()) != -1) {
            headerBytes.write(value);
            if ((state == 0 && value == 13) || (state == 2 && value == 13)) state++;
            else if ((state == 1 && value == 10) || (state == 3 && value == 10)) state++;
            else state = value == 13 ? 1 : 0;
            if (state == 4) break;
            if (headerBytes.size() > 32768) throw new java.io.IOException("HTTP headers too large");
        }
        String headers = new String(headerBytes.toByteArray(), StandardCharsets.ISO_8859_1);
        if (!headers.startsWith("HTTP/1.1 200") && !headers.startsWith("HTTP/1.0 200")) {
            ssl.close();
            throw new java.io.IOException("HTTP " + firstLine(headers));
        }
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) response.write(buffer, 0, n);
        ssl.close();
        byte[] bytes = response.toByteArray();
        if (headers.toLowerCase(java.util.Locale.ROOT).contains("transfer-encoding: chunked"))
            bytes = decodeChunked(bytes);
        return bytes;
    }

    private static String firstLine(String headers) {
        int end = headers.indexOf("\r\n");
        return end < 0 ? "ошибка запроса" : headers.substring(0, end).trim();
    }

    private static byte[] decodeChunked(byte[] input) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < input.length) {
            int lineEnd = pos;
            while (lineEnd + 1 < input.length && !(input[lineEnd] == 13 && input[lineEnd + 1] == 10)) lineEnd++;
            if (lineEnd + 1 >= input.length) break;
            String line = new String(input, pos, lineEnd - pos, StandardCharsets.US_ASCII).trim();
            int semicolon = line.indexOf(';');
            if (semicolon >= 0) line = line.substring(0, semicolon);
            int size = Integer.parseInt(line.trim(), 16);
            pos = lineEnd + 2;
            if (size == 0) break;
            if (pos + size > input.length) throw new java.io.IOException("Truncated chunked response");
            out.write(input, pos, size);
            pos += size + 2;
        }
        return out.toByteArray();
    }
}
