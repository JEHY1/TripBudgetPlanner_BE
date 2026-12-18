#!/usr/bin/env python3
"""smoke.sh small 전용 가짜 서버. EC2 메타데이터(IMDSv2, IAM 역할)와 Azure 영수증 OCR을 흉내 낸다. 실제 클라우드에 접속하지 않는다.

사용법: fake-aws.py <포트> <요청 기록 파일>
"""
import json
import sys
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

port, log_path = int(sys.argv[1]), sys.argv[2]
ROLE = "/latest/meta-data/iam/security-credentials/"


class Handler(BaseHTTPRequestHandler):
    def answer(self, status, body="", headers=None):
        data = (body if isinstance(body, str) else json.dumps(body)).encode()
        self.send_response(status)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def record(self, what):
        with open(log_path, "a", encoding="utf-8") as log:
            log.write(f"{what} {self.client_address[0]}\n")

    def do_PUT(self):
        ttl = self.headers.get("X-aws-ec2-metadata-token-ttl-seconds")
        if self.path != "/latest/api/token" or not ttl:
            return self.answer(400)
        self.answer(200, "smoke-token", {"X-aws-ec2-metadata-token-ttl-seconds": ttl})

    def do_GET(self):
        if self.path == "/result":
            return self.answer(200, {"status": "succeeded", "analyzeResult": {"documents": []}})
        # IMDSv1(토큰 없는 요청)은 거절한다
        if self.headers.get("X-aws-ec2-metadata-token") != "smoke-token":
            return self.answer(401)
        if self.path == ROLE:
            return self.answer(200, "smoke-role")
        if self.path == ROLE + "smoke-role":
            self.record("role")
            now = datetime.now(timezone.utc)
            stamp = "%Y-%m-%dT%H:%M:%SZ"
            return self.answer(200, {
                "Code": "Success", "Type": "AWS-HMAC", "AccessKeyId": "smoke", "SecretAccessKey": "smoke", "Token": "smoke",
                "LastUpdated": now.strftime(stamp), "Expiration": (now + timedelta(hours=6)).strftime(stamp)})
        self.answer(404)

    def do_POST(self):
        image = self.rfile.read(int(self.headers["Content-Length"]))
        self.record("jpeg" if image[:3] == b"\xff\xd8\xff" else "other")
        self.answer(202, "", {"Operation-Location": f"http://{self.headers['Host']}/result"})

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("0.0.0.0", port), Handler).serve_forever()
