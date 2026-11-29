#!/usr/bin/env python3
"""Mint a development JWT accepted by every SCM service (same secret/issuer as scm-common).

    python3 scripts/dev-token.py <username> <ROLE[,ROLE...]> [ttl_seconds] [audience]
    python3 scripts/dev-token.py admin ADMIN
    curl -H "Authorization: Bearer $(python3 scripts/dev-token.py manager MANAGER)" localhost:8080/api/products

SERVICE tokens are only accepted by the service named in their audience (its spring.application.name), and
never through the gateway:
    python3 scripts/dev-token.py order-service SERVICE 300 inventory-service

The secret is JWT_SECRET: taken from the environment, otherwise from the .env file in the project root
(the same one the services use). There is no built-in secret. Never use this in production.
"""
import base64, hashlib, hmac, json, os, sys, time, uuid

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read_env_file(name: str):
    """Value of NAME=value in the project's .env file, or None."""
    path = os.path.join(PROJECT_ROOT, ".env")
    if not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8") as env_file:
        for line in env_file:
            line = line.strip()
            if line.startswith(name + "="):
                return line.split("=", 1)[1]
    return None


def jwt_secret() -> bytes:
    secret = os.environ.get("JWT_SECRET") or read_env_file("JWT_SECRET")
    if not secret:
        sys.exit("JWT_SECRET is not set: export it, or add it to the .env file in the project root "
                 "(see .env.example)")
    return secret.encode()


def b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def mint(sub: str, roles: list, ttl: int = 3600, audience: str = None) -> str:
    secret = jwt_secret()
    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    payload = {"jti": str(uuid.uuid4()), "iss": os.environ.get("JWT_ISSUER", "scm-platform"), "sub": sub,
               "iat": now, "exp": now + ttl, "roles": roles}
    if audience:
        payload["aud"] = audience.lower()
    signing_input = f"{b64(json.dumps(header).encode())}.{b64(json.dumps(payload).encode())}"
    sig = hmac.new(secret, signing_input.encode(), hashlib.sha256).digest()
    return f"{signing_input}.{b64(sig)}"


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    print(mint(sys.argv[1], [r.strip().upper() for r in sys.argv[2].split(",") if r.strip()],
               int(sys.argv[3]) if len(sys.argv) > 3 else 3600,
               sys.argv[4] if len(sys.argv) > 4 else None))
