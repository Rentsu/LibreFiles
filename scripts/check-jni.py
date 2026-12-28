#!/usr/bin/env python3
"""Static JNI contract check. No Android SDK or third-party packages required."""

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app-project/app/src/main/java/io/librefiles/app/engine"
RUST = ROOT / "engine/lf-jni/src"
TYPES = {
    "void": "()", "int": "jint", "long": "jlong", "boolean": "jboolean",
    "String": "JString", "byte[]": "JByteArray", "int[]": "JIntArray",
}


def jni_type(java_type):
    if java_type.endswith("[]") and java_type not in TYPES:
        return "JObjectArray"
    return TYPES.get(java_type, "JObject")


def check():
    java = (JAVA / "NativeEngine.java").read_text()
    package = re.search(r"package ([\w.]+);", java)[1]
    prefix = "Java_" + package.replace(".", "_") + "_NativeEngine_"
    rust = "\n".join(path.read_text() for path in RUST.glob("*.rs"))
    declared = {}
    for ret, name, args in re.findall(
        r"public static native (\S+) (\w+)\(([^)]*)\);", java
    ):
        params = [jni_type(arg.split()[0]) for arg in args.split(",") if arg.strip()]
        declared[prefix + name] = (params, jni_type(ret))

    exports = {}
    for name, args, ret in re.findall(
        r'pub extern "system" fn (Java_\w+)(?:<[^>]*>)?\(([^)]*)\)\s*(?:->\s*(\w+))?', rust
    ):
        params = [arg.split(":")[1].strip().split("<")[0]
                  for arg in args.split(",") if arg.strip()]
        if params[:2] != ["JNIEnv", "JClass"] or name in exports:
            sys.exit("Invalid or duplicate JNI export: " + name)
        exports[name] = (params[2:], ret or "()")

    if not declared:
        sys.exit("No Java declarations found")
    errors = []
    for name in sorted(declared.keys() | exports.keys()):
        if declared.get(name) != exports.get(name):
            errors.append(f"{name}: Java={declared.get(name)}, Rust={exports.get(name)}")

    for cls in ("FileEntry", "ArchiveEntry"):
        model = (JAVA / (cls + ".java")).read_text()
        args = re.search(r"public " + cls + r"\(([^)]*)\)", model)[1]
        types = {"String": "Ljava/lang/String;", "long": "J", "boolean": "Z", "int": "I"}
        descriptor = "(" + "".join(types[p.split()[0]] for p in args.split(",")) + ")V"
        path = package.replace(".", "/") + "/" + cls
        match = re.search(r'find_class\("' + path + r'"\)(.*?)\.new_object\(', rust, re.S)
        if not match or f'"{descriptor}"' not in match[1] + rust[match.end():match.end()+100]:
            errors.append(f"{cls}: missing class or constructor {descriptor}")
    if errors:
        sys.exit("\n".join(errors))
    print(f"Matched {len(declared)} native declarations and 2 model constructors.")


if __name__ == "__main__":
    check()
