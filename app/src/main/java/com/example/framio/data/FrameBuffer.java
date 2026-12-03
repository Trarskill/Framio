package com.example.framio.data;

import java.util.concurrent.atomic.AtomicReference;

public class FrameBuffer {

    public static class Frame {
        private final byte[] data;
        private final long timestamp;
        private final long sequenceNumber;
        private final int width;
        private final int height;

        public Frame(byte[] data, long timestamp, long sequenceNumber, int width, int height) {
            this.data = data;
            this.timestamp = timestamp;
            this.sequenceNumber = sequenceNumber;
            this.width = width;
            this.height = height;
        }

        public byte[] getData() {
            return data;
        }

        public long getTimestamp() {
            return timestamp;
        }

        public long getSequenceNumber() {
            return sequenceNumber;
        }

        public int getWidth() {
            return width;
        }

        public int getHeight() {
            return height;
        }
    }

    private final AtomicReference<Frame> currentFrame = new AtomicReference<>();
    private final Object frameLock = new Object();
    private long sequenceCounter = 0;
    private boolean isStopped = false;

    public void putFrame(byte[] jpegData, int width, int height) {
        if (jpegData == null || jpegData.length < 4
                || (jpegData[0] & 255) != 255 || (jpegData[1] & 255) != 216
                || (jpegData[jpegData.length - 2] & 255) != 255
                || (jpegData[jpegData.length - 1] & 255) != 217) return;

        synchronized (frameLock) {
            if (isStopped) return;
            sequenceCounter++;
            Frame frame = new Frame(jpegData, System.currentTimeMillis(), sequenceCounter, width, height);
            currentFrame.set(frame);
            frameLock.notifyAll();
        }
    }

    public Frame getLatestFrame() {
        return currentFrame.get();
    }

    public Frame waitForNewFrame(long lastSeenSequence, long timeoutMs) throws InterruptedException {
        synchronized (frameLock) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!isStopped) {
                Frame frame = currentFrame.get();
                if (frame != null && frame.getSequenceNumber() > lastSeenSequence) {
                    return frame;
                }
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return null;
                }
                frameLock.wait(remaining);
            }
            return null;
        }
    }

    public void clear() {
        synchronized (frameLock) {
            currentFrame.set(null);
            frameLock.notifyAll();
        }
    }

    public void stop() {
        synchronized (frameLock) {
            isStopped = true;
            frameLock.notifyAll();
        }
    }

    public void reset() {
        synchronized (frameLock) {
            isStopped = false;
            frameLock.notifyAll();
        }
    }

    public boolean isStopped() {
        synchronized (frameLock) {
            return isStopped;
        }
    }
}
