"""Building blocks and cases of CONTRACT.md. Usage: python3 cases.py <case> <direction> [...]
direction: AI = Android pays iPhone, IA = iPhone pays Android. Results are appended to results.jsonl."""
import sqlite3, sys, tempfile, threading
from lab import *

OUT = os.environ.get("NEARBY_OUT", ".")
DONE = r"^Payment (sent|[Ff]ailed)$|^Couldn.t [Cc]onnect$|^Stopped$"


def roles(d):
    return (android, ios) if d == "AI" else (ios, android)


def par(*fs):
    res, err = [None] * len(fs), []

    def run(i, f):
        try:
            res[i] = f()
        except BaseException as e:
            err.append(e)
    ts = [threading.Thread(target=run, args=(i, f)) for i, f in enumerate(fs)]
    [t.start() for t in ts]; [t.join() for t in ts]
    if err:
        raise err[0]
    return res


def balances(phone):
    """Proof sums from the wallet database: {(mint, state): sats}. Reads a copy, never the live file."""
    with tempfile.TemporaryDirectory() as d:
        def get(suffix):
            f = f"{d}/wallet.db{suffix}"
            if phone is android:
                b = phone.adb("exec-out", f"run-as {ANDROID_PKG} cat files/cashu-kotlin/wallet.db{suffix}", binary=True)
                open(f, "wb").write(b)
            else:
                subprocess.run(["xcrun", "devicectl", "device", "copy", "from", "--device", UDID,
                                "--domain-type", "appDataContainer", "--domain-identifier", "com.cashu.me",
                                "--source", f"Library/Application Support/cashu-swift/wallet.db{suffix}",
                                "--destination", f], capture_output=True)
        par(lambda: get(""), lambda: get("-wal"))
        c = sqlite3.connect(f"{d}/wallet.db")
        return {(m.split("//")[1], s): a for m, s, a in
                c.execute("select mint_url,state,sum(amount) from proof where unit='sat' and state!='SPENT' group by 1,2")}


def money():
    a, i = par(lambda: balances(android), lambda: balances(ios))
    return {"Android": a, "iPhone": i}


def total(m, who, mint="mutiny"):
    """Spendable sats, and sats locked in unfinished sends."""
    x = m[who]
    free = sum(v for (u, s), v in x.items() if mint in u and s == "UNSPENT")
    held = sum(v for (u, s), v in x.items() if mint in u and s != "UNSPENT")
    return free, held


def money_line(b, a):
    s = []
    for w in ("Android", "iPhone"):
        (f0, h0), (f1, h1) = total(b, w), total(a, w)
        s.append(f"{w} {f1 - f0:+d} spendable, {h1 - h0:+d} held")
    return "; ".join(s)


def record(case, d, verdict, note):
    log(f"== {case} {d}: {verdict} | {note}")
    with open(f"{OUT}/results.jsonl", "a") as f:
        f.write(json.dumps(dict(case=case, dir=d, verdict=verdict, note=note, at=time.strftime("%F %T")), ensure_ascii=False) + "\n")


def discover(payer, name, timeout=25):
    t = time.time()
    r = wait(payer, rf"^Pay {re.escape(name)}$", timeout)
    return round(time.time() - t, 1) if r else None


def discover_retry(payer, name, tries=3, timeout=12):
    """Setup for later cases. Every miss is returned, so that it is never hidden."""
    misses = 0
    for _ in range(tries):
        t = discover(payer, name, timeout)
        if t is not None:
            return t, misses
        misses += 1
        open_nearby(payer)
    raise AssertionError(f"{payer.name} never listed {name} ({misses} misses)")


def connect(payer, name, match=True, timeout=16):
    """From the list to the review. Returns (seconds, 'check'|'review'|text of the failure)."""
    tap(payer, rf"^Pay {re.escape(name)}$")
    t = time.time()
    r = wait(payer, rf"^Check the emojis$|^Recipient |{DONE}", timeout)
    dt = round(time.time() - t, 1)
    if not r:
        return dt, "nothing"
    what = r[0]["text"]
    if what == "Check the emojis":
        if match:
            tap(payer, r"^They match$")
            wait(payer, r"^Recipient ", 6)
        return dt, "check"
    return dt, "review" if what.startswith("Recipient") else what


