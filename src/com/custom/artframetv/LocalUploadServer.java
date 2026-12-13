package com.custom.artframetv;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LocalUploadServer {
    private static final String TAG = "ArtFrameServer";
    public static final int PORT = 8787;

    public interface ChangeListener {
        void onUserContentChanged(String action, String itemId);
    }

    private static LocalUploadServer instance;
    private final Context appCtx;
    private final File userDir;
    private final File artDir;
    private final File dataFile;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile ServerSocket serverSocket;
    private volatile boolean running = false;
    private volatile ChangeListener listener;

    private static final Pattern YT_ID_PATTERN = Pattern.compile(
            "(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|embed/|shorts/|live/))([A-Za-z0-9_-]{11})"
    );
    private static final Pattern BARE_YT_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private LocalUploadServer(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.userDir = new File(appCtx.getFilesDir(), "artframe_user");
        this.artDir = new File(userDir, "art");
        this.dataFile = new File(userDir, "user_data.json");
        if (!artDir.exists()) artDir.mkdirs();
    }

    public static synchronized LocalUploadServer get(Context ctx) {
        if (instance == null) {
            instance = new LocalUploadServer(ctx);
        }
        return instance;
    }

    public void setListener(ChangeListener l) {
        this.listener = l;
    }

    public synchronized void ensureStarted() {
        if (running) return;
        running = true;
        Thread t = new Thread(new AcceptLoop(this), "ArtFrameHttpAccept");
        t.setDaemon(true);
        t.start();
    }

    public File getArtFile(String name) {
        if (name == null || name.contains("..") || name.contains("/") || name.contains("\\")) {
            return null;
        }
        File f = new File(artDir, name);
        return f.isFile() ? f : null;
    }

    public synchronized String getUserDataJsonString() {
        return loadData().toString();
    }

    public String getUploadBaseUrl() {
        String ip = detectLocalIpv4();
        return "http://" + (ip != null ? ip : "127.0.0.1") + ":" + PORT;
    }

    private static String detectLocalIpv4() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName() != null ? nif.getName().toLowerCase() : "";
                boolean isTunnel = name.startsWith("tun") || name.startsWith("tailscale") || name.startsWith("ppp");
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (host == null) continue;
                        if (!isTunnel && (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172."))) {
                            return host;
                        }
                        if (fallback == null) fallback = host;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "IP detect failed: " + e.getMessage());
        }
        return fallback;
    }

    private synchronized JSONObject loadData() {
        try {
            if (dataFile.isFile()) {
                byte[] b = readFileBytes(dataFile);
                JSONObject o = new JSONObject(new String(b, StandardCharsets.UTF_8));
                if (!o.has("artworks")) o.put("artworks", new JSONArray());
                if (!o.has("scenes")) o.put("scenes", new JSONArray());
                return o;
            }
        } catch (Exception e) {
            Log.w(TAG, "Read user_data failed: " + e.getMessage());
        }
        JSONObject def = new JSONObject();
        try {
            def.put("artworks", new JSONArray());
            def.put("scenes", new JSONArray());
        } catch (Exception ignored) {}
        return def;
    }

    private synchronized void saveData(JSONObject data) throws Exception {
        if (!userDir.exists()) userDir.mkdirs();
        File tmp = new File(userDir, "user_data.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data.toString().getBytes(StandardCharsets.UTF_8));
        }
        tmp.renameTo(dataFile);
    }

    private void notifyTv(String action, String itemId) {
        ChangeListener l = this.listener;
        if (l != null) {
            l.onUserContentChanged(action, itemId);
        }
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] readAssetBytes(Context ctx, String path) throws Exception {
        try (InputStream is = ctx.getAssets().open(path);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static class AcceptLoop implements Runnable {
        private final LocalUploadServer server;

        AcceptLoop(LocalUploadServer server) {
            this.server = server;
        }

        @Override
        public void run() {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(PORT));
                server.serverSocket = ss;
                Log.i(TAG, "HTTP Studio server listening on " + server.getUploadBaseUrl());
                while (server.running) {
                    Socket sock = ss.accept();
                    server.pool.execute(new ClientHandler(server, sock));
                }
            } catch (Exception e) {
                Log.w(TAG, "Server stopped: " + e.getMessage());
                server.running = false;
            }
        }
    }

    private static class ClientHandler implements Runnable {
        private final LocalUploadServer server;
        private final Socket sock;

        ClientHandler(LocalUploadServer server, Socket sock) {
            this.server = server;
            this.sock = sock;
        }

        @Override
        public void run() {
            try {
                sock.setSoTimeout(15000);
                InputStream in = sock.getInputStream();
                OutputStream out = sock.getOutputStream();

                // Read HTTP headers up to \r\n\r\n
                ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
                int prev = -1, cur, stage = 0;
                while (hdrBuf.size() < 32768 && (cur = in.read()) != -1) {
                    hdrBuf.write(cur);
                    if (stage == 0 && cur == '\r') stage = 1;
                    else if (stage == 1 && cur == '\n') stage = 2;
                    else if (stage == 2 && cur == '\r') stage = 3;
                    else if (stage == 3 && cur == '\n') break;
                    else stage = (cur == '\r') ? 1 : 0;
                    prev = cur;
                }
                if (hdrBuf.size() == 0) return;

                String hdrStr = new String(hdrBuf.toByteArray(), StandardCharsets.UTF_8);
                String[] lines = hdrStr.split("\r\n");
                if (lines.length == 0) return;
                String[] reqLine = lines[0].split(" ");
                if (reqLine.length < 2) return;
                String method = reqLine[0].toUpperCase();
                String rawPath = reqLine[1];

                String path = rawPath;
                String query = "";
                int qIdx = rawPath.indexOf('?');
                if (qIdx >= 0) {
                    path = rawPath.substring(0, qIdx);
                    query = rawPath.substring(qIdx + 1);
                }

                int contentLength = 0;
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon > 0) {
                        String k = lines[i].substring(0, colon).trim().toLowerCase();
                        if ("content-length".equals(k)) {
                            try { contentLength = Integer.parseInt(lines[i].substring(colon + 1).trim()); }
                            catch (Exception ignored) {}
                        }
                    }
                }

                byte[] body = new byte[0];
                if (contentLength > 0 && contentLength <= 14 * 1024 * 1024) {
                    body = new byte[contentLength];
                    int read = 0;
                    while (read < contentLength) {
                        int n = in.read(body, read, contentLength - read);
                        if (n <= 0) break;
                        read += n;
                    }
                }

                handleRequest(method, path, parseQuery(query), body, out);
            } catch (Exception e) {
                Log.w(TAG, "Req err: " + e.getMessage());
            } finally {
                try { sock.close(); } catch (Exception ignored) {}
            }
        }

        private void handleRequest(String method, String path, Map<String, String> params, byte[] body, OutputStream out) throws Exception {
            if ("OPTIONS".equals(method)) {
                sendResponse(out, 200, "text/plain", new byte[0]);
                return;
            }
            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                byte[] html = readAssetBytes(server.appCtx, "upload.html");
                sendResponse(out, 200, "text/html; charset=utf-8", html);
                return;
            }
            if ("GET".equals(method) && "/api/data".equals(path)) {
                sendJson(out, 200, server.getUserDataJsonString());
                return;
            }
            if ("GET".equals(method) && path.startsWith("/user/art/")) {
                String fname = path.substring("/user/art/".length());
                File f = server.getArtFile(fname);
                if (f != null) {
                    sendResponse(out, 200, "image/jpeg", readFileBytes(f));
                } else {
                    sendResponse(out, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
                }
                return;
            }
            if ("POST".equals(method) && "/api/upload-art".equals(path)) {
                JSONObject req = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String imgB64 = req.optString("image", "");
                String thumbB64 = req.optString("thumb", "");
                if (imgB64.isEmpty()) {
                    sendJson(out, 400, "{\"error\":\"Empty image\"}");
                    return;
                }
                byte[] imgBytes = Base64.decode(imgB64, Base64.DEFAULT);
                byte[] thumbBytes = thumbB64.isEmpty() ? imgBytes : Base64.decode(thumbB64, Base64.DEFAULT);

                String id = "u_" + System.currentTimeMillis();
                String fileName = id + ".jpg";
                String thumbName = "t_" + id + ".jpg";
                try (FileOutputStream fos = new FileOutputStream(new File(server.artDir, fileName))) {
                    fos.write(imgBytes);
                }
                try (FileOutputStream fos = new FileOutputStream(new File(server.artDir, thumbName))) {
                    fos.write(thumbBytes);
                }

                String title = req.optString("title", "Моё фото").trim();
                if (title.isEmpty()) title = "Моё фото";
                String artist = req.optString("artist", "Мои фото").trim();
                if (artist.isEmpty()) artist = "Мои фото";

                synchronized (server) {
                    JSONObject data = server.loadData();
                    JSONArray arr = data.getJSONArray("artworks");
                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("title", title);
                    item.put("artist", artist);
                    item.put("file", fileName);
                    item.put("thumb", thumbName);
                    // Prepend newest photo first
                    JSONArray next = new JSONArray();
                    next.put(item);
                    for (int i = 0; i < arr.length(); i++) next.put(arr.get(i));
                    data.put("artworks", next);
                    server.saveData(data);
                }
                server.notifyTv("art", id);
                sendJson(out, 200, "{\"ok\":true,\"id\":\"" + id + "\"}");
                return;
            }
            if ("POST".equals(method) && "/api/add-scene".equals(path)) {
                JSONObject req = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String type = req.optString("type", "youtube");
                String rawUrl = req.optString("url", "").trim();
                String name = req.optString("name", "").trim();
                int startSec = Math.max(0, req.optInt("startSec", 0));

                JSONObject item = new JSONObject();
                String id = "cs_" + System.currentTimeMillis();
                item.put("id", id);

                if ("youtube".equals(type)) {
                    String ytId = extractYoutubeId(rawUrl);
                    if (ytId == null) {
                        sendJson(out, 400, "{\"error\":\"Не удалось распознать ссылку YouTube\"}");
                        return;
                    }
                    if (name.isEmpty()) name = "YouTube 4K";
                    item.put("type", "youtube");
                    item.put("name", name);
                    item.put("sub", "YouTube 4K · Моя сцена");
                    item.put("ytId", ytId);
                    item.put("startSec", startSec);
                } else {
                    String cleanUrl = rawUrl;
                    if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
                        cleanUrl = "https://" + cleanUrl;
                    }
                    if (name.isEmpty()) {
                        name = cleanUrl.replaceFirst("^https?://(www\\.)?", "");
                        int slash = name.indexOf('/');
                        if (slash > 0) name = name.substring(0, slash);
                    }
                    item.put("type", "web");
                    item.put("name", name);
                    item.put("sub", "HTML / Ссылка");
                    item.put("url", cleanUrl);
                }

                synchronized (server) {
                    JSONObject data = server.loadData();
                    JSONArray arr = data.getJSONArray("scenes");
                    arr.put(item);
                    data.put("scenes", arr);
                    server.saveData(data);
                }
                server.notifyTv("scene", id);
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("id", id);
                resp.put("name", name);
                sendJson(out, 200, resp.toString());
                return;
            }
            if ("POST".equals(method) && "/api/delete-art".equals(path)) {
                String id = params.get("id");
                synchronized (server) {
                    JSONObject data = server.loadData();
                    JSONArray arr = data.getJSONArray("artworks");
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        if (id != null && id.equals(o.optString("id"))) {
                            File f1 = server.getArtFile(o.optString("file"));
                            File f2 = server.getArtFile(o.optString("thumb"));
                            if (f1 != null) f1.delete();
                            if (f2 != null) f2.delete();
                        } else {
                            next.put(o);
                        }
                    }
                    data.put("artworks", next);
                    server.saveData(data);
                }
                server.notifyTv("refresh", "");
                sendJson(out, 200, "{\"ok\":true}");
                return;
            }
            if ("POST".equals(method) && "/api/delete-scene".equals(path)) {
                String id = params.get("id");
                synchronized (server) {
                    JSONObject data = server.loadData();
                    JSONArray arr = data.getJSONArray("scenes");
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        if (id == null || !id.equals(o.optString("id"))) {
                            next.put(o);
                        }
                    }
                    data.put("scenes", next);
                    server.saveData(data);
                }
                server.notifyTv("refresh", "");
                sendJson(out, 200, "{\"ok\":true}");
                return;
            }
            if ("POST".equals(method) && "/api/select".equals(path)) {
                String kind = params.get("kind");
                String id = params.get("id");
                if (kind != null && id != null) {
                    server.notifyTv(kind, id);
                }
                sendJson(out, 200, "{\"ok\":true}");
                return;
            }
            sendResponse(out, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
        }

        private static String extractYoutubeId(String raw) {
            if (raw == null) return null;
            String s = raw.trim();
            if (BARE_YT_ID.matcher(s).matches()) return s;
            Matcher m = YT_ID_PATTERN.matcher(s);
            return m.find() ? m.group(1) : null;
        }

        private static Map<String, String> parseQuery(String q) {
            Map<String, String> map = new HashMap<>();
            if (q == null || q.isEmpty()) return map;
            for (String part : q.split("&")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    try {
                        String k = URLDecoder.decode(part.substring(0, eq), "UTF-8");
                        String v = URLDecoder.decode(part.substring(eq + 1), "UTF-8");
                        map.put(k, v);
                    } catch (Exception ignored) {}
                }
            }
            return map;
        }

        private static void sendJson(OutputStream out, int code, String json) throws Exception {
            sendResponse(out, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
        }

        private static void sendResponse(OutputStream out, int code, String contentType, byte[] data) throws Exception {
            String status = code == 200 ? "OK" : (code == 400 ? "Bad Request" : "Not Found");
            String hdr = "HTTP/1.1 " + code + " " + status + "\r\n" +
                    "Content-Type: " + contentType + "\r\n" +
                    "Content-Length: " + data.length + "\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            if (data.length > 0) out.write(data);
            out.flush();
        }
    }
}
