"""Testes de tools/sibionics-eco-log.py, com uma gravação inventada. Rodar: python -m unittest discover -s tools/tests"""
import contextlib
import csv
import importlib.util
import io
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("eco_log", Path(__file__).parents[1] / "sibionics-eco-log.py")
eco = importlib.util.module_from_spec(SPEC)
sys.modules["eco_log"] = eco
SPEC.loader.exec_module(eco)

ADDRESS = bytes.fromhex("aabbccddeeff")
T0 = 1_790_000_000


def frame(body: bytes) -> bytes:
    p = bytes([len(body) + 1]) + body
    return p + bytes([-sum(p) & 255])


def wire(body: bytes) -> bytes:
    return eco.rc4(frame(body))


def data(first: int, count: int, remaining: int, start: int = T0) -> bytes:
    recs = b"".join(struct.pack("<4H", 325 + i, 1, 62 + i, 2) for i in range(count))
    return wire(bytes([8, count]) + struct.pack("<HI", first, start + first * 60) + recs + struct.pack("<H", remaining))


class Snoop:
    """Monta um btsnoop como o Android grava."""

    def __init__(self):
        self.out, self.clock = bytearray(b"btsnoop\0" + struct.pack(">II", 1, 1002)), 0

    def packet(self, sent, body, original=None):
        self.clock += 1
        self.out += struct.pack(">IIIIQ", original or len(body), len(body), 0 if sent else 1, 0,
                                eco.BTSNOOP_EPOCH_US + (T0 + self.clock) * 1_000_000) + body

    def att(self, sent, opcode, attr, value, handle=0x40, split=None):
        l2 = struct.pack("<BH", opcode, attr) + value
        l2 = struct.pack("<HH", len(l2), 4) + l2
        parts = [l2] if split is None else [l2[:split], l2[split:]]
        for i, part in enumerate(parts):
            self.packet(sent, b"\x02" + struct.pack("<HH", handle | (0x1000 if i else (0 if sent else 0x2000)), len(part)) + part)

    def write(self, value, **k): self.att(True, 0x12, 0x25, value, **k)
    def notify(self, value, **k): self.att(False, 0x1B, 0x22, value, **k)
    def event(self, body): self.packet(False, b"\x04" + body)

    def advertise(self, name):
        adv = bytes([len(name) + 1, 9]) + name.encode()
        self.event(bytes([0x3E, 12 + len(adv), 2, 1, 0, 0]) + ADDRESS[::-1] + bytes([len(adv)]) + adv + b"\xc4")

    def connect(self, handle=0x40):
        self.event(bytes([0x3E, 19, 1, 0]) + struct.pack("<H", handle) + b"\0\0" + ADDRESS[::-1] + bytes(7))

    def disconnect(self, handle=0x40): self.event(bytes([5, 4, 0]) + struct.pack("<H", handle) + b"\x13")


def session(s: Snoop, key=b"THE544U0TYITE461", first=100):
    s.connect()
    s.write(wire(b"\x01\0" + ADDRESS[::-1] + key))
    s.notify(bytes.fromhex("23f66fdaf0"))
    s.write(wire(b"\xf0\x07"))
    s.write(wire(b"\x08" + struct.pack("<HH", first, 0)))


