package com.vladikshkwok.soundbarcontrol;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** SPP-клиент саундбара Samsung HW-Q600F поверх RFCOMM-сокета. */
public final class SoundbarClient implements AutoCloseable {

    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    public static final String MODEL = "HW-Q600F";
    /** Режимы звука: код протокола -> отображаемое имя (cmd 4). */
    public static final String[] MODE_NAMES = {"Standard", "Surround Sound", "Game Pro", "Adaptive Sound", "DTS Virtual:X"};
    public static final int[] MODE_CODES = {0, 6, 8, 9, 10};

    private static final byte[] IDENTITY_REQUEST = {(byte) 0xFF, (byte) 0xED, 0x02, (byte) 0xEE, 0x00};
    private static final byte[] STATE_REQUEST = {(byte) 0xFF, (byte) 0xEE, 0x05, 0x01, 0, 0, 0, 0, 0};

    private final BluetoothSocket socket;
    private final InputStream input;
    private final OutputStream output;
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final LinkedBlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
    private volatile boolean closed;

    private SoundbarClient(BluetoothSocket socket) throws IOException {
        this.socket = socket;
        this.input = socket.getInputStream();
        this.output = socket.getOutputStream();
        Thread reader = new Thread(this::readLoop);
        reader.setDaemon(true);
        reader.start();
    }

    /** Фоновое чтение: у BluetoothSocket нет таймаута, поэтому данные копятся в очереди. */
    private void readLoop() {
        try {
            byte[] buffer = new byte[256];
            while (!closed) {
                int count = input.read(buffer);
                if (count <= 0) {
                    break;
                }
                incoming.put(java.util.Arrays.copyOf(buffer, count));
            }
        } catch (IOException | InterruptedException error) {
            // Соединение закрыто или поток прерван.
        } finally {
            closed = true;
        }
    }

    public static SoundbarClient connect(BluetoothDevice device) throws IOException {
        BluetoothSocket socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
        try {
            socket.connect();
        } catch (IOException secure) {
            socket.close();
            socket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            socket.connect();
        }
        return new SoundbarClient(socket);
    }

    /** Модель саундбара из кадра ED 06; бросает IOException, если модель не получена. */
    public String identify() throws IOException {
        send(IDENTITY_REQUEST);
        for (Frame frame : readFrames()) {
            if (frame.marker == 0xED && frame.command == 0x06) {
                return frame.text();
            }
        }
        throw new IOException("Саундбар не сообщил модель");
    }

    /** Текущее состояние: режим (код), сабвуфер (-12..6), уровни каналов (5 байт). */
    public State state() throws IOException {
        send(STATE_REQUEST);
        State state = new State();
        for (Frame frame : readFrames()) {
            if (frame.marker != 0xEE || frame.payload.length == 0) {
                continue;
            }
            switch (frame.command) {
                case 4:
                    state.modeCode = frame.payload[0] & 0xFF;
                    break;
                case 5: {
                    int raw = frame.payload[0] & 0xFF;
                    state.woofer = raw >= 6 && raw <= 18 ? raw - 12 : raw == 0 ? -12 : null;
                    break;
                }
                case 6:
                    if (frame.payload.length >= 5) {
                        state.levels = new int[5];
                        for (int index = 0; index < 5; index++) {
                            state.levels[index] = frame.payload[index] & 0xFF;
                        }
                    }
                    break;
                case 0x15:
                    if (state.modeCode != null && state.woofer != null) {
                        return state;
                    }
                    break;
                default:
                    break;
            }
        }
        throw new IOException("Саундбар не подтвердил текущее состояние");
    }

    public void setMode(int code) throws IOException {
        sendSet(4, code, 0, 0, 0, 0);
    }

    /** Сырое значение: 0 = -12, иначе уровень + 12. */
    public void setWoofer(int raw) throws IOException {
        sendSet(5, raw, 0, 0, 0, 0);
    }

    /** Пять байт уровней каналов; порядок байтов = как в протоколе (b0..b4). */
    public void setLevels(int b0, int b1, int b2, int b3, int b4) throws IOException {
        sendSet(6, b0, b1, b2, b3, b4);
    }

    private void sendSet(int command, int b0, int b1, int b2, int b3, int b4) throws IOException {
        send(new byte[]{(byte) 0xFF, (byte) 0xEE, 0x05, (byte) command,
                (byte) b0, (byte) b1, (byte) b2, (byte) b3, (byte) b4});
    }

    private void send(byte[] packet) throws IOException {
        output.write(packet);
        output.flush();
    }

    /** Кадр протокола: FF <маркер ED|EE> <длина> <команда> <полезная нагрузка>. */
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

    /** Чтение кадров: парсинг, затем ожидание данных с таймаутом 600 мс (как RECV_TIMEOUT). */
    private Frame[] readFrames() throws IOException {
        List<Frame> frames = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 2500;
        while (System.currentTimeMillis() < deadline) {
            parseFrames(frames);
            long wait = Math.max(0, Math.min(600, deadline - System.currentTimeMillis()));
            byte[] chunk;
            try {
                chunk = incoming.poll(wait, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
            if (chunk == null) {
                break;
            }
            pending.write(chunk);
        }
        parseFrames(frames);
        return frames.toArray(new Frame[0]);
    }

    private void parseFrames(List<Frame> frames) {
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
            frames.add(new Frame(marker, command, payload));
            consumed += size;
        }
        pending.reset();
        pending.write(buffer, consumed, buffer.length - consumed);
    }

    /** Состояние саундбара; поля равны null, если не получены. */
    public static final class State {
        public Integer modeCode;
        public Integer woofer;
        public int[] levels;

        public String modeName() {
            if (modeCode == null) {
                return null;
            }
            for (int index = 0; index < MODE_CODES.length; index++) {
                if (MODE_CODES[index] == modeCode) {
                    return MODE_NAMES[index];
                }
            }
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}