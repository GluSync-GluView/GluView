#!/usr/bin/env python3
"""Compara dois APKs do GluView arquivo por arquivo, ignorando só a assinatura.

Serve para conferir se o APK publicado saiu do código público (docs/verify-apk.md):

    python tools/compare_apks.py GluView-1.8.9.apk app/build/outputs/apk/release/app-release-unsigned.apk

Saída 0: o conteúdo é o mesmo, a não ser o perfil de inicialização (veja PROFILE). Saída 1: há diferença. Saída 2: algum arquivo não pôde ser lido.

--sem-bibliotecas ignora as bibliotecas da Abbott e da Sibionics (não estão no repositório) e lista o
que ignorou. O BuildConfig guarda se elas existiam na hora de compilar, então o classes*.dex também
muda num build sem elas: a conferência completa pede as mesmas bibliotecas (tools/extract_native_libs.py).
"""
import argparse
import hashlib
import re
import sys
import zipfile

# Assinatura v1 (META-INF/*.SF, .RSA...). As v2/v3 ficam fora dos arquivos do ZIP e não aparecem aqui.
SIGNATURE = re.compile(r"^META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))$", re.I)
VENDOR = re.compile(r"^lib/[^/]+/(libDataProcessing|libSecureKeyBoxJava|libMathRuntimeChecks|libnative-[^/]+)\.so$")

# Lista de métodos que o Android compila antes de abrir o app. Não tem código, e o R8 a gera com pequenas
# diferenças a cada build, mesmo com classes*.dex idêntico. A diferença é mostrada, mas não reprova.
PROFILE = re.compile(r"^assets/dexopt/baseline\.profm?$")


def contents(path, skip_vendor):
    files, skipped = {}, []
    with zipfile.ZipFile(path) as apk:
        for info in apk.infolist():
            if SIGNATURE.match(info.filename):
                continue
            if skip_vendor and VENDOR.match(info.filename):
                skipped.append(info.filename)
                continue
            if info.filename in files:
                raise ValueError(f"{path}: {info.filename} aparece duas vezes")
            files[info.filename] = hashlib.sha256(apk.read(info)).hexdigest()
    return files, skipped


def digest(files):
    """Um número só para o conteúdo inteiro, que não muda com a assinatura nem com a ordem no ZIP."""
    return hashlib.sha256("".join(f"{files[n]}  {n}\n" for n in sorted(files)).encode()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description="Compara dois APKs ignorando a assinatura.")
    parser.add_argument("a")
    parser.add_argument("b")
    parser.add_argument("--sem-bibliotecas", action="store_true", dest="skip_vendor",
                        help="ignora as bibliotecas da Abbott e da Sibionics")
    args = parser.parse_args()
    try:
        (a, skip_a), (b, skip_b) = (contents(p, args.skip_vendor) for p in (args.a, args.b))
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        print(f"não consegui ler: {error}", file=sys.stderr)
        return 2
    lines = [f"só no primeiro: {n}" for n in sorted(a.keys() - b.keys())]
    lines += [f"só no segundo:  {n}" for n in sorted(b.keys() - a.keys())]
    changed = [n for n in sorted(a.keys() & b.keys()) if a[n] != b[n]]
    lines += [f"diferente:      {n}" for n in changed if not PROFILE.match(n)]
    for name in sorted(set(skip_a + skip_b)):
        print(f"ignorada:       {name}")
    profile = [n for n in changed if PROFILE.match(n)]
    for name in profile:
        print(f"perfil varia:   {name} (não é código)")
    same = {n: h for n, h in a.items() if n not in profile}
    print("\n".join(lines) if lines else f"IGUAIS: {len(same)} arquivos, conteúdo {digest(same)}")
    if lines:
        print(f"DIFERENTES: {len(lines)} de {len(a.keys() | b.keys())} arquivos")
    return 1 if lines else 0


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")
    sys.exit(main())