def safe_mint(payer):
    """Money guard: only test mints may pay."""
    t = " | ".join(texts(payer))
    if not re.search(r"(From|Mint) ?,? ?(cdk mutinynet|Testnut)", t) or "ucash" in t:
        raise AssertionError(f"not a test mint, refusing to pay: {t}")


def pay(payer, receiver, secs=22):
    safe_mint(payer)
    tap(payer, r"^Pay ₿")
    return watch(secs, lambda n, x: any(re.search(DONE, a) for a in x) if n == payer.name
                 else any("Payment Received" in a or "could not" in a.lower() for a in x), (payer, receiver))


def both_done(o, payer, receiver):
    p, r = o[payer.name][-1], o[receiver.name][-1]
    ok = "Payment sent" in p[1] and "Not confirmed yet." not in p[1] and "Payment Received!" in r[1]
    return ok, f"payer {p[0]}s, receiver {r[0]}s"


def reach(payer, receiver, name, match=True, until=55):
    """Setup for cases that are not about connecting: opens Nearby until the payer is through.
    Every failed round is returned and goes into the case's note."""
    t0, bad = time.time(), []
    while time.time() - t0 < until:
        t = discover(payer, name, 9)
        if t is None:
            bad.append("not listed")
        else:
            c, how = connect(payer, name, match, 14)
            if how in ("check", "review"):
                return f"listed {t}s, {how} {c}s, failed rounds before: {bad}"
            bad.append(how)
        if os.environ.get("NEARBY_RESET") and find(payer, "You appear as"):
            reset_link(payer)
        else:
            open_nearby(payer)
    raise AssertionError(f"never connected: {bad}")


def prepare(d, amount, mint="mutinynet"):
    payer, receiver = roles(d)
    name, _ = par(lambda: open_request(receiver, amount, mint), lambda: open_nearby(payer))
    t, misses = discover_retry(payer, name)
    return payer, receiver, name, t, misses


def p1(d, amount="37", case="P1"):
    b = money()
    payer, receiver, name, t, misses = prepare(d, amount)
    c, how = connect(payer, name)
    o = pay(payer, receiver); show(o)
    ok, note = both_done(o, payer, receiver)
    shots(f"{case}_{d}"); time.sleep(1)
    m = money_line(b, money())
    record(case, d, "PASS" if ok else "FAIL", f"{amount} sat; listed {t}s after {misses} misses; {how} in {c}s; {note}; {m}")


def links(since):
    """Android's own record of link attempts since a device time: MTU races, client links, server links."""
    pid = android.sh(f"pidof {ANDROID_PKG}").strip()
    l = android.sh(f"logcat -d -v time -T '{since}' --pid={pid} | grep BitchatBleTransport")
    return {k: l.count(p) for k, p in dict(client="Connecting GATT client", mtu_late="MTU timeout",
            watchdog="setup watchdog", server="GATT server connected").items()}


def now():
    return android.sh("date '+%m-%d %H:%M:%S.000'").strip()


def d8(d, n="3", limit="14"):
    """Discovery rate: the request stays open, the payer opens Nearby n times."""
    payer, receiver = roles(d)
    name = own_name(receiver)
    since, got = now(), []
    for _ in range(int(n)):
        open_nearby(payer)
        got.append(discover(payer, name, float(limit)))
        log("listed after", got[-1])
    ok = sum(g is not None and g <= 10 for g in got)
    record("D8", d, "PASS" if ok == len(got) else "FAIL", f"listed within 10s in {ok} of {len(got)}: {got}; android links {links(since)}")


