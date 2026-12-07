package com.vladikshkwok.soundbarcontrol;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * SPP-клиент саундбара Samsung HW-Q600F поверх RFCOMM-сокета.
 *
 * API: конструктор (устройство, callback), connect() в фоне,
 * send/setMode/setWoofer/sendEq/setDrc/sendMenuKey, disconnect().
 * Состояние приходит через Callback.onState(byte[]): data[5]=код режима,
 * data[6]=raw сабвуфера, data[7]=raw DRC.
 */
public final class SoundbarClient {

    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    /** Кадр-запрос модели: FF ED 02 EE 00 -> ответ ED 06 с именем модели. */
    private static final byte[] IDENTITY_REQUEST = {(byte) 0xFF, (byte) 0xED, 0x02, (byte) 0xEE, 0x00};
    /** Запрос состояния: FF EE 05 01 00 00 00 00 00 -> пакет EE-кадров, конец = EE 0x15. */
    private static final byte[] STATE_REQUEST = {(byte) 0xFF, (byte) 0xEE, 0x05, 0x01, 0, 0, 0, 0, 0};

    /** Callback интерфейса: статус (поток/ошибки), лог кадров и состояние саундбара. */
    public interface Callback {
        void onStatus(String status);

        /** Отладочный лог: каждый принятый кадр (для разбора протокола). */
        void onLog(String line);

        /** data[5]=код режима звука, data[6]=raw сабвуфера (0 = -12, иначе level+12),
         * data[7]=raw DRC (0/1; 0, если саундбар его не сообщал). */
        void onState(byte[] data);
    }

    private final BluetoothDevice device;
    private final Callback callback;

    private volatile BluetoothSocket socket;
    private volatile InputStream input;
    private volatile OutputStream output;
    /** Накопительные байты; пишется и разбирается только читателем. */
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private volatile boolean connected;
    private volatile boolean closed;

    // Уловки состояния, обновляемые читателем.
    private volatile String model;
    private volatile Integer modeCode;
    private volatile Integer wooferRaw;
    /** DRC (EE 0x13): 0 = выкл, 1 = вкл; обновляется эхом кадра саундбара. */
    private volatile Integer drcRaw;
    private final Object modelLock = new Object();

    public SoundbarClient(BluetoothDevice device, Callback callback) {
        this.device = device;
        this.callback = callback;
    }

    /** Подключение в фоне: сокет, определение модели, запрос состояния. */
    public void connect() {
        Thread worker = new Thread(this::connectBackground);
        worker.setDaemon(true);
        worker.start();
    }

    private void connectBackground() {
        try {
            BluetoothSocket s = device.createRfcommSocketToServiceRecord(SPP_UUID);
            try {
                s.connect();
            } catch (IOException secure) {
                s.close();
                s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                s.connect();
            }
            socket = s;
            input = s.getInputStream();
            output = s.getOutputStream();
            connected = true;
            Thread reader = new Thread(this::readLoop);
            reader.setDaemon(true);
            reader.start();

            callback.onStatus("Соединение установлено, определяю модель…");
            send(IDENTITY_REQUEST);
            synchronized (modelLock) {
                long deadline = System.currentTimeMillis() + 3000;
                while (model == null && System.currentTimeMillis() < deadline) {
                    modelLock.wait(50);
                }
            }
            if (model == null) {
                callback.onStatus("Саундбар не сообщил модель");
                return;
            }
            callback.onStatus("Подключено: " + model);
            send(STATE_REQUEST);
            // Периодический опрос состояния: подхватываем изменения, сделанные с пульта.
            Thread poller = new Thread(() -> {
                while (!closed && connected) {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (connected && !closed) {
                        send(STATE_REQUEST);
                    }
                }
            });
            poller.setDaemon(true);
            poller.start();
        } catch (IOException error) {
            connected = false;
            callback.onStatus("Ошибка соединения: " + error.getMessage());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            connected = false;
            callback.onStatus("Подключение прервано");
        }
    }

    public boolean isConnected() {
        return connected;
    }

    /** Фоновое чтение: у BluetoothSocket нет таймаута, данные копятся в очереди. */
    private void readLoop() {
        try {
            byte[] buffer = new byte[256];
            while (!closed) {
                int count = input.read(buffer);
                if (count <= 0) {
                    break;
                }
                pending.write(buffer, 0, count);
                drain();
            }
        } catch (IOException error) {
            // Соединение закрыто.
        } finally {
            connected = false;
            callback.onStatus("Отключено");
        }
    }

    /** Отправка кадра в саундбар (потокобезопасно). */
    public void send(byte[] packet) {
        OutputStream out = output;
        if (out == null) {
            return;
        }
        try {
            synchronized (this) {
                callback.onLog(">> " + hex(packet));
                out.write(packet);
                out.flush();
            }
        } catch (IOException error) {
            callback.onStatus("Ошибка отправки: " + error.getMessage());
        }
    }

