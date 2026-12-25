"""Decifra a conversa entre o app oficial e o Sibionics GS1 Eco gravada pelo Android (HCI snoop log).

Uso:  python tools/sibionics-eco-log.py CAMINHO [--saida PASTA]

CAMINHO é o .zip do relatório de bugs do Android ou um arquivo btsnoop solto. O zip é lido na memória,
sem extrair nada. Cria uma pasta ao lado do arquivo com:

  resumo.txt      chave do app, ordem dos comandos, sessões e o que não foi decifrado
  registros.csv   um registro do sensor por minuto, com os valores crus (não são glicemia)
  quadros.csv     cada mensagem trocada, em ordem

Não usa a internet. O resultado tem dados de saúde: a ferramenta se recusa a gravar dentro de um
repositório git. O endereço do transmissor sai mascarado, para o resumo poder ser compartilhado.

Passo a passo da gravação: docs/dev/sibionics-eco-capture.pt-BR.md. Protocolo: SibionicsV120Frames.kt.
GPLv3 (como o GluView).
"""
from __future__ import annotations

import argparse
import csv
import io
import re
import struct
import sys
import zipfile
from collections import Counter
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

RC4_KEY = bytes.fromhex("01380b9a005b025dcd9ec3990937aae8")
KNOWN_APP_KEYS = {
    "THE544U0TYITE461": "Eco internacional (a mesma que o GluView já conhece)",
    "GKSHGDU0TYA456G4": "Eco chinês",
    "LQSS54U0RURUA99J": "Rússia",
}
TRANSMITTER_NAME = re.compile(r"P\d{3}[0-9A-Z]{6}")
SESSION_TOLERANCE_SECS = 600

BTSNOOP_MAGIC = b"btsnoop\0"
BTSNOOP_H4 = 1002
BTSNOOP_EPOCH_US = 0x00DCDDB30F2F8000  # 1970 contado desde o ano 0, em microssegundos
MAX_LOG_BYTES = 512 * 1024 * 1024

ATT_CID = 4
ATT_WRITES = (0x12, 0x52)
ATT_NOTIFIES = (0x1B, 0x1D)

COMMANDS = {
    0x01: "autenticação", 0x03: "acertar hora", 0x07: "INICIAR SENSOR", 0x08: "pedir registros",
    0x10: "ENCERRAR SENSOR", 0xF0: "informação",
}


# ── Protocolo V120 ───────────────────────────────────────────────────────────

def rc4(data: bytes) -> bytes:
    s = list(range(256))
    j = 0
    for i in range(256):
        j = (j + s[i] + RC4_KEY[i % 16]) & 255
        s[i], s[j] = s[j], s[i]
    out, i, j = bytearray(), 0, 0
    for b in data:
        i = (i + 1) & 255
        j = (j + s[i]) & 255
        s[i], s[j] = s[j], s[i]
        out.append(b ^ s[(s[i] + s[j]) & 255])
    return bytes(out)


def is_frame(p: bytes) -> bool:
    return 4 <= len(p) <= 250 and p[0] + 1 == len(p) and sum(p) & 255 == 0


def decode(value: bytes) -> bytes | None:
    if value == b"\x04\0\0\0\xfc":  # a saudação também vem sem cifra
        return value
    plain = rc4(value)
    return plain if is_frame(plain) else None


@dataclass
class Record:
    index: int
    time: int
    temperature: int
    dump: int
    current: int
    extra: int
    remaining: int

    @property
    def start(self) -> int:
        return self.time - self.index * 60


def records_of(p: bytes) -> list[Record]:
    if p[1] != 8 or len(p) == 5 or p[2] == 0 or len(p) != 12 + 8 * p[2]:
        return []
    n = p[2]
    first, start = struct.unpack_from("<HI", p, 3)
    after = struct.unpack_from("<H", p, 9 + 8 * n)[0]
    return [Record(first + i, start + 60 * i, *struct.unpack_from("<4H", p, 9 + 8 * i), after + n - 1 - i)
            for i in range(n)]


