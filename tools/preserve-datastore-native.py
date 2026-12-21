#!/usr/bin/env python3
"""Preserve stripped DataStore bytes from a prior APK after strict ELF checks.
Usage: python tools/preserve-datastore-native.py PREVIOUS_APK UNSIGNED_APK OUTPUT_APK
Run before zipalign/signing. No application code or other ZIP entries are changed.
"""
import hashlib, json, struct, sys, zipfile
from pathlib import Path

def runtime_sections(b):
    assert b[:6] == b'\x7fELF\x02\x01', 'Requires ELF64 little-endian'
    h = struct.unpack_from('<16sHHIQQQIHHHHHH', b)
    ss = [struct.unpack_from('<IIQQQQIIQQ', b, h[6] + i*h[11]) for i in range(h[12])]
    st = ss[h[13]]; names = b[st[4]:st[4]+st[5]]
    sections = {}
    for s in ss:
        if s[2] & 2:
            name = names[s[0]:].split(b'\0')[0].decode()
            # SHT_NOBITS has virtual zeroed storage, not bytes at its file offset.
            data = b'' if s[1] == 8 else b[s[4]:s[4]+s[5]]
            sections[name] = (s[1:4], s[5], data)
    ph = b[h[5]:h[5]+h[9]*h[10]]
    return h[:6] + h[7:12], ph, sections

def main():
    previous, unsigned, output = map(Path, sys.argv[1:])
    assert output.resolve() not in (previous.resolve(), unsigned.resolve())
    name = 'lib/arm64-v8a/libdatastore_shared_counter.so'
    with zipfile.ZipFile(previous) as old, zipfile.ZipFile(unsigned) as new:
        assert old.testzip() is None and new.testzip() is None
        a, b = old.read(name), new.read(name)
        assert runtime_sections(a) == runtime_sections(b), 'Runtime ELF code/layout mismatch'
        assert len(a) <= len(b), 'Previous binary is not stripped'
        with zipfile.ZipFile(output, 'w') as z:
            for item in new.infolist():
                z.writestr(item, a if item.filename == name else new.read(item.filename))
    with zipfile.ZipFile(unsigned) as before, zipfile.ZipFile(output) as after:
        assert before.namelist() == after.namelist() and after.testzip() is None
        assert all(before.read(n) == after.read(n) for n in before.namelist() if n != name)
        assert after.read(name) == a
    print(json.dumps({'library': name, 'runtimeSectionsIdentical': True,
                      'previousBytes': len(a), 'unstrippedBytes': len(b),
                      'preservedSha256': hashlib.sha256(a).hexdigest(),
                      'otherZipEntriesUnchanged': True}, indent=2))
if __name__ == '__main__':
    main()
