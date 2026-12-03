package com.example.framio.server;

import android.util.Log;

import com.example.framio.data.FrameBuffer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class MjpegInputStream extends InputStream {

    private static final String TAG = "MjpegInputStream";
    public static final String BOUNDARY = "frame";

    public interface StreamListener {
        void onClientConnected();
        void onClientDisconnected();
    }

    private final FrameBuffer frameBuffer;
    private final StreamListener streamListener;

    private long lastSequenceNumber = 0;
    private byte[] currentBuffer = null;
    private int bufferPos = 0;
    private int bufferLimit = 0;
    private volatile boolean isClosed = false;

    public MjpegInputStream(FrameBuffer frameBuffer, StreamListener streamListener) {
        this.frameBuffer = frameBuffer;
        // A retained snapshot is not a live frame. Wait for a newly produced frame.
        FrameBuffer.Frame retained = frameBuffer.getLatestFrame();
        lastSequenceNumber = retained == null ? 0 : retained.getSequenceNumber();
        this.streamListener = streamListener;
        if (this.streamListener != null) {
            this.streamListener.onClientConnected();
        }
    }

    @Override
    public int read() throws IOException {
        byte[] b = new byte[1];
        int bytesRead = read(b, 0, 1);
        if (bytesRead <= 0) {
            return -1;
        }
        return b[0] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (b == null) throw new NullPointerException("Buffer is null");
        if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
        if (len == 0) return 0;
        if (isClosed) return -1;

        if (bufferPos >= bufferLimit) {
            if (!fetchNextFrame()) {
                return -1; // EOF when streaming stopped
            }
        }

        int bytesToCopy = Math.min(len, bufferLimit - bufferPos);
        System.arraycopy(currentBuffer, bufferPos, b, off, bytesToCopy);
        bufferPos += bytesToCopy;

        return bytesToCopy;
    }

    private boolean fetchNextFrame() throws IOException {
        while (!isClosed && !frameBuffer.isStopped()) {
            try {
                FrameBuffer.Frame frame = frameBuffer.waitForNewFrame(lastSequenceNumber, 2000);
                // End an idle response so a disconnected client cannot occupy its slot forever.
                if (frame == null || isClosed) return false;
                if (frame != null) {
                    lastSequenceNumber = frame.getSequenceNumber();
                    byte[] jpegData = frame.getData();
                    if (jpegData != null && jpegData.length > 0) {
                        prepareFrameBuffer(jpegData);
                        return true;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private void prepareFrameBuffer(byte[] jpegData) {
        String header = "--" + BOUNDARY + "\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Content-Length: " + jpegData.length + "\r\n" +
                "\r\n";
        byte[] headerBytes = header.getBytes(StandardCharsets.US_ASCII);
        byte[] footerBytes = "\r\n".getBytes(StandardCharsets.US_ASCII);

        int totalLength = headerBytes.length + jpegData.length + footerBytes.length;
        if (currentBuffer == null || currentBuffer.length < totalLength) {
            currentBuffer = new byte[totalLength];
        }

        System.arraycopy(headerBytes, 0, currentBuffer, 0, headerBytes.length);
        System.arraycopy(jpegData, 0, currentBuffer, headerBytes.length, jpegData.length);
        System.arraycopy(footerBytes, 0, currentBuffer, headerBytes.length + jpegData.length, footerBytes.length);

        bufferPos = 0;
        bufferLimit = totalLength;
    }

    @Override
    public synchronized void close() throws IOException {
        if (!isClosed) {
            isClosed = true;
            Log.d(TAG, "MJPEG InputStream closed");
            if (streamListener != null) {
                streamListener.onClientDisconnected();
            }
        }
        super.close();
    }
}
