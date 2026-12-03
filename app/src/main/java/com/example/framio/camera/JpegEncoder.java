package com.example.framio.camera;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public class JpegEncoder {

    private static final String TAG = "JpegEncoder";
    public static final int DEFAULT_QUALITY = 85;

    private byte[] nv21Buffer;
    private byte[] yRowArray;
    private byte[] vRowArray;
    private byte[] uRowArray;

    private final ByteArrayOutputStream outputStream = new ByteArrayOutputStream(256 * 1024);

    public synchronized byte[] encodeToJpeg(Image image, int quality) {
        if (image == null || image.getFormat() != ImageFormat.YUV_420_888) {
            return null;
        }

        long startTime = System.nanoTime();

        int width = image.getWidth();
        int height = image.getHeight();
        Rect crop = image.getCropRect();
        if (crop == null || crop.isEmpty()) {
            crop = new Rect(0, 0, width, height);
        }

        int requiredNv21Size = width * height * 3 / 2;
        if (nv21Buffer == null || nv21Buffer.length != requiredNv21Size) {
            nv21Buffer = new byte[requiredNv21Size];
        }

        toNv21(image, nv21Buffer);

        outputStream.reset();
        YuvImage yuvImage = new YuvImage(nv21Buffer, ImageFormat.NV21, width, height, null);
        boolean success = yuvImage.compressToJpeg(crop, quality, outputStream);

        if (!success) {
            Log.e(TAG, "YuvImage compressToJpeg failed");
            return null;
        }

        byte[] jpegData = outputStream.toByteArray();

        long elapsedMs = (System.nanoTime() - startTime) / 1_000_000;
        Log.d(TAG, "JPEG encoded: " + width + "x" + height + ", size=" + jpegData.length + " B, time=" + elapsedMs + " ms");

        return jpegData;
    }

    public byte[] encodeToJpeg(Image image) {
        return encodeToJpeg(image, DEFAULT_QUALITY);
    }

    private void toNv21(Image image, byte[] nv21) {
        int width = image.getWidth();
        int height = image.getHeight();

        Image.Plane[] planes = image.getPlanes();
        ByteBuffer yBuffer = planes[0].getBuffer();
        ByteBuffer uBuffer = planes[1].getBuffer();
        ByteBuffer vBuffer = planes[2].getBuffer();

        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();

        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();

        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();

        int pos = 0;

        // 1. Copy Y channel
        if (yRowStride == width && yPixelStride == 1) {
            yBuffer.get(nv21, 0, width * height);
            pos = width * height;
        } else {
            if (yRowArray == null || yRowArray.length < yRowStride) {
                yRowArray = new byte[yRowStride];
            }
            for (int row = 0; row < height; row++) {
                int bytesToRead = Math.min(yRowStride, yBuffer.remaining());
                yBuffer.get(yRowArray, 0, bytesToRead);
                if (yPixelStride == 1) {
                    System.arraycopy(yRowArray, 0, nv21, pos, width);
                    pos += width;
                } else {
                    for (int col = 0; col < width; col++) {
                        nv21[pos++] = yRowArray[col * yPixelStride];
                    }
                }
            }
        }

        // 2. Copy UV channels (interleaved V, U, V, U... for NV21)
        int chromaHeight = height / 2;
        int chromaWidth = width / 2;

        if (vRowArray == null || vRowArray.length < vRowStride) {
            vRowArray = new byte[vRowStride];
        }
        if (uRowArray == null || uRowArray.length < uRowStride) {
            uRowArray = new byte[uRowStride];
        }

        for (int row = 0; row < chromaHeight; row++) {
            int vRead = Math.min(vRowStride, vBuffer.remaining());
            int uRead = Math.min(uRowStride, uBuffer.remaining());
            vBuffer.get(vRowArray, 0, vRead);
            uBuffer.get(uRowArray, 0, uRead);

            for (int col = 0; col < chromaWidth; col++) {
                nv21[pos++] = vRowArray[col * vPixelStride];
                nv21[pos++] = uRowArray[col * uPixelStride];
            }
        }
    }
}