def own_name(receiver):
    """The receiver's Nearby name. While a payer is connected the status line shows the payer's name instead."""
    ts = texts(receiver)
    line = next((x for x in ts if "Visible nearby as" in x), None)
    return line.split(" as ")[-1] if line else ts[ts.index("Nearby name") + 1]


def leave_nearby(payer):
    """Closes the sheet the way a person does, from whichever step it shows."""
    for _ in range(5):
        ns = payer.nodes()  # one read per step: it is the slow part
        if find(payer, r"^Send$", nodes=ns) and not find(payer, r"You appear as|^Nearby$", nodes=ns):
            return
        for pat in (r"^Done$", r"^Back$", r"^Close$"):
            hit = find(payer, pat, nodes=ns)
            if hit:
                payer.tap_at(hit[-1]["x"], hit[-1]["y"]); break
        time.sleep(0.7)


def p14(d, n="3", budget="52", kill="1"):
    """Connect again and again, opening Nearby fresh each time. Nothing is paid. Run it until ten are recorded."""
    payer, receiver = roles(d)
    name = own_name(receiver)
    t0, rows = time.time(), []
    for _ in range(int(n)):
        if time.time() - t0 > float(budget) - 14:
            break
        since = now()
        if kill == "0":
            leave_nearby(payer)
        open_nearby(payer, fresh=kill != "0")
        t = discover(payer, name, 12)
        c, how = connect(payer, name, timeout=14) if t is not None else (None, "not listed")
        rows.append(dict(listed=t, connect=c, how=how, links=links(since)))
        if t is None:  # what a miss looked like, and whether it lists later
            shots(f"P14_{d}_miss{len(rows)}")
            line = next((x for x in texts(receiver) if "Visible nearby" in x or "connected" in x), texts(receiver)[:3])
            rows[-1].update(receiver=line, listed_late=discover(payer, name, 25))
        log(rows[-1])
    ok = sum(r["how"] in ("check", "review") for r in rows)
    record("P14", d, "PASS" if rows and ok == len(rows) else "FAIL", f"{ok} of {len(rows)} connected (app {'kept open' if kill == '0' else 'restarted'}): {rows}")


def p6(d, amount="26", secs="150"):
    """Long review. The wait is the case, so it cannot be shorter."""
    b = money()
    payer, receiver = roles(d)
    payer.stop()
    name = open_request(receiver, amount)
    open_nearby(payer)
    how = reach(payer, receiver, name)
    t = time.time(); seen = []
    while time.time() - t < float(secs):
        x = next((a for a in texts(receiver) if "connected" in a or "Visible nearby" in a), "?")
        if not seen or seen[-1][1] != x:
            seen.append((round(time.time() - t), x))
        time.sleep(4)
    o = pay(payer, receiver, 32); show(o)
    ok, note = both_done(o, payer, receiver)
    shots(f"P6_{d}"); time.sleep(1.5)
    record("P6", d, "PASS" if ok else "FAIL", f"{secs}s on review; {how}; receiver line {seen}; {note}; {o[payer.name][-1][1][:5]}; {money_line(b, money())}")


# Cases as functions. `ready` puts both phones into the state most of them start from.

VISIBLE = r"Visible nearby as"
EMPTY = r"^Ask them to open"
BAD = lambda x: "FAIL" if not x else "PASS"


def reset_link(payer):
    """Works around NB-01, so that the cases behind it can run. Never use it for D and P14.
    The payer must already be looking: the wallet, not another app, has to open the first connection."""
    ios_bluetooth(False); time.sleep(2); ios_bluetooth(True); ios.start(); time.sleep(1)


def ready(d, amount="41", mint="mutinynet"):
    payer, receiver = roles(d)
    payer.stop()
    name = open_request(receiver, amount, mint)
    open_nearby(payer)
    if os.environ.get("NEARBY_RESET"):
        reset_link(payer)
    return payer, receiver, name


