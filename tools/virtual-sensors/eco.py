"""Transmissor virtual do Sibionics GS1 Eco (protocolo V120) — Bumble + netsim do emulador.

Lado do transmissor escrito a partir do que o GluView sabe do protocolo (ver docs/dev/sibionics-eco-capture.md),
sem usar o código do app: se os dois discordarem, um deles está errado. Ainda NÃO foi comparado com um GS1 Eco real.

Comporta-se como o transmissor: aceita a apresentação mesmo com a chave errada (só não manda dados e desliga),
derruba a conexão a cada página do histórico e some da busca enquanto está conectado. Inicia sensor (0x07) só se não
houver um em uso, e encerra (0x10) quando a conexão cai, como o SibionicsKit viu em um transmissor real.

Só dados sintéticos. GPLv3 (como o GluView).
"""
from __future__ import annotations

import argparse
import asyncio
import math
import os
import struct
import time

from bumble.device import Connection
from bumble.gatt import Characteristic, CharacteristicValue, Service

from base import log, run_peripheral, setup_logging

P = Characteristic.Properties
RC4_KEY = bytes.fromhex("01380b9a005b025dcd9ec3990937aae8")
APP_KEYS = {"int": b"THE544U0TYITE461", "cn": b"GKSHGDU0TYA456G4", "ru": b"LQSS54U0RURUA99J"}


def uuid16(short: str) -> str:
    return f"0000{short}-0000-1000-8000-00805f9b34fb"


def rc4(data: bytes) -> bytes:
    s, j = list(range(256)), 0
    for i in range(256):
        j = (j + s[i] + RC4_KEY[i % len(RC4_KEY)]) & 255
        s[i], s[j] = s[j], s[i]
    out, i, j = bytearray(), 0, 0
    for b in data:
        i = (i + 1) & 255
        j = (j + s[i]) & 255
        s[i], s[j] = s[j], s[i]
        out.append(b ^ s[(s[i] + s[j]) & 255])
    return bytes(out)


def frame(body: bytes) -> bytes:
    """[tamanho - 1][corpo][soma]: a soma de tudo dá zero."""
    plain = bytes([len(body) + 1]) + body
    return plain + bytes([-sum(plain) & 0xFF])


