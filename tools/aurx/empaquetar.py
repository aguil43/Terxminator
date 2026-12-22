"""Crea los paquetes de aurx y su índice a partir de uno o varios Portfile.

    python3 -I empaquetar.py piloto/Portfile --salida ../../app/src/main/assets/aurx \\
        --repositorio piloto --serial 1 --generado 2026-12-22T00:00:00Z --min-app 6

Los archivos de cada paquete van bajo «home/» en un ZIP reproducible. Las reglas son las de la app
(core/aurx: Rules.kt, Spdx.kt, Index.kt). El índice se firma después con firmar.py.
"""
import argparse
import datetime
import hashlib
import json
import os
import re
import sys
import unicodedata
import zipfile

NAME = re.compile(r"[a-z0-9][a-z0-9._+-]{0,63}")
VERSION = re.compile(r"[0-9A-Za-z][0-9A-Za-z._+~-]{0,63}")
LICENSE_ID = re.compile(r"[A-Za-z0-9.-]+")
LICENSE = re.compile(r"[A-Za-z0-9.-]+\+?|(DocumentRef-[A-Za-z0-9.-]+:)?LicenseRef-[A-Za-z0-9.-]+")
OPERATORS = {"AND", "OR", "WITH"}
MAX_SIZE = 50 * 1024 * 1024
MAX_INSTALLED_SIZE = 200 * 1024 * 1024
MAX_INDEX = 5 * 1024 * 1024
MAX_INT = 2**31 - 1


def check(condition, message):
    if not condition:
        sys.exit(f"empaquetar: {message}")


def has_controls(text):
    return any(unicodedata.category(c) in ("Cc", "Cf", "Zl", "Zp") for c in text)


def is_text(value, limit):
    return isinstance(value, str) and value.strip() != "" and len(value) <= limit and not has_controls(value)


def is_relative_path(path):
    return (is_text(path, 255) and "\\" not in path
            and all(part not in ("", ".", "..") for part in path.split("/")))


def is_number(value):
    return type(value) is int and 0 < value <= MAX_INT


def is_license(text):
    """Solo la forma de la expresión SPDX."""
    if not is_text(text, 256):
        return False
    tokens = re.findall(r"\(|\)|[^\s()]+", text)
    position = 0

    def take():
        nonlocal position
        position += 1
        return tokens[position - 1] if position <= len(tokens) else None

    def following(expected):
        nonlocal position
        if position < len(tokens) and tokens[position] == expected:
            position += 1
            return True
        return False

    def factor():
        if following("("):
            return expression() and following(")")
        license_id = take()
        if license_id is None or license_id in OPERATORS or not LICENSE.fullmatch(license_id):
            return False
        if not following("WITH"):
            return True
        exception = take()
        return exception is not None and exception not in OPERATORS and LICENSE_ID.fullmatch(exception) is not None

    def expression():
        while True:
            while True:
                if not factor():
                    return False
                if not following("AND"):
                    break
            if not following("OR"):
                return True

    return expression() and position == len(tokens)


def read_portfile(path):
    try:
        with open(path, encoding="utf-8") as file:
            port = json.load(file)
    except (OSError, ValueError) as error:
        sys.exit(f"empaquetar: no se puede leer {path}: {error}")
    check(isinstance(port, dict) and port.get("schema") == 1, f"{path}: schema debe ser 1")

    def field(key, valid):
        check(key in port and valid(port[key]), f"{path}: «{key}» falta o no es válido")

    field("name", lambda v: isinstance(v, str) and NAME.fullmatch(v))
    field("version", lambda v: isinstance(v, str) and VERSION.fullmatch(v))
    field("revision", is_number)
    field("type", lambda v: v == "home_overlay")
    field("summary", lambda v: is_text(v, 200))
    field("license", is_license)
    if "homepage" in port:
        field("homepage", lambda v: is_text(v, 512) and v.startswith(("https://", "http://")))
    field("files", lambda v: isinstance(v, list) and v and all(
        isinstance(f, dict) and is_relative_path(f.get("from")) and is_relative_path(f.get("to")) for f in v))
    targets = [f["to"] for f in port["files"]]
    check(len(set(targets)) == len(targets), f"{path}: dos archivos van al mismo destino")
    commands = port.get("commands", {})
    check(isinstance(commands, dict) and all(
        NAME.fullmatch(name) and target in targets for name, target in commands.items()),
        f"{path}: cada comando debe tener un nombre válido y apuntar a un archivo del paquete")
    return port


