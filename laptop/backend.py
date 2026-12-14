import io, json, math, os, re, sqlite3
from pathlib import Path
import httpx
from fastapi import FastAPI, Header, HTTPException, Request, Depends
from fastapi.responses import FileResponse
from pydantic import BaseModel
from pypdf import PdfReader

# load settings from laptop/.env (a variable already set in the terminal wins)
ENV = Path(__file__).with_name(".env")
if ENV.exists():
    for line in ENV.read_text(encoding="utf-8-sig").splitlines():
        key, sep, value = line.partition("=")
        if sep and not key.strip().startswith("#"):
            os.environ.setdefault(key.strip(), value.strip().strip("\"'"))

OLLAMA = "http://localhost:11434"
CHAT_MODEL = os.getenv("CHAT_MODEL", "llama3.2")
EMBED_MODEL = os.getenv("EMBED_MODEL", "nomic-embed-text")
MIN_SCORE = float(os.getenv("MIN_SCORE", "0.5"))
API_KEY = os.environ["API_KEY"]

def db():
    c = sqlite3.connect("rag.db")
    c.execute("CREATE TABLE IF NOT EXISTS chunks(id INTEGER PRIMARY KEY, source TEXT, text TEXT, vec TEXT)")
    c.execute("CREATE TABLE IF NOT EXISTS history(id INTEGER PRIMARY KEY, role TEXT, content TEXT)")
    return c

def auth(x_api_key: str = Header("")):
    if x_api_key != API_KEY:
        raise HTTPException(401, "Wrong API key")

app = FastAPI(dependencies=[Depends(auth)])

def ollama(path, body):
    r = httpx.post(OLLAMA + path, json=body, timeout=180)
    r.raise_for_status()
    return r.json()

def store(source, text):
    parts = [text[i:i + 800] for i in range(0, len(text), 650) if text[i:i + 800].strip()]
    if not parts:
        raise HTTPException(400, "No readable text found")
    vecs = []
    for i in range(0, len(parts), 32):
        batch = ["search_document: " + p for p in parts[i:i + 32]]
        vecs += ollama("/api/embed", {"model": EMBED_MODEL, "input": batch})["embeddings"]
    with db() as c:
        if source not in ("chat note", "about me"):  # re-uploading a file replaces it
            c.execute("DELETE FROM chunks WHERE source=?", (source,))
        c.executemany("INSERT INTO chunks(source,text,vec) VALUES(?,?,?)",
                      [(source, p, json.dumps(v)) for p, v in zip(parts, vecs)])
    return len(parts)

def cosine(a, b):
    dot = sum(x * y for x, y in zip(a, b))
    return dot / (math.hypot(*a) * math.hypot(*b) or 1)

def search(q, k=4):
    qv = ollama("/api/embed", {"model": EMBED_MODEL, "input": "search_query: " + q})["embeddings"][0]
    rows = db().execute("SELECT source,text,vec FROM chunks").fetchall()
    scored = sorted(((cosine(qv, json.loads(r[2])), r) for r in rows), key=lambda x: x[0], reverse=True)[:k]
    print("match scores:", [(round(s, 2), r[0]) for s, r in scored])  # use this to tune MIN_SCORE
    # broad requests like "summarise my files" match no chunk closely, so don't filter them
    broad = re.search(r"summar|\b(my|saved|uploaded) (files?|notes?|documents?|pdfs?)\b", q, re.I)
    return [r for s, r in scored if broad or s >= MIN_SCORE]

class Msg(BaseModel):
    message: str

@app.post("/chat")
def chat(m: Msg):
    text = m.message.strip()
    first, _, rest = text.partition(" ")
    if first.lower().rstrip(":") in ("save", "remember") and rest.strip():
        store("chat note", rest.strip())
        answer, sources = "Saved.", []
    else:
        about = [r[0] for r in db().execute("SELECT text FROM chunks WHERE source='about me' ORDER BY id DESC LIMIT 30")]
        if re.match(r"(my \w+( \w+)? (is|are)|i am|i'm|i like|i love|i study|i live|i work|i prefer)\b", text, re.I) \
                and "?" not in text and text not in about:
            store("about me", text)
            about.insert(0, text)
        hits = search(text)
        context = "\n\n".join(f"[{s}] {t}" for s, t, _ in hits)
        past = db().execute("SELECT role,content FROM history ORDER BY id DESC LIMIT 6").fetchall()[::-1]
        system = ("Answer using the saved context when it is relevant. If the answer is not in it, "
                  "say so, then answer from general knowledge.\n\nThings the user said about themselves:\n"
                  + "\n".join(about) + "\n\nContext:\n" + context)
        msgs = [{"role": "system", "content": system}]
        msgs += [{"role": r, "content": c} for r, c in past]
        msgs.append({"role": "user", "content": text})
        answer = ollama("/api/chat", {"model": CHAT_MODEL, "messages": msgs, "stream": False})["message"]["content"]
        sources = sorted({h[0] for h in hits})
    with db() as c:
        c.executemany("INSERT INTO history(role,content) VALUES(?,?)", [("user", text), ("assistant", answer)])
    return {"answer": answer, "sources": sources}

@app.post("/upload")
async def upload(name: str, request: Request):
    data = await request.body()
    if name.lower().endswith(".pdf"):
        text = "\n".join(p.extract_text() or "" for p in PdfReader(io.BytesIO(data)).pages)
    else:
        text = data.decode("utf-8", errors="ignore")
    return {"chunks": store(name, text)}

@app.get("/sources")
def sources():
    return [r[0] for r in db().execute("SELECT DISTINCT source FROM chunks")]

@app.delete("/sources")
def delete(name: str):
    with db() as c:
        c.execute("DELETE FROM chunks WHERE source=?", (name,))
    return {"ok": True}

@app.get("/history")
def history():
    rows = db().execute("SELECT role,content FROM history ORDER BY id DESC LIMIT 50").fetchall()[::-1]
    return [{"role": r, "content": c} for r, c in rows]

@app.delete("/history")
def clear_history():
    with db() as c:
        c.execute("DELETE FROM history")
    return {"ok": True}

APK_DIR = Path(__file__).parent.parent / "android/app/build/outputs/apk/debug"

@app.get("/update")
def update():
    meta = APK_DIR / "output-metadata.json"
    if not meta.exists():
        raise HTTPException(404, "No APK built yet")
    return {"version": json.loads(meta.read_text())["elements"][0]["versionCode"]}

@app.get("/update/apk")
def apk():
    return FileResponse(APK_DIR / "app-debug.apk", media_type="application/vnd.android.package-archive")
