package com.babyroom.panel;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The baby's photo, chosen in the app or on its web page and kept on this device only. An animated picture (GIF or WebP)
 * is kept as it is; a still one is turned upright and made smaller, because a full camera picture is heavy for an old phone.
 */
final class BabyPhoto {
    private BabyPhoto() {}

    static final long MAX_BYTES = 15L * 1024 * 1024;
    /** Longest side: of a still picture after saving, and the limit of an animated one. */
    private static final int STILL = 1024, MOVING = 1600;
    /** The panel asks for this address; the app answers it itself (see MainActivity). */
    static final String PATH = "babyroom-photo";

    /** A message for the user. */
    static final class Bad extends Exception {
        Bad(String msg) { super(msg); }
    }

    static File file(Context c) { return new File(c.getFilesDir(), "baby_photo"); }

    /** 0 = no photo; otherwise a number that changes with every new photo. */
    static long version(Context c) { File f = file(c); return f.length() > 0 ? f.lastModified() : 0; }

    static synchronized void remove(Context c) {
        //noinspection ResultOfMethodCallIgnored
        file(c).delete();
    }

    static Intent openIntent() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
    }

    /** @param len the number of bytes to expect, or -1 = until the end */
    static synchronized void save(Context c, InputStream in, long len) throws Bad, IOException {
        if (len > MAX_BYTES) throw tooBig(c);
        File tmp = new File(c.getFilesDir(), "baby_photo.tmp"), out = new File(c.getFilesDir(), "baby_photo.new");
        try {
            long got = 0;
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[64 * 1024];
                while (len < 0 || got < len) {
                    int r = in.read(buf, 0, len < 0 ? buf.length : (int) Math.min(buf.length, len - got));
                    if (r < 0) break;
                    got += r;
                    if (got > MAX_BYTES) throw tooBig(c);
                    fo.write(buf, 0, r);
                }
            } finally {
                fo.close();
            }
            if (len >= 0 && got < len) throw new Bad(Prefs.tr(c, "انقطع الرفع، حاول مرة أخرى", "The upload was cut off; try again"));

            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(tmp.getPath(), o);
            int side = Math.max(o.outWidth, o.outHeight);
            if (side <= 0) throw notImage(c);
            File ready = tmp;
            if (moving(head(tmp))) {
                if (side > MOVING) throw new Bad(Prefs.tr(c, "أبعاد الصورة المتحركة كبيرة. الحد الأقصى " + MOVING + " نقطة", "The animated picture is too large. At most " + MOVING + " pixels"));
            } else {
                still(c, tmp, out, side);
                ready = out;
            }
            File dest = file(c);
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            if (!ready.renameTo(dest)) throw new Bad(Prefs.tr(c, "تعذّر حفظ الملف", "Could not save the file"));
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            //noinspection ResultOfMethodCallIgnored
            out.delete();
        }
    }

    private static Bad tooBig(Context c) { return new Bad(Prefs.tr(c, "الصورة أكبر من 15 MB", "The picture is larger than 15 MB")); }
    private static Bad notImage(Context c) { return new Bad(Prefs.tr(c, "هذا الملف ليس صورة يعرفها الجهاز", "This file is not a picture this device can read")); }

    /** Upright and at most STILL pixels long. */
    private static void still(Context c, File from, File to, int side) throws Bad, IOException {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 1;
            while (side / (o.inSampleSize * 2) >= STILL) o.inSampleSize *= 2;
            Bitmap b = BitmapFactory.decodeFile(from.getPath(), o);
            if (b == null) throw notImage(c);
            Matrix m = new Matrix();
            float k = Math.min(1f, STILL / (float) Math.max(b.getWidth(), b.getHeight()));
            m.postScale(k, k);
            m.postRotate(turn(from));
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            FileOutputStream fo = new FileOutputStream(to);
            try {
                if (!b.compress(b.hasAlpha() ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 90, fo)) throw notImage(c);
            } finally {
                fo.close();
            }
        } catch (OutOfMemoryError e) {
            throw notImage(c);
        }
    }

    /** Phones save the way the camera was held next to the picture instead of turning it. */
    private static int turn(File f) {
        try {
            int o = new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            return o == ExifInterface.ORIENTATION_ROTATE_90 ? 90 : o == ExifInterface.ORIENTATION_ROTATE_180 ? 180
                    : o == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static byte[] head(File f) throws IOException {
        byte[] h = new byte[32];
        FileInputStream in = new FileInputStream(f);
        try {
            int n = 0, r;
            while (n < h.length && (r = in.read(h, n, h.length - n)) > 0) n += r;
        } finally {
            in.close();
        }
        return h;
    }

    private static boolean is(byte[] h, int at, String s) {
        for (int i = 0; i < s.length(); i++) if (h[at + i] != s.charAt(i)) return false;
        return true;
    }

    /** A GIF, or a WebP marked as animated. */
    static boolean moving(byte[] h) {
        return is(h, 0, "GIF8") || (is(h, 0, "RIFF") && is(h, 8, "WEBPVP8X") && (h[20] & 2) != 0);
    }

    static String type(Context c) throws IOException {
        byte[] h = head(file(c));
        return is(h, 0, "GIF8") ? "image/gif" : is(h, 0, "RIFF") ? "image/webp" : is(h, 1, "PNG") ? "image/png" : "image/jpeg";
    }

    /** A small still picture for the settings screen, or null. */
    static Bitmap thumb(Context c, int px) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file(c).getPath(), o);
            int side = Math.min(o.outWidth, o.outHeight);
            if (side <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (side / (o.inSampleSize * 2) >= px) o.inSampleSize *= 2;
            return BitmapFactory.decodeFile(file(c).getPath(), o);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }
}
