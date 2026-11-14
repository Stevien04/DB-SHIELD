"""Local Redis emulator for Java integration tests. Not a production Redis server."""
import argparse
from fakeredis import TcpFakeRedisServer
if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--port', type=int, default=16379)
    args=parser.parse_args()
    with TcpFakeRedisServer(('127.0.0.1',args.port),server_type='redis') as server:
        print('Redis-compatible test server ready',flush=True)
        server.serve_forever()
