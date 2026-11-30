# DriveSync - Samsung Ovozli Xabarlar (.m4a) Avto-Yuklagichi

Ushbu loyiha Samsung telefoningizdagi `.m4a` formatidagi ovozli xabarlarni har **10-15 daqiqada** avtomatik ravishda skanerlab:
1. **Telegram Bot** orqali shaxsiy xabaringiz yoki kanalingizga yuboradi.
2. **Google Drive** hisobingizdagi belgilangan papkaga avtomatik yuklaydi.
3. Bir xil faylni qayta-qayta yubormaydi (sinxronizatsiya keshini yuritadi).

---

## 📌 Tanlash uchun 2 xil yechim tayyorlandi:

1. **📱 Android Ilova (To'liq Kotlin loyihasi)**:
   - Chiroyli grafik interfeys (Material 3).
   - Fondagi `Foreground Service` (Samsung One UI batareyani tejash uchun ilovani o'chirib qo'ymasligi ta'minlangan).
   - Telefon o'chib yonganda ham avtomatik ishga tushadi (`BOOT_COMPLETED`).
   - Papkani SAF (Storage Access Framework) orqali xavfsiz tanlash.

2. **⚡ Termux orqali tezkor yechim (Android Studio shart emas)**:
   - To'g'ridan-to'g'ri telefonda 5 daqiqada ishga tushiriladi.
   - Python skript fonda tinimsiz ishlab turadi.

---

## 🛠 1-QADAM: Telegram Botni sozlash (1 daqiqa)

1. Telegramda [@BotFather](https://t.me/BotFather) botiga kiring va `/newbot` buyrug'ini yuboring.
2. Botga nom va username bering.
3. BotFather sizga **HTTP API Token** beradi (masalan: `7123456789:AAFn8d...`).
4. Telegramda [@userinfobot](https://t.me/userinfobot) botiga kirib `/start` bosing va o'zingizning **Id** raqamingizni (Chat ID) oling (masalan: `123456789`).
5. Yangi ochilgan botingizga kiring va unga bir marta `/start` bosib qo'ying (aks holda bot sizga xabar yubora olmaydi).

---

## ☁️ 2-QADAM: Google Drive Web App sozlash (2 daqiqa)

Google Drivega OAuth2 tokenlarining muddati tugab qolish muammosisiz fayl yuklash uchun eng qulay va ishonchli usul — **Google Apps Script**:

1. Kompyuterda yoki telefon brauzerida [script.google.com](https://script.google.com) manziliga kiring (Google hisobingiz bilan).
2. **"New project"** (Yangi loyiha) tugmasini bosing.
3. Ushbu loyihadagi `google-drive-backend/Code.gs` fayli ichidagi kodni to'liq nusxalab, u yerdagi kod o'rniga qo'ying.
4. *(Ixtiyoriy)*: Agar fayllar alohida papkaga tushishini istasangiz, Google Drive'dagi papkangiz ID-sini `var FOLDER_ID = "..."` qatoriga yozing. Bo'sh qoldirsangiz, Drive bosh sahifasiga tushadi.
5. Yuqori o'ng burchakdagi **"Deploy"** (O'rnatish) -> **"New deployment"** (Yangi o'rnatish) tugmasini bosing.
6. Tishli g'ildirak (Gear) belgisini bosib, turni **"Web app"** qilib tanlang:
   - **Description**: DriveSync
   - **Execute as**: `Me (mening nomimdan)`
   - **Who has access**: `Anyone (Har kim)`
7. **"Deploy"** tugmasini bosing va ruxsatlarni tasdiqlang.
8. Paydo bo'lgan **Web App URL** manzilini nusxalab oling (masalan: `https://script.google.com/macros/s/AKfycb.../exec`).

---

## 📱 3-QADAM (A-variant): Android Ilovani ishga tushirish

1. Ushbu `DriveSync` papkasini **Android Studio** dasturida oching (`Open Project`).
2. Menyudan `Build` -> `Build Bundle(s) / APK(s)` -> `Build APK(s)` ni bosing.
3. Yaratilgan `app-debug.apk` faylini Samsung telefoningizga o'tkazing va o'rnating.
4. Ilovani oching:
   - **Papkani tanlash**: Ovozli xabarlar tushadigan papkani tanlang (masalan, `Recordings/Voice Recorder` yoki `Recordings/Call`).
   - **Telegram Token** va **Chat ID** ni kiriting.
   - **Google Drive Web App URL** ni kiriting.
   - Oraliqni tanlang: **10 daqiqa** yoki **15 daqiqa**.
   - **"Hozir sinab ko'rish"** tugmasi orqali test qilib ko'ring.
   - **"Avtomatik xizmatni ishga tushirish"** tugmasini bosing.

---

## 🔋 Samsung telefonlar uchun muhim sozlama (Doze Mode)

Samsung One UI tizimi fondagi ilovalarni batareyani tejash maqsadida "uyqu"ga ketkazib qo'yishi mumkin. Buning oldini olish uchun:
1. Telefon sozlamalari -> **Ilovalar (Apps)** bo'limiga kiring.
2. **DriveSync** ilovasini toping.
3. **Batareya (Battery)** bo'limiga kiring va uni **"Cheklanmagan" (Unrestricted)** qilib belgilang.
4. Sozlamalar -> **Qurilma parvarishi (Device Care)** -> **Batareya** -> **Fondagi foydalanish cheklovlari** ga kiring va DriveSync ilovasi "Sleeping apps" yoki "Deep sleeping apps" ro'yxatida yo'qligiga ishonch hosil qiling.

---

## ⚡ 3-QADAM (B-variant): Termux orqali kompyutersiz ishga tushirish

Agar hozir APK yig'ish imkoni bo'lmasa, telefoningizning o'zida Termux orqali ham buni 5 daqiqada yoqib qo'yishingiz mumkin:

1. Telefonga [F-Droid](https://f-droid.org/) orqali **Termux** ilovasini o'rnating.
2. Termux ilovasini ochib quyidagi buyruqlarni yozing:
   ```bash
   pkg update -y && pkg install -y python
   pip install requests
   termux-setup-storage
   ```
3. `termux-script/sync_audio.py` faylidagi `BOT_TOKEN`, `CHAT_ID`, `DRIVE_WEBAPP_URL` va `FOLDER_PATH` qiymatlarini o'zgartiring va telefonga saqlang.
4. Skriptni fonda doimiy ishlashi uchun ishga tushiring:
   ```bash
   nohup python sync_audio.py > sync.log 2>&1 &
   ```
5. Termux xizmatini fonda to'xtab qolmasligi uchun:
   ```bash
   termux-wake-lock
   ```

---

## 🛡 Xavfsizlik va Takrorlanishdan Himoya:
- Ilova har bir yuborilgan faylning nomi va hajmini (`filename_size`) xotirada saqlab boradi.
- Keyingi har bir skanerlashda faqat yangi paydo bo'lgan `.m4a` ovozli fayllargina yuboriladi.
- Eskilari qayta yuborilmaydi va internet trafigi tejaladi.
