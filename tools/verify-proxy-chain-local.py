#!/usr/bin/env python3
"""Loopback-only data-path smoke test; not Android/device or remote-server proof.

Run ChainSelectionTest with TO_NEXT_QA_DIR set to produce the repository-built
proxy-chain-2-hop.json / proxy-chain-3-hop.json, then run this script with a Linux
Xray CLI built from the SAME pinned source and --config-dir pointing there.
No test credentials, external endpoints or private data are used.
"""
import argparse, asyncio, contextlib, json, socket, struct
from pathlib import Path

async def main(engine, config_dir):
    events = []
    async def copy(r, w):
        try:
            while data := await r.read(65536):
                w.write(data); await w.drain()
        finally:
            w.close()
    async def proxy(r, w, label):
        try:
            ver, n = await r.readexactly(2); methods = await r.readexactly(n)
            assert ver == 5 and 0 in methods
            w.write(b'\x05\x00'); await w.drain()
            ver, cmd, _, atyp = await r.readexactly(4)
            assert ver == 5 and cmd == 1
            if atyp == 1: host = socket.inet_ntoa(await r.readexactly(4))
            elif atyp == 3: host = (await r.readexactly((await r.readexactly(1))[0])).decode()
            else: raise AssertionError(f'Unexpected address type: {atyp}')
            port = struct.unpack('!H', await r.readexactly(2))[0]
            assert host == '127.0.0.1', f'Non-loopback request rejected: {host}'
            events.append({'hop': label, 'host': host, 'port': port})
            rr, ww = await asyncio.open_connection(host, port)
            w.write(b'\x05\x00\x00\x01\x7f\x00\x00\x01\x00\x00'); await w.drain()
            await asyncio.gather(copy(r, ww), copy(rr, w))
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
        finally: w.close()
    async def target(r, w):
        await r.readuntil(b'\r\n\r\n')
        data = b'TO_CHAIN_LOCAL_OK'
        w.write(b'HTTP/1.1 200 OK\r\nContent-Length: ' + str(len(data)).encode() + b'\r\nConnection: close\r\n\r\n' + data)
        await w.drain();w.close()
    servers = [await asyncio.start_server(target, '127.0.0.1', 19084)]
    for port, label in [(19081,'entry'), (19082,'middle'), (19083,'exit')]:
        async def handle(r,w,label=label): await proxy(r,w,label)
        servers.append(await asyncio.start_server(handle, '127.0.0.1', port))
    results=[]
    try:
        for count in [2,3]:
            events.clear()
            config = config_dir / f'proxy-chain-{count}-hop.json'
            check = await asyncio.create_subprocess_exec(str(engine), 'run', '-test', '-config', str(config), stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
            check_out = (await check.communicate())[0].decode(errors='replace')
            assert check.returncode == 0, check_out
            log_path = config_dir / f'native-chain-{count}-hop.log'
            with log_path.open('wb') as log:
                process = await asyncio.create_subprocess_exec(str(engine), 'run', '-config', str(config), stdout=log, stderr=asyncio.subprocess.STDOUT)
                try:
                    for _ in range(100):
                        if process.returncode is not None: raise AssertionError(log_path.read_text())
                        try: r,w=await asyncio.open_connection('127.0.0.1',10808);break
                        except ConnectionRefusedError: await asyncio.sleep(.1)
                    else: raise AssertionError('Xray inbound did not start')
                    w.write(b'\x05\x01\x00');await w.drain();assert await r.readexactly(2)==b'\x05\x00'
                    w.write(b'\x05\x01\x00\x01'+socket.inet_aton('127.0.0.1')+struct.pack('!H',19084));await w.drain()
                    reply=await r.readexactly(10);assert reply[1]==0,reply
                    w.write(b'GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n');await w.drain()
                    response=await asyncio.wait_for(r.read(),15);w.close()
                    assert b'TO_CHAIN_LOCAL_OK' in response,response
                    expected=[('entry',19083),('exit',19084)] if count==2 else [('entry',19082),('middle',19083),('exit',19084)]
                    assert [(e['hop'],e['port']) for e in events]==expected,events
                    results.append({'hop_count':count,'configuration_check':'passed','http_response':'passed','observed_path':events.copy()})
                finally:
                    if process.returncode is None: process.terminate()
                    with contextlib.suppress(asyncio.TimeoutError): await asyncio.wait_for(process.wait(),5)
                    if process.returncode is None: process.kill();await process.wait()
    finally:
        for server in servers: server.close();await server.wait_closed()
    report={'scope':'Linux pinned Xray, loopback SOCKS data path only; not a device/remote connectivity test','results':results}
    (config_dir/'native-chain-smoke-results.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(report,indent=2))

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--engine',type=Path,required=True);p.add_argument('--config-dir',type=Path,required=True);a=p.parse_args()
    asyncio.run(main(a.engine.resolve(),a.config_dir.resolve()))