def describe(p: bytes, sent: bool) -> tuple[str, str]:
    """(nome, conteúdo) de um quadro decifrado, sem o endereço do transmissor."""
    cmd = p[1]
    if sent:
        name = COMMANDS.get(cmd, f"comando {cmd:02X}")
        if cmd == 0x01 and len(p) == 26:
            return name, f"{p[:3].hex(' ')} <endereço> {p[9:25].decode('ascii', 'replace')}"
        if cmd == 0xF0:
            name += {7: " (continuar)", 2: " (sessão nova)"}.get(p[2], "")
        if cmd == 0x08 and len(p) == 7:
            name += f" a partir do {struct.unpack_from('<H', p, 2)[0]}"
        return name, p.hex(" ")
    if len(p) == 5 and cmd == 0:
        return "saudação", p.hex(" ")
    if cmd == 0xF0:
        return "pede reset" if p[2] == 4 else "resposta informação", p.hex(" ")
    if len(p) == 5:
        return f"resposta {COMMANDS.get(cmd, f'{cmd:02X}').lower()}", p.hex(" ")
    if cmd == 0x08:
        rs = records_of(p)
        return (f"registros {rs[0].index} a {rs[-1].index}, faltam {rs[-1].remaining}" if rs else "sem registros"), p.hex(" ")
    return f"resposta {cmd:02X}", p.hex(" ")


# ── Arquivo btsnoop ──────────────────────────────────────────────────────────

@dataclass
class Message:
    time: float
    link: int
    sent: bool
    attr: int
    value: bytes


@dataclass
class Capture:
    messages: list[Message] = field(default_factory=list)
    names: dict[bytes, str] = field(default_factory=dict)      # endereço -> nome anunciado
    peers: dict[int, bytes] = field(default_factory=dict)      # conexão -> endereço
    truncated: int = 0
    packets: int = 0


def find_logs(path: Path) -> list[tuple[str, bytes]]:
    with open(path, "rb") as f:
        head = f.read(8)
    if head == BTSNOOP_MAGIC:
        return [(path.name, path.read_bytes())]
    if not zipfile.is_zipfile(path):
        raise SystemExit("Este arquivo não é um .zip de relatório de bugs nem um registro btsnoop.")
    logs = []
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            if info.is_dir() or info.file_size < 16:
                continue
            with z.open(info) as f:
                if f.read(8) != BTSNOOP_MAGIC:
                    continue
            if info.file_size > MAX_LOG_BYTES:
                print(f"Aviso: {info.filename} é grande demais e foi ignorado.", file=sys.stderr)
                continue
            logs.append((info.filename, z.read(info)))
    if not logs:
        raise SystemExit("O relatório não tem o registro Bluetooth. Confira se o registro "
                         "Bluetooth HCI das opções do desenvolvedor estava ligado e se o Bluetooth foi desligado e ligado depois.")
    return logs


def h4_packets(data: bytes, capture: Capture):
    """(hora, enviado?, bytes) de cada pacote inteiro."""
    if struct.unpack_from(">I", data, 12)[0] != BTSNOOP_H4:
        raise SystemExit("Formato de btsnoop não suportado (só H4, o do Android).")
    at = 16
    while at + 24 <= len(data):
        original, included, flags, _, stamp = struct.unpack_from(">IIIIQ", data, at)
        at += 24
        if at + included > len(data):
            break  # o arquivo ainda estava sendo escrito
        capture.packets += 1
        if included < original:
            capture.truncated += 1
        elif included:
            yield (stamp - BTSNOOP_EPOCH_US) / 1e6, not flags & 1, data[at:at + included]
        at += included