    /** Режим звука: EE 04. Коды: 0/6/8/9/10. */
    public void setMode(int code) {
        sendSet(4, code, 0, 0, 0, 0);
    }

    /**
     * Сабвуфер: EE 05. Уровень -12..+6 (допустимы -12 и -6..+6).
     * Сырое значение: -12 -> 0, иначе level+12 (6..18).
     */
    public void setWoofer(int level) {
        int v = level <= -7 ? 0 : level + 12;
        sendSet(5, v, 0, 0, 0, 0);
    }

    /**
     * DRC: EE 0x13 — двухзначная команда (00 = DRC-OFF, 01 = DRC-ON);
     * саундбар отвечает эхом кадра EE 13, состояние подхватывается поллингом.
     */
    public void setDrc(boolean on) {
        sendSet(0x13, on ? 1 : 0, 0, 0, 0, 0);
    }

    /** Эквалайзер: EE 06, пять байт с запечкованными полу-байтами (nibble = level+6). */
    public void sendEq(byte[] payload) {
        if (payload == null || payload.length < 5) {
            return;
        }
        sendSet(6, payload[0], payload[1], payload[2], payload[3], payload[4]);
    }

    /** Синхронизация: EE 0x46, BCD-значение (максимум 0x97; точная шкала уточняется на устройстве). */
    public void setSyncBcd(int bcd) {
        sendSet(0x46, bcd & 0xFF, 0, 0, 0, 0);
    }

    // ---------- F3-команды (кадры ключей 0xF3) ----------

    /** Сырой F3-кадр: keyA2=0xF3, keyB2=cmd, data0/data1. */
    public void sendMenuKey(int cmd, int d0, int d1) {
        sendKeyFrame(0xF3, cmd, d0, d1);
    }

    /** Открыть страницу TONE (F3 0x35 -> страница 0x17). */
    public void openTone() { sendMenuKey(0x35, 0, 0); }

    /** Открыть страницу CH LEVEL (F3 0x34 -> страница 0x10). */
    public void openChLevel() { sendMenuKey(0x34, 0, 0); }

    /** Открыть страницу SYNC (F3 0x36 -> страница 0x0d). */
    public void openSyncPage() { sendMenuKey(0x36, 0, 0); }

    /** Открыть страницу сабвуфера (F3 0x37 -> страница 4). */
    public void openWooferPage() { sendMenuKey(0x37, 0, 0); }

    /** Открыть эквалайзер (F3 0x3c). */
    public void openEq() { sendMenuKey(0x3c, 0, 0); }

    /** Открыть сервис-монитор (F5 0x47): в прошивке там пункт «U TST» / SPEAKER UNIT TEST. */
    public void openServiceMonitor() { sendMenuItem(0x47, 0); }

    /** Вверх/увеличить значение (F3 0x1b): в меню — заголовок→значение, на значении — флип/инкремент. */
    public void adjustUp() { sendMenuKey(0x1b, 0, 0); }

    /** Вниз/уменьшить значение (F3 0x1c): в меню — заголовок→значение, на значении — флип/декремент. */
    public void adjustDown() { sendMenuKey(0x1c, 0, 0); }

    /** Следующий пункт меню (F3 0x0c -> клавиша 0x0b, 0x111ae4(1)); в TONE/CH LEVEL/EQ — предыдущая полоса. */
    public void navNext() { sendMenuKey(0x0c, 0, 0); }

    /** Предыдущий пункт меню (F3 0x42 -> клавиша 0x0c, 0x111ae4(0)); в TONE/CH LEVEL/EQ — следующая полоса. */
    public void navPrev() { sendMenuKey(0x42, 0, 0); }

    /** Enter/подтвердить (F3 0x40): фиксирует значение и закрывает контекст редактирования. */
    public void sendEnter() { sendMenuKey(0x40, 0, 0); }

    // ---------- F5-кадры (пункты меню) ----------

    /** Кадр меню-пункта: keyA2=0xF5, keyB2=item, data0 = под-значение.
     *  Рабочие пункты: 0x46 = SYNC (sub = BCD-значение), 0x47 = сервис-монитор,
     *  0x48 = страница «OFF». Остальные известные пункты закрывают меню. */
    public void sendMenuItem(int item, int sub) {
        sendKeyFrame(0xF5, item, sub, 0);
    }

    /** Попытка открытия меню настроек (кандидат, проверяется на устройстве). */
    public void openSettings() { sendMenuItem(0x19, 0); }

