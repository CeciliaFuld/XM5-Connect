"""WH-1000XM5 settings shared by the Windows window, tray and hotkeys."""

from .v2_protocol import DATA_TYPE_MDR_T1, DATA_TYPE_MDR_T2, V2Command, Xm5V2Protocol as Sony

# Query headers are unique across MDR tables for these settings.
QUERIES = {
    "model": Sony.get_model_name(),
    "firmware": Sony.get_firmware_version(),
    "battery": Sony.get_battery(),
    "ambient": Sony.get_ambient_sound(),
    "eq": Sony.get_equalizer(),
    "dsee": Sony.get_dsee_extreme(),
    "chat": Sony.get_speak_to_chat_enabled(),
    "quality": Sony.get_connection_quality(),
    "devices": Sony.get_multipoint_devices(),
    "codec": Sony.get_audio_codec(),
    "conversation": Sony.get_speak_to_chat_config(),
}
# Match the Android Xm5V2Protocol commands. Device-specific features are only
# editable after the current connection has reported their values.
for key, header in {
    "touch": "D6 D1", "multipoint": "D6 D2", "cycle": "66 30",
    "pause": "F6 01", "assistant": "F6 04", "quick": "F6 0D", "power": "26 05",
    "guidance": "46 01", "volume": "46 20", "automatic": "36 01",
}.items():
    table = DATA_TYPE_MDR_T2 if key in ("guidance", "volume", "automatic") else DATA_TYPE_MDR_T1
    QUERIES[key] = V2Command(table, bytes.fromhex(header), "GET_" + key.upper(), key)

# MDR returns a GET reply at opcode +1, a change notification at +3.
REPLIES = {}
for key, query in QUERIES.items():
    for delta in (1, 3):
        header = bytes([query.payload[0] + delta, query.payload[1]])
        REPLIES[query.data_type, header] = (key, delta == 1)


def setting_command(key: str, *values: int) -> V2Command:
    query = QUERIES[key]
    code, sub = query.payload
    payload = bytes([code + 2, sub, *values])
    return V2Command(query.data_type, payload, "SET_" + key.upper(), key)
