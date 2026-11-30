# DriveSync - Samsung Ovozli Xabarlar (.m4a) Avtomatik Sinxronizatori

Ushbu repository Samsung telefonlarida kunlik saqlanadigan `.m4a` formatidagi audio/ovozli fayllarni har 10-15 daqiqada avtomatik skanerlab, **Google Drive** va **Telegram Bot**ga yuborib turuvchi to'liq shaxsiy ilova va skriptlar to'plamidir.

Batafsil o'zbekcha qo'llanma: [QOLLANMA.md](file:///d:/Antigravity/DriveSync/QOLLANMA.md)

## Loyiha tuzilmasi:
- `app/` - To'liq Android ilova kodi (Kotlin, Jetpack, OkHttp, SAF, Foreground Service).
- `google-drive-backend/Code.gs` - Google Apps Script orqali Drivega fayl yuklovchi Web App kodi.
- `termux-script/` - Kompyutersiz telefonda to'g'ridan-to'g'ri ishga tushirish uchun Python skript.
- `QOLLANMA.md` - O'rnatish va sozlash bo'yicha to'liq bosqichma-bosqich qo'llanma.
