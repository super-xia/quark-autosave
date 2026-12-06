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
 * Android 10+ 走 MediaStore（免存储权限）；Android 8/9 直接写公共下载目录（需 WRITE_EXTERNAL_STORAGE）。
 */
public class DownloadStore {

    public static final String SUBDIR = "夸克下载";

    /** 在应用私有缓存创建可随机写的临时文件（.part） */
    public static File newTempFile(Context ctx, String name) {
        File dir = new File(ctx.getCacheDir(), "dl");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, safeName(name) + ".part");
    }

    /** 把临时文件发布到 Download/夸克下载/，返回可读路径描述 */
    public static String publish(Context ctx, File temp, String name) throws Exception {
        String safe = safeName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            return publishMediaStore(ctx, temp, safe);
        }
        return publishLegacy(temp, safe);
    }

    private static String publishMediaStore(Context ctx, File temp, String name) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(name));
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR);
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
        return "Download/" + SUBDIR + "/" + name;
    }

    private static String publishLegacy(File temp, String name) throws Exception {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), SUBDIR);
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
