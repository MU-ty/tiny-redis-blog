"""Real TCP tests, process kill/restart, malformed clients, and concurrent INCR."""
import concurrent.futures
import pathlib
import socket
import subprocess
import sys
import tempfile
import time
from client import encode, read_reply


def main():
    exe = str(pathlib.Path(sys.argv[1]).resolve())
    with tempfile.TemporaryDirectory(prefix='tiny-redis-network-') as temp:
        with socket.socket() as reservation:
            reservation.bind(('127.0.0.1', 0))
            port = reservation.getsockname()[1]
        aof = pathlib.Path(temp) / 'test.aof'
        proc = None

        def start():
            p = subprocess.Popen([exe, '--port', str(port), '--aof', str(aof)],
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            for _ in range(100):
                if p.poll() is not None:
                    raise RuntimeError(p.communicate())
                try:
                    with socket.create_connection(('127.0.0.1', port), timeout=.1):
                        return p
                except OSError:
                    time.sleep(.05)
            p.kill(); p.wait()
            raise RuntimeError('server did not start')

        def command(*args):
            with socket.create_connection(('127.0.0.1', port), timeout=5) as s:
                s.sendall(encode(args))
                with s.makefile('rb') as stream:
                    return read_reply(stream)

        try:
            proc = start()
            assert command('PING') == b'+PONG'
            frame = encode(['SET', 'binary', b'hello\x00\r\nworld'])
            with socket.create_connection(('127.0.0.1', port), timeout=5) as s:
                for byte in frame:
                    s.sendall(bytes([byte])); time.sleep(.002)
                with s.makefile('rb') as stream:
                    assert read_reply(stream) == b'+OK'
                    s.sendall(encode(['GET', 'binary']) + encode(['INCR', 'n']) + encode(['GET', 'n']))
                    assert read_reply(stream) == b'hello\x00\r\nworld'
                    assert read_reply(stream) == 1
                    assert read_reply(stream) == b'1'
                    s.sendall(b''.join(encode(['PING']) for _ in range(200)))
                    assert all(read_reply(stream) == b'+PONG' for _ in range(200))
            assert command('HSET', 'user', 'name', 'alice', 'age', '20') == 2
            assert command('GET', 'user').startswith(b'-WRONGTYPE')
            assert command('HGET', 'user', 'name') == b'alice'
            assert command('SET', 'life', 'short', 'PX', '150') == b'+OK'
            assert command('SET', 'future', 'long', 'PX', '60000') == b'+OK'
            assert command('SET', 'lock', 'owner', 'NX', 'PX', '5000') == b'+OK'
            assert command('SET', 'lock', 'other', 'NX', 'PX', '5000') is None
            assert command('CADDEL', 'lock', 'other') == 0
            assert command('CADDEL', 'lock', 'owner') == 1
            with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
                results = list(pool.map(lambda _: command('INCR', 'shared'), range(80)))
            assert sorted(results) == list(range(1, 81))
            for bad in [b'*0\r\n', b'*2\r\n$-1\r\n', b'*1\r\n$1\r\naXX']:
                with socket.create_connection(('127.0.0.1', port), timeout=5) as s:
                    s.sendall(bad)
                    with s.makefile('rb') as stream:
                        assert read_reply(stream).startswith(b'-ERR')
            assert command('PING') == b'+PONG'
            # Kill without shutdown: acknowledged writes must survive from AOF.
            proc.kill(); proc.communicate(); proc = None
            time.sleep(.2)
            proc = start()
            assert command('GET', 'binary') == b'hello\x00\r\nworld'
            assert command('GET', 'shared') == b'80'
            assert command('HGETALL', 'user') == [b'age', b'20', b'name', b'alice']
            assert command('GET', 'life') is None
            assert command('GET', 'future') == b'long'
            assert 0 < command('PTTL', 'future') < 60000
            proc.kill(); proc.communicate(); proc = None
            with aof.open('ab') as f:
                f.write(b'*3\r\n$3\r\nSET\r\n$5\r\n')
            broken = subprocess.run([exe, '--port', str(port), '--aof', str(aof)], capture_output=True, timeout=10)
            assert broken.returncode != 0 and b'truncated AOF' in broken.stderr
            print('PASS: real TCP, fragmentation, binary values, 200-command pipeline, 80 concurrent writes, malformed clients, kill/restart, TTL, AOF corruption')
        finally:
            if proc is not None:
                proc.kill(); proc.communicate()


if __name__ == '__main__':
    main()
