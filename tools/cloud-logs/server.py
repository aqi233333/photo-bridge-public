"""Self-hosted PhotoBridge text diagnostics inbox. Archives are never extracted."""
import argparse
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import ssl
import sqlite3
from contextlib import contextmanager
import secrets
import tempfile
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = Path('diagnostic-inbox')
MAX_UPLOAD = 2 * 1024 * 1024
MAX_STORAGE = 1024 * 1024 * 1024
LOCK = threading.Lock()
UPLOAD_SLOTS = threading.BoundedSemaphore(2)
SHA256 = re.compile(r"[0-9a-f]{64}")


def clean():
    files = sorted(ROOT.glob('*.zip'), key=lambda f: f.stat().st_mtime)
    total = sum(f.stat().st_size for f in files)
    for file in files:
        size = file.stat().st_size
        if file.stat().st_mtime < time.time() - 30 * 86400 or total > MAX_STORAGE:
            file.unlink()
            total -= size


class LogUploadGuard:
    """Anonymous proof-of-work registration, per-install identities, one-use grants and quotas."""
    def __init__(self, root):
        self.path = root / 'upload-guard.sqlite3'

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.path, timeout=5, isolation_level=None)
        db.execute("PRAGMA busy_timeout=5000")
        db.executescript("""
            CREATE TABLE IF NOT EXISTS challenges (digest TEXT PRIMARY KEY, ip TEXT NOT NULL, expires INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS devices (digest TEXT PRIMARY KEY, id TEXT UNIQUE NOT NULL, created INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS grants (digest TEXT PRIMARY KEY, device TEXT NOT NULL, sha TEXT NOT NULL,
                size INTEGER NOT NULL, expires INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS limits (key TEXT PRIMARY KEY, window INTEGER NOT NULL,
                count INTEGER NOT NULL, bytes INTEGER NOT NULL);
        """)
        try:
            yield db
        finally:
            db.close()

    @staticmethod
    def digest(value):
        return hashlib.sha256(value.encode('ascii')).hexdigest()

    @staticmethod
    def clean(db, now):
        db.execute("DELETE FROM challenges WHERE expires <= ?", (now,))
        db.execute("DELETE FROM grants WHERE expires <= ?", (now,))
        db.execute("DELETE FROM limits WHERE window < ?", (now - 172800,))

    @staticmethod
    def limit(db, key, now, period, max_count, max_bytes=0, size=0):
        window = now - now % period
        old = db.execute("SELECT count, bytes FROM limits WHERE key=? AND window=?", (key, window)).fetchone()
        count, used = old or (0, 0)
        if count >= max_count or (max_bytes and used + size > max_bytes):
            return False
        db.execute("INSERT OR REPLACE INTO limits VALUES (?, ?, ?, ?)",
                   (key, window, count + 1, used + size))
        return True

    POW_BITS = 18

    @classmethod
    def valid_proof(cls, challenge, nonce):
        if type(nonce) is not int or not 0 <= nonce < 2**32:
            return False
        raw = hashlib.sha256(f'{challenge}:{nonce}'.encode('ascii')).digest()
        return int.from_bytes(raw[:4], 'big') >> (32 - cls.POW_BITS) == 0

    def challenge(self, ip):
        now = int(time.time())
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            if not (self.limit(db, 'enroll-ip:' + ip, now, 3600, 30)
                    and self.limit(db, 'enroll-global', now, 86400, 3000)):
                db.rollback()
                return 429, {}
            value = secrets.token_urlsafe(24)
            db.execute("INSERT INTO challenges VALUES (?, ?, ?)",
                       (self.digest(value), ip, now + 120))
            db.commit()
            return 200, {'challenge': value, 'difficulty': self.POW_BITS, 'expiresIn': 120}

    def revoke(self, device):
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("DELETE FROM grants WHERE device=?", (device,))
            db.execute("DELETE FROM devices WHERE id=?", (device,))
            db.commit()

    @staticmethod
    def valid(value):
        return isinstance(value, str) and 20 <= len(value) <= 128 and re.fullmatch(r'[A-Za-z0-9_-]+', value)

    def request_allowed(self, ip):
        now = int(time.time())
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            self.clean(db, now)
            allowed = self.limit(db, 'requests:' + ip, now, 60, 30)
            db.commit()
            return allowed

    def enroll(self, challenge, nonce, ip):
        if not self.valid(challenge) or not self.valid_proof(challenge, nonce):
            return 401, {}
        now = int(time.time())
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            found = db.execute("DELETE FROM challenges WHERE digest=? AND ip=? AND expires>?",
                               (self.digest(challenge), ip, now)).rowcount
            if not found:
                db.commit()
                return 401, {}
            identity = secrets.token_urlsafe(32)
            device = secrets.token_hex(12)
            db.execute("INSERT INTO devices VALUES (?,?,?)", (self.digest(identity), device, now))
            db.commit()
            return 200, {'deviceId': device, 'credential': identity}

    def grant(self, identity, sha, size, ip):
        if not self.valid(identity) or not SHA256.fullmatch(sha) or not 0 < size <= MAX_UPLOAD:
            return 401, {}
        now = int(time.time())
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT id FROM devices WHERE digest=?", (self.digest(identity),)).fetchone()
            if not row:
                db.commit()
                return 401, {}
            device = row[0]
            if not (self.limit(db, 'daily-device:' + device, now, 86400, 20, 20*1024*1024, size)
                    and self.limit(db, 'daily-ip:' + ip, now, 86400, 100, 100*1024*1024, size)
                    and self.limit(db, 'daily-global', now, 86400, 1000, 256*1024*1024, size)):
                db.rollback()
                return 429, {}
            value = secrets.token_urlsafe(32)
            db.execute("INSERT INTO grants VALUES (?,?,?,?,?)",
                       (self.digest(value), device, sha, size, now + 120))
            db.commit()
            return 200, {'grant': value, 'expiresIn': 120}

    def consume(self, value, sha, size):
        if not self.valid(value):
            return False
        now = int(time.time())
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            found = db.execute("DELETE FROM grants WHERE digest=? AND sha=? AND size=? AND expires>?",
                               (self.digest(value), sha, size, now)).rowcount
            db.commit()
            return bool(found)


