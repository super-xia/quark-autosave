package com.quarksave.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 游客态分享解析 + 直链 + 多线程分片下载（夸克 / UC 共用）。
 *
 * 移植自 Chaquopy 版本 quark_guest.py / uc_guest.py / dl_engine.py：
 *   1. share_token  用分享 ID + 提取码换 stoken（游客身份，不需要账号/cookie）
 *   2. detail       用 stoken 遍历目录，拿 fid / share_fid_token
 *   3. 直链         夸克走 rich_text/preview，UC 走 file/download?fr=wechat
 *   4. 下载         多线程 HTTP Range 分片，自动降级单线程
 */
public class GuestDownloader {

    public interface Log { void onLog(String line); }
    public interface Progress {
        void onProgress(long done, long total);
        boolean isCancelled();
        boolean isPaused();
    }

    public static class ShareFile {
        public String platform;   // quark / uc
        public String pwdId;
        public String stoken;
        public String fid;
        public String fidToken;
        public String name;
        public String path;
        public long size;
        public boolean video;
        @Override public String toString() { return name; }
    }

    public static class DirectUrl {
        public String url;
        public Map<String, String> headers = new LinkedHashMap<>();
    }

    public static class RangeUnsupported extends Exception {
        public RangeUnsupported() { super("服务端不支持 Range 请求"); }
    }

    public static class PausedException extends Exception {
        public PausedException() { super("已暂停"); }
    }

    // 游客 UA：夸克分享页用 Chrome UA，UC 用官方客户端 UA
    private static final String UA_GUEST =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final String UA_UC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "uc-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";

    private static final String QUARK_BASE = "https://drive-pc.quark.cn/1/clouddrive";
    private static final String QUARK_PREVIEW = "https://drive.quark.cn/1/clouddrive";
    private static final String UC_BASE = "https://pc-api.uc.cn/1/clouddrive";

    private static final Pattern QUARK_RE = Pattern.compile("https?://pan\\.quark\\.cn/s/([0-9a-zA-Z]+)");
    private static final Pattern UC_RE = Pattern.compile("https?://(?:drive|fast)\\.uc\\.cn/s/([0-9a-zA-Z]+)");
    private static final Pattern SHARE_ID_RE = Pattern.compile("/s/([0-9A-Za-z]+)");

    private Log log = line -> { };
    public void setLog(Log l) { this.log = l != null ? l : (line -> { }); }
    private void emit(String s) { try { log.onLog(s); } catch (Exception ignored) { } }

    // ---------------- 链接解析 ----------------

    public static String platformOf(String url) {
        if (url == null) return "";
        if (QUARK_RE.matcher(url).find()) return "quark";
        if (UC_RE.matcher(url).find()) return "uc";
        return "";
    }

    public static String shareId(String url) {
        Matcher m = SHARE_ID_RE.matcher(url == null ? "" : url);
        return m.find() ? m.group(1) : (url == null ? "" : url);
    }

    public static String passcodeOf(String url) {
        if (url == null) return "";
        int i = url.indexOf("pwd=");
        if (i < 0) i = url.indexOf("passcode=");
        if (i < 0) return "";
        int eq = url.indexOf('=', i);
        if (eq < 0) return "";
        String s = url.substring(eq + 1);
        int amp = s.indexOf('&'); if (amp >= 0) s = s.substring(0, amp);
        int hash = s.indexOf('#'); if (hash >= 0) s = s.substring(0, hash);
        return s;
    }

    // ---------------- 解析分享文件列表 ----------------

    public List<ShareFile> listFiles(String shareUrl, String passcode) throws Exception {
        String plat = platformOf(shareUrl);
        if (plat.isEmpty()) throw new Exception("不是夸克 / UC 分享链接");
        String pwdId = shareId(shareUrl);
        String pc = (passcode == null || passcode.isEmpty()) ? passcodeOf(shareUrl) : passcode;
        String stoken = shareToken(plat, pwdId, pc);
        if (stoken.isEmpty()) throw new Exception("获取分享 token 失败（链接失效 / 需要提取码）");
        List<ShareFile> out = new ArrayList<>();
        walk(plat, pwdId, stoken, "0", "", "", out, 0);
        return out;
    }