def read_source(folder, relative):
    path = folder
    for part in relative.split("/"):
        path = os.path.join(path, part)
        check(not os.path.islink(path), f"no se admiten enlaces: {path}")
    check(os.path.isfile(path), f"no existe el archivo {path}")
    with open(path, "rb") as file:
        return file.read()


def build(portfile, output, min_app):
    port = read_portfile(portfile)
    folder = os.path.dirname(os.path.abspath(portfile))
    files = sorted((f["to"], read_source(folder, f["from"])) for f in port["files"])
    installed = sum(len(data) for _, data in files)
    check(0 < installed <= MAX_INSTALLED_SIZE, f"{port['name']}: tamaño instalado fuera de límites")

    relative = f"packages/{port['name']}-{port['version']}-{port['revision']}.zip"
    target = os.path.join(output, relative)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    with zipfile.ZipFile(target, "w") as archive:
        for name, data in files:
            info = zipfile.ZipInfo("home/" + name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data, compresslevel=9)
    with open(target, "rb") as file:
        content = file.read()
    check(len(content) <= MAX_SIZE, f"{port['name']}: el paquete pasa de 50 MB")

    entry = {key: port[key] for key in
             ("name", "version", "revision", "type", "summary", "license", "homepage") if key in port}
    entry["min_app"] = min_app
    entry["archive"] = {
        "path": relative,
        "sha256": hashlib.sha256(content).hexdigest(),
        "size": len(content),
        "installed_size": installed,
    }
    if port.get("commands"):
        entry["commands"] = port["commands"]
    return entry


def main():
    parser = argparse.ArgumentParser(description="Empaqueta Portfiles y genera index.json.")
    parser.add_argument("portfiles", nargs="+")
    parser.add_argument("--salida", required=True)
    parser.add_argument("--repositorio", required=True)
    parser.add_argument("--serial", required=True, type=int)
    parser.add_argument("--generado", default=datetime.datetime.now(datetime.timezone.utc)
                        .strftime("%Y-%m-%dT%H:%M:%SZ"))
    parser.add_argument("--min-app", required=True, type=int)
    args = parser.parse_args()
    check(NAME.fullmatch(args.repositorio), "nombre de repositorio no válido")
    check(0 < args.serial < 2**63 and is_number(args.min_app), "serial y min-app deben ser enteros positivos")
    try:
        datetime.datetime.strptime(args.generado, "%Y-%m-%dT%H:%M:%SZ")
    except ValueError:
        sys.exit("empaquetar: --generado debe tener la forma 2026-12-22T00:00:00Z")

    packages = sorted((build(p, args.salida, args.min_app) for p in args.portfiles), key=lambda p: p["name"])
    check(len({p["name"] for p in packages}) == len(packages), "hay paquetes repetidos")
    index = {
        "schema": 1,
        "repository": args.repositorio,
        "serial": args.serial,
        "generated": args.generado,
        "packages": packages,
    }
    data = (json.dumps(index, ensure_ascii=False, indent=2) + "\n").encode()
    check(len(data) <= MAX_INDEX, "el índice pasa de 5 MB")
    path = os.path.join(args.salida, "index.json")
    with open(path, "wb") as file:
        file.write(data)
    if os.path.exists(path + ".sig"):
        os.remove(path + ".sig")  # era de otro contenido
        print("Se borró la firma anterior.")
    print(f"{len(packages)} paquete(s) en {path}; falta firmarlo con firmar.py")


if __name__ == "__main__":
    main()
