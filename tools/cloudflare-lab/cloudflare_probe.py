#!/usr/bin/env python3
"""Isolated Kinozal Cloudflare transport experiment. Does not modify the Android app."""
from __future__ import annotations
import argparse, asyncio, json, os, re, sys, time
from pathlib import Path
from urllib.parse import urlparse

BASE = os.getenv("KINOZAL_BASE_URL", "https://kinozal.me").rstrip("/")
TARGETS = ["/my.php", "/browse.php", "/top.php", "/novinki.php"]
PROFILE = Path(__file__).resolve().parent / "browser-profile"
STATE = Path(__file__).resolve().parent / "playwright-state.json"

def classify(status, url, body):
    text = (body or "").lower()
    if "login.php" in url.lower() or re.search("type=[\\\"']password", text):
        return "LOGIN_REQUIRED"
    if status in (403, 429) or "cf-chl-" in text or "just a moment" in text or "cloudflare" in text and "challenge" in text:
        return "CLOUDFLARE_CHALLENGE_OR_BLOCK"
    if status == 200 and ("logout.php?hash4u=" in text or "logout.php" in text):
        return "AUTHENTICATED_PAGE"
    if status == 200:
        return "HTTP_OK_UNVERIFIED_AUTH"
    return f"HTTP_{status}"

def safe_url(url):
    p = urlparse(url)
    return f"{p.scheme}://{p.netloc}{p.path}"

async def browser_probe(manual_login: bool):
    from playwright.async_api import async_playwright
    from playwright_stealth import Stealth
    PROFILE.mkdir(parents=True, exist_ok=True)
    async with async_playwright() as p:
        ctx = await p.chromium.launch_persistent_context(
            str(PROFILE), headless=not manual_login, viewport={"width": 1365, "height": 900},
            locale="ru-RU", user_agent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        )
        page = ctx.pages[0] if ctx.pages else await ctx.new_page()
        await Stealth().apply_stealth_async(page)
        await page.goto(BASE, wait_until="domcontentloaded", timeout=90000)
        if manual_login:
            print("Открылся браузер. Пройдите Cloudflare и войдите в Kinozal вручную.")
            print("После появления авторизованной страницы вернитесь в консоль и нажмите Enter.")
            await asyncio.to_thread(input)
        results=[]
        for path in TARGETS:
            started=time.monotonic()
            try:
                response=await page.goto(BASE+path, wait_until="domcontentloaded", timeout=90000)
                body=await page.content()
                status=response.status if response else 0
                results.append({"path":path,"status":status,"result":classify(status,page.url,body),
                                "final_url":safe_url(page.url),"html_length":len(body),
                                "seconds":round(time.monotonic()-started,2)})
            except Exception as e:
                results.append({"path":path,"result":"NAVIGATION_ERROR","error":str(e)[:240],
                                "seconds":round(time.monotonic()-started,2)})
        await ctx.storage_state(path=str(STATE))
        await ctx.close()
    return results

def curl_probe():
    from curl_cffi import requests
    cookies={}
    if STATE.exists():
        data=json.loads(STATE.read_text(encoding="utf-8"))
        for c in data.get("cookies",[]):
            if "kinozal" in c.get("domain",""):
                cookies[c["name"]]=c["value"]
    s=requests.Session(impersonate="chrome")
    s.cookies.update(cookies)
    results=[]
    for path in TARGETS:
        started=time.monotonic()
        try:
            r=s.get(BASE+path, timeout=45, allow_redirects=True)
            body=r.text or ""
            results.append({"path":path,"status":r.status_code,"result":classify(r.status_code,r.url,body),
                            "final_url":safe_url(r.url),"html_length":len(body),
                            "seconds":round(time.monotonic()-started,2)})
        except Exception as e:
            results.append({"path":path,"result":"REQUEST_ERROR","error":str(e)[:240]})
    return results

async def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("mode",choices=["browser","curl","both"])
    ap.add_argument("--manual-login",action="store_true",help="open visible browser for manual Cloudflare/login")
    args=ap.parse_args()
    report={"base":BASE,"timestamp":time.strftime("%Y-%m-%dT%H:%M:%SZ",time.gmtime()),"tests":{}}
    if args.mode in ("browser","both"):
        report["tests"]["playwright_stealth"]=await browser_probe(args.manual_login)
    if args.mode in ("curl","both"):
        report["tests"]["curl_cffi"]=curl_probe()
    out=Path(__file__).resolve().parent/"report.json"
    out.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    print(json.dumps(report,ensure_ascii=False,indent=2))
    print(f"Отчёт сохранён: {out}")

if __name__=="__main__":
    asyncio.run(main())
