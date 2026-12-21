"""Empaqueta el runtime de Neovim en un zip reproducible: orden fijo, fecha fija, sin permisos del PC.

    python3 -I pack_runtime.py <carpeta runtime> <zip de salida>
"""
import os
import sys
import zipfile

# Solo para interfaces gráficas: Terxminator es un terminal.
EXCLUDED = {"neovim.ico", "menu.vim", "synmenu.vim", "makemenu.vim"}


def main(source, target):
    entries = []
    for directory, dirs, files in os.walk(source):
        dirs.sort()
        for name in sorted(files):
            path = os.path.join(directory, name)
            relative = os.path.relpath(path, source).replace(os.sep, "/")
            if relative in EXCLUDED:
                continue
            if os.path.islink(path):
                sys.exit(f"enlace inesperado en el runtime: {relative}")
            entries.append((relative, path))
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for relative, path in entries:
            info = zipfile.ZipInfo(relative, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            with open(path, "rb") as data:
                archive.writestr(info, data.read(), compresslevel=9)
    print(f"{len(entries)} archivos")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
