package com.vladikshkwok.soundbarcontrol;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Управление Samsung HW-Q600F по SPP.
 *
 * Протокол (подтверждён реверсом прошивки MLC3750):
 *  - EE-кадры: режим (04), сабвуфер (05), эквалайзер (06), DRC (5 байт).
 *  - F3-кадры: страницы (0x34 CH LEVEL, 0x35 TONE, 0x36 SYNC, 0x37 WOOFER, 0x3c EQ),
 *    вверх/вниз (0x1b/0x1c), следующий/предыдущий пункт (0x0c/0x42), Enter (0x40).
 *  - Настройки: меню из 6 пунктов (VOICE ENHANCE, NIGHT MODE, SYNC, SOUND GROUPING,
 *    PRIVATE REAR, VIRTUAL); вверх/вниз спускаются к значению и переключают его.
 *  - Саундбар не отвечает на установки — всё состояние приложение держит само.
 */
public class MainActivity extends Activity {

    private static final String[] MODES = { "STANDARD", "SURROUND", "GAME PRO", "ADAPTIVE", "DTS VIRTUAL:X" };
    private static final int[] MODE_CODES = { 0, 6, 8, 9, 10 };
    private static final String[] EQ_FREQS = { "150 Гц", "300 Гц", "600 Гц", "1,2 кГц", "2,5 кГц", "5 кГц", "10 кГц" };

    // Пункты меню настроек, порядок как на дисплее саундбара.
    private static final int ITEM_VOICE = 0, ITEM_NIGHT = 1, ITEM_SYNC = 2,
            ITEM_GROUPING = 3, ITEM_PRIVATE = 4, ITEM_VIRTUAL = 5;

    /** Пауза между кадрами меню-последовательности, мс. */
    private static final long FRAME_GAP_MS = 60;

    private SoundbarClient client;
    private Spinner deviceSpinner;
    private Button connectButton;
    private TextView statusText;
    private TextView logText;
    private final List<Button> modeButtons = new ArrayList<>();
    private int activeMode = -1;
    private SeekBar wooferBar;
    private TextView wooferValue;
    private final SeekBar[] eqBars = new SeekBar[7];
    private TextView[] eqValues = new TextView[7];

    private SeekBar trebleBar, bassBar, centerBar, frontTopBar, rearBar, syncBar;
    private TextView trebleValue, bassValue, centerValue, frontTopValue, rearValue, syncValue;
    private Switch voiceSwitch, nightSwitch, groupingSwitch, privateRearSwitch, virtualSwitch, drcSwitch;

    // ----- Состояние, которое саундбар не сообщает (приложение держит само) -----
    private int trebleLevel = 0, bassLevel = 0;
    private int centerLevel = 0, frontTopLevel = 0, rearLevel = 0;
    private int syncLevel = 0; // 0..12 (шаг 25 мс, 0..300 мс)
    private boolean voiceOn, nightOn, groupingOn, privateRearOn, virtualOn;

