#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
DriveSync - Samsung telefonlari uchun Termux orqali avtomatik ovozli xabarlar sinxronizatori.
Ushbu skript har 10-15 daqiqada telefondagi papkani tekshiradi va belgilangan sanadan
boshlab yangi .m4a fayllarni Telegram Bot (Topic ochgan holda) va Google Drivega yuboradi.
"""

import os
import time
import json
import base64
import requests
from datetime import datetime

# ================= SOZLAMALAR =================
FOLDER_PATH = "/sdcard/Recordings/Voice Recorder"
BOT_TOKEN = "SIZNING_BOT_TOKENINGIZ"
CHAT_ID = "SIZNING_CHAT_IDINGIZ"     # Guruh ID si: -100... bilan boshlanadi
ENABLE_TOPICS = True                 # Kunlik sana bilan Topic ochish (Forum guruhi)
START_DATE = "2026-12-01"            # Qaysi sanadan boshlab yuborilsin (YYYY-MM-DD formatida, bo'sh bo'lsa cheklovsiz)
DRIVE_WEBAPP_URL = "SIZNING_GOOGLE_SCRIPT_WEBAPP_URL"
INTERVAL_SECONDS = 600               # 10 daqiqa = 600 soniya
STATE_FILE = "synced_files.json"
TOPICS_FILE = "topics_cache.json"
# ===============================================

def load_json(filepath, default):
    if os.path.exists(filepath):
        try:
            with open(filepath, "r", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return default
    return default

def save_json(filepath, data):
    with open(filepath, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)

def get_or_create_topic(date_str):
    if not ENABLE_TOPICS or not CHAT_ID.startswith("-100"):
        return None

    topics = load_json(TOPICS_FILE, {})
    if date_str in topics:
        return topics[date_str]

    url = f"https://api.telegram.org/bot{BOT_TOKEN}/createForumTopic"
    try:
        res = requests.post(url, json={"chat_id": CHAT_ID, "name": f"📅 {date_str}"}, timeout=20)
        data = res.json()
        if data.get("ok"):
            thread_id = data["result"]["message_thread_id"]
            topics[date_str] = thread_id
            save_json(TOPICS_FILE, topics)
            print(f"[Topic] Guruhda '{date_str}' mavzusi ochildi (ID: {thread_id})")
            return thread_id
        else:
            print(f"[Topic Xatosi]: {data}")
            return None
    except Exception as e:
        print(f"[Topic Ulanish Xatosi]: {e}")
        return None

def send_telegram(file_path, file_name, file_timestamp):
    if not BOT_TOKEN or "SIZNING_" in BOT_TOKEN:
        print("[Telegram] Bot token kiritilmagan, o'tkazib yuborildi.")
        return True

    url = f"https://api.telegram.org/bot{BOT_TOKEN}/sendAudio"
    file_dt = datetime.fromtimestamp(file_timestamp)
    date_day = file_dt.strftime('%d.%m.%Y')
    created_time = file_dt.strftime('%Y-%m-%d %H:%M:%S')

    thread_id = get_or_create_topic(date_day)

    caption = f"🎙 Yangi ovozli xabar: {file_name}\n📅 Vaqti: {created_time}"

    try:
        with open(file_path, "rb") as audio:
            files = {"audio": (file_name, audio, "audio/m4a")}
            data = {"chat_id": CHAT_ID, "caption": caption}
            if thread_id:
                data["message_thread_id"] = thread_id

            res = requests.post(url, files=files, data=data, timeout=60)
            res_json = res.json()
            if res_json.get("ok"):
                print(f"[Telegram] Muvaffaqiyatli yuborildi: {file_name} (Topic: {date_day})")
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

    start_timestamp = 0
    if START_DATE and START_DATE.strip():
        try:
            start_timestamp = datetime.strptime(START_DATE.strip(), "%Y-%m-%d").timestamp()
        except Exception:
            start_timestamp = 0

    synced = set(load_json(STATE_FILE, []))
    files = [f for f in os.listdir(FOLDER_PATH) if f.lower().endswith(".m4a")]
    files.sort(key=lambda x: os.path.getmtime(os.path.join(FOLDER_PATH, x)))

    new_count = 0
    for file_name in files:
        file_path = os.path.join(FOLDER_PATH, file_name)
        file_size = os.path.getsize(file_path)
        file_mtime = os.path.getmtime(file_path)

        # Sanani tekshirish
        if start_timestamp > 0 and file_mtime < start_timestamp:
            continue

        file_id = f"{file_name}_{file_size}"
        if file_id in synced:
            continue

        print(f"\n[Yangi fayl]: {file_name} ({file_size // 1024} KB)")

        tg_ok = send_telegram(file_path, file_name, file_mtime)
        drive_ok = upload_google_drive(file_path, file_name)

        if tg_ok and drive_ok:
            synced.add(file_id)
            save_json(STATE_FILE, list(synced))
            new_count += 1
            print(f"[Tayyor] {file_name} muvaffaqiyatli jo'natildi!")

    now = datetime.now().strftime("%H:%M:%S")
    print(f"[{now}] Tekshiruv yakunlandi. Yangi yuklangan fayllar: {new_count} ta.")

def main():
    print("=" * 55)
    print(" DriveSync - Ovozli Xabarlar Sinxronizatori")
    print(f" Papka: {FOLDER_PATH}")
    if START_DATE:
        print(f" Boshlanish sanasi: {START_DATE} dan keyingi fayllar")
    print("=" * 55)

    while True:
        try:
            scan_and_upload()
        except Exception as e:
            print(f"[Xatolik]: {e}")

        time.sleep(INTERVAL_SECONDS)

if __name__ == "__main__":
    main()