def until_listed(payer, name, budget=100, limit=11):
    """Reopens Nearby until the receiver is listed. Returns (seconds or None, rounds). The rounds go into the note."""
    t0, k = time.time(), 0
    while time.time() - t0 < budget:
        k += 1
        t = discover(payer, name, limit)
        if t is not None:
            return t, k
        open_nearby(payer)
    return None, k


PREFS = "com.apple.Preferences"


def ios_bluetooth(on):
    """The real switch in Settings; the one in Control Center only disconnects accessories."""
    ios.call("activate", app=PREFS); time.sleep(0.6)
    if not any(n["type"] == 40 for n in find(ios, r"^Bluetooth$", PREFS)):
        ios.call("launch", app=PREFS); time.sleep(1)
        for _ in range(4):
            if find(ios, r"^Bluetooth$", PREFS):
                break
            ios.call("drag", app=PREFS, x=214, y=300, x2=214, y2=700)
        tap(ios, r"^Bluetooth$", app=PREFS); time.sleep(1)
    sw = next(n for n in ios.nodes(PREFS) if n["type"] == 40)
    if (sw["value"] == "1") != on:
        ios.tap_at(sw["x"] + sw["w"] / 2 - 30, sw["y"], PREFS); time.sleep(0.8)
    return next(n for n in ios.nodes(PREFS) if n["type"] == 40)["value"]


def ios_airplane(on):
    ios.call("launch", app=PREFS); time.sleep(1.2)
    sw = lambda: next(n for n in ios.nodes(PREFS) if n["type"] == 40 and "irplane" in n["text"])
    n = sw()
    if (n["value"] == "1") != on:
        ios.tap_at(n["x"] + n["w"] / 2 - 30, n["y"], PREFS); time.sleep(1.5)
    return sw()["value"], [x["text"] for x in ios.nodes(PREFS) if re.search("Wi-Fi|Bluetooth|^Off$|^On$|Not Connected", x["text"])]


def badge(payer):
    return [x for x in texts(payer) if x in ("New", "Remembered")]


def emojis(phone):
    """The four emoji names. iOS and Android both read them as one element."""
    x = texts(phone)
    return [a for a in x if a.count(",") == 3 and "₿" not in a] or x


def timed(phone, pat, limit):
    t = time.time()
    r = wait(phone, pat, limit)
    return round(time.time() - t, 1) if r else None


def d2(d):
    payer, receiver, name = ready(d, None)
    t = discover(payer, name, 25)
    ok = t is not None and t <= 10 and find(payer, "Any amount")
    record("D2", d, BAD(ok), f"Any amount, listed after {t}s")


def d3(d, amount="58"):
    """The receiver is listed. It changes the amount."""
    payer, receiver = roles(d)
    tap(receiver, r"^Edit Amount$|^Amount$"); time.sleep(0.9)
    ns = receiver.nodes()
    k = find(receiver, r"^Delete", nodes=ns)[-1]
    for _ in range(5):
        receiver.tap_at(k["x"], k["y"])
    for key in list(amount) + ["Done"]:
        k = find(receiver, f"^{key}$", nodes=ns)[-1]; receiver.tap_at(k["x"], k["y"])
    t = timed(payer, f"₿{amount}$", 20)
    people = [x for x in texts(payer) if re.search("(person|people) nearby", x)]
    record("D3", d, BAD(t is not None and t <= 10 and people == ["1 person nearby"]), f"new amount after {t}s; {people}")


def d4(d, new):
    """The receiver is listed. It changes its Nearby name."""
    payer, receiver = roles(d)
    old = find(receiver, VISIBLE)[0]["text"].split(" as ")[-1]
    if not find(receiver, r"^Your name$"):
        tap(receiver, r"^Edit Nearby name$|^Nearby name$", index=0); time.sleep(1.2)
    field = next(n for n in receiver.nodes() if n["type"] in ("EditText", 49) or n["text"] == old)
    receiver.tap_at(field["x"] + field["w"] / 2 - 8, field["y"])
    if receiver is android:
        android.sh("input keyevent MOVE_END; input keyevent " + " ".join(["67"] * 24))
        android.type(new)
    else:
        ios.type("\u0008" * 24 + new)
    tap(receiver, r"^Save$")
    t = timed(payer, f"^Pay {new}$", 20)
    record("D4", d, BAD(t is not None and t <= 10 and not find(payer, f"^Pay {old}$")), f"new name after {t}s")


