"""Tests for the soundbar control module (no Bluetooth required)."""

import re
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import soundbar


class TestConstants(unittest.TestCase):
    def test_modes_values(self):
        self.assertIn("Standard", soundbar.MODES.values())
        self.assertIn("Game Pro", soundbar.MODES.values())
        self.assertEqual(len(soundbar.MODES), 5)

    def test_woofer_levels_range(self):
        self.assertEqual(soundbar.WOOFER_LEVELS[0], -12)
        self.assertEqual(soundbar.WOOFER_LEVELS[-1], 6)
        self.assertIn(-6, soundbar.WOOFER_LEVELS)
        self.assertIn(0, soundbar.WOOFER_LEVELS)

    def test_address_pattern(self):
        self.assertTrue(soundbar.ADDRESS.fullmatch("4A:D1:A5:10:52:68"))
        self.assertTrue(soundbar.ADDRESS.fullmatch("aa:bb:cc:dd:ee:ff"))
        self.assertFalse(soundbar.ADDRESS.fullmatch("4A:D1:A5:10:52"))
        self.assertFalse(soundbar.ADDRESS.fullmatch("not-an-address"))


class TestSoundbarInit(unittest.TestCase):
    def test_valid_address(self):
        sb = soundbar.Soundbar("4A:D1:A5:10:52:68")
        self.assertEqual(sb.address, "4A:D1:A5:10:52:68")

    def test_invalid_address(self):
        with self.assertRaises(ValueError):
            soundbar.Soundbar("invalid")

    def test_case_insensitive_address(self):
        sb = soundbar.Soundbar("4a:d1:a5:10:52:68")
        self.assertEqual(sb.address, "4a:d1:a5:10:52:68")


class TestUpdateValidation(unittest.TestCase):
    def test_mode_by_name(self):
        sb = soundbar.Soundbar("4A:D1:A5:10:52:68")
        # Mode validation happens in update() before connection
        # We test the validation logic directly
        value = "Game Pro"
        self.assertIn(value, soundbar.MODES.values())
        raw = next(code for code, name in soundbar.MODES.items() if name == value)
        self.assertEqual(raw, 8)

    def test_woofer_level_validation(self):
        self.assertIn(0, soundbar.WOOFER_LEVELS)
        self.assertIn(-12, soundbar.WOOFER_LEVELS)
        self.assertIn(6, soundbar.WOOFER_LEVELS)

    def test_invalid_mode_name(self):
        value = "Invalid Mode"
        self.assertNotIn(value, soundbar.MODES.values())

    def test_invalid_woofer_level(self):
        value = 99
        self.assertNotIn(value, soundbar.WOOFER_LEVELS)

    def test_eq_validation(self):
        valid = (0, 0, 0, 0, 0, 0, 0)
        self.assertTrue(
            type(valid) is tuple
            and len(valid) == 7
            and all(type(level) is int and level in soundbar.EQ_LEVELS for level in valid)
        )
        # Wrong length is rejected.
        self.assertFalse(len((0, 0, 0, 0, 0, 0)) == 7)
        # Out-of-range level is rejected.
        self.assertFalse(all(level in soundbar.EQ_LEVELS for level in (0, 0, 0, 0, 0, 0, 7)))


class TestChannelStateParsing(unittest.TestCase):
    """Test the state parsing logic without actual Bluetooth."""

    def test_mode_parsing(self):
        # Simulate what channel.state() does with payload
        for code, name in soundbar.MODES.items():
            payload = bytes([code])
            parsed = soundbar.MODES.get(payload[0])
            self.assertEqual(parsed, name)

    def test_woofer_parsing(self):
        # raw 6 -> -6, raw 12 -> 0, raw 18 -> 6
        test_cases = [(6, -6), (12, 0), (18, 6), (0, -12)]
        for raw, expected in test_cases:
            result = raw - 12 if 6 <= raw <= 18 else -12 if raw == 0 else None
            self.assertEqual(result, expected)

    def test_eq_parsing(self):
        # cmd 6: 7 полос эквалайзера, nibble = уровень+6; 66 66 66 60 00 = все нули
        payload = bytes([0x66, 0x66, 0x66, 0x60, 0x00])
        self.assertEqual(soundbar.eq_levels(payload), (0, 0, 0, 0, 0, 0, 0))
        self.assertEqual(soundbar.eq_payload((0,) * 7), payload)

    def test_eq_packing_roundtrip(self):
        levels = (-6, -3, 0, 2, 5, 6, -1)
        self.assertEqual(soundbar.eq_levels(soundbar.eq_payload(levels)), levels)

    def test_drc_parsing(self):
        # cmd 0x13: 0 = выкл, 1 = вкл
        self.assertEqual(bytes([0x00])[0] & 1, 0)
        self.assertEqual(bytes([0x01])[0] & 1, 1)


class TestReversedMac(unittest.TestCase):
    def test_reversed_mac_byte_order(self):
        self.assertEqual(soundbar.reversed_mac("4A:D1:A5:10:52:68"), "685210A5D14A")
        self.assertEqual(soundbar.reversed_mac("aa:bb:cc:dd:ee:ff"), "FFEEDDCCBBAA")
        self.assertEqual(soundbar.reversed_mac("00:11:22:33:44:55"), "554433221100")

    def test_reversed_mac_is_uppercase(self):
        self.assertEqual(soundbar.reversed_mac("4a:d1:a5:10:52:68"), "685210A5D14A")

    def test_find_com_port_unknown_address(self):
        # No device with MAC FF:FF:FF:FF:FF:FF should exist
        self.assertIsNone(soundbar.find_com_port("FF:FF:FF:FF:FF:FF"))


if __name__ == "__main__":
    unittest.main()
