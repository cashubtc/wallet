"""Drives the two phones of the Nearby device suite.

Environment:
  NEARBY_IOS_UDID   hardware UDID of the iPhone (USB)
  NEARBY_ADB_SERIAL adb serial of the Android phone (optional with one device)
  NEARBY_ADB        path to adb (default: adb)
"""
import base64, json, os, plistlib, re, socket, struct, subprocess, time
import xml.etree.ElementTree as ET

ADB = os.environ.get("NEARBY_ADB", "adb")
SERIAL = os.environ.get("NEARBY_ADB_SERIAL")
UDID = os.environ.get("NEARBY_IOS_UDID", "")
ANDROID_PKG = os.environ.get("NEARBY_ANDROID_PKG", "com.cashu.me.debug")
T0 = time.time()


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


class IOS:
    name = "iPhone"
    port = 8765

    def _mux(self, msg, s=None):
        if s is None:
            s = socket.socket(socket.AF_UNIX); s.connect("/var/run/usbmuxd"); s.settimeout(120)
        body = plistlib.dumps(dict(msg, ClientVersionString="nearby", ProgName="nearby"))
        s.sendall(struct.pack("<IIII", 16 + len(body), 1, 8, 1) + body)
        head = self._read(s, 16)
        size = struct.unpack("<I", head[:4])[0]
        return s, plistlib.loads(self._read(s, size - 16))

    @staticmethod
    def _read(s, n):
        out = b""
        while len(out) < n:
            c = s.recv(n - len(out))
            if not c:
                raise IOError("usbmuxd closed")
            out += c
        return out

    def call(self, op, **kw):
        s, r = self._mux({"MessageType": "ListDevices"})
        dev = next(d["DeviceID"] for d in r["DeviceList"]
                   if d["Properties"]["SerialNumber"].replace("-", "") == UDID.replace("-", "")
                   and d["Properties"]["ConnectionType"] == "USB")
        s.close()
        s, r = self._mux({"MessageType": "Connect", "DeviceID": dev, "PortNumber": socket.htons(self.port)})
        if r.get("Number") != 0:
            raise IOError(f"driver not reachable: {r}")
        s.sendall(json.dumps(dict(kw, op=op)).encode() + b"\n")
        buf = b""
        while not buf.endswith(b"\n"):
            c = s.recv(1 << 20)
            if not c:
                break
            buf += c
        s.close()
        return json.loads(buf)

    def nodes(self, app=None):
        r = self.call("tree", **({"app": app} if app else {}))
        return [dict(text=n["l"] or n["v"], id=n["i"], value=n["v"], type=n["t"], enabled=n["e"],
                     x=n["f"][0] + n["f"][2] / 2, y=n["f"][1] + n["f"][3] / 2, w=n["f"][2], h=n["f"][3])
                for n in r.get("nodes", [])]

    def tap_at(self, x, y, app=None):
        return self.call("tapxy", x=x, y=y, **({"app": app} if app else {}))

    def shot(self, path):
        open(path, "wb").write(base64.b64decode(self.call("shot")["png"]))

    def type(self, text):
        return self.call("type", text=text)

    def start(self, fresh=False):
        return self.call("launch" if fresh else "activate")

    def stop(self):
        return self.call("terminate")

    def home(self):
        return self.call("home")


class Android:
    name = "Android"

    def adb(self, *a, binary=False, timeout=60):
        cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + list(a)
        r = subprocess.run(cmd, capture_output=True, timeout=timeout)
        return r.stdout if binary else r.stdout.decode(errors="replace") + r.stderr.decode(errors="replace")

    def sh(self, cmd, timeout=60):
        return self.adb("shell", cmd, timeout=timeout)

    def nodes(self, app=None):
        for _ in range(4):
            out = self.adb("exec-out", "uiautomator dump /dev/tty 2>/dev/null", binary=True).decode(errors="replace")
            i = out.find("<?xml")
            j = out.rfind("</hierarchy>")
            if i >= 0 and j > 0:
                break
            time.sleep(0.4)
        else:
            return []
        res = []
        for n in ET.fromstring(out[i:j + 12]).iter("node"):
            t, d = n.get("text") or "", n.get("content-desc") or ""
            rid = n.get("resource-id") or ""
            if not (t or d or rid or n.get("clickable") == "true"):
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds")))
            res.append(dict(text=t or d, id=rid, value=d, type=n.get("class", "").split(".")[-1],
                            enabled=n.get("enabled") == "true", clickable=n.get("clickable") == "true",
                            x=(x1 + x2) / 2, y=(y1 + y2) / 2, w=x2 - x1, h=y2 - y1))
        return res

    def tap_at(self, x, y, app=None):
        self.sh(f"input tap {int(x)} {int(y)}")

    def shot(self, path):
        open(path, "wb").write(self.adb("exec-out", "screencap", "-p", binary=True))

    def type(self, text):
        self.sh("input text '%s'" % text.replace(" ", "%s"))

    def start(self, fresh=False):
        if fresh:
            self.stop()
        self.sh(f"monkey -p {ANDROID_PKG} -c android.intent.category.LAUNCHER 1")

    def stop(self):
        self.sh(f"am force-stop {ANDROID_PKG}")

    def home(self):
        self.sh("input keyevent HOME")



