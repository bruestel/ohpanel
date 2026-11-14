#!/usr/bin/env python3
"""Checks a password against the NSPanel Pro web interface's stored hash.

The eWeLink app keeps it in shared_prefs/plain_config.xml under
LOCAL_WEB_AUTH_TOKEN: {"salt": "<hex>", "hash": "<hex>", "passwordVersion": n},
hash = PBKDF2-HMAC-SHA256(password, salt as its hex TEXT, 10000, 32 bytes), hex.

Usage: check_web_password.py [plain_config.xml]   (password on stdin)
"""
import getpass
import hashlib
import hmac
import json
import sys
import xml.etree.ElementTree as ET

KEY = "LOCAL_WEB_AUTH_TOKEN"


def load_token(path):
    for node in ET.parse(path).getroot().iter("string"):
        if node.get("name") == KEY:
            return json.loads(node.text or "")
    sys.exit(f"{KEY} not in {path} (no password set?)")


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "plain_config.xml"
    token = load_token(path)
    if sys.stdin.isatty():
        password = getpass.getpass("Passwort: ")
    else:
        password = sys.stdin.readline().rstrip("\r\n")
    digest = hashlib.pbkdf2_hmac(
        "sha256", password.encode(), token["salt"].encode(), 10000, 32).hex()
    if hmac.compare_digest(digest, token["hash"].lower()):
        print(f"richtig (passwordVersion {token.get('passwordVersion')})")
        return 0
    print("falsch")
    return 1


if __name__ == "__main__":
    sys.exit(main())
