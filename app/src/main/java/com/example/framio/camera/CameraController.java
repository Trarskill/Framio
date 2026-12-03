package com.example.framio.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Range;
import android.util.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class CameraController {

    private static final String TAG = "CameraController";
    private static final int TARGET_FPS = 24;

    public interface FrameCallback {
        void onFrameAvailable(Image image);
        void onFpsUpdated(float fps);
        void onError(String errorMessage);
    }

    public static class CameraInfo {
        public final String id;
        public final int facing;
        public final String displayName;

        public CameraInfo(String id, int facing, String displayName) {
            this.id = id;
            this.facing = facing;
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    private final Context context;
    private final CameraManager cameraManager;

    private HandlerThread backgroundThread;
    private Handler backgroundHandler;

    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;

    private FrameCallback frameCallback;
    private String activeCameraId;
    private Size selectedSize;

    // FPS measurement variables
    private long fpsStartTime = 0;
    private int frameCounter = 0;
    private float currentFps = 0f;

    public CameraController(Context context) {
        this.context = context.getApplicationContext();
        this.cameraManager = (CameraManager) this.context.getSystemService(Context.CAMERA_SERVICE);
    }

    public void setFrameCallback(FrameCallback callback) {
        this.frameCallback = callback;
    }

    public List<CameraInfo> getAvailableCameras() {
        List<CameraInfo> list = new ArrayList<>();
        if (cameraManager == null) return list;

        try {
            String[] ids = cameraManager.getCameraIdList();
            for (String id : ids) {
                CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(id);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                if (facing == null) continue;

                String name;
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    name = "Back Camera (" + id + ")";
                } else if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    name = "Front Camera (" + id + ")";
                } else {
                    name = "External Camera (" + id + ")";
                }
                list.add(new CameraInfo(id, facing, name));
            }
        } catch (CameraAccessException e) {
            Log.e(TAG, "Error listing cameras", e);
        }
        return list;
    }

    public List<Size> getSupportedResolutions(String cameraId) {
        List<Size> result = new ArrayList<>();
        if (cameraManager == null || cameraId == null) return result;

        try {
            CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(cameraId);
            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes != null) {
                    for (Size size : sizes) {
                        result.add(size);
                    }
                    // Sort sizes descending by area
                    Collections.sort(result, new Comparator<Size>() {
                        @Override
                        public int compare(Size o1, Size o2) {
                            return Integer.compare(o2.getWidth() * o2.getHeight(), o1.getWidth() * o1.getHeight());
                        }
                    });
                }
            }
        } catch (CameraAccessException e) {
            Log.e(TAG, "Error getting supported resolutions", e);
        }
        return result;
    }

    public Size selectBestMatchingResolution(String cameraId, String modeStr) {
        List<Size> available = getSupportedResolutions(cameraId);
        if (available.isEmpty()) {
            return new Size(1920, 1080);
        }

        if (modeStr == null || modeStr.equals("Maximum")) {
            return available.get(0); // Max resolution
        }

        int targetW = 1920;
        int targetH = 1080;

        if (modeStr.contains("640x480") || modeStr.contains("SD")) {
            targetW = 640; targetH = 480;
        } else if (modeStr.contains("1280x720") || modeStr.contains("HD")) {
            targetW = 1280; targetH = 720;
        } else if (modeStr.contains("1920x1080") || modeStr.contains("Full HD")) {
            targetW = 1920; targetH = 1080;
        } else if (modeStr.contains("2560x1440") || modeStr.contains("QHD")) {
            targetW = 2560; targetH = 1440;
        } else if (modeStr.contains("3840x2160") || modeStr.contains("4K")) {
            targetW = 3840; targetH = 2160;
        }

        // Find exact or closest by area diff
        Size bestMatch = available.get(0);
        long minDiff = Long.MAX_VALUE;
        long targetArea = (long) targetW * targetH;

        for (Size s : available) {
            if (s.getWidth() == targetW && s.getHeight() == targetH) {
                return s;
            }
            long diff = Math.abs((long) s.getWidth() * s.getHeight() - targetArea);
            if (diff < minDiff) {
                minDiff = diff;
                bestMatch = s;
            }
        }

        return bestMatch;
    }

    private Range<Integer> getBestFpsRange(CameraCharacteristics characteristics) {
        Range<Integer>[] fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fpsRanges == null || fpsRanges.length == 0) {
            return new Range<>(TARGET_FPS, TARGET_FPS);
        }

        Range<Integer> bestRange = fpsRanges[0];
        int minDiff = Integer.MAX_VALUE;

        for (Range<Integer> range : fpsRanges) {
            int diff = Math.abs(range.getUpper() - TARGET_FPS);
            if (diff < minDiff) {
                minDiff = diff;
                bestRange = range;
            }
        }
        Log.d(TAG, "Selected FPS range: [" + bestRange.getLower() + ", " + bestRange.getUpper() + "]");
        return bestRange;
    }

    @SuppressLint("MissingPermission")
    public void startCamera(String cameraId, Size targetSize) {
        stopCamera();

        this.activeCameraId = cameraId;
        this.selectedSize = targetSize;
        startBackgroundThread();

        try {
            CameraCharacteristics characteristics = cameraManager.getCameraCharacteristics(cameraId);
            Range<Integer> fpsRange = getBestFpsRange(characteristics);

            imageReader = ImageReader.newInstance(
                    selectedSize.getWidth(),
                    selectedSize.getHeight(),
                    ImageFormat.YUV_420_888,
                    2 // Max images as requested in spec
            );

            imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    Image image = reader.acquireLatestImage();
                    if (image == null) return;

                    calculateFps();

                    Log.d(TAG, "Frame received: " + image.getWidth() + "x" + image.getHeight()
                            + ", format=" + image.getFormat()
                            + ", timestamp=" + image.getTimestamp()
                            + ", FPS=" + String.format("%.1f", currentFps));

                    if (frameCallback != null) {
                        frameCallback.onFrameAvailable(image);
                    } else {
                        image.close();
                    }
                }
            }, backgroundHandler);

            cameraManager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    createCaptureSession(fpsRange);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    Log.w(TAG, "Camera disconnected: " + camera.getId());
                    stopCamera();
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    String msg = "Camera device error code: " + error;
                    Log.e(TAG, msg);
                    if (frameCallback != null) {
                        frameCallback.onError(msg);
                    }
                    stopCamera();
                }
            }, backgroundHandler);

        } catch (Exception e) {
            Log.e(TAG, "Error starting camera", e);
            if (frameCallback != null) {
                frameCallback.onError("Failed to start camera: " + e.getMessage());
            }
            stopCamera();
        }
    }

    private void createCaptureSession(final Range<Integer> fpsRange) {
        if (cameraDevice == null || imageReader == null) return;

        try {
            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(imageReader.getSurface());
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);

            cameraDevice.createCaptureSession(
                    Collections.singletonList(imageReader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null) return;
                            captureSession = session;
                            try {
                                captureSession.setRepeatingRequest(builder.build(), null, backgroundHandler);
                                Log.i(TAG, "Camera capture session started: " + selectedSize.getWidth() + "x" + selectedSize.getHeight());
                            } catch (CameraAccessException e) {
                                Log.e(TAG, "Failed to start repeating request", e);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            Log.e(TAG, "Failed to configure camera session");
                            if (frameCallback != null) {
                                frameCallback.onError("Failed to configure camera capture session");
                            }
                        }
                    },
                    backgroundHandler
            );
        } catch (CameraAccessException e) {
            Log.e(TAG, "Error creating capture session", e);
        }
    }

    private void calculateFps() {
        frameCounter++;
        long now = System.currentTimeMillis();
        if (fpsStartTime == 0) {
            fpsStartTime = now;
        } else {
            long diff = now - fpsStartTime;
            if (diff >= 1000) {
                currentFps = (frameCounter * 1000.0f) / diff;
                frameCounter = 0;
                fpsStartTime = now;
                if (frameCallback != null) {
                    frameCallback.onFpsUpdated(currentFps);
                }
            }
        }
    }

    public synchronized void stopCamera() {
        if (captureSession != null) {
            try {
                captureSession.stopRepeating();
                captureSession.close();
            } catch (Exception e) {
                Log.e(TAG, "Error stopping capture session", e);
            }
            captureSession = null;
        }

        if (cameraDevice != null) {
            try {
                cameraDevice.close();
            } catch (Exception e) {
                Log.e(TAG, "Error closing camera device", e);
            }
            cameraDevice = null;
        }

        if (imageReader != null) {
            try {
                imageReader.close();
            } catch (Exception e) {
                Log.e(TAG, "Error closing image reader", e);
            }
            imageReader = null;
        }

        stopBackgroundThread();
        fpsStartTime = 0;
        frameCounter = 0;
        currentFps = 0f;
        Log.i(TAG, "Camera stopped and resources released");
    }

    private void startBackgroundThread() {
        if (backgroundThread == null) {
            backgroundThread = new HandlerThread("CameraBackground");
            backgroundThread.start();
            backgroundHandler = new Handler(backgroundThread.getLooper());
        }
    }

    private void stopBackgroundThread() {
        if (backgroundThread != null) {
            backgroundThread.quitSafely();
            try {
                backgroundThread.join();
            } catch (InterruptedException e) {
                Log.e(TAG, "Background thread join interrupted", e);
            }
            backgroundThread = null;
            backgroundHandler = null;
        }
    }

    public boolean isCameraOpen() {
        return cameraDevice != null;
    }

    public Size getSelectedSize() {
        return selectedSize;
    }

    public String getActiveCameraId() {
        return activeCameraId;
    }
}