def find(phone, pat, app=None, nodes=None):
    """Elements whose text or identifier matches the regular expression `pat`."""
    ns = nodes if nodes is not None else phone.nodes(app)
    return [n for n in ns if re.search(pat, n["text"] or "") or re.search(pat, n["id"] or "")]


def wait(phone, pat, timeout=20, app=None):
    end = time.time() + timeout
    while True:
        r = find(phone, pat, app)
        if r:
            return r
        if time.time() > end:
            return []
        time.sleep(0.3)


def tap(phone, pat, timeout=15, index=-1, app=None):
    r = wait(phone, pat, timeout, app)
    if not r:
        raise AssertionError(f"{phone.name}: nothing matches {pat!r}; on screen: {texts(phone)}")
    n = r[index]
    phone.tap_at(n["x"], n["y"], app)
    return n


def texts(phone, app=None):
    seen, out = set(), []
    for n in phone.nodes(app):
        if n["text"] and n["text"] not in seen:
            seen.add(n["text"]); out.append(n["text"])
    return out


ios, android = IOS(), Android()

NOISE = {"Cashu", "dismiss popup", "Sheet Grabber", "Vertical scroll bar, 1 page", "Horizontal scroll bar, 1 page",
         "Close sheet", "Drag handle", "QR code", "Selected", "1"}


def watch(secs, until=None, phones=None):
    """Records what both screens say. `until(phone_name, texts)` may end it early for that phone."""
    import threading
    out = {}

    def run(p):
        rows, last, t = [], None, time.time()
        while time.time() - t < secs:
            x = [a for a in texts(p) if a not in NOISE]
            if x != last:
                rows.append((round(time.time() - t, 1), x)); last = x
            if until and until(p.name, x):
                break
            time.sleep(0.15)
        out[p.name] = rows
    ts = [threading.Thread(target=run, args=(p,)) for p in (phones or (ios, android))]
    [t.start() for t in ts]; [t.join() for t in ts]
    return out


def show(o, n=9):
    for k, rows in o.items():
        for t, x in rows:
            print(f"  {k:7} +{t:>5}s", x[:n], flush=True)


def shots(tag):
    d = os.environ.get("NEARBY_OUT", os.environ.get("S", ".") + "/shots") + "/"
    ios.shot(d + tag + "-ios.png"); android.shot(d + tag + "-and.png")
    subprocess.run(["sips", "-Z", "900", d + tag + "-ios.png", d + tag + "-and.png"], capture_output=True)


def tap_until(phone, pat, expect, tries=4, timeout=3):
    """Taps again when a sheet animation swallowed the tap."""
    for _ in range(tries):
        if find(phone, pat):
            tap(phone, pat, 1)
        if wait(phone, expect, timeout):
            return
    raise AssertionError(f"{phone.name}: {expect!r} never came after {pat!r}; on screen: {texts(phone)}")


# Row centres of the iPhone mint sheet, in points, in the order the mints were added.
IOS_MINT_ROWS = {"Any mint": 540, "ucash": 609, "Testnut": 676, "mutinynet": 742}
TEST_MINTS = r"mutinynet|Testnut"


def open_request(phone, amount=None, mint="mutinynet"):
    """A new Cashu Request, visible nearby. mint=None leaves it open to any mint."""
    phone.start(fresh=True)
    tap(phone, r"^Receive$", 15)
    tap_until(phone, r"^Ecash\.? ?|^wallet-flow-receiveEcash$", r"^New Request$")
    # The app may reopen the newest unpaid request; always start from a new one.
    if find(phone, r"^(Edit Amount|Amount)$"):
        tap(phone, r"^New Request$"); time.sleep(0.8)
    if amount is not None:
        tap_until(phone, r"^Set an amount$", r"^Done$")
        ns = phone.nodes()  # one read of the keypad is enough
        for key in list(str(amount)) + ["Done"]:
            k = find(phone, f"^{key}$", nodes=ns)[-1]
            phone.tap_at(k["x"], k["y"]); time.sleep(0.12)
        wait(phone, r"^New Request$", 5); time.sleep(0.5)
    if mint:
        if phone is ios:
            # Known issue NB-05: the mint sheet is missing from the accessibility tree, so pick by place.
            tap(phone, r"^Choose a mint$|^Mint$", 5, index=0); time.sleep(1.3)
            if find(phone, mint):
                tap(phone, mint)
            else:
                phone.tap_at(150, IOS_MINT_ROWS[mint])
            time.sleep(0.8)
        else:
            tap_until(phone, r"^Choose a mint$|^Mint$", mint)
            time.sleep(0.4)
            tap(phone, mint)
        wait(phone, r"^New Request$", 5)
        if not find(phone, mint):
            raise AssertionError(f"{phone.name}: mint not set: {texts(phone)}")
    if not wait(phone, r"Visible nearby as", 8):
        raise AssertionError(f"{phone.name}: not visible nearby: {texts(phone)}")
    return next(n["text"] for n in find(phone, r"Visible nearby as")).split(" as ")[-1]


def open_nearby(phone, fresh=True):
    if fresh:
        phone.start(fresh=True)
    tap_until(phone, r"^Send$", r"^Nearby\. Pay")
    tap_until(phone, r"^Nearby\. Pay", r"You appear as")
