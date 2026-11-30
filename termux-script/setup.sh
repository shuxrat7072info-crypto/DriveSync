#!/data/data/com.termux/files/usr/bin/bash
# DriveSync Termux o'rnatish skripti

echo "=== DriveSync o'rnatilmoqda ==="
termux-setup-storage
pkg update -y
pkg install -y python
pip install requests

echo "Tayyor! Endi sync_audio.py faylidagi BOT_TOKEN va DRIVE_WEBAPP_URL larni kiriting va:"
echo "python sync_audio.py"
echo "buyrug'i bilan ishga tushiring."
