"""Build disposable, synthetic inputs for the JVM tests in the host test directory."""
import gzip
import io
from pathlib import Path
import struct
import tarfile
import zipfile

FIXTURES = Path("fixtures")


def binary_xml(utf8):
    def words(*values):
        return struct.pack("<" + "I" * len(values), *values)

    def chunk(kind, header, data):
        return struct.pack("<HHI", kind, header, 8 + len(data)) + data

    def node(kind, data):
        return chunk(kind, 16, words(1, missing) + data)

    def attribute(namespace, name, raw, kind, value):
        return words(namespace, name, raw) + struct.pack("<HBBI", 8, 0, kind, value)

    def start(name, attrs):
        header = struct.pack("<6H", 20, 20, len(attrs), 0, 0, 0)
        return node(0x102, words(missing, name) + header + b"".join(attrs))

    missing = 0xffffffff
    names = [
        "manifest", "android", "http://schemas.android.com/apk/res/android",
        "package", "io.librefiles.sample", "versionCode", "application",
        "label", "A & B", "debuggable",
    ]
    data = bytearray()
    offsets = []
    for name in names:
        offsets.append(len(data))
        if utf8:
            data.extend(bytes([len(name), len(name)]) + name.encode() + b"\0")
        else:
            data.extend(struct.pack("<H", len(name)) + name.encode("utf-16le") + b"\0\0")
    data.extend(b"\0" * (-len(data) % 4))
    metadata = words(len(names), 0, 256 if utf8 else 0, 28 + 4 * len(names), 0)
    pool = chunk(1, 28, metadata + words(*offsets) + data)
    xml = pool + node(0x100, words(1, 2))
    xml += start(0, [attribute(missing, 3, 4, 3, 4), attribute(2, 5, missing, 16, 7)])
    xml += start(6, [attribute(2, 7, missing, 3, 8), attribute(2, 9, missing, 18, 0)])
    xml += node(0x103, words(missing, 6)) + node(0x103, words(missing, 0))
    return chunk(3, 8, xml + node(0x101, words(1, 2)))


def archive(name, entries, method=zipfile.ZIP_STORED):
    with zipfile.ZipFile(FIXTURES / name, "w", method) as output:
        for path, content in entries:
            output.writestr(path, content)


def make_archives():
    archive("manifest.zip", [("AndroidManifest.xml", binary_xml(True))])
    archive("normal.zip", [
        ("docs/notes.txt", b"hello"), ("images/test.png", b"\x89PNG\r\n\x1a\n"), ("empty/", b""),
    ])
    normal = (FIXTURES / "normal.zip").read_bytes()
    (FIXTURES / "truncated.zip").write_bytes(normal[:-24])
    archive("ratio-limit.zip", [("large.txt", b"x" * 256 * 1024)], zipfile.ZIP_DEFLATED)
    archive("big.zip", [("big.bin", b"X" * 1024 * 1024)])
    for label, name in [
        ("unsafe-names", "/absolute"), ("protected", "Android/file"),
        ("backslash", "a\\b"), ("snapshot", "file.rbs"), ("escape", "../outside"),
    ]:
        archive(label + ".zip", [(name, b"blocked")])
    link = zipfile.ZipInfo("link")
    link.create_system = 3
    link.external_attr = 0o120777 << 16
    archive("symlink.zip", [(link, b"outside")])
    with tarfile.open(FIXTURES / "normal.tar", "w") as output:
        item = tarfile.TarInfo("text.txt")
        item.size = 5
        output.addfile(item, io.BytesIO(b"hello"))
    tar = (FIXTURES / "normal.tar").read_bytes()
    (FIXTURES / "normal.tar.gz").write_bytes(gzip.compress(tar, mtime=0))
    (FIXTURES / "broken.tar").write_bytes(tar[:512])
    (FIXTURES / "plain.gz").write_bytes(gzip.compress(b"hello", mtime=0))
    (FIXTURES / "bad.gz").write_bytes(gzip.compress(b"hello", mtime=0)[:-4])


if __name__ == "__main__":
    FIXTURES.mkdir()
    (FIXTURES / "axml8.xml").write_bytes(binary_xml(True))
    (FIXTURES / "axml16.xml").write_bytes(binary_xml(False))
    (FIXTURES / "utf8-crlf.txt").write_bytes("hello\r\nworld\r\n".encode())
    (FIXTURES / "utf16le-crlf.txt").write_bytes(b"\xff\xfe" + "hello\r\nworld\r\n".encode("utf-16le"))
    (FIXTURES / "utf16be-lf.txt").write_bytes(b"\xfe\xff" + "hello\nworld\n".encode("utf-16be"))
    (FIXTURES / "invalid-utf8.txt").write_bytes(b"\xff\x81\xff\x80")
    (FIXTURES / "empty.bin").touch()
    make_archives()