def validate_log_archive(path):
    with zipfile.ZipFile(path) as archive:
        items = archive.infolist()
        names = [i.filename for i in items]
        content_names = {'ptp.txt', 'crash.txt', 'feedback.txt'}
        allowed = {'incident.txt', 'contact.txt'} | content_names
        if len(names) != len(set(names)) or set(names) - allowed or 'incident.txt' not in names:
            return False
        if len(set(names) & content_names) != 1 or sum(i.file_size for i in items) > 8 * 1024 * 1024:
            return False
        for item in items:
            if item.is_dir() or item.flag_bits & 1 or (item.filename == 'contact.txt' and item.file_size > 512):
                return False
            raw = archive.read(item)
            text = raw.decode('utf-8', errors='strict')
            if any(ord(c) < 32 and c not in '\r\n\t' for c in text):
                return False
        return True


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def setup(self):
        super().setup()
        self.connection.settimeout(60)

    def reply(self, code, payload):
        data = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Connection', 'close')
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(data)
        self.close_connection = True

    def do_GET(self):
        if self.path == '/health':
            return self.reply(200, {'ok': True})
        return self.reply(404, {'error': 'path'})

    def do_POST(self):
        if self.path in ('/v1/logs/challenge', '/v1/logs/enroll', '/v1/logs/grant'):
            return self.handle_log_control()
        match = re.fullmatch(r'/v1/logs/([0-9a-f]{64})', self.path)
        if not match:
            return self.reply(404, {'error': 'path'})
        guard = LogUploadGuard(ROOT)
        if not guard.request_allowed(self.client_address[0]):
            return self.reply(429, {'error': 'rate limited'})
        try:
            size = int(self.headers.get('Content-Length', '-1'))
        except ValueError:
            size = -1
        if not 0 < size <= MAX_UPLOAD or self.headers.get('Transfer-Encoding'):
            return self.reply(413, {'error': 'size'})
        grant = self.headers.get('Authorization', '').removeprefix('Bearer ')
        if not UPLOAD_SLOTS.acquire(blocking=False):
            return self.reply(503, {'error': 'upload busy'})
        try:
            if not guard.consume(grant, match.group(1), size):
                return self.reply(401, {'error': 'upload grant required'})
            return self.store_log(match.group(1), size)
        finally:
            UPLOAD_SLOTS.release()

    def store_log(self, digest, size):
        self.connection.settimeout(15)
        target = ROOT / (digest + '.zip')
        temp = None
        try:
            with tempfile.NamedTemporaryFile(dir=ROOT, suffix='.part', delete=False) as output:
                temp = Path(output.name)
                sha = hashlib.sha256()
                remaining = size
                while remaining:
                    chunk = self.rfile.read(min(65536, remaining))
                    if not chunk:
                        raise ValueError('incomplete')
                    sha.update(chunk)
                    output.write(chunk)
                    remaining -= len(chunk)
                output.flush()
                os.fsync(output.fileno())
            if sha.hexdigest() != digest:
                return self.reply(422, {'error': 'sha256'})
            if not validate_log_archive(temp):
                return self.reply(422, {'error': 'text archive required'})
            with LOCK:
                clean()
                if not target.exists():
                    os.replace(temp, target)
                    os.chmod(target, 0o600)
                clean()
            self.reply(200, {'id': digest, 'stored': True})
        except (ValueError, UnicodeError, RuntimeError, NotImplementedError, zipfile.BadZipFile):
            self.reply(422, {'error': 'invalid zip'})
        except (TimeoutError, OSError):
            self.reply(503, {'error': 'retry later'})
        finally:
            if temp is not None:
                temp.unlink(missing_ok=True)

    def handle_log_control(self):
        guard = LogUploadGuard(ROOT)
        ip = self.client_address[0]
        if not guard.request_allowed(ip):
            return self.reply(429, {'error': 'rate limited'})
        try:
            size = int(self.headers.get('Content-Length', '-1'))
            if not 0 < size <= 2048 or self.headers.get('Transfer-Encoding'):
                return self.reply(413, {'error': 'size'})
            raw = self.rfile.read(size)
            if len(raw) != size:
                return self.reply(400, {'error': 'incomplete'})
            body = json.loads(raw)
            if not isinstance(body, dict):
                return self.reply(400, {'error': 'body'})
            if self.path.endswith('/challenge'):
                status, result = guard.challenge(ip)
            elif self.path.endswith('/enroll'):
                status, result = guard.enroll(body.get('challenge'), body.get('nonce'), ip)
            else:
                identity = self.headers.get('Authorization', '').removeprefix('Bearer ')
                sha, size = body.get('sha256'), body.get('size')
                if not isinstance(sha, str) or type(size) is not int:
                    return self.reply(400, {'error': 'body'})
                status, result = guard.grant(identity, sha, size, ip)
            return self.reply(status, result)
        except (ValueError, OSError, sqlite3.Error):
            return self.reply(400, {'error': 'invalid request'})

class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 16
    slots = threading.BoundedSemaphore(8)

    def get_request(self):
        connection, address = super().get_request()
        connection.settimeout(10)
        return connection, address

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            request.close()
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            request = self.tls.wrap_socket(request, server_side=True)
            super().process_request_thread(request, address)
        except (OSError, ssl.SSLError):
            request.close()
        finally:
            self.slots.release()


def main():
    global ROOT
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('--root', type=Path, required=True, help='Private storage directory outside the repository')
    args.add_argument('--cert', type=Path, required=True)
    args.add_argument('--key', type=Path, required=True)
    args.add_argument('--bind', default='127.0.0.1')
    args.add_argument('--port', type=int, default=8443)
    config = args.parse_args()
    ROOT = config.root
    ROOT.mkdir(parents=True, exist_ok=True, mode=0o700)
    clean()
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(config.cert, config.key)

    def housekeeping():
        while True:
            time.sleep(3600)
            with LOCK:
                clean()

    with Server((config.bind, config.port), Handler) as server:
        server.tls = tls
        threading.Thread(target=housekeeping, daemon=True).start()
        server.serve_forever()


if __name__ == '__main__':
    main()
