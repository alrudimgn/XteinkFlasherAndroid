import unittest
import struct
from xteink_probe import MODELS, classify, image, partitions, Probe, GPIO

class ProbeTests(unittest.TestCase):
    def test_classification(self):
        self.assertEqual(classify("esp32c3", scores=(2,3)), "X3")
        self.assertEqual(classify("esp32c3", scores=(0,0)), "X4")
        self.assertEqual(classify("esp32c3", scores=(1,3)), "UNKNOWN")
        self.assertEqual(classify("esp32s3", touch=True), "X4_PRO")
        self.assertEqual(classify("esp32s3", imu=True), "X4_CLASSIC")
        self.assertEqual(classify("esp32s3"), "UNKNOWN")
        self.assertEqual(classify("esp32s3", b"X4CB02EN"), "X4_PRO")
        with self.assertRaises(ValueError):
            classify("esp32s3", b"X4BB02CN", touch=True)
        with self.assertRaises(ValueError):
            classify("esp32s3", touch=True, imu=True)

    def test_geometry_and_images(self):
        for model, (chip, chip_id, app1, slot_size) in MODELS.items():
            rows = [(1,0,0xE000,0x2000),(0,0x10,0x10000,slot_size),(0,0x11,app1,slot_size)]
            if chip == "esp32s3":
                rows += [(1,2,0x9000,0x5000),(1,0x83,0xFD0000,0x14000),(1,3,0xFE4000,0x1C000)]
            table = b"".join(struct.pack("<HBBII20x",0x50AA,*row) for row in rows) + b"\xff"*32
            partitions(table, model)
            wrong = "X4_PRO" if chip == "esp32c3" else "X4"
            with self.assertRaises(ValueError):
                partitions(table, wrong)
            header = bytearray(24)
            header[0], header[12] = 0xE9, chip_id
            image(header, model, slot_size)
            with self.assertRaises(ValueError):
                image(header, wrong, slot_size)

    def test_restore_even_when_bus_fails(self):
        class Fake:
            def __init__(self):
                self.regs = {0x3FCDF07C: 3}
                self.writes = []
            def read_reg(self, address):
                return self.regs.get(address, 0)
            def write_reg(self, address, value, mask):
                self.writes.append((address,value,mask))
                self.regs[address] = (self.regs.get(address,0) & ~mask) | (value & mask)
        for chip in ("esp32c3","esp32s3"):
            fake = Fake()
            with self.assertRaises(ValueError):
                Probe(fake, chip).detect()
            self.assertTrue(fake.writes)
            self.assertEqual(fake.regs[GPIO+0x20], 0)
            self.assertTrue(all(v == 0 for k,v in fake.regs.items() if k != 0x3FCDF07C))

if __name__ == "__main__":
    unittest.main()