def d7(d):
    payer, receiver = roles(d)
    name = own_name(receiver)
    receiver.home(); a = timed(payer, EMPTY, 32)
    receiver.start(); b = timed(payer, f"^Pay {name}$", 20)
    record("D7", d, BAD(a is not None and b is not None and b <= 10), f"gone after {a}s, listed again after {b}s")


def d5(d):
    payer, receiver = roles(d)
    tap(receiver, r"^Close$"); a = timed(payer, EMPTY, 30)
    record("D5", d, BAD(a is not None and a <= 5), f"gone after {a}s")


def d6(d):
    payer, receiver = roles(d)
    receiver.stop(); a = timed(payer, EMPTY, 34)
    record("D6", d, BAD(a is not None and a <= 30), f"gone {a}s after the receiver app was killed")


def back_visible(receiver, limit=20):
    return timed(receiver, VISIBLE, limit)


def check_open(payer, receiver, name):
    """Waits for the emoji check on both phones, compares them. Returns (equal, emojis, how)."""
    how = reach(payer, receiver, name, match=False, until=40)
    wait(receiver, r"^Check the emojis$", 6)
    a, b = emojis(payer), emojis(receiver)
    return a[:1] == b[:1], a[:1] + b[:1], how


def forget(phone, label):
    phone.start(fresh=True)
    tap(phone, r"^Settings$"); time.sleep(1)
    for _ in range(6):
        if find(phone, r"^Nearby payments"):
            break
        if phone is ios:
            ios.call("drag", x=214, y=700, x2=214, y2=300)
        else:
            android.sh("input swipe 500 1800 500 700 200")
        time.sleep(0.6)
    tap(phone, r"^Nearby payments"); time.sleep(1)
    tap(phone, f"^{re.escape(label)}"); time.sleep(1)
    tap(phone, r"^Forget Receiver$|^Forget receiver$"); time.sleep(1)
    if find(phone, r"^Forget( [Rr]eceiver)?$"):
        tap(phone, r"^Forget( [Rr]eceiver)?$"); time.sleep(1)


def v2345(d):
    """Needs a receiver that is not remembered. Payer refuses, retry, receiver refuses, payer goes back."""
    payer, receiver, name = ready(d)
    eq, e1, how = check_open(payer, receiver, name)
    tap(payer, r"^They don.t match$")
    p = wait(payer, r"^Stopped$", 6); t = back_visible(receiver)
    x = texts(payer); shots(f"V2_{d}")
    record("V2", d, BAD(p and "Nothing was sent." in x and t is not None and t <= 5), f"{how}; {x[-5:]}; receiver visible after {t}s")
    tap(payer, r"^Try Again$")
    r = wait(payer, r"^Check the emojis$|^Couldn.t|^Pay " + re.escape(name), 16)
    if r and r[0]["text"].startswith("Pay "):
        connect(payer, name, match=False)
    wait(receiver, r"^Check the emojis$", 6)
    a, b = emojis(payer)[:1], emojis(receiver)[:1]
    record("V4", d, BAD(a == b and a != e1[:1] and len(a[0].split(",")) == 4), f"{e1[:1]} then payer {a}, receiver {b}")
    tap(receiver, r"^They don.t match$")
    p = wait(payer, r"^Stopped$", 8); t = back_visible(receiver); x = texts(payer); shots(f"V3_{d}")
    record("V3", d, BAD(p and any("They said the emojis didn" in q for q in x) and t is not None and t <= 5), f"{x[-5:]}; receiver visible after {t}s")