def read_capture(data: bytes, capture: Capture, link_base: int) -> int:
    """Junta os pedaços do L2CAP e guarda escritas e notificações. Devolve o próximo número de conexão."""
    link, links = link_base, {}
    pending: dict[tuple[int, bool], bytearray] = {}

    def link_of(handle: int) -> int:
        nonlocal link
        if handle not in links:
            link += 1
            links[handle] = link
        return links[handle]

    for time, sent, packet in h4_packets(data, capture):
        kind, body = packet[0], packet[1:]
        if kind == 4 and len(body) >= 3:
            if body[0] == 0x05 and len(body) >= 5:  # desconexão: o próximo uso do número é outra conexão
                links.pop(struct.unpack_from("<H", body, 3)[0] & 0xFFF, None)
            elif body[0] == 0x3E:
                read_le_event(body[2:], capture, links, link_of)
        elif kind == 2 and len(body) >= 4:
            raw_handle = struct.unpack_from("<H", body)[0]
            handle, key = raw_handle & 0xFFF, (raw_handle & 0xFFF, sent)
            if (raw_handle >> 12) & 3 == 1:
                if key not in pending:
                    continue  # o começo ficou fora da gravação
                pending[key] += body[4:]
            else:
                pending[key] = bytearray(body[4:])
            buffer = pending[key]
            if len(buffer) < 4 or len(buffer) < 4 + struct.unpack_from("<H", buffer)[0]:
                continue
            size, cid = struct.unpack_from("<HH", buffer)
            att = bytes(buffer[4:4 + size])
            del pending[key]
            if cid == ATT_CID and len(att) >= 3 and att[0] in (ATT_WRITES if sent else ATT_NOTIFIES):
                capture.messages.append(Message(time, link_of(handle), sent, struct.unpack_from("<H", att, 1)[0], att[3:]))
    return link


def read_le_event(event: bytes, capture: Capture, links: dict, link_of) -> None:
    sub = event[0]
    if sub in (0x01, 0x0A, 0x29) and len(event) >= 12 and event[1] == 0:
        handle = struct.unpack_from("<H", event, 2)[0] & 0xFFF
        links.pop(handle, None)
        capture.peers[link_of(handle)] = event[6:12]
    elif sub == 0x02 and len(event) >= 11 and event[1] == 1:
        read_name(event[4:10], event[11:11 + event[10]], capture)
    elif sub == 0x0D and len(event) >= 26 and event[1] == 1:
        read_name(event[5:11], event[26:26 + event[25]], capture)


def read_name(address: bytes, adv: bytes, capture: Capture) -> None:
    at = 0
    while at + 1 < len(adv) and adv[at]:
        if adv[at + 1] in (8, 9):
            capture.names[bytes(address)] = adv[at + 2:at + 1 + adv[at]].decode("utf-8", "replace")
        at += 1 + adv[at]


# ── Resultado ────────────────────────────────────────────────────────────────

def group_sessions(records: list[Record]) -> list[list[Record]]:
    """Separa os sensores: mesmo início (±10 min) = mesmo sensor. Dentro dele, um registro por índice."""
    sessions: list[dict[int, Record]] = []
    for r in records:
        for s in sessions:
            if abs(next(iter(s.values())).start - r.start) <= SESSION_TOLERANCE_SECS:
                s.setdefault(r.index, r)
                break
        else:
            sessions.append({r.index: r})
    return [sorted(s.values(), key=lambda r: r.index) for s in sessions]


def gaps(session: list[Record]) -> int:
    return session[-1].index - session[0].index + 1 - len(session)


def when(secs: float) -> str:
    return datetime.fromtimestamp(secs).strftime("%d/%m/%Y %H:%M:%S")


