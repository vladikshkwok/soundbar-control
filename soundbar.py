"""Windows Bluetooth Classic client for the Samsung HW-Q600F."""

import ctypes
import re
import serial
import sys
import time
import uuid
from contextlib import contextmanager
from ctypes import wintypes
from serial.tools import list_ports


SPP_UUID = uuid.UUID("00001101-0000-1000-8000-00805f9b34fb")
IDENTITY = bytes.fromhex("ff ed 02 ee 00")
STATE = bytes.fromhex("ff ee 05 01 00 00 00 00 00")
MODES = {0: "Standard", 6: "Surround Sound", 8: "Game Pro", 9: "Adaptive Sound", 10: "DTS Virtual:X"}
WOOFER_LEVELS = (-12, *range(-6, 7))
EQ_BANDS = ("150 Hz", "300 Hz", "600 Hz", "1.2 kHz", "2.5 kHz", "5 kHz", "10 kHz")
EQ_LEVELS = range(-6, 7)
ADDRESS = re.compile(r"(?:[0-9a-f]{2}:){5}[0-9a-f]{2}", re.IGNORECASE)
BAUD_RATE = 115200
RECV_TIMEOUT = 0.6


def reversed_mac(address):
    """'4A:D1:A5:10:52:68' -> '685210A5D14A', как в hwid службы BTHENUM."""
    mac = address.replace(":", "")
    pairs = [mac[index:index + 2] for index in range(0, len(mac), 2)]
    return "".join(reversed(pairs)).upper()


