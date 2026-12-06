package com.quarksave.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把下载好的临时文件发布到系统 Download/夸克下载/。
 * 保留分享里的目录结构（如 tvbox/KODI/file.apk），避免不同文件夹的同名文件互相覆盖。
 * Android 10+ 走 MediaStore（免存储权限）；Android 8/9 直接写公共下载目录（需 WRITE_EXTERNAL_STORAGE）。
 */
public class DownloadStore {

    public static final String SUBDIR = "夸克下载";

    /** 在应用私有缓存创建可随机写的临时文件（.part），用完整相对路径的 hash 保证同名不冲突 */
    public static File newTempFile(Context ctx, String relPath) {
        File dir = new File(ctx.getCacheDir(), "dl");
        if (!dir.exists()) dir.mkdirs();
        String base = basename(relPath);
        String h = Integer.toHexString((relPath == null ? "" : relPath).hashCode());
        return new File(dir, safeName(base) + "-" + h + ".part");
    }

    /** 把临时文件发布到 Download/夸克下载/<相对路径>，返回可读路径描述 */
    public static String publish(Context ctx, File temp, String relPath) throws Exception {
        String safe = safePath(relPath);
        if (Build.VERSION.SDK_INT >= 29) {
            return publishMediaStore(ctx, temp, safe);
        }
        return publishLegacy(temp, safe);
    }

    private static String publishMediaStore(Context ctx, File temp, String relPath) throws Exception {
        int slash = relPath.lastIndexOf('/');
        String subDir = slash > 0 ? relPath.substring(0, slash) : "";
        String name = slash > 0 ? relPath.substring(slash + 1) : relPath;
        String relativePath = Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR + (subDir.isEmpty() ? "" : "/" + subDir);
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name));
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new Exception("无法创建下载文件");
        try (InputStream is = new FileInputStream(temp);
             OutputStream os = cr.openOutputStream(uri, "w")) {
            if (os == null) throw new Exception("无法打开目标文件");
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, done, null, null);
        return relativePath + "/" + name;
    }

    private static String publishLegacy(File temp, String relPath) throws Exception {
        int slash = relPath.lastIndexOf('/');
        String subDir = slash > 0 ? relPath.substring(0, slash) : "";
        String name = slash > 0 ? relPath.substring(slash + 1) : relPath;
        File baseDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), SUBDIR);
        File dir = subDir.isEmpty() ? baseDir : new File(baseDir, subDir);
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建下载目录");
        File dest = new File(dir, name);
        int i = 1;
        while (dest.exists()) {
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            dest = new File(dir, base + " (" + i + ")" + ext);
            i++;
        }
        try (InputStream is = new FileInputStream(temp);
             OutputStream os = new FileOutputStream(dest)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
        return dest.getAbsolutePath();
    }

    public static String safeName(String name) {
        if (name == null || name.trim().isEmpty()) name = "file";
        String s = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (s.isEmpty()) s = "file";
        if (s.length() > 180) s = s.substring(0, 180);
        return s;
    }

    /** 保留 "/" 分层，逐段清理非法字符 */
    public static String safePath(String relPath) {
        if (relPath == null || relPath.trim().isEmpty()) return "file";
        StringBuilder sb = new StringBuilder();
        for (String part : relPath.split("/")) {
            String s = safeName(part);
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(s);
        }
        return sb.length() == 0 ? "file" : sb.toString();
    }

    private static String basename(String p) {
        if (p == null || p.isEmpty()) return "file";
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    static String mimeOf(String name) {
        String l = name.toLowerCase();
        if (l.endsWith(".mp4") || l.endsWith(".m4v")) return "video/mp4";
        if (l.endsWith(".mkv")) return "video/x-matroska";
        if (l.endsWith(".ts")) return "video/mp2t";
        if (l.endsWith(".avi")) return "video/x-msvideo";
        if (l.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (l.endsWith(".zip")) return "application/zip";
        if (l.endsWith(".rar")) return "application/x-rar-compressed";
        if (l.endsWith(".7z")) return "application/x-7z-compressed";
        if (l.endsWith(".pdf")) return "application/pdf";
        if (l.endsWith(".jpg") || l.endsWith(".jpeg")) return "image/jpeg";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".mp3")) return "audio/mpeg";
        if (l.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }
}
