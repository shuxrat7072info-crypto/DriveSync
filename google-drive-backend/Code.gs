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
// Masalan: https://drive.google.com/drive/folders/1a2b3c4d5e... -> ID: "1a2b3c4d5e..."
var FOLDER_ID = ""; 

function doPost(e) {
  try {
    var contents = e.postData.contents;
    var data = JSON.parse(contents);

    var fileName = data.filename || ("Voice_" + new Date().getTime() + ".m4a");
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
