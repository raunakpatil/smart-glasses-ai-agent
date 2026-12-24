"""Stands in for the person at the browser: signs in to the test Hermes and follows the page back to the app."""
import json, os, re, sys, urllib.error, urllib.request
from urllib.parse import urljoin, urlsplit

class Stay(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a): return None

url = sys.argv[1]
base = "{0.scheme}://{0.netloc}".format(urlsplit(url))
opener = urllib.request.build_opener(Stay, urllib.request.ProxyHandler({}))
try:
    r = opener.open(url)
except urllib.error.HTTPError as e:
    r = e
cookies = "; ".join(c.split(";")[0] for c in r.headers.get_all("set-cookie") or [])
body = json.dumps({"provider": "basic", "username": "tester", "password": os.environ["HERMES_E2E_PW"], "next": ""}).encode()
answer = json.load(opener.open(urllib.request.Request(base + "/auth/password-login", body,
    {"content-type": "application/json", "cookie": cookies, "origin": base})))
back = answer.get("next") or answer.get("redirect") or answer.get("url")
print("sign-in page finished:", urllib.request.build_opener(urllib.request.ProxyHandler({})).open(urljoin(base, back)).status)
