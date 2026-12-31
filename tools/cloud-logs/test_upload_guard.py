import hashlib
import http.client
import io
import json
from pathlib import Path
import tempfile
import threading
import unittest
import zipfile
from http.server import ThreadingHTTPServer
import server


class UploadGuardTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.old_root = server.ROOT
        self.old_pow = server.LogUploadGuard.POW_BITS
        server.LogUploadGuard.POW_BITS = 8
        server.ROOT = Path(self.temp.name)
        self.guard = server.LogUploadGuard(server.ROOT)
        self.httpd = ThreadingHTTPServer(('127.0.0.1', 0), server.Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        server.ROOT = self.old_root
        server.LogUploadGuard.POW_BITS = self.old_pow
        self.temp.cleanup()

    def post(self, path, data, bearer=None):
        conn = http.client.HTTPConnection('127.0.0.1', self.httpd.server_address[1], timeout=5)
        headers = {'Content-Type': 'application/json'}
        if bearer:
            headers['Authorization'] = 'Bearer ' + bearer
        if isinstance(data, dict):
            data = json.dumps(data).encode()
        try:
            conn.request('POST', path, data, headers)
            r = conn.getresponse()
            return r.status, json.loads(r.read())
        finally:
            conn.close()

    def enroll(self):
        status, proof = self.post('/v1/logs/challenge', {})
        self.assertEqual(status, 200)
        challenge = proof['challenge']
        nonce = next(n for n in range(100000) if self.guard.valid_proof(challenge, n))
        body = {'challenge': challenge, 'nonce': nonce}
        self.assertFalse(self.guard.enroll(challenge, nonce, '192.0.2.50')[0] == 200)
        status, result = self.post('/v1/logs/enroll', body)
        self.assertEqual(status, 200)
        self.assertEqual(self.post('/v1/logs/enroll', body)[0], 401)
        return result

    def archive(self, name='crash.txt', data=b'java.lang.Exception'):
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, 'w') as z:
            z.writestr('incident.txt', 'version=0.5.68')
            z.writestr(name, data)
            z.writestr('contact.txt', 'wechat=test_user')
        return buf.getvalue()

    def grant(self, identity, body):
        sha = hashlib.sha256(body).hexdigest()
        status, result = self.post('/v1/logs/grant', {'sha256': sha, 'size': len(body)}, identity)
        self.assertEqual(status, 200)
        return sha, result['grant']

    def test_full_path_rejects_legacy_and_replay(self):
        registration = self.enroll()
        identity = registration['credential']
        body = self.archive()
        sha, grant = self.grant(identity, body)
        path = '/v1/logs/' + sha
        self.assertEqual(self.post(path, body, identity)[0], 401)
        self.assertEqual(self.post(path, body, grant), (200, {'id': sha, 'stored': True}))
        self.assertEqual(self.post(path, body, grant)[0], 401)
        self.assertEqual((server.ROOT / (sha + '.zip')).read_bytes(), body)
        self.guard.revoke(registration['deviceId'])
        self.assertEqual(self.post('/v1/logs/grant', {'sha256': sha, 'size': len(body)}, identity)[0], 401)

    def test_rejects_image_and_nontext_and_wrong_digest(self):
        identity = self.enroll()['credential']
        for body in (self.archive('photo.jpg', b'jpg'), self.archive(data=b'\xff\x00')):
            sha, grant = self.grant(identity, body)
            self.assertEqual(self.post('/v1/logs/' + sha, body, grant)[0], 422)
        body = self.archive()
        sha, grant = self.grant(identity, body)
        self.assertEqual(self.post('/v1/logs/' + sha, bytes([body[0] ^ 1]) + body[1:], grant)[0], 422)
        self.assertFalse(list(server.ROOT.glob('*.zip')))

    def test_feedback_uses_same_text_upload_contract(self):
        identity = self.enroll()['credential']
        body = self.archive('feedback.txt', 'Feedback from Android'.encode('utf-8'))
        sha, grant = self.grant(identity, body)
        self.assertEqual(self.post('/v1/logs/' + sha, body, grant), (200, {'id': sha, 'stored': True}))

    def test_device_quota_does_not_consume_other_device_quota(self):
        first = self.enroll()['credential']
        sha = 'a' * 64
        for _ in range(20):
            self.assertEqual(self.guard.grant(first, sha, 100, '1.2.3.4')[0], 200)
        self.assertEqual(self.guard.grant(first, sha, 100, '1.2.3.4')[0], 429)
        second = self.enroll()['credential']
        self.assertEqual(self.guard.grant(second, sha, 100, '1.2.3.4')[0], 200)

    def test_public_registration_limits_and_bad_proof(self):
        for i in range(30):
            self.assertEqual(self.guard.challenge('192.0.2.99')[0], 200)
        self.assertEqual(self.guard.challenge('192.0.2.99')[0], 429)
        _, response = self.guard.challenge('192.0.2.100')
        challenge = response['challenge']
        bad_nonce = next(n for n in range(100) if not self.guard.valid_proof(challenge, n))
        self.assertEqual(self.guard.enroll(challenge, bad_nonce, '192.0.2.100')[0], 401)