def analyse(capture: Capture) -> tuple[str, list[list], list[list[Record]]]:
    decoded = [(m, decode(m.value)) for m in capture.messages]
    # Uma sequência aleatória passa por acaso 1 vez em 65 mil: só vale a conexão com autenticação ou registros.
    eco_links = {m.link for m, p in decoded if p and
                 ((m.sent and p[1] == 1 and len(p) == 26) or (not m.sent and records_of(p)))}
    named_links = {link for link, peer in capture.peers.items()
                   if TRANSMITTER_NAME.fullmatch(capture.names.get(bytes(peer), "").upper())}
    channels = {(m.link, m.attr) for m, p in decoded if p and m.link in eco_links}

    rows, records, keys, sequences, unknown = [], [], Counter(), {}, 0
    for m, p in decoded:
        if m.link not in eco_links | named_links:
            continue
        if p is None or m.link not in eco_links:
            if (m.link, m.attr) in channels or m.link in named_links - eco_links:
                unknown += 1
                rows.append([when(m.time), m.link, "app" if m.sent else "sensor", "NÃO DECIFRADO", len(m.value), m.value.hex(" ")])
            continue
        name, content = describe(p, m.sent)
        rows.append([when(m.time), m.link, "app" if m.sent else "sensor", name, len(p), content])
        if m.sent:
            sequences.setdefault(m.link, []).append(name)
            if p[1] == 1 and len(p) == 26:
                keys[p[9:25].decode("ascii", "replace")] += 1
        records += records_of(p)

    sessions = group_sessions(records)
    out = ["Sibionics GS1 Eco: resumo da gravação", "",
           f"Pacotes Bluetooth lidos: {capture.packets}"]
    if capture.truncated:
        out.append(f"ATENÇÃO: {capture.truncated} pacotes vieram cortados. O registro estava no modo filtrado; "
                   "escolha a opção completa e grave de novo.")
    if not rows:
        out += ["", "Nenhuma conversa com o transmissor foi encontrada.",
                "Confira se o app oficial recebeu leituras depois de o registro ser ligado."]
        return "\n".join(out) + "\n", rows, sessions

    out += ["", "CHAVE DO APP"]
    out += [f"  {k}  ({n} vezes)  {KNOWN_APP_KEYS.get(k, 'NOVA: o GluView ainda não conhece')}" for k, n in keys.most_common()] \
        or ["  Não apareceu. Grave uma conexão desde o início: feche e abra o app oficial com o registro ligado."]

    out += ["", "COMANDOS DO APP, POR CONEXÃO"]
    for link, names in sequences.items():
        shown = " -> ".join(names[:12]) + (f" -> … (+{len(names) - 12})" if len(names) > 12 else "")
        out.append(f"  conexão {link}: {shown}")

    out += ["", "SENSORES"]
    for s in sessions:
        out.append(f"  início {when(s[0].start)}: registros {s[0].index} a {s[-1].index}, "
                   f"{len(s)} recebidos, {gaps(s)} faltando no meio")
    if not sessions:
        out.append("  Nenhum registro recebido.")
    if unknown:
        out += ["", f"NÃO DECIFRADO: {unknown} mensagens do transmissor (em quadros.csv). Se forem quase todas, "
                    "o fabricante mudou o protocolo."]
    return "\n".join(out) + "\n", rows, sessions


def write_csv(path: Path, header: list[str], rows) -> None:
    with open(path, "w", newline="", encoding="utf-8-sig") as f:  # com BOM, para o Excel abrir os acentos
        w = csv.writer(f, delimiter=";")
        w.writerow(header)
        w.writerows(rows)


def decimal(tenths: int) -> str:
    return f"{tenths // 10},{tenths % 10}"


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        if isinstance(stream, io.TextIOWrapper):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="Decifra a conversa do app oficial com o Sibionics GS1 Eco.")
    parser.add_argument("caminho", type=Path, help=".zip do relatório de bugs ou arquivo btsnoop")
    parser.add_argument("--saida", type=Path, help="pasta do resultado (padrão: ao lado do arquivo)")
    args = parser.parse_args(argv)
    if not args.caminho.is_file():
        raise SystemExit(f"Arquivo não encontrado: {args.caminho}")
    out = (args.saida or args.caminho.with_name(args.caminho.stem + "-decifrado")).resolve()
    if any((p / ".git").exists() for p in (out, *out.parents)):
        raise SystemExit("O resultado tem dados de saúde e não pode ficar dentro de um repositório git. "
                         "Use --saida com outra pasta.")

    capture, link = Capture(), 0
    for _, data in sorted(find_logs(args.caminho), key=lambda log: log[1][32:40]):  # pela hora do 1º pacote
        link = read_capture(data, capture, link)
    summary, rows, sessions = analyse(capture)

    out.mkdir(parents=True, exist_ok=True)
    (out / "resumo.txt").write_text(summary, encoding="utf-8")
    write_csv(out / "quadros.csv", ["hora", "conexao", "de", "mensagem", "bytes", "conteudo"], rows)
    write_csv(out / "registros.csv",
              ["sensor", "indice", "hora", "temperatura_c", "valor_cru", "campo_dump", "campo_extra", "faltavam"],
              ([n, r.index, when(r.time), decimal(r.temperature), decimal(r.current), r.dump, r.extra, r.remaining]
               for n, s in enumerate(sessions, 1) for r in s))
    print(summary)
    print(f"Arquivos em: {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
