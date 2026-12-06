package com.vladikshkwok.soundbarcontrol;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private static final int PERMISSION_REQUEST = 7;
    private static final int HIGHLIGHT_COLOR = 0x4D2196F3;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private final List<Button> modeButtons = new ArrayList<>();
    private final List<SeekBar> levelBars = new ArrayList<>();
    private final List<TextView> levelLabels = new ArrayList<>();

    private Spinner devicesSpinner;
    private Button connectButton;
    private TextView statusView;
    private LinearLayout modesLayout;
    private SeekBar wooferBar;
    private TextView wooferLabel;
    private TextView rearLabel;
    private SoundbarClient client;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        devicesSpinner = findViewById(R.id.devices);
        connectButton = findViewById(R.id.connect);
        statusView = findViewById(R.id.status);
        modesLayout = findViewById(R.id.modes);
        wooferBar = findViewById(R.id.woofer);
        wooferLabel = findViewById(R.id.wooferLabel);
        rearLabel = findViewById(R.id.rearLabel);

        buildModeButtons();
        buildLevelControls();
        wooferBar.setOnSeekBarChangeListener(new WooferListener());

        findViewById(R.id.refresh).setOnClickListener(view -> refreshState());
        connectButton.setOnClickListener(view -> toggleConnect());

        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, PERMISSION_REQUEST);
        } else {
            populateDevices();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            populateDevices();
        } else {
            setStatus(getString(R.string.error_format, getString(R.string.permission_denied)));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        SoundbarClient closing = client;
        client = null;
        if (closing != null) {
            try {
                closing.close();
            } catch (IOException ignored) {
                // Сокет уже закрыт.
            }
        }
        executor.shutdown();
    }

    private void buildModeButtons() {
        for (int index = 0; index < SoundbarClient.MODE_NAMES.length; index++) {
            final int modeIndex = index;
            Button button = new Button(this);
            button.setText(SoundbarClient.MODE_NAMES[index]);
            button.setAllCaps(false);
            button.setBackgroundColor(0x00000000);
            button.setPadding(dp(16), dp(8), dp(16), dp(8));
            button.setOnClickListener(view -> setMode(modeIndex));
            modesLayout.addView(button);
            modeButtons.add(button);
        }
    }

    private void buildLevelControls() {
        int[] barIds = {R.id.level0, R.id.level1, R.id.level2, R.id.level3};
        int[] labelIds = {R.id.level0Label, R.id.level1Label, R.id.level2Label, R.id.level3Label};
        for (int index = 0; index < barIds.length; index++) {
            SeekBar bar = findViewById(barIds[index]);
            bar.setMax(index == 3 ? 15 : 255);
            TextView label = findViewById(labelIds[index]);
            label.setText(getString(R.string.level_format, index + 1, "--"));
            bar.setOnSeekBarChangeListener(new LevelListener(index));
            levelBars.add(bar);
            levelLabels.add(label);
        }
    }

    private void populateDevices() {
        BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            setStatus(getString(R.string.bluetooth_off));
            return;
        }
        devices.clear();
        List<String> names = new ArrayList<>();
        for (BluetoothDevice device : adapter.getBondedDevices()) {
            devices.add(device);
            String name = device.getName();
            names.add(name == null ? device.getAddress() : name + " (" + device.getAddress() + ")");
        }
        if (names.isEmpty()) {
            setStatus(getString(R.string.no_devices));
            return;
        }
        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, names);
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        devicesSpinner.setAdapter(spinnerAdapter);
        for (int index = 0; index < names.size(); index++) {
            if (names.get(index).contains("Soundbar") || names.get(index).contains("Q600")) {
                devicesSpinner.setSelection(index);
                break;
            }
        }
    }

    private BluetoothDevice selectedDevice() {
        int position = devicesSpinner.getSelectedItemPosition();
        return position >= 0 && position < devices.size() ? devices.get(position) : null;
    }

    private void toggleConnect() {
        if (client != null) {
            final SoundbarClient closing = client;
            client = null;
            executor.execute(() -> {
                try {
                    closing.close();
                } catch (IOException ignored) {
                    // Сокет уже закрыт.
                }
            });
            connectButton.setText(getString(R.string.connect));
            setStatus(getString(R.string.status_idle));
            clearModeHighlights();
            return;
        }
        BluetoothDevice device = selectedDevice();
        if (device == null) {
            Toast.makeText(this, getString(R.string.connect_first), Toast.LENGTH_SHORT).show();
            return;
        }
        connectButton.setEnabled(false);
        setStatus(getString(R.string.connecting));
        executor.execute(() -> {
            try {
                SoundbarClient fresh = SoundbarClient.connect(device);
                String model = fresh.identify();
                client = fresh;
                main.post(() -> {
                    connectButton.setText(getString(R.string.disconnect));
                    connectButton.setEnabled(true);
                    setStatus(getString(model.equals(SoundbarClient.MODEL)
                            ? R.string.connected_format : R.string.model_mismatch_format, model));
                    refreshState();
                });
            } catch (Exception error) {
                main.post(() -> {
                    connectButton.setEnabled(true);
                    setStatus(getString(R.string.error_format, String.valueOf(error.getMessage())));
                });
            }
        });
    }

    private void refreshState() {
        final SoundbarClient current = client;
        if (current == null) {
            return;
        }
        executor.execute(() -> {
            try {
                SoundbarClient.State state = current.state();
                main.post(() -> applyState(state));
            } catch (Exception error) {
                main.post(() -> setStatus(getString(R.string.error_format, String.valueOf(error.getMessage()))));
            }
        });
    }

    private void setMode(int index) {
        final SoundbarClient current = client;
        if (current == null) {
            Toast.makeText(this, getString(R.string.connect_first), Toast.LENGTH_SHORT).show();
            return;
        }
        executor.execute(() -> {
            try {
                current.setMode(SoundbarClient.MODE_CODES[index]);
                SoundbarClient.State state = current.state();
                main.post(() -> applyState(state));
            } catch (Exception error) {
                main.post(() -> setStatus(getString(R.string.error_format, String.valueOf(error.getMessage()))));
            }
        });
    }

    private void applyWoofer(int raw) {
        final SoundbarClient current = client;
        if (current == null) {
            return;
        }
        executor.execute(() -> {
            try {
                current.setWoofer(raw);
                SoundbarClient.State state = current.state();
                main.post(() -> applyState(state));
            } catch (Exception error) {
                main.post(() -> setStatus(getString(R.string.error_format, String.valueOf(error.getMessage()))));
            }
        });
    }

    private void applyLevels() {
        final SoundbarClient current = client;
        if (current == null) {
            return;
        }
        final int b0 = levelBars.get(0).getProgress();
        final int b1 = levelBars.get(1).getProgress();
        final int b2 = levelBars.get(2).getProgress();
        final int b3 = levelBars.get(3).getProgress() * 0x10;
        executor.execute(() -> {
            try {
                current.setLevels(b0, b1, b2, b3, 0);
                SoundbarClient.State state = current.state();
                main.post(() -> applyState(state));
            } catch (Exception error) {
                main.post(() -> setStatus(getString(R.string.error_format, String.valueOf(error.getMessage()))));
            }
        });
    }

    private void applyState(SoundbarClient.State state) {
        for (int index = 0; index < modeButtons.size(); index++) {
            boolean selected = state.modeCode != null && state.modeCode == SoundbarClient.MODE_CODES[index];
            modeButtons.get(index).setBackgroundColor(selected ? HIGHLIGHT_COLOR : 0x00000000);
        }
        if (state.woofer != null) {
            wooferBar.setProgress(state.woofer == -12 ? 0 : state.woofer + 12);
        }
        if (state.levels != null) {
            levelBars.get(0).setProgress(state.levels[0]);
            levelBars.get(1).setProgress(state.levels[1]);
            levelBars.get(2).setProgress(state.levels[2]);
            levelBars.get(3).setProgress(state.levels[3] >> 4);
            rearLabel.setText(getString(R.string.rear_format, String.format("%02x", state.levels[4])));
        }
    }

    private void clearModeHighlights() {
        for (Button button : modeButtons) {
            button.setBackgroundColor(0x00000000);
        }
    }

    private void setStatus(String text) {
        statusView.setText(text);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class WooferListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            wooferLabel.setText(getString(R.string.woofer_format, progress == 0 ? -12 : progress - 12));
        }

        @Override
        public void onStartTrackingTouch(SeekBar bar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar bar) {
            applyWoofer(bar.getProgress());
        }
    }

    private final class LevelListener implements SeekBar.OnSeekBarChangeListener {
        private final int index;

        LevelListener(int index) {
            this.index = index;
        }

        @Override
        public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            int value = index == 3 ? progress * 0x10 : progress;
            levelLabels.get(index).setText(
                    getString(R.string.level_format, index + 1, String.format("%02x", value)));
        }

        @Override
        public void onStartTrackingTouch(SeekBar bar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar bar) {
            applyLevels();
        }
    }
}