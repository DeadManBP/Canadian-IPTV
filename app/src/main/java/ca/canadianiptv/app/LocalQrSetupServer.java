package ca.canadianiptv.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class LocalQrSetupServer {

    interface Listener {
        void onPlaylistSubmitted(PlaylistStore.PlaylistSource source);
        String onExportBackupJson();
        boolean onRestoreBackupJson(String json);
    }

    private final Listener listener;
    private final String sessionPath = "/" + UUID.randomUUID().toString().substring(0, 8);
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private int boundPort = -1;

    LocalQrSetupServer(Listener listener) {
        this.listener = listener;
    }

    String start() throws Exception {
        serverSocket = new ServerSocket(0);
        boundPort = serverSocket.getLocalPort();
        running = true;
        acceptThread = new Thread(() -> {
            while (running && serverSocket != null && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    handleClient(client);
                } catch (Exception ignored) {
                }
            }
        }, "LocalQrSetupServer");
        acceptThread.setDaemon(true);
        acceptThread.start();
        String ip = findLanIp();
        if (ip == null) ip = "127.0.0.1";
        return "http://" + ip + ":" + boundPort + sessionPath + "/";
    }

    void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) { }
        serverSocket = null;
    }

    static Bitmap generateQrBitmap(String content, int sizePx) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            for (int y = 0; y < sizePx; y++) {
                for (int x = 0; x < sizePx; x++) {
                    bmp.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    static String findLanIp() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String ifaceName = nif.getName().toLowerCase();
                boolean preferredIface = ifaceName.startsWith("wlan") || ifaceName.startsWith("eth") || ifaceName.startsWith("en");
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (addr.isSiteLocalAddress() && preferredIface) return host;
                        if (addr.isSiteLocalAddress() && fallback == null) fallback = host;
                        else if (fallback == null) fallback = host;
                    }
                }
            }
        } catch (Exception ignored) { }
        return fallback;
    }

    private void handleClient(Socket client) {
        Thread worker = new Thread(() -> {
            try (Socket s = client) {
                s.setSoTimeout(10000);
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
                int prev = 0;
                int b;
                boolean headersDone = false;
                while ((b = in.read()) != -1) {
                    headerBuf.write(b);
                    byte[] arr = headerBuf.toByteArray();
                    int n = arr.length;
                    if (n >= 4 && arr[n - 4] == '\r' && arr[n - 3] == '\n' && arr[n - 2] == '\r' && arr[n - 1] == '\n') {
                        headersDone = true;
                        break;
                    }
                    if (n > 32768) break;
                }
                if (!headersDone) return;

                String headerStr = headerBuf.toString("UTF-8");
                String[] lines = headerStr.split("\r\n");
                if (lines.length == 0) return;
                String[] reqLine = lines[0].split(" ");
                if (reqLine.length < 2) return;
                String method = reqLine[0];
                String path = reqLine[1];
                int contentLength = 0;
                for (int i = 1; i < lines.length; i++) {
                    String low = lines[i].toLowerCase();
                    if (low.startsWith("content-length:")) {
                        try { contentLength = Integer.parseInt(lines[i].substring(15).trim()); }
                        catch (Exception ignored) { }
                    }
                }
                byte[] bodyBytes = new byte[Math.min(contentLength, 2 * 1024 * 1024)];
                int readTotal = 0;
                while (readTotal < bodyBytes.length) {
                    int n = in.read(bodyBytes, readTotal, bodyBytes.length - readTotal);
                    if (n <= 0) break;
                    readTotal += n;
                }
                String body = new String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8);

                if (!path.startsWith(sessionPath)) {
                    writeResponse(out, "404 Not Found", "text/plain", "Invalid setup session");
                    return;
                }
                String sub = path.substring(sessionPath.length());

                if ("GET".equalsIgnoreCase(method) && ("/".equals(sub) || sub.isEmpty())) {
                    writeResponse(out, "200 OK", "text/html; charset=utf-8", renderHtmlPage(""));
                } else if ("GET".equalsIgnoreCase(method) && "/backup.json".equals(sub)) {
                    String backup = listener != null ? listener.onExportBackupJson() : "{}";
                    byte[] payload = backup.getBytes(StandardCharsets.UTF_8);
                    String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/json; charset=utf-8\r\n"
                        + "Content-Disposition: attachment; filename=\"canadian-iptv-backup.json\"\r\n"
                        + "Content-Length: " + payload.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                    out.write(headers.getBytes(StandardCharsets.UTF_8));
                    out.write(payload);
                    out.flush();
                } else if ("POST".equalsIgnoreCase(method) && "/add-xtream".equals(sub)) {
                    Map<String, String> form = parseForm(body);
                    PlaylistStore.PlaylistSource src = new PlaylistStore.PlaylistSource();
                    src.id = UUID.randomUUID().toString();
                    src.type = "xtream";
                    src.enabled = true;
                    src.name = nonEmpty(form.get("name"), "Xtream Provider");
                    src.server = PlaylistStore.normalizeServerUrl(form.get("server"));
                    src.user = safe(form.get("user"));
                    src.pass = safe(form.get("pass"));
                    src.outputFormat = "m3u8".equalsIgnoreCase(form.get("format")) ? "m3u8" : "ts";
                    if (src.server.isEmpty() || src.user.isEmpty() || src.pass.isEmpty()) {
                        writeResponse(out, "200 OK", "text/html; charset=utf-8", renderHtmlPage("Please fill server, username, and password."));
                    } else {
                        if (listener != null) listener.onPlaylistSubmitted(src);
                        writeResponse(out, "200 OK", "text/html; charset=utf-8", renderHtmlPage("Xtream playlist \"" + esc(src.name) + "\" sent to your TV!"));
                    }
                } else if ("POST".equalsIgnoreCase(method) && "/add-m3u".equals(sub)) {
                    Map<String, String> form = parseForm(body);
                    PlaylistStore.PlaylistSource src = new PlaylistStore.PlaylistSource();
                    src.id = UUID.randomUUID().toString();
                    src.type = "m3u";
                    src.enabled = true;
                    src.name = nonEmpty(form.get("name"), "M3U Playlist");
                    src.m3uUrl = safe(form.get("url")).trim();
                    src.epgUrl = safe(form.get("epg")).trim();
                    if (src.m3uUrl.isEmpty()) {
                        writeResponse(out, "200 OK", "text/html; charset=utf-8", renderHtmlPage("Please enter a valid M3U playlist URL."));
                    } else {
                        if (listener != null) listener.onPlaylistSubmitted(src);
                        writeResponse(out, "200 OK", "text/html; charset=utf-8", renderHtmlPage("M3U playlist \"" + esc(src.name) + "\" sent to your TV!"));
                    }
                } else if ("POST".equalsIgnoreCase(method) && "/restore".equals(sub)) {
                    Map<String, String> form = parseForm(body);
                    String backupJson = safe(form.get("backup_json"));
                    boolean ok = listener != null && listener.onRestoreBackupJson(backupJson);
                    writeResponse(out, "200 OK", "text/html; charset=utf-8",
                        renderHtmlPage(ok ? "Backup restored on your TV!" : "Invalid backup JSON — please check the contents and try again."));
                } else {
                    writeResponse(out, "404 Not Found", "text/plain", "Not found");
                }
            } catch (Exception ignored) { }
        });
        worker.setDaemon(true);
        worker.start();
    }

    private void writeResponse(OutputStream out, String status, String contentType, String body) throws Exception {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Content-Length: " + payload.length + "\r\n"
            + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(payload);
        out.flush();
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> map = new HashMap<>();
        if (body == null || body.isEmpty()) return map;
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                map.put(k, v);
            } catch (Exception ignored) { }
        }
        return map;
    }

    private static String safe(String v) { return v == null ? "" : v; }
    private static String nonEmpty(String v, String fallback) {
        return (v == null || v.trim().isEmpty()) ? fallback : v.trim();
    }
    private static String esc(String s) {
        return safe(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private String renderHtmlPage(String notice) {
        String banner = notice.isEmpty() ? "" : "<div class='notice'>" + esc(notice) + "</div>";
        return "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<title>Canadian IPTV Setup</title><style>"
            + "body{margin:0;padding:18px;font-family:system-ui,-apple-system,sans-serif;background:#0a0c10;color:#f5f7fa;}"
            + ".wrap{max-width:520px;margin:0 auto;}"
            + ".brand{font-size:20px;font-weight:800;letter-spacing:.04em;margin-bottom:14px;}.brand span{color:#dc303a;}"
            + ".card{background:#181d26;border:1px solid #222934;border-radius:12px;padding:16px;margin-bottom:16px;}"
            + "h2{margin:0 0 10px 0;font-size:15px;text-transform:uppercase;letter-spacing:.08em;color:#f5f7fa;}"
            + "label{display:block;font-size:12px;color:#9da7b5;margin:10px 0 4px;}"
            + "input,select,textarea{width:100%;box-sizing:border-box;padding:11px;border-radius:8px;border:1px solid #2d3646;background:#0f1218;color:#f5f7fa;font-size:15px;}"
            + "button,.btn{display:inline-block;margin-top:14px;padding:11px 18px;border-radius:8px;border:none;background:#dc303a;color:#fff;font-weight:700;font-size:14px;text-decoration:none;cursor:pointer;}"
            + ".btn-sec{background:#232a35;border:1px solid #343d4e;}"
            + ".notice{background:#48161c;border:1px solid #dc303a;padding:12px;border-radius:8px;margin-bottom:14px;font-weight:600;}"
            + "</style></head><body><div class='wrap'>"
            + "<div class='brand'>CANADIAN <span>IPTV</span> — Phone Setup</div>"
            + banner
            + "<div class='card'><h2>Add Xtream Codes Playlist</h2>"
            + "<form method='post' action='" + sessionPath + "/add-xtream'>"
            + "<label>Playlist Name</label><input name='name' placeholder='My Provider'>"
            + "<label>Server URL</label><input name='server' placeholder='http://provider.com:8080' required>"
            + "<label>Username</label><input name='user' required>"
            + "<label>Password</label><input name='pass' type='password' required>"
            + "<label>Live Stream Format</label><select name='format'><option value='ts'>MPEG-TS (.ts)</option><option value='m3u8'>HLS (.m3u8)</option></select>"
            + "<button type='submit'>Send Xtream to TV</button></form></div>"
            + "<div class='card'><h2>Add M3U Playlist</h2>"
            + "<form method='post' action='" + sessionPath + "/add-m3u'>"
            + "<label>Playlist Name</label><input name='name' placeholder='My M3U Channels'>"
            + "<label>M3U / M3U8 URL</label><input name='url' placeholder='https://example.com/playlist.m3u' required>"
            + "<label>Optional XMLTV EPG URL</label><input name='epg' placeholder='https://example.com/epg.xml'>"
            + "<button type='submit'>Send M3U to TV</button></form></div>"
            + "<div class='card'><h2>Backup &amp; Restore</h2>"
            + "<a class='btn btn-sec' href='" + sessionPath + "/backup.json'>Download TV Backup (.json)</a>"
            + "<form method='post' action='" + sessionPath + "/restore'>"
            + "<label>Restore Backup JSON</label><textarea id='bj' name='backup_json' rows='4' placeholder='Paste backup JSON or load file below...'></textarea>"
            + "<input type='file' accept='.json,application/json' style='margin-top:8px' onchange=\"var f=this.files[0];if(f){var r=new FileReader();r.onload=function(e){document.getElementById('bj').value=e.target.result;};r.readAsText(f);}\">"
            + "<button type='submit'>Restore Backup to TV</button></form></div>"
            + "</div></body></html>";
    }
}
