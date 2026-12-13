import os
import httpx
from fastapi import FastAPI, Request, Response

LAPTOP = os.environ["LAPTOP_URL"].rstrip("/")
KEY = os.environ["API_KEY"]
app = FastAPI()

@app.get("/")
def health():
    return {"ok": True}

@app.api_route("/{path:path}", methods=["GET", "POST", "DELETE"])
async def forward(path: str, request: Request):
    if request.headers.get("x-api-key") != KEY:
        return Response("Wrong API key", 401)
    try:
        async with httpx.AsyncClient(timeout=180) as client:
            r = await client.request(
                request.method, f"{LAPTOP}/{path}", params=request.query_params,
                content=await request.body(),
                headers={"x-api-key": KEY, "ngrok-skip-browser-warning": "1",
                         "content-type": request.headers.get("content-type", "application/json")})
    except httpx.HTTPError:
        return Response("Laptop is not reachable. Check the backend and ngrok.", 502)
    return Response(r.content, r.status_code, media_type=r.headers.get("content-type"))
