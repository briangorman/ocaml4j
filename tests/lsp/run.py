#!/usr/bin/env python3
"""Scripted editor session against `ocamlj lsp`.

In a fresh project: type Java.Util.Concurrent. and complete (the class index offers
ConcurrentHashMap, which has no bindings yet); pick it, type a dot and complete again (ocamllsp
offers its members once the proxy has generated the bindings); check that the document has no
diagnostics and that hovering a member shows its Javadoc.

Usage: tests/lsp/run.py [project-dir]   (default: a new project in a temporary directory)
Run it under scripts/capped.sh.
"""
import json, os, subprocess, sys, tempfile, threading, time, queue

root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ocamlj = os.path.join(root, "bin", "ocamlj")

if len(sys.argv) > 1:
    proj = os.path.abspath(sys.argv[1])
else:
    tmp = tempfile.mkdtemp(prefix="ocamlj-lsp-")
    subprocess.run([ocamlj, "new", "lspdemo"], cwd=tmp, check=True, stdout=subprocess.DEVNULL)
    proj = os.path.join(tmp, "lspdemo")

proc = subprocess.Popen([ocamlj, "lsp"], cwd=proj, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
inbox = queue.Queue()

def reader():
    f = proc.stdout
    while True:
        length = None
        while True:
            line = f.readline()
            if not line:
                inbox.put(None)
                return
            line = line.decode().strip()
            if not line:
                break
            if line.lower().startswith("content-length:"):
                length = int(line.split(":")[1])
        inbox.put(json.loads(f.read(length)))

threading.Thread(target=reader, daemon=True).start()
next_id = [0]
diagnostics = {}

def send(msg):
    body = json.dumps(msg).encode()
    proc.stdin.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
    proc.stdin.flush()

def request(method, params, timeout=180):
    next_id[0] += 1
    rid = next_id[0]
    msg = {"jsonrpc": "2.0", "id": rid, "method": method}
    if params is not None:
        msg["params"] = params
    send(msg)
    deadline = time.time() + timeout
    while time.time() < deadline:
        msg = inbox.get(timeout=max(0.1, deadline - time.time()))
        if msg is None:
            sys.exit("server exited")
        if msg.get("method") == "textDocument/publishDiagnostics":
            diagnostics[msg["params"]["uri"]] = msg["params"]["diagnostics"]
        elif "method" in msg and "id" in msg:  # a request from the server: answer null
            send({"jsonrpc": "2.0", "id": msg["id"], "result": None})
        elif msg.get("id") == rid:
            return msg.get("result")
    sys.exit("timeout waiting for " + method)

def notify(method, params):
    msg = {"jsonrpc": "2.0", "method": method}
    if params is not None:
        msg["params"] = params
    send(msg)

def items(result):
    if result is None:
        return []
    return result["items"] if isinstance(result, dict) else result

def drain(seconds):
    end = time.time() + seconds
    while time.time() < end:
        try:
            msg = inbox.get(timeout=0.2)
        except queue.Empty:
            continue
        if msg and msg.get("method") == "textDocument/publishDiagnostics":
            diagnostics[msg["params"]["uri"]] = msg["params"]["diagnostics"]

failures = []
def check(name, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + name + ("" if ok else "  " + detail))
    if not ok:
        failures.append(name)

uri = "file://" + os.path.join(proj, "src", "main.ml")
request("initialize", {"processId": os.getpid(), "rootUri": "file://" + proj,
                       "capabilities": {"textDocument": {"completion": {"completionItem": {}},
                                                         "hover": {"contentFormat": ["markdown", "plaintext"]}}}})
notify("initialized", {})
base = open(os.path.join(proj, "src", "main.ml")).read()
notify("textDocument/didOpen", {"textDocument": {"uri": uri, "languageId": "ocaml", "version": 1, "text": base}})

def edit(version, text):
    notify("textDocument/didChange", {"textDocument": {"uri": uri, "version": version},
                                      "contentChanges": [{"text": text}]})

def complete_at_end(text):
    lines = text.split("\n")
    return request("textDocument/completion", {"textDocument": {"uri": uri},
                   "position": {"line": len(lines) - 1, "character": len(lines[-1])}})

t1 = base + "\nlet m = Java.Util.Concurrent."
edit(2, t1)
r = items(complete_at_end(t1))
labels = {i["label"] for i in r}
check("package completion offers ConcurrentHashMap", "ConcurrentHashMap" in labels, str(sorted(labels)[:20]))
chm = [i for i in r if i["label"] == "ConcurrentHashMap"]
check("class item has Javadoc", bool(chm and chm[0].get("documentation")), str(chm))
check("package completion offers subpackages", "Atomic" in labels and "Locks" in labels)

t2 = base + "\nlet m = Java.Util.Concurrent.ConcurrentHashMap."
edit(3, t2)
r = items(complete_at_end(t2))
labels = {i["label"] for i in r}
check("members of a class never used before", {"create", "put", "get", "size"} <= labels, str(sorted(labels)[:30]))

t3 = base + "\nlet m : (_, _) Java.Util.Concurrent.ConcurrentHashMap.t = Java.Util.Concurrent.ConcurrentHashMap.create ()\nlet n = Java.Util.Concurrent.ConcurrentHashMap.size m\n"
edit(4, t3)
drain(8)
errs = [d for d in diagnostics.get(uri, []) if d.get("severity", 1) == 1]
check("no errors in the completed program", not errs, json.dumps(errs)[:400])

lines = t3.split("\n")
line = len(lines) - 2
col = lines[line].index("size") + 1
h = request("textDocument/hover", {"textDocument": {"uri": uri}, "position": {"line": line, "character": col}})
text = json.dumps(h)
check("hover shows the member's type", "int" in text, text[:300])
check("hover shows the Javadoc", "number of key-value mappings" in text, text[:400])

t4 = t3 + "let k = m#!"
edit(5, t4)
r = items(complete_at_end(t4))
labels = {i["label"] for i in r}
check("methods after obj#! from the receiver's type", {"put", "get", "size", "toString"} <= labels, str(sorted(labels)[:30]))
t5 = t3 + "let k = m#!pu"
edit(6, t5)
labels = {i["label"] for i in items(complete_at_end(t5))}
check("method prefix", "put" in labels and "size" not in labels, str(sorted(labels)[:30]))

request("shutdown", None)
notify("exit", None)
try:
    proc.wait(timeout=20)
except subprocess.TimeoutExpired:
    proc.kill()
print("lsp: %d failed" % len(failures))
sys.exit(1 if failures else 0)
