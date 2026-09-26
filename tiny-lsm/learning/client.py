"""Minimal RESP2 client: python client.py SET hello world (no pip packages)."""
import argparse
import socket


def encode(args):
    values = [a if isinstance(a, bytes) else str(a).encode() for a in args]
    return b'*%d\r\n' % len(values) + b''.join(b'$%d\r\n' % len(v) + v + b'\r\n' for v in values)


def read_reply(stream):
    line = stream.readline()
    if not line.endswith(b'\r\n'):
        raise EOFError('connection closed before reply')
    kind, value = line[:1], line[1:-2]
    if kind in (b'+', b'-'):
        return line[:-2]
    if kind == b':':
        return int(value)
    if kind == b'$':
        size = int(value)
        if size == -1:
            return None
        payload = stream.read(size)
        if len(payload) != size or stream.read(2) != b'\r\n':
            raise EOFError('incomplete bulk reply')
        return payload
    if kind == b'*':
        return [read_reply(stream) for _ in range(int(value))]
    raise ValueError('unexpected RESP reply')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=6379)
    parser.add_argument('command', nargs='+')
    args = parser.parse_args()
    with socket.create_connection(('127.0.0.1', args.port), timeout=5) as sock:
        sock.sendall(encode(args.command))
        with sock.makefile('rb') as stream:
            print(repr(read_reply(stream)))
