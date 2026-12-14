# RAG Chat
Phone app -> Render relay -> ngrok -> laptop (backend + Ollama + rag.db)

## 1. Laptop (PowerShell)
Put `API_KEY=your-secret` in `laptop/.env` once (same key as on Render and in the app).

    ollama pull llama3.2
    ollama pull nomic-embed-text
    cd laptop
    pip install -r requirements.txt
    uvicorn backend:app --port 8000
In a second terminal (use the free dev domain shown in your ngrok dashboard):
    ngrok http --url=YOUR-NAME.ngrok-free.app 8000

## 2. Render
1. Push this folder to a private GitHub repo.
2. New > Web Service, pick the repo, set Root Directory to `relay`.
3. Build: `pip install -r requirements.txt`
4. Start: `uvicorn relay:app --host 0.0.0.0 --port $PORT`
5. Environment variables: `API_KEY` (same secret), `LAPTOP_URL` (full https ngrok URL).

## 3. Android
Open the `android` folder in Android Studio, let Gradle sync, run on your phone.
In the app, enter the Render URL and the same API key.

## Notes
- The laptop must be on, awake, and running both terminals.
- A free Render service sleeps when idle, so the first request can take about a minute.
- Data lives in laptop/rag.db. Do not commit it to GitHub.
- Uploads: PDF with selectable text, or plain text files.