    private String shareToken(String plat, String pwdId, String passcode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("pwd_id", pwdId);
        body.put("passcode", passcode == null ? "" : passcode);
        String url;
        String ua;
        if ("quark".equals(plat)) {
            url = QUARK_BASE + "/share/sharepage/token?__t=" + System.currentTimeMillis();
            ua = UA_GUEST;
        } else {
            url = UC_BASE + "/share/sharepage/token?pr=UCBrowser&fr=pc";
            ua = UA_UC;
        }
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", ua);
        h.put("Content-Type", "application/json; charset=utf-8");
        h.put("Referer", "quark".equals(plat) ? "https://pan.quark.cn/" : "https://drive.uc.cn");
        JSONObject d = new JSONObject(http("POST", url, body.toString(), h, 15000));
        if (d.optInt("code", -1) != 0) {
            emit("share_token 失败: " + d.optString("message", "code=" + d.optInt("code")));
            return "";
        }
        JSONObject data = d.optJSONObject("data");
        return data == null ? "" : data.optString("stoken", "");
    }

    private void walk(String plat, String pwdId, String stoken, String pdirFid, String pdirToken,
                      String parentPath, List<ShareFile> out, int depth) throws Exception {
        if (depth > 12) return;
        int page = 1;
        while (true) {
            String detailUrl;
            Map<String, String> params = new LinkedHashMap<>();
            if ("quark".equals(plat)) {
                detailUrl = QUARK_BASE + "/share/sharepage/detail";
                params.put("pr", "ucpro");
                params.put("fr", "pc");
                params.put("pwd_id", pwdId);
                params.put("stoken", stoken);
                params.put("pdir_fid", pdirFid);
                params.put("force", "0");
                params.put("_fetch_banner", "0");
                params.put("_fetch_share", "0");
                params.put("_fetch_total", "1");
                params.put("_sort", "file_type:asc,file_name:asc");
                params.put("share_fid_token", pdirToken == null ? "" : pdirToken);
                params.put("_page", String.valueOf(page));
                params.put("_size", "50");
            } else {
                detailUrl = UC_BASE + "/share/sharepage/detail";
                params.put("pr", "UCBrowser");
                params.put("fr", "pc");
                params.put("pwd_id", pwdId);
                params.put("stoken", stoken);
                params.put("pdir_fid", pdirFid);
                params.put("force", "0");
                params.put("_fetch_total", "1");
                params.put("_page", String.valueOf(page));
                params.put("_size", "100");
                params.put("_sort", "file_type:asc,file_name:asc");
                params.put("share_fid_token", pdirToken == null ? "" : pdirToken);
            }
            Map<String, String> h = new LinkedHashMap<>();
            h.put("User-Agent", "quark".equals(plat) ? UA_GUEST : UA_UC);
            h.put("Accept", "application/json, text/plain, */*");
            h.put("Referer", "quark".equals(plat) ? "https://pan.quark.cn/" : "https://drive.uc.cn");
            JSONObject d = new JSONObject(http("GET", detailUrl + "?" + buildQuery(params), null, h, 20000));
            if (d.optInt("code", -1) != 0) return;
            JSONObject data = d.optJSONObject("data");
            if (data == null) return;
            JSONArray items = data.optJSONArray("list");
            if (items == null || items.length() == 0) return;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                boolean isDir = it.optBoolean("dir") || it.optInt("file_type", -1) == 0;
                String fname = it.optString("file_name", "未命名");
                if (isDir) {
                    String dirName = it.optString("file_name", "");
                    String subPath = parentPath.isEmpty() ? dirName : parentPath + "/" + dirName;
                    walk(plat, pwdId, stoken, it.optString("fid", "0"),
                            it.optString("share_fid_token", ""), subPath, out, depth + 1);
                } else {
                    ShareFile f = new ShareFile();
                    f.platform = plat;
                    f.pwdId = pwdId;
                    f.stoken = stoken;
                    f.fid = it.optString("fid", "");
                    f.fidToken = it.optString("share_fid_token", "");
                    f.name = fname;
                    f.path = parentPath.isEmpty() ? fname : parentPath + "/" + fname;
                    f.size = it.optLong("size", 0);
                    f.video = isVideo(plat, it, fname);
                    out.add(f);
                }
            }
            JSONObject meta = data.optJSONObject("metadata");
            if (meta == null) return;
            int size = meta.optInt("_size", "quark".equals(plat) ? 50 : 100);
            int total = meta.optInt("_total", 0);
            if (items.length() < size || (total > 0 && page * size >= total)) return;
            page++;
        }
    }

    private static boolean isVideo(String plat, JSONObject it, String name) {
        String low = name.toLowerCase();
        String[] ext = {".mp4", ".mkv", ".ts", ".iso", ".rmvb", ".avi", ".mov", ".mpeg", ".mpg",
                ".wmv", ".3gp", ".asf", ".m4v", ".flv", ".vob", ".strm", ".tp", ".f4v", ".webm", ".m2ts", ".ogv"};
        for (String e : ext) if (low.endsWith(e)) return true;
        if ("quark".equals(plat)) {
            int c = it.optInt("category", 0);
            return c == 1 || c == 2;
        }
        return "video".equals(it.optString("obj_category", ""));
    }

    // ---------------- 取直链 ----------------

    public DirectUrl directUrl(ShareFile f) {
        try {
            return "quark".equals(f.platform) ? quarkDirect(f) : ucDirect(f);
        } catch (Exception e) {
            emit("取直链失败: " + e.getMessage());
            return null;
        }
    }

    private DirectUrl quarkDirect(ShareFile f) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("fid", f.fid);
        params.put("fid_token", f.fidToken == null ? "" : f.fidToken);
        params.put("fr", "h5");
        params.put("pr", "ucpro");
        params.put("pwd_id", f.pwdId);
        params.put("stoken", f.stoken);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA_GUEST);
        h.put("Accept", "application/json, text/plain, */*");
        h.put("Referer", "https://vt.quark.cn/");
        h.put("Origin", "https://vt.quark.cn");
        h.put("x-clouddrive-st", "null");
        String resp = http("GET", QUARK_PREVIEW + "/share/sharepage/rich_text/preview?" + buildQuery(params), null, h, 20000);
        String t = resp.trim();
        if (t.startsWith("<") || t.startsWith("<!DOCTYPE")) return null; // 返回 HTML = 该通道不可用
        JSONObject d = new JSONObject(resp);
        if (d.optInt("code", -1) != 0) return null;
        JSONObject data = d.optJSONObject("data");
        String url = data == null ? "" : data.optString("download_url", "");
        if (url.isEmpty()) return null;
        DirectUrl du = new DirectUrl();
        du.url = url;
        du.headers.put("User-Agent", UA_GUEST);
        du.headers.put("Accept", "*/*");
        du.headers.put("Accept-Encoding", "identity");
        return du;
    }

    private DirectUrl ucDirect(ShareFile f) throws Exception {
        JSONObject body = new JSONObject();
        JSONArray fids = new JSONArray(); fids.put(f.fid);
        JSONArray toks = new JSONArray(); toks.put(f.fidToken == null ? "" : f.fidToken);
        body.put("fids", fids);
        body.put("fids_token", toks);
        body.put("pwd_id", f.pwdId);
        body.put("stoken", f.stoken);
        body.put("speedup_session", "");
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA_UC);
        h.put("Referer", "https://drive.uc.cn");
        h.put("Accept", "application/json, text/plain, */*");
        String[] queries = {"pr=UCBrowser&fr=wechat", "pr=UCBrowser&fr=pc"};
        for (String q : queries) {
            try {
                JSONObject d = new JSONObject(http("POST", UC_BASE + "/file/download?" + q, body.toString(), h, 20000));
                if (d.optInt("code", -1) != 0) continue;
                Object data = d.opt("data");
                String url = "";
                if (data instanceof JSONArray) {
                    JSONArray arr = (JSONArray) data;
                    if (arr.length() > 0 && arr.optJSONObject(0) != null) {
                        url = arr.optJSONObject(0).optString("download_url", "");
                    }
                } else if (data instanceof JSONObject) {
                    url = ((JSONObject) data).optString("download_url", "");
                }
                if (url.startsWith("http")) {
                    DirectUrl du = new DirectUrl();
                    du.url = url;
                    du.headers.put("User-Agent", UA_UC);
                    du.headers.put("Referer", "https://drive.uc.cn/");
                    du.headers.put("Accept", "*/*");
                    du.headers.put("Accept-Encoding", "identity");
                    return du;
                }
            } catch (Exception ignored) { }
        }
        return null;
    }

    // ---------------- 下载 ----------------

    /** 下载到 dest；size<=0 时自动探测。 */
    public void download(DirectUrl du, File dest, long size, int threads, Progress cb) throws Exception {
        if (size <= 0) size = probeSize(du);
        int th = Math.max(1, Math.min(64, threads));
        if (th > 1 && size >= 2 * 1024 * 1024 && probeRange(du)) {
            try {
                downloadParallel(du, dest, size, th, cb);
                return;
            } catch (RangeUnsupported e) {
                emit("服务端不支持分片，转单线程");
            }
        }
        downloadSingle(du, dest, size, cb);
    }

    private long probeSize(DirectUrl du) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(du.url).openConnection();
        c.setRequestMethod("HEAD");
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        for (Map.Entry<String, String> e : du.headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        long len = c.getContentLengthLong();
        c.disconnect();
        return len;
    }

    private boolean probeRange(DirectUrl du) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(du.url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            for (Map.Entry<String, String> e : du.headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            c.setRequestProperty("Range", "bytes=0-0");
            int code = c.getResponseCode();
            String cr = c.getHeaderField("Content-Range");
            return code == 206 && cr != null && cr.toLowerCase().contains("bytes");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    private void downloadParallel(final DirectUrl du, final File dest, final long size,
                                  int threads, final Progress cb) throws Exception {
        long block = calcBlock(size, threads);
        final List<long[]> blocks = new ArrayList<>();
        for (long a = 0; a < size; a += block) blocks.add(new long[]{a, Math.min(size - 1, a + block - 1)});
        int workers = Math.min(threads, blocks.size());
        if (workers <= 1) throw new RangeUnsupported();

        final File stateFile = new File(dest.getPath() + ".state");
        final AtomicLongArray blockDone = new AtomicLongArray(blocks.size());
        if (stateFile.exists()) {
            try {
                JSONObject st = new JSONObject(readAll(stateFile));
                if (st.optLong("size") == size && st.optLong("block") == block) {
                    JSONArray arr = st.optJSONArray("done");
                    if (arr != null) {
                        for (int i = 0; i < Math.min(arr.length(), blocks.size()); i++) {
                            long len = blocks.get(i)[1] - blocks.get(i)[0] + 1;
                            blockDone.set(i, Math.max(0, Math.min(arr.optLong(i), len)));
                        }
                    }
                }
            } catch (Exception ignored) { }
        }

        try (RandomAccessFile raf = new RandomAccessFile(dest, "rw")) {
            if (raf.length() < size) raf.setLength(size);
        }

        final AtomicLong done = new AtomicLong(0);
        for (int i = 0; i < blocks.size(); i++) done.addAndGet(blockDone.get(i));
        final AtomicBoolean cancel = new AtomicBoolean(false);
        final AtomicBoolean paused = new AtomicBoolean(false);
        final AtomicInteger idx = new AtomicInteger(0);
        final List<HttpURLConnection> active = Collections.synchronizedList(new ArrayList<>());
        final Exception[] err = new Exception[1];

        Thread watcher = new Thread(() -> {
            long lastTime = 0;
            while (!cancel.get() && !paused.get() && err[0] == null) {
                try { Thread.sleep(300); } catch (InterruptedException e) { return; }
                if (cb != null && cb.isCancelled()) {
                    cancel.set(true);
                    closeActive(active);
                    return;
                }
                if (cb != null && cb.isPaused()) {
                    paused.set(true);
                    closeActive(active);
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastTime >= 500) {
                    lastTime = now;
                    if (cb != null) cb.onProgress(done.get(), size);
                }
            }
        }, "dl-watch");
        watcher.setDaemon(true);
        watcher.start();

        List<Thread> ths = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            Thread t = new Thread(() -> {
                try (RandomAccessFile raf = new RandomAccessFile(dest, "rw")) {
                    while (!cancel.get() && !paused.get() && err[0] == null) {
                        int my = idx.getAndIncrement();
                        if (my >= blocks.size()) break;
                        long[] b = blocks.get(my);
                        long blockLen = b[1] - b[0] + 1;
                        long already = blockDone.get(my);
                        if (already >= blockLen) continue;
                        final long[] p = {b[0] + already};
                        final long end = b[1];
                        final int myIdx = my;
                        int attempt = 0;
                        while (p[0] <= end) {
                            if (cancel.get() || paused.get()) return;
                            attempt++;
                            HttpURLConnection c = null;
                            try {
                                c = (HttpURLConnection) new URL(du.url).openConnection();
                                c.setRequestMethod("GET");
                                c.setConnectTimeout(15000);
                                c.setReadTimeout(15000);
                                for (Map.Entry<String, String> e : du.headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                                c.setRequestProperty("Range", "bytes=" + p[0] + "-" + end);
                                int code = c.getResponseCode();
                                if (code == 200 && p[0] > 0) { err[0] = new RangeUnsupported(); return; }
                                if (code != 200 && code != 206) throw new IOException("HTTP " + code);
                                if (code == 200 && end < size - 1) { err[0] = new RangeUnsupported(); return; }
                                active.add(c);
                                try (InputStream is = c.getInputStream()) {
                                    byte[] buf = new byte[65536];
                                    int n;
                                    raf.seek(p[0]);
                                    while ((n = is.read(buf)) > 0) {
                                        if (cancel.get() || paused.get()) return;
                                        raf.write(buf, 0, n);
                                        p[0] += n;
                                        done.addAndGet(n);
                                        blockDone.set(myIdx, p[0] - b[0]);
                                        if (p[0] > end) break;
                                    }
                                }
                                active.remove(c);
                                c.disconnect();
                                if (p[0] > end) break;
                            } catch (Exception e) {
                                if (c != null) {
                                    active.remove(c);
                                    try { c.disconnect(); } catch (Exception ignored) { }
                                }
                                if (cancel.get() || paused.get()) return;
                                if (attempt >= 3) { err[0] = e; return; }
                                try { Thread.sleep(400L * attempt); } catch (InterruptedException ie) { return; }
                            }
                        }
                    }
                } catch (Exception e) {
                    if (err[0] == null) err[0] = e;
                }
            }, "dl-" + i);
            t.start();
            ths.add(t);
        }
        for (Thread t : ths) t.join();
        watcher.interrupt();

        if (paused.get()) {
            saveState(stateFile, size, block, blockDone);
            throw new PausedException();
        }
        if (cancel.get()) {
            stateFile.delete();
            throw new IOException("已取消");
        }
        if (err[0] instanceof RangeUnsupported) throw new RangeUnsupported();
        if (err[0] != null) throw err[0];
        long totalDone = 0;
        for (int i = 0; i < blocks.size(); i++) totalDone += blockDone.get(i);
        if (totalDone != size) throw new IOException("分片下载不完整：" + totalDone + "/" + size);
        stateFile.delete();
        if (cb != null) cb.onProgress(size, size);
    }

    private static void closeActive(List<HttpURLConnection> active) {
        synchronized (active) {
            for (HttpURLConnection c : active) try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static void saveState(File stateFile, long size, long block, AtomicLongArray blockDone) {
        try {
            JSONObject st = new JSONObject();
            st.put("size", size);
            st.put("block", block);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < blockDone.length(); i++) arr.put(blockDone.get(i));
            st.put("done", arr);
            try (FileOutputStream fos = new FileOutputStream(stateFile)) {
                fos.write(st.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }

    private static String readAll(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private void downloadSingle(DirectUrl du, File dest, long size, Progress cb) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(du.url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        for (Map.Entry<String, String> e : du.headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : size;
        long got = 0;
        try (InputStream is = c.getInputStream(); FileOutputStream fos = new FileOutputStream(dest)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) {
                if (cb != null && cb.isCancelled()) throw new IOException("已取消");
                fos.write(buf, 0, n);
                got += n;
                if (cb != null) cb.onProgress(got, total);
            }
        }
        c.disconnect();
    }

    private static long calcBlock(long size, int threads) {
        long b = Math.max(1048576L, Math.min(8388608L, size / Math.max(1, threads * 4)));
        if (size / b < threads * 2) b = Math.max(65536L, size / Math.max(1, threads * 2));
        return Math.min(b, size);
    }

    // ---------------- HTTP 辅助 ----------------

    private String http(String method, String url, String jsonBody,
                        Map<String, String> headers, int readTimeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(readTimeout);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        }
        if (jsonBody != null) {
            c.setDoOutput(true);
            byte[] b = jsonBody.getBytes(StandardCharsets.UTF_8);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.flush();
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
        }
        c.disconnect();
        if (code >= 300) throw new IOException("HTTP " + code + " " + sb);
        return sb.toString();
    }

    private static String buildQuery(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(urlenc(e.getKey())).append('=').append(urlenc(e.getValue()));
        }
        return sb.toString();
    }

    private static String urlenc(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }
}
