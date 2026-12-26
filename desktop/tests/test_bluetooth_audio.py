"""No hardware access. Simulate Windows rebuilding Bluetooth audio endpoints."""
import ctypes
from types import SimpleNamespace
from threading import Event
import unittest
from unittest.mock import Mock, patch

from pycaw.constants import AudioDeviceState
from xm5_desktop import bluetooth_audio as audio


class BluetoothAudioTests(unittest.TestCase):
    def setUp(self):
        self.mac = "AABBCCDDEEFF"
        self.active = self.endpoint(self.mac, AudioDeviceState.Active)
        self.lost = self.endpoint(self.mac, AudioDeviceState.Unplugged)
        self.other = self.endpoint("001122334455", AudioDeviceState.Unplugged)
        self.cancel = Mock(spec=Event)
        self.cancel.wait.return_value = self.cancel.is_set.return_value = False

    def endpoint(self, mac, state):
        return SimpleNamespace(state=state, FriendlyName="Headphones (WH-1000XM5)",
                               properties={"address": "BTHENUM\\" + mac})

    def test_driver_request_is_oneshot_reconnect_never_disconnect(self):
        # Ksmedia.h defines reconnect and disconnect as adjacent ids 0 and 1.
        adapter_id = ctypes.create_unicode_buffer("mock-adapter")
        endpoint, topology, adapter, control = Mock(), Mock(), Mock(), Mock()
        endpoint._dev.Activate.return_value.QueryInterface.return_value = topology
        topology.GetConnector.return_value.GetDeviceIdConnectedTo.return_value = ctypes.addressof(adapter_id)
        adapter.Activate.return_value.QueryInterface.return_value = control
        with patch.object(audio.AudioUtilities, "GetDeviceEnumerator") as enumerator, \
                patch.object(audio, "windll") as win:
            enumerator.return_value.GetDevice.return_value = adapter
            audio.request_reconnect(endpoint)
            enumerator.return_value.GetDevice.assert_called_once_with("mock-adapter")
            win.ole32.CoTaskMemFree.assert_called_once()
        pointer, size, data, length = control.KsProperty.call_args.args
        request = pointer._obj
        self.assertEqual(str(request.set), "{7FA06C40-B8F6-4C7E-8556-E8C33A12E54D}")
        self.assertEqual((request.id, request.flags, size, data, length), (0, 1, 24, None, 0))

    def test_driver_ack_does_not_end_recovery_until_audio_is_active(self):
        with patch.object(audio.AudioUtilities, "GetAllDevices", side_effect=[
                [self.active], [self.other, self.lost], [self.lost], [self.active]]), \
                patch.object(audio, "request_reconnect") as request:
            self.assertTrue(audio.restore_audio(self.mac, False, self.cancel))
            self.assertEqual([call.args[0] for call in request.call_args_list], [self.lost, self.lost])

    def test_never_claim_an_unrelated_or_previously_disconnected_output(self):
        with patch.object(audio.AudioUtilities, "GetAllDevices", return_value=[self.other, self.lost]), \
                patch.object(audio, "request_reconnect") as request:
            audio.restore_audio(self.mac, False, self.cancel)
            self.cancel.wait.return_value = True
            audio.restore_audio(self.mac, True, self.cancel)
            request.assert_not_called()

    def test_unsupported_driver_stops_and_reports_failure(self):
        with patch.object(audio.AudioUtilities, "GetAllDevices", return_value=[self.lost]), \
                patch.object(audio, "request_reconnect", side_effect=OSError()) as request:
            self.assertFalse(audio.restore_audio(self.mac, True, self.cancel))
            self.assertLessEqual(request.call_count, 4)