def eq_payload(levels):
    """7 уровней −6…+6 -> пять байт EE 06 (nibble = level+6, чётная полоса — старший)."""
    payload = bytearray(5)
    for index, level in enumerate(levels):
        nibble = level + 6
        if index % 2 == 0:
            payload[index // 2] |= nibble << 4
        else:
            payload[index // 2] |= nibble
    return bytes(payload)


def eq_levels(payload):
    """Пять байт EE 06 -> 7 уровней −6…+6."""
    levels = []
    for index in range(7):
        nibble = (payload[index // 2] >> 4) & 0xF if index % 2 == 0 else payload[index // 2] & 0xF
        levels.append(nibble - 6)
    return tuple(levels)


def find_com_port(address):
    """COM-порт SPP-службы саундбара; Windows создаёт его автоматически."""
    target = reversed_mac(address)
    for port in list_ports.comports():
        hardware_id = (port.hwid or "").upper()
        if target in hardware_id and "1101" in hardware_id:
            return port.device
    return None


class BluetoothAddress(ctypes.Structure):
    _pack_ = 1
    _fields_ = [
        ("family", wintypes.USHORT),
        ("device", ctypes.c_uint64),
        ("service", ctypes.c_ubyte * 16),
        ("port", wintypes.ULONG),
    ]


@contextmanager
def bluetooth_connection(address):
    if sys.platform != "win32":
        raise RuntimeError("Bluetooth-подключение реализовано для Windows")
    port = find_com_port(address)
    if port is not None:
        try:
            serial_port = serial.Serial(port, BAUD_RATE, timeout=RECV_TIMEOUT)
        except (serial.SerialException, OSError):
            serial_port = None
        if serial_port is not None:
            try:
                yield SerialChannel(serial_port)
            finally:
                serial_port.close()
            return
    winsock = ctypes.WinDLL("ws2_32")
    handle = ctypes.c_size_t
    signatures = {
        "WSAStartup": ([wintypes.WORD, ctypes.c_void_p], ctypes.c_int),
        "socket": ([ctypes.c_int] * 3, handle),
        "connect": ([handle, ctypes.POINTER(BluetoothAddress), ctypes.c_int], ctypes.c_int),
        "setsockopt": ([handle, ctypes.c_int, ctypes.c_int, ctypes.c_void_p, ctypes.c_int], ctypes.c_int),
        "send": ([handle, ctypes.c_void_p, ctypes.c_int, ctypes.c_int], ctypes.c_int),
        "recv": ([handle, ctypes.c_void_p, ctypes.c_int, ctypes.c_int], ctypes.c_int),
        "closesocket": ([handle], ctypes.c_int),
    }
    for name, (arguments, result) in signatures.items():
        function = getattr(winsock, name)
        function.argtypes = arguments
        function.restype = result

    startup = winsock.WSAStartup(0x0202, ctypes.create_string_buffer(1024))
    if startup:
        raise OSError(startup, "Winsock startup")
    connection = winsock.socket(32, 1, 3)  # AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM
    invalid_socket = ctypes.c_size_t(-1).value
    try:
        if connection == invalid_socket:
            raise OSError(winsock.WSAGetLastError(), "RFCOMM socket")
        service = (ctypes.c_ubyte * 16).from_buffer_copy(SPP_UUID.bytes_le)
        destination = BluetoothAddress(32, int(address.replace(":", ""), 16), service, 0)
        if winsock.connect(connection, ctypes.byref(destination), ctypes.sizeof(destination)):
            raise OSError(winsock.WSAGetLastError(), "RFCOMM connection")
        timeout = wintypes.DWORD(600)
        for option in (0x1005, 0x1006):  # SO_SNDTIMEO, SO_RCVTIMEO
            if winsock.setsockopt(connection, 0xFFFF, option, ctypes.byref(timeout), ctypes.sizeof(timeout)):
                raise OSError(winsock.WSAGetLastError(), "RFCOMM timeout")
        yield WinsockChannel(winsock, connection)
    finally:
        if connection != invalid_socket:
            winsock.closesocket(connection)
        winsock.WSACleanup()


class Channel:
    """Разбор кадров SPP-протокола; транспорт задают наследники."""

    def __init__(self):
        self.pending = bytearray()

    def send(self, packet):
        raise NotImplementedError

    def recv(self, size):
        raise NotImplementedError

    def packets(self):
        deadline = time.monotonic() + 2.5
        while time.monotonic() < deadline:
            while len(self.pending) >= 3:
                marker, length = self.pending[1:3]
                if self.pending[0] != 0xFF or marker not in (0xED, 0xEE) or length == 0:
                    del self.pending[0]
                    continue
                size = length + (4 if marker == 0xEE else 3)
                if len(self.pending) < size:
                    break
                frame = bytes(self.pending[3:size])
                del self.pending[:size]
                yield marker, frame[0], frame[1:]
            data = self.recv(256)
            if data:
                self.pending.extend(data)
                continue
            return

    def identify(self):
        self.send(IDENTITY)
        for namespace, command, payload in self.packets():
            if namespace == 0xED and command == 0x06:
                return payload.split(b"\0", 1)[0].decode("ascii")
        raise TimeoutError("Саундбар не сообщил модель")

    def state(self):
        self.send(STATE)
        values = {}
        for namespace, command, payload in self.packets():
            if namespace != 0xEE or not payload:
                continue
            if command == 4:
                values["mode"] = MODES.get(payload[0])
            if command == 5:
                raw = payload[0]
                values["woofer"] = raw - 12 if 6 <= raw <= 18 else -12 if raw == 0 else None
            if command == 6:
                # Семь полос эквалайзера (EE 06): nibble = уровень+6, чётная полоса — старший.
                values["eq"] = eq_levels(payload)
            if command == 0x13:
                values["drc"] = payload[0] & 1
            if command == 0x15 and {"mode", "woofer"} <= values.keys():
                return values
        raise TimeoutError("Саундбар не подтвердил текущее состояние")


class SerialChannel(Channel):
    def __init__(self, port):
        super().__init__()
        self.port = port

    def send(self, packet):
        self.port.write(packet)
        self.port.flush()

    def recv(self, size):
        return self.port.read(size)


class WinsockChannel(Channel):
    def __init__(self, winsock, connection):
        super().__init__()
        self.winsock = winsock
        self.connection = connection

    def send(self, packet):
        if self.winsock.send(self.connection, packet, len(packet), 0) != len(packet):
            raise OSError(self.winsock.WSAGetLastError(), "RFCOMM send")

    def recv(self, size):
        buffer = ctypes.create_string_buffer(size)
        count = self.winsock.recv(self.connection, buffer, size, 0)
        if count > 0:
            return buffer.raw[:count]
        if count < 0:
            error = self.winsock.WSAGetLastError()
            if error != 10060:
                raise OSError(error, "RFCOMM receive")
        return b""


class Soundbar:
    def __init__(self, address):
        if not ADDRESS.fullmatch(address):
            raise ValueError("Укажи Bluetooth-адрес в формате XX:XX:XX:XX:XX:XX")
        self.address = address

    def read(self):
        with bluetooth_connection(self.address) as channel:
            self.check_model(channel)
            return channel.state()

    def update(self, setting, value):
        if setting == "mode" and type(value) is str and value in MODES.values():
            command = 4
            payload = (next(code for code, name in MODES.items() if name == value), 0, 0, 0, 0)
        elif setting == "woofer" and type(value) is int and value in WOOFER_LEVELS:
            command = 5
            payload = (0 if value == -12 else value + 12, 0, 0, 0, 0)
        elif (
            setting == "eq"
            and type(value) is tuple
            and len(value) == 7
            and all(type(level) is int and level in EQ_LEVELS for level in value)
        ):
            command = 6
            payload = eq_payload(value)
        elif setting == "drc" and type(value) is bool:
            command = 0x13
            payload = (1 if value else 0, 0, 0, 0, 0)
        else:
            raise ValueError("Недопустимая настройка или значение")

        packet = bytes((0xFF, 0xEE, 5, command)) + bytes(payload)
        with bluetooth_connection(self.address) as channel:
            self.check_model(channel)
            state = channel.state()
            if state.get(setting) == value:
                return state
            channel.send(packet)
            for _ in range(2):
                time.sleep(0.25)
                state = channel.state()
                if state.get(setting) == value:
                    return state
        raise TimeoutError("Саундбар не подтвердил новое значение. Проверь текущее состояние")

    @staticmethod
    def check_model(channel):
        if channel.identify() != "HW-Q600F":
            raise ValueError("Bluetooth-устройство не подтвердило модель HW-Q600F")


def main():
    import argparse

    parser = argparse.ArgumentParser(description="Управление саундбаром Samsung HW-Q600F по Bluetooth")
    parser.add_argument("address", help="Bluetooth-адрес саундбара (XX:XX:XX:XX:XX:XX)")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("read", help="текущее состояние")
    sub.add_parser("modes", help="доступные режимы")
    sub.add_parser("woofer-range", help="доступные уровни сабвуфера")

    mode_parser = sub.add_parser("mode", help="установить режим звука")
    mode_parser.add_argument("value", help=f"один из: {', '.join(MODES.values())}")

    woofer_parser = sub.add_parser("woofer", help="установить уровень сабвуфера")
    woofer_parser.add_argument("value", type=int, help=f"от {WOOFER_LEVELS[0]} до {WOOFER_LEVELS[-1]}")

    eq_parser = sub.add_parser("eq", help="установить 7 полос эквалайзера (−6…+6)")
    eq_parser.add_argument(
        "values",
        type=int,
        nargs=7,
        metavar="L0 L1 L2 L3 L4 L5 L6",
        help="уровни полос 150 Гц, 300 Гц, 600 Гц, 1,2 кГц, 2,5 кГц, 5 кГц, 10 кГц от −6 до +6",
    )

    drc_parser = sub.add_parser("drc", help="включить/выключить DRC (кадр EE 13)")
    drc_parser.add_argument("value", type=int, choices=(0, 1), help="0 — выкл, 1 — вкл")

    args = parser.parse_args()
    soundbar = Soundbar(args.address)

    try:
        if args.command == "read":
            state = soundbar.read()
            print(f"Режим: {state.get('mode') or 'неизвестно'}")
            woofer = state.get("woofer")
            print(f"Сабвуфер: {woofer if woofer is not None else 'неизвестно'}")
            eq = state.get("eq")
            print("Эквалайзер: " + (" ".join(str(level) for level in eq) if eq else "неизвестно"))
        elif args.command == "modes":
            for name in MODES.values():
                print(name)
        elif args.command == "woofer-range":
            print(", ".join(str(v) for v in WOOFER_LEVELS))
        elif args.command == "mode":
            state = soundbar.update("mode", args.value)
            print(f"Режим: {state.get('mode')}")
        elif args.command == "woofer":
            state = soundbar.update("woofer", args.value)
            print(f"Сабвуфер: {state.get('woofer')}")
        elif args.command == "eq":
            state = soundbar.update("eq", tuple(args.values))
            print("Эквалайзер: " + " ".join(str(level) for level in state["eq"]))
        elif args.command == "drc":
            state = soundbar.update("drc", bool(args.value))
            print("DRC: " + ("вкл" if state.get("drc") else "выкл"))
    except (OSError, ValueError, TimeoutError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
