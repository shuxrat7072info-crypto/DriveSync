/**
 * Google Drivega ovozli xabarlarni (.m4a) avtomatik qabul qilib saqlash uchun Web App
 * 
 * O'rnatish tartibi:
 * 1. https://script.google.com saytiga kiring.
 * 2. "Yangi loyiha" (New project) tugmasini bosing.
 * 3. Ushbu kodni nusxalab joylashtiring.
 * 4. FOLDER_ID o'rniga Google Drive'dagi papkangiz ID-sini yozing (yoki bo'sh qoldirsangiz bosh sahifaga tushadi).
 * 5. "Deploy" (Deploy) -> "New deployment" -> Turi: "Web app".
 * 6. "Execute as": "Me (Mening nomimdan)".
 * 7. "Who has access": "Anyone" (Har kim).
 * 8. "Deploy" tugmasini bosing va berilgan Web App URL manzilini ilovaga nusxalang.
 */

// Ixtiyoriy: Agar fayllar alohida papkaga tushishini xohlasangiz, papka linkidagi ID-ni qo'ying.
var FOLDER_ID = "";

// Ixtiyoriy xavfsizlik kaliti (agar xohlasangiz, maxfiy so'z yozing va ilova yuborishini moslang)
var SECRET_TOKEN = "";

function doPost(e) {
  try {
    var contents = e.postData.contents;
    var data = JSON.parse(contents);

    if (SECRET_TOKEN && SECRET_TOKEN.trim() !== "") {
      if (data.token !== SECRET_TOKEN.trim()) {
        return ContentService.createTextOutput(JSON.stringify({
          status: "error",
          message: "Unauthorized"
        })).setMimeType(ContentService.MimeType.JSON);
      }
    }

    var rawName = data.filename || ("Voice_" + new Date().getTime() + ".m4a");
    var fileName = String(rawName).replace(/[\\/:*?"<>|\x00-\x1F]/g, "_").slice(0, 180);
    var mimeType = data.mimeType || "audio/mp4";
    var base64Data = data.base64;

    var decodedBytes = Utilities.base64Decode(base64Data);
    var blob = Utilities.newBlob(decodedBytes, mimeType, fileName);

    var targetFolder;
    if (FOLDER_ID && FOLDER_ID.trim() !== "") {
      targetFolder = DriveApp.getFolderById(FOLDER_ID.trim());
    } else {
      targetFolder = DriveApp.getRootFolder();
    }

    var file = targetFolder.createFile(blob);

    return ContentService.createTextOutput(JSON.stringify({
      status: "success",
      fileId: file.getId(),
      fileName: file.getName(),
      url: file.getUrl()
    })).setMimeType(ContentService.MimeType.JSON);

  } catch (error) {
    return ContentService.createTextOutput(JSON.stringify({
      status: "error",
      message: error.toString()
    })).setMimeType(ContentService.MimeType.JSON);
  }
}

function doGet(e) {
  return ContentService.createTextOutput("DriveSync Web App muvaffaqiyatli ishlamoqda!");
}
