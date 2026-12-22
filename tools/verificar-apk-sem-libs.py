"""Confere que um APK não leva biblioteca proprietária dos fabricantes de sensor.

    python tools/verificar-apk-sem-libs.py app/build/outputs/apk/demo/app-demo.apk

Sai com erro se achar alguma das listadas em extract_native_libs.py, pelo nome ou pelo conteúdo. Serve
para o APK de demonstração, que pode ser distribuído sem elas. Requer Python 3.8+, só biblioteca padrão.
"""
import hashlib
import sys
import zipfile

from extract_native_libs import LIBRELINK, SIBIONICS

PROPRIETARY = {**LIBRELINK, **SIBIONICS}


def find_proprietary(apk_path):
    hashes = set(PROPRIETARY.values())
    found = []
    with zipfile.ZipFile(apk_path) as apk:
        libs = [n for n in apk.namelist() if n.endswith(".so")]
        for name in libs:
            if name.rsplit("/", 1)[-1] in PROPRIETARY or hashlib.sha256(apk.read(name)).hexdigest() in hashes:
                found.append(name)
    return libs, found


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    libs, found = find_proprietary(sys.argv[1])
    if found:
        sys.exit("bibliotecas proprietárias no APK:\n  " + "\n  ".join(found))
    print(f"ok: {len(libs)} bibliotecas nativas, nenhuma dos fabricantes de sensor")


if __name__ == "__main__":
    main()