class EcoLogTest(unittest.TestCase):
    def run_tool(self, raw: bytes, zipped=False):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / ("bugreport.zip" if zipped else "btsnoop_hci.log")
            if zipped:
                with zipfile.ZipFile(path, "w") as z:
                    z.writestr("bugreport.txt", "x" * 100)
                    z.writestr("FS/data/misc/bluetooth/logs/btsnoop_hci.log", raw)
            else:
                path.write_bytes(raw)
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, eco.main([str(path)]))
            out = path.with_name(path.stem + "-decifrado")

            def rows(name):
                with open(out / name, encoding="utf-8-sig", newline="") as f:
                    return list(csv.DictReader(f, delimiter=";"))
            return (out / "resumo.txt").read_text(encoding="utf-8"), rows("registros.csv"), rows("quadros.csv")

    def test_vetores_iguais_aos_do_app(self):
        # Os mesmos de SibionicsV120FramesTest.kt.
        self.assertEqual("21ff6ed90873a9", wire(bytes.fromhex("0801000000")).hex())
        self.assertEqual("34ff6ebd0873a98fd8c487030f89068c82b3e41f",
                         eco.rc4(bytes.fromhex("130801640000f1536545010000 3e00000000 0053".replace(" ", ""))).hex())

    def test_conversa_completa_no_zip(self):
        s = Snoop()
        s.advertise("P42607MZR1")
        session(s)
        s.notify(data(100, 3, 1), split=11)  # em dois pedaços, como no Bluetooth de verdade
        s.notify(data(103, 1, 0))
        summary, records, frames = self.run_tool(bytes(s.out), zipped=True)
        self.assertIn("THE544U0TYITE461  (1 vezes)  Eco internacional", summary)
        self.assertIn("autenticação -> informação (continuar) -> pedir registros a partir do 100", summary)
        self.assertIn("registros 100 a 103, 4 recebidos, 0 faltando", summary)
        self.assertEqual(["100", "101", "102", "103"], [r["indice"] for r in records])
        self.assertEqual(("32,5", "6,2", "3"), (records[0]["temperatura_c"], records[0]["valor_cru"], records[0]["faltavam"]))
        self.assertEqual(6, len(frames))

    def test_endereco_nunca_aparece(self):
        s = Snoop()
        session(s)
        s.notify(data(100, 1, 0))
        summary, records, frames = self.run_tool(bytes(s.out))
        everything = (summary + str(records) + str(frames)).lower().replace(" ", "").replace(":", "")
        self.assertNotIn(ADDRESS.hex(), everything)
        self.assertNotIn(ADDRESS[::-1].hex(), everything)

    def test_chave_nova_e_troca_de_sensor(self):
        s = Snoop()
        session(s, key=b"ABCDEFGHIJKLMNOP")
        s.notify(data(20_000, 2, 0))
        s.write(wire(b"\x10\0"))
        s.disconnect()
        session(s, key=b"ABCDEFGHIJKLMNOP", first=1)
        s.notify(data(1, 2, 0, start=T0 + 30 * 86_400))
        s.notify(data(1, 2, 0, start=T0 + 30 * 86_400))  # repetido
        summary, records, _ = self.run_tool(bytes(s.out))
        self.assertIn("ABCDEFGHIJKLMNOP  (2 vezes)  NOVA", summary)
        self.assertIn("ENCERRAR SENSOR", summary)
        self.assertEqual([("1", "20000"), ("1", "20001"), ("2", "1"), ("2", "2")], [(r["sensor"], r["indice"]) for r in records])
        self.assertIn("conexão 2:", summary)

    def test_protocolo_mudou(self):
        s = Snoop()
        s.advertise("P42607MZR1")
        s.connect()
        s.write(b"\x99" * 26)
        s.notify(b"\x77" * 20)
        summary, records, frames = self.run_tool(bytes(s.out))
        self.assertIn("NÃO DECIFRADO: 2 mensagens", summary)
        self.assertEqual([], records)
        self.assertEqual(["99 " * 25 + "99", "77 " * 19 + "77"], [f["conteudo"] for f in frames])

    def test_outros_aparelhos_ficam_de_fora(self):
        s = Snoop()
        s.advertise("Fone de ouvido")
        s.connect()
        s.write(b"senha do fone")
        summary, _, frames = self.run_tool(bytes(s.out))
        self.assertIn("Nenhuma conversa", summary)
        self.assertEqual([], frames)

    def test_pacotes_cortados_avisam(self):
        s = Snoop()
        s.packet(True, b"\x02\x40\x00", original=40)
        self.assertIn("ATENÇÃO: 1 pacotes vieram cortados", self.run_tool(bytes(s.out))[0])

    def test_gravacao_interrompida_no_meio(self):
        s = Snoop()
        session(s)
        s.notify(data(100, 1, 0))
        full = bytes(s.out)
        for cut in range(17, len(full), 7):
            self.run_tool(full[:cut])

    def test_recusa_arquivo_errado_e_repositorio(self):
        with tempfile.TemporaryDirectory() as d:
            text = Path(d) / "a.txt"
            text.write_text("nada")
            with self.assertRaises(SystemExit):
                eco.main([str(text)])
            empty = Path(d) / "b.zip"
            with zipfile.ZipFile(empty, "w") as z:
                z.writestr("bugreport.txt", "sem registro Bluetooth")
            with self.assertRaisesRegex(SystemExit, "não tem o registro"):
                eco.main([str(empty)])
            (Path(d) / ".git").mkdir()
            log = Path(d) / "c.log"
            log.write_bytes(bytes(Snoop().out))
            with self.assertRaisesRegex(SystemExit, "repositório git"):
                eco.main([str(log)])


if __name__ == "__main__":
    unittest.main()
