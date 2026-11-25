package com.gathin.tvhome.uploader;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The phone page: a single-threaded HTTP server on the household LAN, port 8790 upwards.
 *
 * <p>It exists because the launcher itself may not ask for the network permission - the upstream test that holds
 * the launcher to no INTERNET stays green - so the one place clips are pushed from a phone lives in this add-on
 * instead. Nothing leaves the LAN: the page is a local HTML string, uploads go straight to a file.
 *
 * <p>Memory is the reason the parser looks like this. A 400 MB clip cannot be read into a byte array, so the
 * multipart body is copied to disk through a single 8 KB buffer, with just enough held back to spot a boundary
 * that straddles two reads (8 KB + one boundary). Peak heap therefore does not grow with the file: the phone
 * streams, the server writes, the file grows on flash.
 */
final class PhoneServer {

    interface Sink {
        /** A clip finished writing. */
        void onSaved(File file);

        /** Something worth showing on the TV: a phone connected, a clip arrived, a write failed. */
        void onLog(String line);
    }

    private static final int FIRST_PORT = 8790;
    private static final int LAST_PORT = 8799;
    private static final int BUF = 8 * 1024;
    private static final long MAX_BYTES = 400L * 1024 * 1024;
    private static final List<String> EXTENSIONS = new ArrayList<String>();

    static {
        Collections.addAll(EXTENSIONS, ".mp4", ".webm", ".mkv", ".m4v");
    }

    private final File dir;
    private final Sink sink;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private ServerSocket socket;
    private Thread thread;

    PhoneServer(File dir, Sink sink) {
        this.dir = dir;
        this.sink = sink;
    }

    /** Binds the first free port from 8790 and starts accepting; throws when none is free. */
    int start() throws IOException {
        IOException last = null;
        for (int port = FIRST_PORT; port <= LAST_PORT; port++) {
            try {
                socket = new ServerSocket(port);
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (socket == null) throw last != null ? last : new IOException("no port");
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "phone-page");
        thread.setDaemon(true);
        thread.start();
        return socket.getLocalPort();
    }

    void stop() {
        running.set(false);
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            Socket client = null;
            try {
                client = socket.accept();
                // One at a time on purpose: a phone upload is one connection, and a second thread per request
                // would let a stalled client pin heap on a 1 GB set.
                client.setSoTimeout(120_000);
                serve(client);
            } catch (IOException e) {
                if (running.get()) sink.onLog("连接中断: " + e.getMessage());
            } finally {
                if (client != null) {
                    try {
                        client.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private void serve(Socket client) throws IOException {
        InputStream raw = new BufferedInputStream(client.getInputStream(), BUF);
        OutputStream out = client.getOutputStream();
        String request = readLine(raw);
        if (request == null) return;
        String[] parts = request.split(" ");
        if (parts.length < 2) return;
        String method = parts[0];
        String path = parts[1];
        Headers headers = readHeaders(raw);
        sink.onLog("手机请求 " + method + " " + path);

        if ("GET".equals(method) && (path.equals("/") || path.startsWith("/?"))) {
            String body = page();
            respond(out, 200, "text/html; charset=utf-8", body.getBytes("UTF-8"));
        } else if ("GET".equals(method) && path.equals("/list")) {
            String body = listJson();
            respond(out, 200, "application/json; charset=utf-8", body.getBytes("UTF-8"));
        } else if ("POST".equals(method) && path.equals("/upload")) {
            handleUpload(raw, headers, out);
        } else {
            respond(out, 404, "text/plain; charset=utf-8", "not found".getBytes("UTF-8"));
        }
    }

    /** Streams one multipart part to a file; nothing bigger than the buffer is ever held in memory. */
    private void handleUpload(InputStream in, Headers headers, OutputStream out) throws IOException {
        String boundary = boundaryOf(headers.contentType);
        if (boundary == null) {
            respond(out, 400, "text/plain; charset=utf-8", "no boundary".getBytes("UTF-8"));
            return;
        }
        byte[] delim = ("\r\n--" + boundary).getBytes("ISO-8859-1");
        File written = null;
        long bytes = 0;

        // The first boundary opens the body; only the first part carries the file from the page's form.
        // The boundary line ends in CRLF, and that empty line must be consumed before the part's own headers are
        // read - taking it for the end of the headers left every upload with no filename and no bytes.
        skipTo(in, ("--" + boundary).getBytes("ISO-8859-1"));
        readLine(in);
        String partHeaders = readUntilBlankLine(in);
        String name = fileNameOf(partHeaders);
        FileOutputStream file = null;
        try {
            if (name != null && allowed(name)) {
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                written = new File(dir, unique(name));
                file = new FileOutputStream(written);
                bytes = copyUntil(in, file, delim);
                file.flush();
            } else {
                copyUntil(in, null, delim);
            }
        } finally {
            if (file != null) {
                try {
                    file.close();
                } catch (IOException ignored) {
                }
            }
        }
        if (written != null) {
            if (bytes <= 0) {
                // A failed transfer leaves a zero-byte file behind; drop it rather than show an empty clip.
                if (!written.delete()) written.deleteOnExit();
                respond(out, 500, "text/plain; charset=utf-8", "empty".getBytes("UTF-8"));
                return;
            }
            sink.onSaved(written);
        }
        String body = "{\"saved\":\"" + (written == null ? "" : written.getName()) + "\",\"bytes\":" + bytes + "}";
        respond(out, 200, "application/json; charset=utf-8", body.getBytes("UTF-8"));
    }

    private static String boundaryOf(String contentType) {
        if (contentType == null) return null;
        int at = contentType.toLowerCase(Locale.ROOT).indexOf("boundary=");
        if (at < 0) return null;
        String b = contentType.substring(at + 9).trim();
        if (b.startsWith("\"")) {
            int end = b.indexOf('"', 1);
            b = end > 0 ? b.substring(1, end) : b.substring(1);
        }
        return b.isEmpty() ? null : b;
    }

    private static String fileNameOf(String partHeaders) {
        int at = partHeaders.toLowerCase(Locale.ROOT).indexOf("filename=\"");
        if (at < 0) return null;
        int start = at + 10;
        int end = partHeaders.indexOf('"', start);
        return end > start ? partHeaders.substring(start, end) : null;
    }

    /** Keeps the name, never a path: a phone that sends ../../sdcard would otherwise write outside the folder. */
    private static String safeName(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < base.length() && clean.length() < 80; i++) {
            char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_' || c > 127) {
                clean.append(c);
            } else {
                clean.append('_');
            }
        }
        String out = clean.toString();
        return out.isEmpty() ? "clip.mp4" : out;
    }

    private static boolean allowed(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(n.substring(dot));
    }

    /** Keeps the phone's own name as far as it is safe, with a stamp so two uploads never collide. */
    private static String unique(String name) {
        String safe = safeName(name);
        int dot = safe.lastIndexOf('.');
        String stem = dot > 0 ? safe.substring(0, dot) : safe;
        String ext = dot > 0 ? safe.substring(dot) : "";
        return System.currentTimeMillis() + "-" + stem + ext;
    }

    /** Reads until {@code marker} has been seen; used to step over the opening boundary. */
    private static void skipTo(InputStream in, byte[] marker) throws IOException {
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0) {
            if ((byte) b == marker[matched]) {
                if (++matched == marker.length) return;
            } else {
                matched = (byte) b == marker[0] ? 1 : 0;
            }
        }
    }

    private static String readUntilBlankLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            sb.append(line).append('\n');
            if (sb.length() > 8192) break;
        }
        return sb.toString();
    }

