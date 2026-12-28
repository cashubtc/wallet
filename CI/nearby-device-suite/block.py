"""The cases that follow each other, one direction: python3 block.py AI|IA "<receiver's saved name>"

Forgets that receiver on the payer first, so that the emoji check comes back."""
import sys
import cases
from cases import *
d = sys.argv[1]
payer, receiver = roles(d)
SAVED = sys.argv[2]


def step(label, f):
    try:
        f()
    except BaseException as e:
        log("!!", label, type(e).__name__, str(e)[:300]); shots(f"err_{label}_{d}")


step("forget", lambda: forget(payer, SAVED))
step("V2345", lambda: v2345(d))
step("V5", lambda: v5(d))
step("V6", lambda: v6(d))
step("P1/V1", lambda: p1(d, "31", "P1"))
step("D2", lambda: d2(d))
def listed():
    ready(d); assert discover(payer, own_name(receiver), 12) is not None
step("listed", listed)
step("D3", lambda: d3(d))
step("D7", lambda: d7(d))
step("D8", lambda: d8(d, "4"))
step("D5", lambda: d5(d))
step("listed2", listed)
step("D6", lambda: d6(d))
