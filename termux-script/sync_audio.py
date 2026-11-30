#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
DriveSync - Samsung telefonlari uchun Termux orqali avtomatik ovozli xabarlar sinxronizatori.
Ushbu skript har 10-15 daqiqada telefondagi papkani tekshiradi va yangi .m4a fayllarni
Telegram Bot va Google Drivega yuboradi.
"""

import os
import time
import json
import base64
import requests
from datetime import datetime

# ================= SOZLAMALAR =================
# 1. Telefondagi ovozli xabarlar saqlanadigan papka yo'li (Samsung diktofon yoki audio papkasi):
FOLDER_PATH = "/sdcard/Recordings/Voice Recorder"  # yoki /sdcard/Recordings/Call yoki /sdcard/Music

# 2. Telegram Bot sozlamalari:
BOT_TOKEN = "SIZNING_BOT_TOKENINGIZ"  # @BotFather dan olingan
CHAT_ID = "SIZNING_CHAT_IDINGIZ"      # Shaxsiy profilingiz yoki kanal ID si

# 3. Google Drive sozlamalari (Google Apps Script Web App URL):
DRIVE_WEBAPP_URL = "SIZNING_GOOGLE_SCRIPT_WEBAPP_URL"

# 4. Skanerlash oralig'i (soniyalarda, 10 daqiqa = 600, 15 daqiqa = 900):
INTERVAL_SECONDS = 600

# 5. Yuklangan fayllar bazasi:
STATE_FILE = "synced_files.json"
# ===============================================

def load_synced():
    if os.path.exists(STATE_FILE):
        try:
            with open(STATE_FILE, "r", encoding="utf-8") as f:
                return set(json.load(f))
        except Exception:
            return set()
    return set()

def save_synced(synced_set):
    with open(STATE_FILE, "w", encoding="utf-8") as f:
        json.dump(list(synced_set), f, ensure_ascii=False, indent=2)

def send_telegram(file_path, file_name):
    if not BOT_TOKEN or "SIZNING_" in BOT_TOKEN:
        print("[Telegram] Bot token kiritilmagan, o'tkazib yuborildi.")
        return True

    url = f"https://api.telegram.org/bot{BOT_TOKEN}/sendAudio"
    created_time = datetime.fromtimestamp(os.path.getctime(file_path)).strftime('%Y-%m-%d %H:%M:%S')
    caption = f"🎙 Yangi ovozli xabar: {file_name}\n📅 Vaqti: {created_time}"

    try:
        with open(file_path, "rb") as audio:
            files = {"audio": (file_name, audio, "audio/m4a")}
            data = {"chat_id": CHAT_ID, "caption": caption}
            res = requests.post(url, files=files, data=data, timeout=60)
            res_json = res.json()
            if res_json.get("ok"):
                print(f"[Telegram] Muvaffaqiyatli yuborildi: {file_name}")
                return True
            else:
                print(f"[Telegram] Xatolik: {res_json}")
                return False
    except Exception as e:
        print(f"[Telegram] Ulanish xatosi: {e}")
        return False

def upload_google_drive(file_path, file_name):
    if not DRIVE_WEBAPP_URL or "SIZNING_" in DRIVE_WEBAPP_URL:
        print("[Google Drive] URL kiritilmagan, o'tkazib yuborildi.")
        return True

    try:
        with open(file_path, "rb") as f:
            encoded_bytes = base64.b64encode(f.read()).decode("utf-8")

        payload = {
            "filename": file_name,
            "mimeType": "audio/m4a",
            "base64": encoded_bytes
        }

        res = requests.post(DRIVE_WEBAPP_URL, json=payload, timeout=90)
        if res.status_code == 200:
            print(f"[Google Drive] Muvaffaqiyatli yuklandi: {file_name}")
            return True
        else:
            print(f"[Google Drive] Xatolik ({res.status_code}): {res.text}")
            return False
    except Exception as e:
        print(f"[Google Drive] Ulanish xatosi: {e}")
        return False

def scan_and_upload():
    if not os.path.exists(FOLDER_PATH):
        print(f"[Xato] Papka topilmadi: {FOLDER_PATH}")
        return

    synced = load_synced()
    files = [f for f in os.listdir(FOLDER_PATH) if f.lower().endswith(".m4a")]
    # Eskilaridan yangilariga qarab tartiblash
    files.sort(key=lambda x: os.path.getmtime(os.path.join(FOLDER_PATH, x)))

    new_count = 0
    for file_name in files:
        file_path = os.path.join(FOLDER_PATH, file_name)
        file_size = os.path.getsize(file_path)
        file_id = f"{file_name}_{file_size}"

        if file_id in synced:
            continue

        print(f"\n[Yangi fayl topildi]: {file_name} ({file_size // 1024} KB)")

        tg_ok = send_telegram(file_path, file_name)
        drive_ok = upload_google_drive(file_path, file_name)

        if tg_ok and drive_ok:
            synced.add(file_id)
            save_synced(synced)
            new_count += 1
            print(f"[Tayyor] {file_name} ikkala xizmatga ham muvaffaqiyatli jo'natildi!")

    now = datetime.now().strftime("%H:%M:%S")
    print(f"[{now}] Tekshiruv yakunlandi. Yangi yuklangan fayllar: {new_count} ta.")

def main():
    print("=" * 55)
    print(" DriveSync - Samsung Ovozli Xabarlar Avto-sinxronizatori")
    print(f" Papka: {FOLDER_PATH}")
    print(f" Skanerlash oralig'i: har {INTERVAL_SECONDS // 60} daqiqada")
    print("=" * 55)

    while True:
        try:
            scan_and_upload()
        except Exception as e:
            print(f"[Xatolik yuz berdi]: {e}")

        print(f"Keyingi tekshiruv {INTERVAL_SECONDS // 60} daqiqadan so'ng...")
        time.sleep(INTERVAL_SECONDS)

if __name__ == "__main__":
    main()
