#!/usr/bin/env python3
"""Restore checksum-pinned binary inputs from the paired self-contained source ZIP."""
import argparse, hashlib, json, os, pathlib, tempfile, zipfile

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--from', dest='archive', required=True)
    parser.add_argument('--engines-only', action='store_true')
    args = parser.parse_args()
    root = pathlib.Path(__file__).resolve().parents[1]
    manifest = json.loads((root / 'BUILD-INPUTS.json').read_text())
    records = manifest['files']
    if args.engines_only:
        records = [x for x in records if x['path'].startswith('app/')]
    count = 0
    with zipfile.ZipFile(args.archive) as source:
        names = source.namelist()
        if len(names) != len(set(names)):
            raise RuntimeError('Duplicate ZIP entry rejected')
        for record in records:
            relative = pathlib.PurePosixPath(record['path'])
            if relative.is_absolute() or '..' in relative.parts:
                raise RuntimeError('Unsafe input manifest path')
            target = root.joinpath(*relative.parts)
            if not target.resolve().is_relative_to(root):
                raise RuntimeError('Out-of-tree destination rejected')
            if target.is_file() and digest(target) == record['sha256']:
                continue
            info = source.getinfo('TO-Client/' + record['path'])
            if info.file_size != record['size'] or info.is_dir():
                raise RuntimeError('Declared input size mismatch')
            if (info.external_attr >> 16) & 0o170000 == 0o120000:
                raise RuntimeError('Symlink ZIP entry rejected')
            target.parent.mkdir(parents=True, exist_ok=True)
            fd, name = tempfile.mkstemp(prefix='.restore-', dir=target.parent)
            temporary = pathlib.Path(name)
            try:
                h = hashlib.sha256()
                total = 0
                with os.fdopen(fd, 'wb') as output, source.open(info) as stream:
                    while True:
                        block = stream.read(1024 * 1024)
                        if not block:
                            break
                        total += len(block)
                        if total > record['size']:
                            raise RuntimeError('Actual input size mismatch')
                        h.update(block)
                        output.write(block)
                if total != record['size'] or h.hexdigest() != record['sha256']:
                    raise RuntimeError('Binary input checksum mismatch')
                temporary.chmod(record.get('mode', 0o644) & 0o777)
                os.replace(temporary, target)
                count += 1
            finally:
                temporary.unlink(missing_ok=True)
    print('Verified restoration completed; files restored:', count)

def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(block)
    return h.hexdigest()

if __name__ == '__main__':
    main()
