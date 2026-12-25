import tempfile
import unittest
from pathlib import Path

from xm5_desktop.bt_client import WindowsRfcommBackend
from xm5_desktop.history import Store, merged, phone_row, power_summary
from xm5_desktop.v2_protocol import V2Frame, DATA_TYPE_MDR_T1, MultipointDeviceInfo


class HistoryTests(unittest.TestCase):
    def test_only_a5_and_forget_slot(self):
        backend = WindowsRfcommBackend()
        events = []
        backend.observation = lambda op, msg: events.append(msg[2])
        backend._state.connection_state = "CONNECTED"
        backend.observe_frame(V2Frame(DATA_TYPE_MDR_T1,0,bytes.fromhex("A9 01 00 01 00")))
        self.assertEqual(events, [])
        backend.observe_frame(V2Frame(DATA_TYPE_MDR_T1,0,bytes.fromhex("A5 01 00 01 00")))
        self.assertTrue(events[-1]["playing"])
        self.assertIsNone(events[-1]["battery"])
        backend._reports["devices"] = b""
        backend._state.connected_devices = [MultipointDeviceInfo("phone","phone",True,True,False)]
        backend.observe_frame(V2Frame(DATA_TYPE_MDR_T1,0,bytes.fromhex("A5 01 00 03 00")))
        self.assertIsNone(events[-1]["playing"])
        backend.observe_frame(V2Frame(DATA_TYPE_MDR_T1,0,bytes.fromhex("A5 01 00 02 00")))
        self.assertFalse(events[-1]["playing"])

    def test_replay_restart_clock_and_legacy(self):
        phone = dict(id="a5_phone_1",start=1000,end=301000,level=12,playing=True,
                     battery=70,charging=False,origin="PHONE",source="PHONE",mode="OFF",codec="AAC",eq="OFF")
        self.assertTrue(phone_row(phone))
        self.assertFalse(phone_row(dict(phone,id="usage_1")))
        self.assertFalse(phone_row(dict(phone,origin="BATTERY")))
        pc = dict(phone,id="a5_pc_1",start=270000,end=420000,offsetMs=1000,origin="PC")
        with tempfile.TemporaryDirectory() as d:
            path = Path(d)/"history.sqlite"
            for _ in range(2):
                store = Store(path)
                store.save("xm5",[phone,pc,phone,pc,dict(pc,end=280000)])
                store.save("second",[phone])
                rows = store.read("xm5")
                self.assertEqual(len(rows),2)
                self.assertEqual(sum(r["end"]-r["start"] for r in merged(rows)),420000)
                store.db.close()

    def test_charging_and_gap_are_not_discharge(self):
        first = dict(start=0,end=3600000,mode="OFF",codec="AAC",battery=90,charging=False,level=0)
        later = dict(first,start=3800000,end=4000000,battery=80)
        self.assertIn("不足",power_summary([first,later]))
        self.assertIn("不足",power_summary([first,dict(later,start=3600000,charging=True)]))
        self.assertIn("10.0%",power_summary([first,dict(later,start=3600000,end=3600000)]))
