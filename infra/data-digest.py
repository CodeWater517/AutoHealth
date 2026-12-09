"""Fingerprint the COPY blocks and sequence positions of a pg_dump data stream."""
import hashlib
import sys

blocks = {}
table = None
for line in sys.stdin.buffer:
    if table is not None:
        if line == b"\\.\n":
            blocks[table] = digest.digest()
            table = None
        else:
            digest.update(line)
    elif line.startswith(b"COPY "):
        table = line
        digest = hashlib.sha256()
    elif line.startswith(b"SELECT pg_catalog.setval("):
        blocks[line] = b""
if table is not None or not any(key.startswith(b"COPY ") for key in blocks):
    raise SystemExit("Missing or incomplete COPY data")
fingerprint = hashlib.sha256()
for key, value in sorted(blocks.items()):
    fingerprint.update(key)
    fingerprint.update(value)
print(fingerprint.hexdigest())