    /** Фоновое выполнение меню-последовательности с паузами между кадрами. */
    private volatile boolean sessionRunning;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        setupDeviceSpinner();
        log("Приложение готово. Нажмите «Подключить».");
    }

    // ---------- UI ----------

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Samsung HW-Q600F");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        LinearLayout conn = new LinearLayout(this);
        conn.setOrientation(LinearLayout.HORIZONTAL);
        deviceSpinner = new Spinner(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        conn.addView(deviceSpinner, sp);
        connectButton = new Button(this);
        connectButton.setText("Подключить");
        connectButton.setOnClickListener(v -> connect());
        conn.addView(connectButton);
        root.addView(conn);

        statusText = new TextView(this);
        statusText.setText("Отключено");
        statusText.setTextSize(13);
        statusText.setPadding(0, dp(6), 0, dp(6));
        root.addView(statusText);

        // --- Режим звука ---
        root.addView(section("РЕЖИМ ЗВУКА"));
        HorizontalScrollView modeScroll = new HorizontalScrollView(this);
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < MODES.length; i++) {
            Button b = new Button(this);
            b.setText(MODES[i]);
            b.setTextSize(12);
            final int code = MODE_CODES[i];
            b.setOnClickListener(v -> setMode(code));
            modeRow.addView(b);
            modeButtons.add(b);
        }
        modeScroll.addView(modeRow);
        root.addView(modeScroll);

        // --- Сабвуфер ---
        root.addView(section("САБВУФЕР (−12 / −6…+6 дБ)"));
        wooferBar = stepBar(-12, 6, 0, (v, commit) -> {
            wooferValue.setText(wooferLabel(v));
            if (commit && client != null && client.isConnected()) client.setWoofer(v);
        });
        wooferValue = valueLabel("0 дБ");
        root.addView(wooferBar);
        root.addView(wooferValue);

        // --- EQ ---
        root.addView(section("ЭКВАЛАЙЗЕР (7 ПОЛОС, −6…+6 дБ, режим STANDARD)"));
        for (int i = 0; i < 7; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = new TextView(this);
            name.setText(EQ_FREQS[i]);
            name.setTextSize(12);
            name.setWidth(dp(64));
            row.addView(name);
            eqBars[i] = stepBar(-6, 6, 0, (v, commit) -> {
                eqValues[idx].setText(fmtLevel(v));
                if (commit) sendEq();
            });
            row.addView(eqBars[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            eqValues[i] = valueLabel("0");
            eqValues[i].setTextSize(12);
            row.addView(eqValues[i]);
            root.addView(row);
        }
        Button eqReset = new Button(this);
        eqReset.setText("Сбросить эквалайзер (0)");
        eqReset.setOnClickListener(v -> {
            for (int i = 0; i < 7; i++) {
                eqBars[i].setProgress(6);
                eqValues[i].setText("0");
            }
            sendEq();
        });
        root.addView(eqReset);

        // --- Тон ---
        root.addView(section("ТОН (TREBLE / BASS, −6…+6 дБ)"));
        trebleBar = stepBar(-6, 6, 0, (v, commit) -> {
            trebleValue.setText(fmtLevel(v));
            if (commit) sendTone(true, v);
        });
        trebleValue = valueLabel("0");
        root.addView(row("ВЧ (TREBLE)", trebleBar, trebleValue));
        bassBar = stepBar(-6, 6, 0, (v, commit) -> {
            bassValue.setText(fmtLevel(v));
            if (commit) sendTone(false, v);
        });
        bassValue = valueLabel("0");
        root.addView(row("НЧ (BASS)", bassBar, bassValue));

        // --- Уровень каналов ---
        root.addView(section("УРОВЕНЬ КАНАЛОВ (−6…+6 дБ)"));
        centerBar = stepBar(-6, 6, 0, (v, commit) -> {
            centerValue.setText(fmtLevel(v));
            if (commit) sendChLevel(0, v);
        });
        centerValue = valueLabel("0");
        root.addView(row("ЦЕНТР", centerBar, centerValue));
        frontTopBar = stepBar(-6, 6, 0, (v, commit) -> {
            frontTopValue.setText(fmtLevel(v));
            if (commit) sendChLevel(1, v);
        });
        frontTopValue = valueLabel("0");
        root.addView(row("ФРОНТ. ТЫЛ ВЕРХ", frontTopBar, frontTopValue));
        rearBar = stepBar(-6, 6, 0, (v, commit) -> {
            rearValue.setText(fmtLevel(v));
            if (commit) sendChLevel(2, v);
        });
        rearValue = valueLabel("0");
        root.addView(row("ТЫЛ (при наличии)", rearBar, rearValue));

        // --- SYNC ---
        root.addView(section("СИНХРОНИЗАЦИЯ (0–300 мс, шаг 25)"));
        syncBar = stepBar(0, 12, 0, (v, commit) -> {
            syncValue.setText((v * 25) + " мс");
            if (commit) sendSync(v);
        });
        syncValue = valueLabel("0 мс");
        root.addView(syncBar);
        root.addView(syncValue);

        // --- Переключатели ---
        root.addView(section("НАСТРОЙКИ ЗВУКА"));
        voiceSwitch = toggle("Голосовое усиление (VOICE ENHANCE)", ITEM_VOICE);
        nightSwitch = toggle("Ночной режим (NIGHT MODE)", ITEM_NIGHT);
        groupingSwitch = toggle("Группировка звука (SOUND GROUPING)", ITEM_GROUPING);
        privateRearSwitch = toggle("Приватный тыл (PRIVATE REAR)", ITEM_PRIVATE);
        virtualSwitch = toggle("Виртуальный объём (VIRTUAL)", ITEM_VIRTUAL);
        root.addView(voiceSwitch);
        root.addView(nightSwitch);
        root.addView(groupingSwitch);
        root.addView(privateRearSwitch);
        root.addView(virtualSwitch);

        drcSwitch = new Switch(this);
        drcSwitch.setText("DRC (скрытая настройка)");
        drcSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (client == null || !client.isConnected()) return;
            // DRC: 5-байтный кадр (в прошивке: [4, 0x0c=ON / 0x0b=OFF, 0,0,0])
            client.send(new byte[] { 4, (byte) (checked ? 0x0c : 0x0b), 0, 0, 0 });
            log("DRC: " + (checked ? "вкл" : "выкл"));
        });
        root.addView(drcSwitch);

        // --- Журнал ---
        root.addView(section("ЖУРНАЛ"));
        logText = new TextView(this);
        logText.setTextSize(12);
        logText.setTextIsSelectable(true);
        root.addView(logText);

        scroll.addView(root);
        return scroll;
    }

    private LinearLayout row(String label, SeekBar bar, TextView value) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12);
        t.setWidth(dp(120));
        l.addView(t);
        l.addView(bar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        l.addView(value);
        return l;
    }

    private TextView section(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(13);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    /**
     * Ползунок, отправляющий команду только при отпускании (committed = true),
     * потому что команды меню — шаговые (один кадр = один шаг).
     */
    private interface OnValueChange { void on(int value, boolean committed); }

    private TextView valueLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setPadding(dp(4), 0, 0, 0);
        return t;
    }

    private SeekBar stepBar(int min, int max, int initial, OnValueChange l) {
        SeekBar b = new SeekBar(this);
        b.setMax(max - min);
        b.setProgress(initial - min);
        b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                l.on(min + progress, false);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                l.on(min + s.getProgress(), true);
            }
        });
        return b;
    }

    private Switch toggle(String label, int item) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setOnCheckedChangeListener((v, checked) -> {
            if (client == null || !client.isConnected()) {
                s.setChecked(!checked);
                return;
            }
            sendToggle(item, checked);
        });
        return s;
    }

    // ---------- действия ----------

    private void setMode(int code) {
        if (client != null && client.isConnected()) client.setMode(code);
        activeMode = code;
        for (int i = 0; i < modeButtons.size(); i++) {
            modeButtons.get(i).setAlpha(MODE_CODES[i] == code ? 1f : 0.5f);
        }
        log("Режим: " + MODES[modeIndexOf(code)]);
    }

    private int modeIndexOf(int code) {
        for (int i = 0; i < MODE_CODES.length; i++) if (MODE_CODES[i] == code) return i;
        return 0;
    }

    private String fmtLevel(int v) {
        if (v > 0) return "+" + v;
        if (v < 0) return "−" + (-v);
        return "0";
    }

    private String wooferLabel(int level) {
        return fmtLevel(level) + " дБ";
    }

    private void sendEq() {
        if (client == null || !client.isConnected()) return;
        byte[] payload = new byte[5];
        for (int i = 0; i < 7; i++) {
            int nibble = eqBars[i].getProgress(); // 0..12 = level+6
            if (i % 2 == 0) payload[i / 2] |= (byte) (nibble << 4);
            else payload[i / 2] |= (byte) nibble;
        }
        client.sendEq(payload);
    }

    /**
     * Меню-последовательность: кадры с паузами, в фоновом потоке.
     * Пока одна последовательность идёт, новые не запускаются.
     */
    private void runSession(String title, Runnable steps) {
        if (client == null || !client.isConnected()) return;
        if (sessionRunning) {
            log("Идёт предыдущая команда, подождите…");
            return;
        }
        sessionRunning = true;
        Thread t = new Thread(() -> {
            try {
                steps.run();
                log(title + ": отправлено");
            } finally {
                sessionRunning = false;
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void frame(Runnable send) {
        send.run();
        try {
            Thread.sleep(FRAME_GAP_MS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * TONE: открываем страницу (F3 0x35), выбираем полосу (0x0c/0x42),
     * шагаем значение (0x1b/0x1c — один кадр = один шаг дисплея), подтверждаем (0x40).
     * Полосы в порядке страницы: TREBLE (индекс 0), BASS (индекс 1).
     */
    private void sendTone(boolean treble, int target) {
        int band = treble ? 0 : 1;
        int current = treble ? trebleLevel : bassLevel;
        runSession("Тон " + (treble ? "ВЧ" : "НЧ") + " → " + fmtLevel(target), () -> {
            frame(() -> client.openTone());
            for (int i = 0; i < band; i++) {
                frame(() -> client.navPrev()); // 0x42 = следующая полоса (арг 0xc)
            }
            int diff = target - current;
            for (int i = 0; i < Math.abs(diff); i++) {
                if (diff > 0) frame(() -> client.adjustUp());
                else frame(() -> client.adjustDown());
            }
            frame(() -> client.sendEnter());
        });
        if (treble) trebleLevel = target; else bassLevel = target;
    }

    /**
     * CH LEVEL: страница (F3 0x34), полосы в порядке: CENTER (0), FRONT TOP (1), REAR (2).
     * Шаг значения = 1 дБ на кадр.
     */
    private void sendChLevel(int band, int target) {
        int current = band == 0 ? centerLevel : band == 1 ? frontTopLevel : rearLevel;
        String[] names = { "Центр", "Фронт. тыл верх", "Тыл" };
        runSession("Уровень " + names[band] + " → " + fmtLevel(target), () -> {
            frame(() -> client.openChLevel());
            for (int i = 0; i < band; i++) {
                frame(() -> client.navPrev());
            }
            int diff = target - current;
            for (int i = 0; i < Math.abs(diff); i++) {
                if (diff > 0) frame(() -> client.adjustUp());
                else frame(() -> client.adjustDown());
            }
            frame(() -> client.sendEnter());
        });
        if (band == 0) centerLevel = target;
        else if (band == 1) frontTopLevel = target;
        else rearLevel = target;
    }

    /**
     * SYNC: через меню настроек (пункт 2). Открыть меню → 2× следующий пункт →
     * спуск к значению → шаги вверх/вниз (уровень 0..12, шаг 25 мс) → Enter.
     */
    private void sendSync(int target) {
        int current = syncLevel;
        runSession("SYNC → " + (target * 25) + " мс", () -> {
            frame(() -> client.openSettings());
            frame(() -> client.navNext());
            frame(() -> client.navNext());
            frame(() -> client.adjustUp()); // спуск с заголовка на строку значения
            int diff = target - current;
            for (int i = 0; i < Math.abs(diff); i++) {
                if (diff > 0) frame(() -> client.adjustUp());
                else frame(() -> client.adjustDown());
            }
            frame(() -> client.sendEnter());
        });
        syncLevel = target;
    }

    /**
     * Переключатель: открыть меню настроек → перейти к пункту (0x0c) →
     * спуск к значению (0x1b) → переключить (0x1b) → Enter.
     * Порядок пунктов: VOICE, NIGHT, SYNC, GROUPING, PRIVATE REAR, VIRTUAL.
     */
    private void sendToggle(int item, boolean checked) {
        String[] names = { "VOICE ENHANCE", "NIGHT MODE", "SYNC", "SOUND GROUPING", "PRIVATE REAR", "VIRTUAL" };
        runSession(names[item] + " → " + (checked ? "ON" : "OFF"), () -> {
            frame(() -> client.openSettings());
            for (int i = 0; i < item; i++) {
                frame(() -> client.navNext());
            }
            frame(() -> client.adjustUp()); // заголовок → строка значения
            frame(() -> client.adjustUp()); // переключить
            frame(() -> client.sendEnter());
        });
        switch (item) {
            case ITEM_VOICE: voiceOn = checked; break;
            case ITEM_NIGHT: nightOn = checked; break;
            case ITEM_GROUPING: groupingOn = checked; break;
            case ITEM_PRIVATE: privateRearOn = checked; break;
            case ITEM_VIRTUAL: virtualOn = checked; break;
        }
    }

    // ---------- подключение ----------

    private void setupDeviceSpinner() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        List<String> names = new ArrayList<>();
        final List<BluetoothDevice> devices = new ArrayList<>();
        if (adapter != null && adapter.isEnabled()) {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            for (BluetoothDevice d : bonded) {
                if (d.getName() != null && d.getName().toUpperCase().contains("Q600F")) {
                    names.add(d.getName());
                    devices.add(d);
                }
            }
        }
        if (names.isEmpty()) {
            names.add("Нет сопряжённых Q600F");
        }
        ArrayAdapter<String> ap = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ap.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        deviceSpinner.setAdapter(ap);
        deviceSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < devices.size()) connectTo(devices.get(position));
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void connect() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { log("Bluetooth не поддерживается"); return; }
        if (!adapter.isEnabled()) {
            adapter.enable();
            log("Включаю Bluetooth…");
            return;
        }
        int pos = deviceSpinner.getSelectedItemPosition();
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        int i = 0;
        for (BluetoothDevice d : bonded) {
            if (d.getName() != null && d.getName().toUpperCase().contains("Q600F")) {
                if (i == pos) { connectTo(d); return; }
                i++;
            }
        }
        Toast.makeText(this, "Сначала сопрягите саундбар в настройках Bluetooth", Toast.LENGTH_LONG).show();
    }

    private void connectTo(BluetoothDevice device) {
        if (client != null) client.disconnect();
        client = new SoundbarClient(device, new SoundbarClient.Callback() {
            @Override public void onStatus(String s) { runOnUiThread(() -> statusText.setText(s)); log(s); }
            @Override public void onState(byte[] data) {
                runOnUiThread(() -> applyState(data));
            }
        });
        client.connect();
    }

    private void applyState(byte[] data) {
        if (data == null || data.length < 7) return;
        int mode = data[5] & 0xff;
        int wooferRaw = data[6] & 0xff;
        int level = wooferRaw <= 5 ? -12 : wooferRaw - 12;
        activeMode = mode;
        for (int i = 0; i < modeButtons.size(); i++) {
            modeButtons.get(i).setAlpha(MODE_CODES[i] == mode ? 1f : 0.5f);
        }
        int pos = level == -12 ? 0 : level + 12;
        wooferBar.setProgress(pos);
        wooferValue.setText(wooferLabel(level));
        log("Состояние: режим=" + MODES[modeIndexOf(mode)] + ", сабвуфер=" + wooferLabel(level));
    }

    private void log(String s) {
        String old = logText.getText().toString();
        String line = s + "\n";
        String next = old + line;
        if (next.length() > 4000) next = next.substring(next.length() - 4000);
        logText.setText(next);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
