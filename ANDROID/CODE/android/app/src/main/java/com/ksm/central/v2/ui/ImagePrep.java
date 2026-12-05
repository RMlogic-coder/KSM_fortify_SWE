package com.ksm.central.v2.ui;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;

import com.ksm.central.v2.core.ScanEngine;
import com.ksm.central.v2.core.ScanImage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Phase A12: prepare_image for a phone picture: decode (sub-sampled), fix the EXIF rotation, shrink to SCREEN_MAX_WIDTH, JPEG at SCREEN_JPEG_QUALITY, plus a 640x400 preview at 70. Blocking: background thread. */
final class ImagePrep {
    private ImagePrep() {
    }

    static ScanImage prepare(ContentResolver cr, Uri uri, int maxWidth, int quality, String source) throws IOException {
        int orient = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) {
                orient = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            }
        } catch (IOException | RuntimeException e) {
            // no readable EXIF: keep the picture as it is
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("This file is not a picture the app can read.");
        }
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        while (longest / (sample * 2) >= maxWidth) {
            sample *= 2;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap bmp;
        try (InputStream in = cr.openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, o);
        }
        if (bmp == null) {
            throw new IOException("This file is not a picture the app can read.");
        }
        Matrix m = new Matrix();
        switch (orient) {
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.postRotate(90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.postRotate(270); m.postScale(-1, 1); break;
            default: break;
        }
        if (!m.isIdentity()) {
            Bitmap r = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (r != bmp) {
                bmp.recycle();
            }
            bmp = r;
        }
        // the size the picture really has (rotation applied); the sub-sample factor gives the original size
        int origW = bmp.getWidth() * sample;
        int origH = bmp.getHeight() * sample;
        int[] t = ScanEngine.targetSize(bmp.getWidth(), bmp.getHeight(), maxWidth);
        Bitmap work = bmp;
        if (t[0] != bmp.getWidth()) {
            work = Bitmap.createScaledBitmap(bmp, t[0], Math.max(1, t[1]), true);
        }
        byte[] jpeg = jpeg(work, quality);
        int pw = work.getWidth();
        int ph = work.getHeight();
        double k = Math.min(1.0, Math.min(640.0 / pw, 400.0 / ph));
        Bitmap prev = k < 1.0 ? Bitmap.createScaledBitmap(work, Math.max(1, (int) (pw * k)), Math.max(1, (int) (ph * k)), true) : work;
        byte[] preview = jpeg(prev, 70);
        return new ScanImage(jpeg, preview, origW, origH, pw, ph, source);
    }

    private static byte[] jpeg(Bitmap b, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return out.toByteArray();
    }
}
