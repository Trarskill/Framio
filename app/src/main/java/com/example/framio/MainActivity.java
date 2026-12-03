package com.example.framio;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.Image;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.util.Size;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.app.AlertDialog;

import com.example.framio.camera.CameraController;
import com.example.framio.camera.JpegEncoder;
import com.example.framio.data.FrameBuffer;
import com.example.framio.server.WebServer;
import com.example.framio.utils.NetworkUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements CameraController.FrameCallback, WebServer.WebServerListener {

    private static final String TAG = "MainActivity";
    private static final int REQUEST_CAMERA_PERMISSION = 1001;
    private static final int SERVER_PORT = 8080;
    private static final long MIN_ENCODE_INTERVAL_MS = 40; // ~24 FPS max rate limit
    private static final float STREAMING_BRIGHTNESS = 0.05f; // 5% brightness during stream

    private CameraController cameraController;
    private WebServer webServer;
    private final FrameBuffer frameBuffer = new FrameBuffer();
    private final JpegEncoder jpegEncoder = new JpegEncoder();
    private long lastEncodeTimestamp = 0;

    private TextView tvServerStatus;
    private RadioGroup rgCamera;
    private RadioButton rbCamBack;
    private RadioButton rbCamFront;
    private Spinner spResolution;
    private RadioGroup rgConnectionMode;
    private RadioButton rbWifi;
    private RadioButton rbUsb;
    private TextView tvWifiAddress;
    private TextView tvUsbAddress;
    private Button btnUsbSettings;
    private Button btnRefreshUsb;
    private TextView tvUsbStatus;
    private Button btnStartStop;
    private TextView tvConnectedClients;
    private TextView tvActiveResolution;
    private TextView tvActualFps;
    private TextView tvErrorLog;

    private List<CameraController.CameraInfo> cameraList = new ArrayList<>();
    private String selectedCameraId;
    private String selectedResolutionMode = "Full HD (1920x1080)";

    private boolean isStreaming = false;
    private NetworkUtils.NetworkAddress selectedUsbAddress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        cameraController = new CameraController(this);
        cameraController.setFrameCallback(this);

        initViews();
        setupListeners();
        loadCameraOptions();
        updateNetworkAddresses();
    }

    private void initViews() {
        tvServerStatus = findViewById(R.id.tvServerStatus);
        rgCamera = findViewById(R.id.rgCamera);
        rbCamBack = findViewById(R.id.rbCamBack);
        rbCamFront = findViewById(R.id.rbCamFront);
        spResolution = findViewById(R.id.spResolution);
        rgConnectionMode = findViewById(R.id.rgConnectionMode);
        rbWifi = findViewById(R.id.rbWifi);
        rbUsb = findViewById(R.id.rbUsb);
        tvWifiAddress = findViewById(R.id.tvWifiAddress);
        tvUsbAddress = findViewById(R.id.tvUsbAddress);
        btnUsbSettings = findViewById(R.id.btnUsbSettings);
        btnRefreshUsb = findViewById(R.id.btnRefreshUsb);
        tvUsbStatus = findViewById(R.id.tvUsbStatus);
        btnStartStop = findViewById(R.id.btnStartStop);
        tvConnectedClients = findViewById(R.id.tvConnectedClients);
        tvActiveResolution = findViewById(R.id.tvActiveResolution);
        tvActualFps = findViewById(R.id.tvActualFps);
        tvErrorLog = findViewById(R.id.tvErrorLog);
    }

    private void setupListeners() {
        rgCamera.setOnCheckedChangeListener((group, checkedId) -> {
            if (isStreaming) return;
            updateSelectedCamera();
        });

        spResolution.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isStreaming) return;
                selectedResolutionMode = (String) parent.getItemAtPosition(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        rgConnectionMode.setOnCheckedChangeListener((group, checkedId) -> updateNetworkAddresses());

        btnUsbSettings.setOnClickListener(v -> openTetheringSettings());
        btnRefreshUsb.setOnClickListener(v -> updateNetworkAddresses());

        btnStartStop.setOnClickListener(v -> {
            if (isStreaming) {
                stopStreaming();
            } else {
                startStreaming();
            }
        });
    }

    private void updateNetworkAddresses() {
        String wifiIp = NetworkUtils.getWifiIpv4Address(this);
        tvWifiAddress.setText(NetworkUtils.formatUrl(wifiIp, SERVER_PORT) != null
                ? NetworkUtils.formatUrl(wifiIp, SERVER_PORT) : getString(R.string.network_not_detected));

        List<NetworkUtils.NetworkAddress> usbCandidates = NetworkUtils.getUsbCandidates(this);
        if (selectedUsbAddress != null) {
            boolean stillPresent = false;
            for (NetworkUtils.NetworkAddress candidate : usbCandidates) {
                if (candidate.getInterfaceName().equals(selectedUsbAddress.getInterfaceName())
                        && candidate.getHostAddress().equals(selectedUsbAddress.getHostAddress())) {
                    stillPresent = true;
                    break;
                }
            }
            if (!stillPresent) selectedUsbAddress = null;
        }

        if (usbCandidates.isEmpty()) {
            tvUsbStatus.setText(R.string.usb_network_not_detected);
            tvUsbAddress.setText(R.string.usb_address_unavailable);
            btnUsbSettings.setVisibility(View.VISIBLE);
        } else if (usbCandidates.size() == 1) {
            selectedUsbAddress = usbCandidates.get(0);
            tvUsbStatus.setText(R.string.usb_network_detected);
            tvUsbAddress.setText(NetworkUtils.formatUrl(selectedUsbAddress.getHostAddress(), SERVER_PORT));
            btnUsbSettings.setVisibility(View.GONE);
        } else {
            tvUsbStatus.setText(R.string.usb_select_network);
            tvUsbAddress.setText(R.string.usb_select_address);
            btnUsbSettings.setVisibility(View.GONE);
        }
        btnRefreshUsb.setVisibility(View.VISIBLE);
    }

    private void loadCameraOptions() {
        cameraList = cameraController.getAvailableCameras();
        if (cameraList.isEmpty()) {
            showError("No cameras available on device");
            btnStartStop.setEnabled(false);
            return;
        }

        for (CameraController.CameraInfo info : cameraList) {
            if (info.facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) {
                selectedCameraId = info.id;
                rbCamBack.setChecked(true);
                break;
            }
        }
        if (selectedCameraId == null && !cameraList.isEmpty()) {
            selectedCameraId = cameraList.get(0).id;
            if (cameraList.get(0).facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) {
                rbCamFront.setChecked(true);
            } else {
                rbCamBack.setChecked(true);
            }
        }

        updateResolutionSpinner();
    }

    private void updateSelectedCamera() {
        int checkedId = rgCamera.getCheckedRadioButtonId();
        int targetFacing = (checkedId == R.id.rbCamFront) ?
                android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT :
                android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK;

        for (CameraController.CameraInfo info : cameraList) {
            if (info.facing == targetFacing) {
                selectedCameraId = info.id;
                break;
            }
        }
        updateResolutionSpinner();
    }

    private void updateResolutionSpinner() {
        if (selectedCameraId == null) return;

        List<String> options = new ArrayList<>();
        options.add("Full HD (1920x1080)");
        options.add("HD (1280x720)");
        options.add("SD (640x480)");
        options.add("QHD (2560x1440)");
        options.add("4K (3840x2160)");
        options.add("Maximum");

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spResolution.setAdapter(adapter);

        int defaultPos = options.indexOf("Full HD (1920x1080)");
        if (defaultPos >= 0) {
            spResolution.setSelection(defaultPos);
        }
    }

    private void startStreaming() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA_PERMISSION);
            return;
        }

        if (selectedCameraId == null) {
            showError("No camera selected");
            return;
        }

        tvErrorLog.setVisibility(View.GONE);
        updateStatus(getString(R.string.status_starting), R.color.status_stopped);

        frameBuffer.reset();
        lastEncodeTimestamp = 0;

        // 1. Select a real local address and start HTTP Server on that interface only.
        boolean isUsbMode = rgConnectionMode.getCheckedRadioButtonId() == R.id.rbUsb;
        if (isUsbMode) {
            List<NetworkUtils.NetworkAddress> candidates = NetworkUtils.getUsbCandidates(this);
            if (candidates.isEmpty()) {
                showUsbUnavailable();
                return;
            }
            if (selectedUsbAddress == null || !containsAddress(candidates, selectedUsbAddress)) {
                if (candidates.size() > 1) {
                    showUsbAddressChooser(candidates);
                    return;
                }
                selectedUsbAddress = candidates.get(0);
            }
        }
        String host = isUsbMode ? selectedUsbAddress.getHostAddress() : NetworkUtils.getWifiIpv4Address(this);
        if (host == null) {
            showError(isUsbMode ? getString(R.string.usb_network_not_detected)
                    : getString(R.string.wifi_network_not_detected));
            return;
        }

        try {
            webServer = new WebServer(this, host, SERVER_PORT, frameBuffer);
            webServer.setListener(this);
            webServer.start();
            Log.i(TAG, "HTTP WebServer started on host: " + host + ":" + SERVER_PORT);
        } catch (IOException e) {
            Log.e(TAG, "Failed to start HTTP server", e);
            showError("Failed to start server on port " + SERVER_PORT + ": " + e.getMessage());
            return;
        }

        // 2. Start Camera
        Size targetSize = cameraController.selectBestMatchingResolution(selectedCameraId, selectedResolutionMode);
        cameraController.startCamera(selectedCameraId, targetSize);

        isStreaming = true;
        setControlsEnabled(false);
        btnStartStop.setText(R.string.btn_stop);
        btnStartStop.setBackgroundResource(R.drawable.bg_button_stop);

        // Keep screen awake and dim window brightness to 5% during stream
        setScreenBehavior(true);

        tvActiveResolution.setText(String.format(Locale.US, "Resolution: %dx%d", targetSize.getWidth(), targetSize.getHeight()));
        updateStatus(getString(R.string.status_waiting), R.color.status_stopped);
    }

    private void stopStreaming() {
        frameBuffer.stop();
        if (webServer != null) {
            try {
                webServer.stop();
            } catch (Exception e) {
                Log.e(TAG, "Error stopping web server", e);
            }
            webServer = null;
        }

        cameraController.stopCamera();
        frameBuffer.stop();
        isStreaming = false;

        setControlsEnabled(true);
        btnStartStop.setText(R.string.btn_start);
        btnStartStop.setBackgroundResource(R.drawable.bg_button);

        // Restore screen behavior (remove FLAG_KEEP_SCREEN_ON and restore system brightness)
        setScreenBehavior(false);

        updateStatus(getString(R.string.status_stopped), R.color.status_stopped);
        tvActualFps.setText("Actual FPS: 0.0");
        tvConnectedClients.setText("Connected clients: 0");
    }

    private void setScreenBehavior(boolean enableStreamingMode) {
        runOnUiThread(() -> {
            if (enableStreamingMode) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = STREAMING_BRIGHTNESS;
                getWindow().setAttributes(lp);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                getWindow().setAttributes(lp);
            }
        });
    }

    private void setControlsEnabled(boolean enabled) {
        for (int i = 0; i < rgCamera.getChildCount(); i++) {
            rgCamera.getChildAt(i).setEnabled(enabled);
        }
        for (int i = 0; i < rgConnectionMode.getChildCount(); i++) {
            rgConnectionMode.getChildAt(i).setEnabled(enabled);
        }
        spResolution.setEnabled(enabled);
    }

    private void updateStatus(String statusText, int colorResId) {
        runOnUiThread(() -> {
            tvServerStatus.setText(statusText);
            tvServerStatus.setTextColor(getColor(colorResId));
        });
    }

    private void showError(String message) {
        runOnUiThread(() -> {
            tvErrorLog.setText(message);
            tvErrorLog.setVisibility(View.VISIBLE);
            tvServerStatus.setText(R.string.status_error);
            tvServerStatus.setTextColor(getColor(R.color.status_error));
            setScreenBehavior(false);
        });
    }

    private boolean containsAddress(List<NetworkUtils.NetworkAddress> addresses,
                                    NetworkUtils.NetworkAddress selected) {
        for (NetworkUtils.NetworkAddress address : addresses) {
            if (address.getInterfaceName().equals(selected.getInterfaceName())
                    && address.getHostAddress().equals(selected.getHostAddress())) return true;
        }
        return false;
    }

    private void showUsbAddressChooser(List<NetworkUtils.NetworkAddress> candidates) {
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) labels[i] = candidates.get(i).toString();
        new AlertDialog.Builder(this)
                .setTitle(R.string.usb_select_network)
                .setItems(labels, (dialog, which) -> {
                    selectedUsbAddress = candidates.get(which);
                    updateNetworkAddresses();
                    startStreaming();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showUsbUnavailable() {
        updateNetworkAddresses();
        Toast.makeText(this, R.string.usb_network_not_detected, Toast.LENGTH_LONG).show();
    }

    private void openTetheringSettings() {
        Intent[] intents = new Intent[] {
                new Intent("android.settings.TETHER_SETTINGS"),
                new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : intents) {
            try {
                startActivity(intent);
                return;
            } catch (ActivityNotFoundException ignored) { }
        }
        Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startStreaming();
            } else {
                showError("Camera permission is required to stream video.");
            }
        }
    }

    // CameraController.FrameCallback
    @Override
    public void onFrameAvailable(Image image) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastEncodeTimestamp >= MIN_ENCODE_INTERVAL_MS) {
                lastEncodeTimestamp = now;
                byte[] jpegData = jpegEncoder.encodeToJpeg(image, JpegEncoder.DEFAULT_QUALITY);
                if (jpegData != null) {
                    frameBuffer.putFrame(jpegData, image.getWidth(), image.getHeight());
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error encoding frame", e);
        } finally {
            image.close();
        }
    }

    @Override
    public void onFpsUpdated(float fps) {
        runOnUiThread(() -> tvActualFps.setText(String.format(Locale.US, "Actual FPS: %.1f", fps)));
    }

    @Override
    public void onError(String errorMessage) {
        showError(errorMessage);
        runOnUiThread(this::stopStreaming);
    }

    // WebServer.WebServerListener
    @Override
    public void onClientConnectedCountChanged(int count) {
        runOnUiThread(() -> {
            tvConnectedClients.setText("Connected clients: " + count);
            if (isStreaming) {
                if (count > 0) {
                    updateStatus(getString(R.string.status_streaming), R.color.status_active);
                } else {
                    updateStatus(getString(R.string.status_waiting), R.color.status_stopped);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isStreaming && selectedUsbAddress != null
                && !NetworkUtils.isAddressActive(selectedUsbAddress.getHostAddress())) {
            stopStreaming();
            showError(getString(R.string.usb_disconnected));
        }
        updateNetworkAddresses();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isStreaming) {
            stopStreaming();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cameraController != null) {
            cameraController.stopCamera();
        }
        if (webServer != null) {
            webServer.stop();
        }
        frameBuffer.stop();
        setScreenBehavior(false);
        frameBuffer.clear();
    }
}