class EcoTransmitter:
    def __init__(self, name: str, address: str, key: bytes, minutes: int, page: int, new: bool) -> None:
        self.name, self.key, self.page = name, key, page
        self.mac_reversed = bytes(reversed(bytes.fromhex(address.replace(":", ""))))
        self.state_file = f"eco-{name}-inicio.txt"
        if new or not os.path.exists(self.state_file):
            self.set_start(time.time() - minutes * 60)
        self.start = float(open(self.state_file, encoding="ascii").read())  # 0 = sem sensor
        self.ending = False
        self.refuse_start = False
        self.loose_from = 0  # minuto em que o transmissor saiu do sensor; 0 = encaixado
        self.device = None
        self.connection: Connection | None = None
        self.live = False
        self.accepted = False
        self.sent = 0
        self.bad_sums = 0
        self.lost = 0
        self.wrong_key = False
        self.notify = Characteristic(uuid16("ff31"), P.NOTIFY, Characteristic.READABLE, b"")
        self.write = Characteristic(uuid16("ff32"), P.WRITE | P.WRITE_WITHOUT_RESPONSE, Characteristic.WRITEABLE,
                                    CharacteristicValue(write=self.on_write))

    def set_start(self, when: float) -> None:
        self.start = when
        with open(self.state_file, "w", encoding="ascii") as f:
            f.write(str(when))

    def services(self) -> list:
        return [Service(uuid16("ff30"), [self.notify, self.write])]

    def newest(self) -> int:
        return int((time.time() - self.start) / 60) if self.start else 0

    def on_connection(self, connection: Connection) -> None:
        self.connection, self.live, self.accepted = connection, False, False
        connection.on("disconnection", lambda _reason: self.on_gone())

    def on_gone(self) -> None:
        self.connection, self.live = None, False
        if self.ending:
            self.ending = False
            self.set_start(0)
            log.info("Sensor anterior ENCERRADO")

    async def send(self, body: bytes) -> None:
        if self.connection is None:
            return
        plain = bytearray(frame(body))
        if self.lost > 0:
            self.lost -= 1
            log.info("Pacote perdido de propósito")
            return
        if self.bad_sums > 0:
            self.bad_sums -= 1
            plain[-1] ^= 0x55
            log.info("Pacote com soma errada de propósito")
        await self.device.notify_subscriber(self.connection, self.notify, rc4(bytes(plain)))

    async def disconnect(self) -> None:
        if self.connection is not None:
            await self.connection.disconnect()

    # ── Pedidos do app ───────────────────────────────────────────────────────

    async def on_write(self, _connection, value: bytes) -> None:
        plain = rc4(bytes(value))
        if len(plain) < 3 or plain[0] != len(plain) - 1 or sum(plain) & 0xFF:
            log.info("Pedido INVÁLIDO, %d bytes", len(plain))
            return
        command = plain[1]
        if command == 0x01:
            ok = plain[3:9] == self.mac_reversed and plain[9:25] == self.key and not self.wrong_key
            log.info("Apresentação: endereço %s, chave %s", "ok" if plain[3:9] == self.mac_reversed else "ERRADO",
                     "ok" if ok else "ERRADA")
            self.accepted = ok
            await self.send(bytes([0x01, 1, 0]))
            if not ok:
                asyncio.get_running_loop().call_later(30, lambda: asyncio.ensure_future(self.disconnect()))
        elif command == 0x08:
            start = struct.unpack_from("<H", plain, 2)[0]
            log.info("Pedido de registros a partir de %d (o mais novo é %d)", start, self.newest())
            if self.accepted and not self.newest():
                self.live, self.sent = True, 0
                await self.send(bytes([0x08, 0, 3]))
            elif self.accepted:
                asyncio.ensure_future(self.history(max(start, 1)))
        elif command == 0xF0 and plain[2] == 7:
            log.info("Continuar a sessão")
        elif command == 0x07:
            when = struct.unpack_from("<I", plain, 2)[0]
            busy = bool(self.start)
            log.info("INICIAR SENSOR: %s", "recusado, há um em uso" if busy else "recusado de propósito" if self.refuse_start else "iniciado")
            if not busy and not self.refuse_start:
                self.set_start(when)
            await self.send(bytes([0x07, 0, 4]) if busy else bytes([0x07, 0, 3]) if self.refuse_start else bytes([0x07, 1, 0]))
        elif command == 0x10:
            self.ending = bool(self.start)
            log.info("ENCERRAR SENSOR: %s", "vale quando a conexão cair" if self.ending else "não há sensor")
            await self.send(bytes([0x10, 1 if self.ending else 0, 0]))
        elif command == 0x03 or command == 0xF0 and plain[2] == 2:
            log.info("!!! O GluView não pode enviar isto: 0x%02x !!!", command)
        else:
            log.info("Pedido desconhecido 0x%02x", command)

    async def history(self, start: int) -> None:
        connection, end = self.connection, self.newest()
        last = min(end, start + self.page - 1)
        # Quantos cabem numa notificação: MTU 23 leva um só (12 + 8 bytes).
        fit = max(1, min(20, (connection.att_mtu - 3 - 12) // 8))
        for first in range(start, last + 1, fit):
            if self.connection is not connection:
                return
            await self.records(first, min(last, first + fit - 1), end)
            await asyncio.sleep(0.01)
        self.sent = min(max(last, start - 1), end)
        log.info("Enviado até %d (MTU %d, %d por pacote)", self.sent, connection.att_mtu, fit)
        if last < end:
            await asyncio.sleep(0.2)
            await self.disconnect()
        else:
            self.live = True

    async def records(self, first: int, last: int, newest: int) -> None:
        when = int(self.start) + first * 60
        body = bytes([0x08, last - first + 1]) + struct.pack("<HI", first, when)
        for i in range(first, last + 1):
            body += struct.pack("<HHHH", 320 + i % 7, i % 5, 0 if 0 < self.loose_from <= i else self.signal(i), 0)
        await self.send(body + struct.pack("<H", newest - last))

    @staticmethod
    def signal(i: int) -> int:
        """Sinal inventado, em décimos: sobe e desce entre 3 e 11, para a glicemia calculada variar."""
        return round((7 + 3 * math.sin(i / 95) + math.sin(i / 37 + 1)) * 10)

    async def live_loop(self) -> None:
        while True:
            await asyncio.sleep(1)
            if self.live and self.newest() > self.sent:
                self.sent += 1
                await self.records(self.sent, self.sent, self.newest())
                log.info("Registro ao vivo %d", self.sent)

    # ── Cenários ─────────────────────────────────────────────────────────────

    async def control_loop(self, path: str) -> None:
        open(path, "a", encoding="utf-8").close()
        while True:
            await asyncio.sleep(1)
            with open(path, encoding="utf-8") as f:
                lines = f.read().split("\n")
            if any(line.strip() for line in lines):
                open(path, "w", encoding="utf-8").close()
                for line in filter(None, map(str.strip, lines)):
                    log.info("Cenário: %s", line)
                    await self.scenario(line.split())

    async def scenario(self, parts: list[str]) -> None:
        number = int(parts[1]) if len(parts) > 1 else None
        if parts[0] == "drop":
            await self.disconnect()
        elif parts[0] == "away":
            self.device.paused_advertising = True
            await self.disconnect()
            asyncio.ensure_future(self.come_back(number or 5))
        elif parts[0] == "badsum":
            self.bad_sums = number or 1
        elif parts[0] == "lose":
            self.lost = number or 1
        elif parts[0] == "wrongkey":
            self.wrong_key = True
            await self.disconnect()
        elif parts[0] == "newsensor":
            self.set_start(time.time() - (number or 0) * 60)
            await self.disconnect()
        elif parts[0] == "nosensor":
            self.set_start(0)
            await self.disconnect()
        elif parts[0] == "loose":
            self.loose_from = self.newest() + 1
        elif parts[0] == "refusestart":
            self.refuse_start = True
        elif parts[0] == "normal":
            self.refuse_start, self.loose_from = False, 0
            self.wrong_key, self.bad_sums, self.lost = False, 0, 0
        else:
            log.info("Cenário desconhecido")

    async def come_back(self, minutes: int) -> None:
        await asyncio.sleep(minutes * 60)
        self.device.paused_advertising = False
        await self.device.advertise_again()


async def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--name", default="P225043KMM", help="nome Bluetooth = código do transmissor")
    ap.add_argument("--address", default="F0:A1:B2:C3:D4:EC")
    ap.add_argument("--key", choices=APP_KEYS, default="int")
    ap.add_argument("--start-minute", type=int, default=2500, help="idade do sensor ao ligar (min)")
    ap.add_argument("--page", type=int, default=1000, help="registros por conexão")
    ap.add_argument("--novo", action="store_true", help="esquece o início guardado")
    ap.add_argument("--control", default="control-eco.txt")
    ap.add_argument("--transport", default="android-netsim")
    args = ap.parse_args()

    setup_logging(f"eco-{args.name}")
    eco = EcoTransmitter(args.name, args.address, APP_KEYS[args.key], args.start_minute, args.page, args.novo)

    async def on_ready(device) -> None:
        eco.device = device
        device.on("connection", eco.on_connection)
        asyncio.ensure_future(eco.live_loop())
        asyncio.ensure_future(eco.control_loop(args.control))
        log.info("Sensor no minuto %d", eco.newest() if eco.start else -1)

    await run_peripheral(args.name, args.address, eco.services(), 0xFF30, None, on_ready, args.transport)


if __name__ == "__main__":
    asyncio.run(main())
