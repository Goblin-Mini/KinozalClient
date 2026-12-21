package com.goblinmini.kinozalclient;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Loopback HTTP proxy for WebView. Resolves CONNECT/HTTP destination names via
 * DNS-over-HTTPS, then opens the destination socket directly. No VPN and no
 * device-wide DNS changes. HTTPS payload remains end-to-end encrypted.
 */
final class DnsOverHttpsProxy {
    static final String PREFS = "kinozal_doh";
    static final String KEY_ENDPOINT = "endpoint";
    static final String SYSTEM = "system";
    private final Context context;
    private ServerSocket server;
    private ExecutorService workers;
    private Thread acceptThread;
    private volatile boolean running;
    private volatile int port;

    DnsOverHttpsProxy(Context context) { this.context = context.getApplicationContext(); }

    static String[] providerNames() {
        return new String[]{"Системный DNS", "Cloudflare", "Google", "AdGuard", "Quad9", "Яндекс", "Пользовательский DoH"};
    }
    static String[] providerUrls() {
        return new String[]{SYSTEM, "https://cloudflare-dns.com/dns-query",
                "https://dns.google/dns-query", "https://dns.adguard-dns.com/dns-query",
                "https://dns.quad9.net/dns-query", "https://common.dot.dns.yandex.net/dns-query", ""};
    }
    String endpoint() {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ENDPOINT, SYSTEM);
    }
    void saveEndpoint(String endpoint) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ENDPOINT, endpoint).apply();
    }
    synchronized int start() throws Exception {
        stop();
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        server = ss; port = ss.getLocalPort(); running = true;
        workers = Executors.newCachedThreadPool();
        acceptThread = new Thread(() -> {
            while (running) try {
                Socket client = ss.accept();
                workers.execute(() -> handle(client));
            } catch (Exception e) { if (running) android.util.Log.w("KinozalDoH", "accept", e); }
        }, "Kinozal-DoH-proxy");
        acceptThread.setDaemon(true); acceptThread.start();
        return port;
    }
    synchronized void stop() {
        running = false;
        if (server != null) try { server.close(); } catch (Exception ignored) {}
        server = null;
        if (workers != null) workers.shutdownNow();
        workers = null; port = 0;
    }
    int getPort() { return port; }

    private void handle(Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(20000);
            InputStream in = client.getInputStream(); OutputStream out = client.getOutputStream();
            byte[] header = readHeader(in);
            if (header == null) return;
            String[] lines = new String(header, StandardCharsets.ISO_8859_1).split("\\r\\n");
            String[] first = lines[0].split(" ", 3);
            if (first.length < 2) throw new java.io.IOException("Bad proxy request");
            boolean connect = "CONNECT".equalsIgnoreCase(first[0]);
            String authority = connect ? first[1] : absoluteAuthority(first[1], lines);
            HostPort hp = parseAuthority(authority, connect ? 443 : 80);
            InetAddress ip = resolve(hp.host);
            upstream = new Socket();
            upstream.connect(new InetSocketAddress(ip, hp.port), 10000);
            if (connect) {
                out.write("HTTP/1.1 200 Connection Established\\r\\nProxy-Agent: Kinozal-DoH\\r\\n\\r\\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } else {
                java.net.URI uri = java.net.URI.create(first[1]);
                String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                        + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                StringBuilder request = new StringBuilder(first[0]).append(' ').append(path).append(' ').append(first[2]).append("\\r\\n");
                for (int i=1;i<lines.length;i++) {
                    if (lines[i].isEmpty() || lines[i].toLowerCase(java.util.Locale.ROOT).startsWith("proxy-connection:")) continue;
                    request.append(lines[i]).append("\\r\\n");
                }
                request.append("\\r\\n");
                upstream.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
                upstream.getOutputStream().flush();
            }
            tunnel(client, upstream);
        } catch (Exception e) {
            android.util.Log.w("KinozalDoH", "proxy request failed", e);
            try { client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\\r\\nConnection: close\\r\\nContent-Length: 0\\r\\n\\r\\n".getBytes(StandardCharsets.US_ASCII)); } catch (Exception ignored) {}
        } finally { close(client); close(upstream); }
    }
    private static String absoluteAuthority(String target, String[] lines) throws Exception {
        java.net.URI uri = java.net.URI.create(target);
        if (uri.isAbsolute() && uri.getHost()!=null) return uri.getRawAuthority();
        for (String line:lines) if (line.regionMatches(true,0,"Host:",0,5)) return line.substring(5).trim();
        throw new java.io.IOException("Host header missing");
    }
    private static final class HostPort { final String host; final int port; HostPort(String h,int p){host=h;port=p;} }
    private static HostPort parseAuthority(String a,int defaultPort) throws Exception {
        String h=a; int p=defaultPort;
        int colon=a.lastIndexOf(':');
        if (colon>0 && a.indexOf(']')<colon) { h=a.substring(0,colon); p=Integer.parseInt(a.substring(colon+1)); }
        if (h.startsWith("[") && h.endsWith("]")) h=h.substring(1,h.length()-1);
        if (p<1 || p>65535 || h.isEmpty()) throw new java.io.IOException("Invalid host/port");
        return new HostPort(h,p);
    }
    private InetAddress resolve(String host) throws Exception {
        String endpoint=endpoint();
        if (SYSTEM.equals(endpoint)) return InetAddress.getByName(host);
        byte[] q=query(host,1);
        byte[] answer=postDns(endpoint,q);
        List<InetAddress> ips=parseA(answer);
        if (ips.isEmpty()) throw new java.io.IOException("DoH не вернул IPv4 для "+host);
        return ips.get(0);
    }
    private byte[] postDns(String endpoint, byte[] query) throws Exception {
        java.net.URL url=new java.net.URL(endpoint);
        String dnsHost=url.getHost();
        // Bootstrap only the DoH provider; destination hostname resolution is performed by DoH.
        InetAddress bootstrap=InetAddress.getByName(dnsHost);
        try (Socket raw=new Socket()) {
            raw.connect(new InetSocketAddress(bootstrap,443),8000); raw.setSoTimeout(10000);
            SSLSocket ssl=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(raw,dnsHost,443,true);
            ssl.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(dnsHost,ssl.getSession()))
                throw new javax.net.ssl.SSLPeerUnverifiedException("DoH TLS hostname mismatch");
            OutputStream out=ssl.getOutputStream();
            String path=url.getFile().isEmpty()?"/dns-query":url.getFile();
            String headers="POST "+path+" HTTP/1.1\\r\\nHost: "+dnsHost+"\\r\\nAccept: application/dns-message\\r\\nContent-Type: application/dns-message\\r\\nContent-Length: "+query.length+"\\r\\nConnection: close\\r\\n\\r\\n";
            out.write(headers.getBytes(StandardCharsets.US_ASCII)); out.write(query); out.flush();
            ByteArrayOutputStream all=new ByteArrayOutputStream(); byte[] b=new byte[4096]; int n;
            while((n=ssl.getInputStream().read(b))!=-1) all.write(b,0,n);
            ssl.close();
            byte[] response=all.toByteArray(); int split=-1;
            for(int i=0;i+3<response.length;i++) if(response[i]==13&&response[i+1]==10&&response[i+2]==13&&response[i+3]==10){split=i+4;break;}
            if(split<0) throw new java.io.IOException("Invalid DoH HTTP response");
            String h=new String(response,0,split,StandardCharsets.ISO_8859_1);
            if(!h.startsWith("HTTP/1.1 200")&&!h.startsWith("HTTP/2 200")) throw new java.io.IOException("DoH "+h.substring(0,h.indexOf("\\r\\n")));
            byte[] body=java.util.Arrays.copyOfRange(response,split,response.length);
            if(h.toLowerCase(java.util.Locale.ROOT).contains("transfer-encoding: chunked")) throw new java.io.IOException("Chunked DoH response unsupported");
            return body;
        }
    }
    private static byte[] query(String host,int type) throws Exception {
        ByteArrayOutputStream o=new ByteArrayOutputStream(); o.write(new byte[]{0x4b,0x21,1,0,0,1,0,0,0,0,0,0});
        for(String label:host.split("\\.")){byte[] x=label.getBytes(StandardCharsets.US_ASCII); if(x.length==0||x.length>63)throw new java.io.IOException("Invalid DNS label");o.write(x.length);o.write(x);}
        o.write(0);o.write(0);o.write(type);o.write(0);o.write(1);return o.toByteArray();
    }
    private static List<InetAddress> parseA(byte[] b) throws Exception {
        if(b.length<12 || (b[3]&15)!=0) throw new java.io.IOException("DNS response error");
        int qd=u16(b,4),an=u16(b,6),p=12;
        for(int i=0;i<qd;i++){p=skipName(b,p)+4;if(p>b.length)throw new java.io.IOException("DNS question truncated");}
        List<InetAddress> out=new ArrayList<>();
        for(int i=0;i<an&&p<b.length;i++){p=skipName(b,p);if(p+10>b.length)break;int type=u16(b,p),cl=u16(b,p+2),len=u16(b,p+8);p+=10;if(p+len>b.length)break;if(type==1&&cl==1&&len==4)out.add(InetAddress.getByAddress(java.util.Arrays.copyOfRange(b,p,p+4)));p+=len;}
        return out;
    }
    private static int skipName(byte[] b,int p)throws Exception{while(p<b.length){int n=b[p]&255;if((n&192)==192){if(p+1>=b.length)throw new java.io.IOException("DNS pointer");return p+2;}p++;if(n==0)return p;p+=n;}throw new java.io.IOException("DNS name truncated");}
    private static int u16(byte[] b,int p){return ((b[p]&255)<<8)|(b[p+1]&255);}
    private static byte[] readHeader(InputStream in)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();int state=0,c;while((c=in.read())!=-1){o.write(c);if((state==0||state==2)&&c==13)state++;else if((state==1||state==3)&&c==10)state++;else state=c==13?1:0;if(state==4)return o.toByteArray();if(o.size()>65536)throw new java.io.IOException("Headers too large");}return null;}
    private static void tunnel(Socket a,Socket b)throws Exception{
        ExecutorService pair=Executors.newFixedThreadPool(2);
        pair.execute(()->copy(a,b)); pair.execute(()->copy(b,a));
        pair.shutdown();
        try{pair.awaitTermination(10,java.util.concurrent.TimeUnit.MINUTES);}finally{pair.shutdownNow();}
    }
    private static void copy(Socket from,Socket to){try{byte[] b=new byte[16384];int n;while((n=from.getInputStream().read(b))!=-1){to.getOutputStream().write(b,0,n);to.getOutputStream().flush();}}catch(Exception ignored){}finally{try{to.shutdownOutput();}catch(Exception ignored){}}}
    private static void close(Socket s){if(s!=null)try{s.close();}catch(Exception ignored){}}
}
