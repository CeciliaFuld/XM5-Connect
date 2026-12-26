"""Restore a previously connected XM5 render endpoint after a codec restart."""

from ctypes import HRESULT, POINTER, Structure, byref, c_void_p, sizeof, windll, wstring_at
from ctypes.wintypes import BOOL, DWORD, UINT
import re
import time

from comtypes import CLSCTX_ALL, COMMETHOD, COMError, GUID, IUnknown
from pycaw.constants import AudioDeviceState, DEVICE_STATE, EDataFlow
from pycaw.pycaw import AudioUtilities


# The SDK's devicetopology.h and ksproxy.h interfaces, in vtable order through
# the last method we call. GetDeviceIdConnectedTo returns CoTaskMemAlloc memory.
class IConnector(IUnknown):
    _iid_ = GUID("{9C2C4058-23F5-41DE-877A-DF3AF236A09E}")
    _methods_ = [
        COMMETHOD([], HRESULT, "GetType", (["out"], POINTER(UINT), "kind")),
        COMMETHOD([], HRESULT, "GetDataFlow", (["out"], POINTER(UINT), "flow")),
        COMMETHOD([], HRESULT, "ConnectTo", (["in"], c_void_p, "other")),
        COMMETHOD([], HRESULT, "Disconnect"),
        COMMETHOD([], HRESULT, "IsConnected", (["out"], POINTER(BOOL), "value")),
        COMMETHOD([], HRESULT, "GetConnectedTo", (["out"], POINTER(c_void_p), "other")),
        COMMETHOD([], HRESULT, "GetConnectorIdConnectedTo", (["out"], POINTER(c_void_p), "id")),
        COMMETHOD([], HRESULT, "GetDeviceIdConnectedTo", (["out"], POINTER(c_void_p), "id")),
    ]


class IDeviceTopology(IUnknown):
    _iid_ = GUID("{2A07407E-6497-4A18-9787-32F79BD0D98F}")
    _methods_ = [
        COMMETHOD([], HRESULT, "GetConnectorCount", (["out"], POINTER(UINT), "count")),
        COMMETHOD([], HRESULT, "GetConnector", (["in"], UINT, "index"),
                  (["out"], POINTER(POINTER(IConnector)), "connector")),
    ]


class KsProperty(Structure):
    _fields_ = [("set", GUID), ("id", DWORD), ("flags", DWORD)]


class IKsControl(IUnknown):
    _iid_ = GUID("{28F54685-06FD-11D2-B27A-00A0C9223196}")
    _methods_ = [
        COMMETHOD([], HRESULT, "KsProperty", (["in"], POINTER(KsProperty), "request"),
                  (["in"], DWORD, "size"), (["in"], c_void_p, "data"),
                  (["in"], DWORD, "length"), (["out"], POINTER(DWORD), "returned")),
    ]


def matches_headset(device, mac):
    return bool(device and re.fullmatch("[0-9A-F]{12}", mac) and
                "WH-1000XM5" in (device.FriendlyName or "") and
                any(mac in str(value).upper() for value in device.properties.values()))


def request_reconnect(device):
    topology = device._dev.Activate(IDeviceTopology._iid_, CLSCTX_ALL, None).QueryInterface(IDeviceTopology)
    adapter_id = topology.GetConnector(0).GetDeviceIdConnectedTo()
    if not adapter_id:
        return
    try:
        adapter = AudioUtilities.GetDeviceEnumerator().GetDevice(wstring_at(adapter_id))
    finally:
        windll.ole32.CoTaskMemFree(c_void_p(adapter_id))
    control = adapter.Activate(IKsControl._iid_, CLSCTX_ALL, None).QueryInterface(IKsControl)
    # KSPROPSETID_BtAudio, KSPROPERTY_ONESHOT_RECONNECT, KSPROPERTY_TYPE_GET.
    request = KsProperty(GUID("{7FA06C40-B8F6-4C7E-8556-E8C33A12E54D}"), 0, 1)
    control.KsProperty(byref(request), sizeof(request), None, 0)


def restore_audio(mac, recently_active, cancelled):
    """Run on a COM worker. A driver accepting the request doesn't prove a connection."""
    started = time.monotonic()
    was_connected = recently_active
    disconnected = False
    states = DEVICE_STATE.ACTIVE.value | DEVICE_STATE.UNPLUGGED.value | DEVICE_STATE.NOTPRESENT.value
    schedule = (0, 2, 4, 8, 12, 12)
    for index, delay in enumerate(schedule):
        if cancelled.wait(delay):
            return True
        if time.monotonic() - started > 45:
            break
        try:
            devices = AudioUtilities.GetAllDevices(EDataFlow.eRender.value, states)
            endpoints = [d for d in devices if matches_headset(d, mac)]
            if any(d.state == AudioDeviceState.Active for d in endpoints):
                if disconnected or time.monotonic() - started >= 10:
                    return True
                was_connected = True
            elif not was_connected:
                # Never claim an audio slot the PC didn't have before the change.
                return True
            elif delay:
                disconnected = True
                if index == len(schedule) - 1:
                    break  # Leave a final grace period to check the last attempt.
                for device in endpoints:
                    if cancelled.is_set():
                        return True
                    try:
                        request_reconnect(device)
                        break
                    except (COMError, OSError, ValueError):
                        continue
        except (COMError, OSError, ValueError):
            # Windows may remove the endpoint temporarily during renegotiation.
            continue
    return not disconnected
