"""Firma un index.json de aurx con una llave Ed25519 en PEM cifrado.

Crear la llave, una sola vez y fuera del repositorio:

    openssl genpkey -algorithm ed25519 -aes-256-cbc -out aurx-llave.pem

Firmar (openssl pide la contraseña en la terminal, dos veces):

    python3 -I firmar.py <index.json> --llave aurx-llave.pem [--publica aurx.pub]

Deja <index.json>.sig al lado del índice y escribe la llave pública (por defecto, junto a la privada,
terminada en .pub). Esa línea es la que va en TrustedKeys.kt. Necesita openssl 3.0 o posterior.
"""
import argparse
import base64
import hashlib
import os
import subprocess
import sys
import tempfile

# Cabecera DER de una llave pública Ed25519; detrás van sus 32 bytes.
SPKI = bytes.fromhex("302a300506032b6570032100")


def openssl(*arguments):
    """Sin capturar nada: la contraseña la pide openssl en la terminal."""
    if subprocess.run(["openssl", *arguments]).returncode != 0:
        sys.exit("firmar: openssl falló")


def main():
    parser = argparse.ArgumentParser(description="Firma un index.json de aurx.")
    parser.add_argument("indice")
    parser.add_argument("--llave", required=True)
    parser.add_argument("--publica")
    args = parser.parse_args()
    try:
        with open(args.llave, "rb") as file:
            encrypted = b"ENCRYPTED" in file.read(16384)
    except OSError as error:
        sys.exit(f"firmar: no se puede leer la llave: {error.strerror}")
    if not encrypted:
        sys.exit("firmar: la llave debe estar cifrada con contraseña (formato PEM)")
    if not os.path.isfile(args.indice):
        sys.exit(f"firmar: no existe {args.indice}")

    with tempfile.TemporaryDirectory() as temporary:
        der = os.path.join(temporary, "publica.der")
        signature = os.path.join(temporary, "firma")
        # Se firma y se verifica la misma copia, aunque el índice cambie entretanto.
        data = os.path.join(temporary, "index.json")
        with open(args.indice, "rb") as source, open(data, "wb") as copy:
            copy.write(source.read())
        openssl("pkey", "-in", args.llave, "-pubout", "-outform", "DER", "-out", der)
        with open(der, "rb") as file:
            public = file.read()
        if len(public) != len(SPKI) + 32 or not public.startswith(SPKI):
            sys.exit("firmar: la llave no es Ed25519")
        openssl("pkeyutl", "-sign", "-rawin", "-inkey", args.llave, "-in", data, "-out", signature)
        openssl("pkeyutl", "-verify", "-rawin", "-pubin", "-keyform", "DER", "-inkey", der,
                "-in", data, "-sigfile", signature)
        with open(signature, "rb") as file:
            signed = file.read()

    key = public[len(SPKI):]
    key_id = hashlib.sha256(key).hexdigest()[:16]
    published = args.publica or os.path.splitext(args.llave)[0] + ".pub"
    with open(args.indice + ".sig", "w", encoding="ascii") as file:
        file.write(f"aurx-sig-v1 {key_id} {base64.b64encode(signed).decode()}\n")
    with open(published, "w", encoding="ascii") as file:
        file.write(f"aurx-key-v1 {key_id} {base64.b64encode(key).decode()}\n")
    print(f"Firma: {args.indice}.sig\nLlave pública: {published}")


if __name__ == "__main__":
    main()