    /** generic ключевой кадр: [1f][len1][00][00][1f][len2][kA2][kB2][d0][d1][xor2][xor1]. */
    private void sendKeyFrame(int keyA2, int keyB2, int d0, int d1) {
        int data0 = d0 & 0xFF;
        int data1 = d1 & 0xFF;
        int len2 = (2 + 1) * 8 + 4; // strlen2 = 2 -> 28
        int xor2 = len2 ^ keyA2 ^ keyB2 ^ data0 ^ data1;
        int strlenInner = 5 + 2; // [1f][len2][kA2][kB2][xor2] = 5 + 2 data
        int len1 = (strlenInner + 1) * 8 + 4; // 68
        int xor1 = len1 ^ 0x00 ^ 0x00 ^ 0x1F ^ len2 ^ keyA2 ^ keyB2 ^ data0 ^ data1 ^ xor2;
        send(new byte[]{
                (byte) 0x1F, (byte) len1, 0x00, 0x00,
                (byte) 0x1F, (byte) len2, (byte) keyA2, (byte) keyB2,
                (byte) data0, (byte) data1,
                (byte) xor2, (byte) xor1
        });
    }

    public void disconnect() {
        closed = true;
        connected = false;
        BluetoothSocket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // Уже закрыт.
            }
        }
    }

    private void sendSet(int command, int b0, int b1, int b2, int b3, int b4) {
        send(new byte[]{(byte) 0xFF, (byte) 0xEE, 0x05, (byte) command,
                (byte) b0, (byte) b1, (byte) b2, (byte) b3, (byte) b4});
    }

    /** Кадр протокола: FF &lt;маркер ED|EE&gt; &lt;длина&gt; &lt;команда&gt; &lt;полезная нагрузка&gt;. */
    private static final class Frame {
        final int marker;
        final int command;
        final byte[] payload;

        Frame(int marker, int command, byte[] payload) {
            this.marker = marker;
            this.command = command;
            this.payload = payload;
        }

        String text() {
            int end = 0;
            while (end < payload.length && payload[end] != 0) {
                end++;
            }
            return new String(payload, 0, end, StandardCharsets.US_ASCII);
        }
    }

    /** Обработка накопленных байтов: разбор кадров ED/EE, обновление состояния. */
    private void drain() {
        byte[] buffer = pending.toByteArray();
        int consumed = 0;
        while (buffer.length - consumed >= 3) {
            int marker = buffer[consumed + 1] & 0xFF;
            int length = buffer[consumed + 2] & 0xFF;
            if (buffer[consumed] != (byte) 0xFF || (marker != 0xED && marker != 0xEE) || length == 0) {
                consumed++;
                continue;
            }
            int size = length + (marker == 0xEE ? 4 : 3);
            if (buffer.length - consumed < size) {
                break;
            }
            int command = buffer[consumed + 3] & 0xFF;
            byte[] payload = new byte[size - 4];
            System.arraycopy(buffer, consumed + 4, payload, 0, payload.length);
            consumed += size;
            handleFrame(marker, command, payload);
        }
        pending.reset();
        pending.write(buffer, consumed, buffer.length - consumed);
    }

    private void handleFrame(int marker, int command, byte[] payload) {
        callback.onLog(String.format("<< %02X %02X [%s]", marker, command, hex(payload)));
        if (marker == 0xED && command == 0x06) {
            model = payloadText(payload);
            synchronized (modelLock) {
                modelLock.notifyAll();
            }
            return;
        }
        if (marker != 0xEE || payload.length == 0) {
            return;
        }
        switch (command) {
            case 4:
                modeCode = payload[0] & 0xFF;
                publishState(command);
                break;
            case 5:
                wooferRaw = payload[0] & 0xFF;
                publishState(command);
                break;
            case 0x13:
                drcRaw = payload[0] & 0xFF;
                publishState(command);
                break;
            case 0x15:
                publishState(command);
                break;
            default:
                break;
        }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    /**
     * Публикация состояния; data[0]=команда-триггер (UI сверяет DRC только по 0x13,
     * чтобы эхо EE 04 до прихода EE 13 не дёргало переключатель).
     */
    private void publishState(int trigger) {
        Integer mode = modeCode;
        if (mode == null) {
            return;
        }
        int woofer = wooferRaw == null ? 0 : wooferRaw;
        byte[] data = new byte[8];
        data[0] = (byte) trigger;
        data[5] = mode.byteValue();
        data[6] = (byte) woofer;
        data[7] = drcRaw == null ? 0 : drcRaw.byteValue();
        callback.onState(data);
    }

    private String payloadText(byte[] payload) {
        int end = 0;
        while (end < payload.length && payload[end] != 0) {
            end++;
        }
        return new String(payload, 0, end, StandardCharsets.US_ASCII);
    }
}