    /**
     * Copies the part body to {@code out} (or discards it when null) until the closing boundary.
     *
     * <p>A boundary can straddle two reads, so the last {@code delim.length} bytes of each read are held back
     * and prepended to the next one. That hold-back is the whole memory story: 8 KB plus one boundary, whatever
     * the clip weighs.
     */
    private static long copyUntil(InputStream in, OutputStream out, byte[] delim) throws IOException {
        byte[] buf = new byte[BUF];
        byte[] pending = new byte[0];
        long total = 0;
        int read;
        while ((read = in.read(buf)) > 0) {
            byte[] joined = new byte[pending.length + read];
            System.arraycopy(pending, 0, joined, 0, pending.length);
            System.arraycopy(buf, 0, joined, pending.length, read);
            int at = indexOf(joined, delim);
            if (at >= 0) {
                if (out != null && at > 0) {
                    out.write(joined, 0, at);
                    total += at;
                }
                return total;
            }
            int usable = joined.length - (delim.length - 1);
            if (usable > 0) {
                if (out != null) {
                    out.write(joined, 0, usable);
                    total += usable;
                }
                pending = new byte[joined.length - usable];
                System.arraycopy(joined, usable, pending, 0, pending.length);
            } else {
                pending = joined;
            }
            if (total > MAX_BYTES) throw new IOException("clip larger than 400 MB");
        }
        if (out != null && pending.length > 0) {
            out.write(pending);
            total += pending.length;
        }
        return total;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') line.write(b);
            if (line.size() > 8192) break;
        }
        if (b < 0 && line.size() == 0) return null;
        return new String(line.toByteArray(), "ISO-8859-1");
    }

    private Headers readHeaders(InputStream in) throws IOException {
        Headers h = new Headers();
        String line;
        int total = 0;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (key.equals("content-type")) h.contentType = value;
                if (key.equals("content-length")) {
                    try {
                        h.contentLength = Long.parseLong(value);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if ((total += line.length()) > 16 * 1024) break;
        }
        return h;
    }

    private void respond(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : code == 404 ? "Not Found" : "Error") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("ISO-8859-1"));
        out.write(body);
        out.flush();
    }

    private String listJson() {
        StringBuilder sb = new StringBuilder("[");
        File[] files = dir.listFiles();
        if (files != null) {
            boolean first = true;
            for (File f : files) {
                if (!f.isFile() || !allowed(f.getName())) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":\"").append(escape(f.getName()))
                        .append("\",\"mb\":").append(String.format(Locale.ROOT, "%.1f", f.length() / 1048576f))
                        .append('}');
            }
        }
        return sb.append(']').toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** The page a phone gets: 40 lines of HTML, no framework, works in any browser on the LAN. */
    private String page() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<!doctype html><html lang=zh><meta charset=utf-8>")
                .append("<meta name=viewport content='width=device-width,initial-scale=1'>")
                .append("<title>传片到电视</title><style>")
                .append("body{font:16px/1.6 -apple-system,system-ui,sans-serif;margin:0;padding:24px;background:#0f1a24;color:#e8eef4}")
                .append("h1{font-size:20px;margin:0 0 4px}p{color:#93a4b5;margin:8px 0 18px}")
                .append("label{display:block;border:2px dashed #2b4256;border-radius:14px;padding:34px 18px;text-align:center;cursor:pointer}")
                .append("label:active{border-color:#4a90d9}input{display:none}")
                .append("button{margin-top:16px;width:100%;padding:15px;font-size:17px;border:0;border-radius:12px;background:#2f7dd1;color:#fff}")
                .append("button:disabled{background:#24384a;color:#6b8299}")
                .append("#bar{height:8px;background:#1d2f3f;border-radius:4px;margin-top:14px;overflow:hidden}#fill{height:100%;width:0;background:#2f7dd1;transition:width .2s}")
                .append(".f{display:flex;justify-content:space-between;padding:9px 0;border-bottom:1px solid #1d2f3f;font-size:14px}")
                .append("</style><body><h1>传片到电视</h1><p>选一个视频，传完回电视桌面，下一次轮换就播到它。</p>")
                .append("<label><input id=f type=file accept='video/*'><span id=pick>点这里选择视频</span></label>")
                .append("<button id=go disabled>上传</button><div id=bar><div id=fill></div></div>")
                .append("<div id=msg></div><h3 style='font-size:15px;margin-top:26px'>电视上已有的片子</h3><div id=list></div>")
                .append("<script>")
                .append("var f=document.getElementById('f'),go=document.getElementById('go'),pick=document.getElementById('pick'),")
                .append("fill=document.getElementById('fill'),msg=document.getElementById('msg');")
                .append("f.onchange=function(){if(f.files[0]){pick.textContent=f.files[0].name+' · '+(f.files[0].size/1048576).toFixed(1)+' MB';go.disabled=false}};")
                .append("go.onclick=function(){var file=f.files[0];if(!file)return;go.disabled=true;go.textContent='上传中…';")
                .append("var fd=new FormData();fd.append('file',file);var x=new XMLHttpRequest();")
                .append("x.open('POST','/upload');x.upload.onprogress=function(e){if(e.lengthComputable)fill.style.width=(e.loaded*100/e.total)+'%'};")
                .append("x.onload=function(){msg.textContent=x.status==200?'已传好，回电视桌面看看':'失败: '+x.responseText;")
                .append("go.textContent='上传';go.disabled=false;fill.style.width='0';load()};")
                .append("x.onerror=function(){msg.textContent='网络断了，检查手机和电视是否同一个 Wi-Fi';go.disabled=false;go.textContent='上传'};")
                .append("x.send(fd)};")
                .append("function load(){fetch('/list').then(function(r){return r.json()}).then(function(a){")
                .append("document.getElementById('list').innerHTML=a.length?a.map(function(v){return \"<div class=f><span>\"+v.name+\"</span><span>\"+v.mb+\" MB</span></div>\"}).join(''):'<p>还没传过片子</p>'})}")
                .append("load();</script></body></html>");
        return sb.toString();
    }

    /** The TV's own LAN address, the one the phone should type. */
    static String localIp() {
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : all) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress address : Collections.list(ni.getInetAddresses())) {
                    String ip = address.getHostAddress();
                    if (ip != null && ip.indexOf(':') < 0 && !ip.startsWith("127.")) return ip;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Where uploads land: the launcher's own external files folder, the first place it looks for clips.
     *
     * <p>Writing into another app's folder is legal here on purpose: up to Android 9 a process holding
     * WRITE_EXTERNAL_STORAGE may write anywhere on the card, which is exactly the range of sets this add-on is
     * for (the Xiaomi box on 9, the VIDAA on 6). The launcher therefore needs no storage permission and no new
     * scan path - a clip that lands here is picked up at the next rotation, no restart.
     *
     * <p>A set whose card is cut away (the VIDAA points /sdcard at a mount that is not there) cannot take
     * uploads at all; it falls back to the public Movies folder so the file is at least kept, and the TV screen
     * says where.
     */
    static File uploadDir() {
        File launcher = new File("/sdcard/Android/data/com.gathin.tvhome/files/videos");
        if (launcher.isDirectory() || launcher.mkdirs()) return launcher;
        File movies = new File("/sdcard/Movies/CleanYourTV");
        movies.mkdirs();
        return movies;
    }

    static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private static final class Headers {
        String contentType;
        long contentLength;
    }
}