def v5(d):
    payer, receiver = roles(d)
    name = own_name(receiver)
    open_nearby(payer)
    eq, e, how = check_open(payer, receiver, name)
    tap(payer, r"^Back$|^Navigate up$"); t = back_visible(receiver)
    record("V5", d, BAD(t is not None and t <= 5 and "Remembered" not in badge(payer)), f"{how}; receiver visible after {t}s; list says {badge(payer)}")


def v6(d):
    payer, receiver = roles(d)
    name = own_name(receiver)
    if not find(payer, r"^Check the emojis$"):
        if not find(payer, "You appear as"):
            open_nearby(payer)
        check_open(payer, receiver, name)
    payer.stop(); t = back_visible(receiver, 25)
    open_nearby(payer)
    try:
        how = reach(payer, receiver, name, match=False, until=30)
    except AssertionError as e:
        how = str(e)
    record("V6", d, BAD(t is not None and t <= 15 and "never" not in how), f"receiver visible {t}s after the payer app was killed; then {how}")


def refused(d, case, during, amount, expect, secs=26):
    """P7, P8, P9: something goes wrong around Pay. `during(payer, receiver, stage)` breaks it."""
    b = money()
    payer, receiver, name = ready(d, amount)
    how = reach(payer, receiver, name, until=40)
    safe_mint(payer)
    during(payer, receiver, "before")
    # A payer that was told in time has nothing left to tap.
    if find(payer, r"^Pay ₿"):
        tap(payer, r"^Pay ₿")
    during(payer, receiver, "after")
    o = watch(secs, lambda n, x: any(re.search(DONE, a) for a in x) if n == payer.name
              else any("eceived" in a or "could" in a.lower() or "failed" in a.lower() for a in x))
    show(o); shots(f"{case}_{d}"); time.sleep(2)
    a = money(); last = o[payer.name][-1]
    ok = any(re.search(expect, q) for q in last[1])
    record(case, d, BAD(ok), f"{how}; payer after {last[0]}s: {last[1][:7]}; receiver: {o[receiver.name][-1][1][:6]}; {money_line(b, a)}")


def p7(d):
    def close(p, r, stage):
        if stage == "before":
            tap(r, r"^Close$"); time.sleep(1.5)
    refused(d, "P7", close, "33", r"^Payment [Ff]ailed$")


def p8(d):
    def kill(p, r, stage):
        if stage == "after":
            r.stop()
    refused(d, "P8", kill, "33", r"^Not confirmed yet|^Payment [Ff]ailed$")


def p13(d):
    """Cancel while connecting."""
    payer, receiver, name = ready(d)
    t, miss = discover_retry(payer, name)
    tap(payer, rf"^Pay {re.escape(name)}$")
    r = wait(payer, r"^Connecting|^Cancel$|^Back$|^Check the emojis$|^Recipient ", 4)
    seen = texts(payer)[:8]
    tap(payer, r"^Cancel$|^Back$|^Navigate up$", 3)
    a = timed(payer, "You appear as", 5); b = back_visible(receiver, 20)
    record("P13", d, BAD(a is not None and b is not None and b <= 15), f"cancelled at {seen}; list back after {a}s; receiver visible after {b}s")


def p12(d, amount="22"):
    """Any-mint request paid from mutinynet. The receiver's default mint decides whether it has to be converted."""
    b = money(); payer, receiver, name = ready(d, amount, None)
    how = reach(payer, receiver, name, until=40)
    if not find(payer, r"mutinynet"):  # a mint that both phones know
        tap(payer, r"^From "); time.sleep(1.2); tap(payer, r"mutinynet"); time.sleep(1.2)
    safe_mint(payer)
    o = pay(payer, receiver, 45); show(o); shots(f"P12_{d}"); time.sleep(2)
    ok, note = both_done(o, payer, receiver)
    record("P12", d, BAD(ok), f"{how}; {note}; payer {o[payer.name][-1][1][:7]}; receiver {o[receiver.name][-1][1][:7]}; {money_line(b, money())}")


if __name__ == "__main__":
    globals()[sys.argv[1]](*sys.argv[2:])
