#!/usr/bin/env python3
"""Verifica que todas las declaraciones `external fun` de com.copiloto.core.mlnative
tengan implementación nativa en libcopiloto_native.so del APK.

- Extrae las declaraciones native y sus descriptores con `javap -p -s` de las clases
  compiladas (incluidas las clases Companion de Kotlin).
- Calcula el símbolo JNI manglado exacto (con `$` -> `_00024`) y comprueba que esté
  exportado en el `.so` del APK.
- Comprueba que el `.so` exporte `JNI_OnLoad` y contenga cada descriptor de firma que
  usa la tabla `RegisterNatives`, de modo que una firma incorrecta falle al cargar.
"""
import os
import re
import subprocess
import sys


def mangle_jni(text: str) -> str:
    out = []
    for ch in text:
        if ch == ".":
            out.append("_")
        elif ch == "/":
            out.append("_")
        elif ch == "_":
            out.append("_1")
        elif ch == "$":
            out.append("_00024")
        elif ch == ";":
            out.append("_2")
        elif ch == "[":
            out.append("_3")
        elif ch.isascii() and ch.isalnum():
            out.append(ch)
        else:
            out.append("_0%04x" % ord(ch))
    return "".join(out)


def run(cmd):
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if proc.returncode != 0:
        raise RuntimeError(f"Fallo {' '.join(cmd)}: {proc.stderr.strip()}")
    return proc.stdout


def collect_native_methods(classes_dir: str, javap: str):
    pkg_dir = os.path.join(classes_dir, "com", "copiloto", "core", "mlnative")
    if not os.path.isdir(pkg_dir):
        raise RuntimeError(f"No existe el paquete compilado {pkg_dir}")
    methods = []
    for name in sorted(os.listdir(pkg_dir)):
        if not name.endswith(".class"):
            continue
        fqcn = "com.copiloto.core.mlnative." + name[:-6]
        output = run([javap, "-p", "-s", "-classpath", classes_dir, fqcn])
        current_class = None
        lines = output.splitlines()
        i = 0
        while i < len(lines):
            line = lines[i]
            cls_match = re.search(r"\b(?:class|interface|enum)\s+([\w.$]+)", line)
            if cls_match and "(" not in line:
                current_class = cls_match.group(1)
            if re.search(r"\bnative\b", line) and "(" in line:
                method_match = re.search(r"([\w$]+)\s*\(", line)
                if not method_match:
                    raise RuntimeError(f"No se pudo parsear método native: {line}")
                method_name = method_match.group(1)
                descriptor = None
                j = i + 1
                while j < len(lines) and not lines[j].strip().startswith("descriptor:"):
                    if lines[j].strip():
                        break
                    j += 1
                if j < len(lines) and lines[j].strip().startswith("descriptor:"):
                    descriptor = lines[j].strip().split("descriptor:", 1)[1].strip()
                if current_class is None or descriptor is None:
                    raise RuntimeError(f"No se pudo obtener clase/descriptor para {fqcn}.{method_name}")
                methods.append((current_class, method_name, descriptor))
            i += 1
    return methods


def main() -> int:
    if len(sys.argv) != 5:
        print("Uso: verify_jni_symbols.py <classes_dir> <libcopiloto_native.so> <javap> <llvm-nm>", file=sys.stderr)
        return 2
    classes_dir, so_path, javap, llvm_nm = sys.argv[1:5]
    if not os.path.isfile(so_path):
        print(f"ERROR: falta {so_path}", file=sys.stderr)
        return 1
    if not os.access(javap, os.X_OK):
        print(f"ERROR: javap no ejecutable: {javap}", file=sys.stderr)
        return 1
    if not os.access(llvm_nm, os.X_OK):
        print(f"ERROR: llvm-nm no ejecutable: {llvm_nm}", file=sys.stderr)
        return 1
    try:
        methods = collect_native_methods(classes_dir, javap)
    except Exception as exc:
        print(f"ERROR extrayendo declaraciones external fun: {exc}", file=sys.stderr)
        return 1
    if not methods:
        print("ERROR: no se encontró ninguna declaración external fun en com.copiloto.core.mlnative", file=sys.stderr)
        return 1

    nm_out = run([llvm_nm, "-D", "--defined-only", so_path])
    exported = set()
    for line in nm_out.splitlines():
        parts = line.split()
        if parts:
            exported.add(parts[-1])
    with open(so_path, "rb") as fh:
        blob = fh.read()

    failures = []
    if "JNI_OnLoad" not in exported:
        failures.append("El .so no exporta JNI_OnLoad (no se ejecuta RegisterNatives)")
    print(f"Declaraciones external fun encontradas: {len(methods)}")
    for cls, method, descriptor in methods:
        symbol = "Java_" + mangle_jni(cls) + "_" + mangle_jni(method)
        ok_symbol = symbol in exported
        ok_descriptor = descriptor.encode("utf-8") in blob
        status = "OK" if (ok_symbol and ok_descriptor) else "FALTA"
        print(f"  [{status}] {cls}.{method} {descriptor} -> {symbol}")
        if not ok_symbol:
            failures.append(f"Símbolo JNI ausente para {cls}.{method}: {symbol}")
        if not ok_descriptor:
            failures.append(f"Descriptor ausente en RegisterNatives/.so para {cls}.{method}: {descriptor}")
    if failures:
        for msg in failures:
            print("ERROR:", msg, file=sys.stderr)
        return 1
    print(
        f"JNI OK: {len(methods)} métodos external verificados en libcopiloto_native.so "
        f"(JNI_OnLoad + RegisterNatives + símbolos exportados)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
