# YTM Smart Player (Kotlin Multiplatform + Compose Multiplatform)

Ứng dụng quản lý, trộn bài chống lặp và phát nhạc YouTube Music **độc lập hoàn toàn** (không cần server backend Python/FastAPI trung gian), chạy native trên:
- **Android** (`.apk`)
- **Desktop PC** (Windows `.exe`/`.msi`, Linux `.AppImage`/`.deb`)

---

## Kiến trúc dự án

- **`composeApp/src/commonMain`**:
  - `auth/AuthModels.kt`: Mô hình `AuthSession`, thuật toán `SAPISIDHASH` viết thuần Kotlin (`sha1Hex`), bộ phân tích cookie dự phòng.
  - `api/InnerTubeClient.kt`: Client Ktor thuần Kotlin gọi trực tiếp `https://music.youtube.com/youtubei/v1/` (`browse`, `search`, `playlist/create`, `browse/edit_playlist` gom batch 50 moves/request, `player`).
  - `sqldelight/com/ytmkmp/db/YtmDatabase.sq`: CSDL SQLite local lưu playlist, track, lịch sử phát, điểm dừng (`lastTrackId`, `lastTimestamp`) và cấu hình luật trộn bài.
  - `shuffle/ShuffleEngine.kt`: Thuật toán trộn bài theo luật (Cycle Non-Repeat + Cooldown + Ưu tiên lượt nghe thấp + Max-Heap Artist Spacing).
  - `ui/`: Giao diện Material 3 Dark Mode responsive (`LibraryScreen`, `SearchScreen`, `ShuffleRulesScreen`, `PlayerBar`).
- **`composeApp/src/androidMain`**:
  - `WebAuthScreen.android.kt`: Màn hình `WebView` nội bộ trỏ tới `accounts.google.com/ServiceLogin?continue=https://music.youtube.com`, User-Agent di động, dùng `CookieManager` tự động bắt `SAPISID`, `SID`, `HSID`, `SSID`, `APISID`, `__Secure-3PAPISID`.
  - `AuthStorage.android.kt`: Mã hóa AES-256-GCM bằng `AndroidKeyStore`.
- **`composeApp/src/desktopMain`**:
  - `WebAuthScreen.desktop.kt`: Nhúng JavaFX `WebView` + `java.net.CookieManager` bắt toàn bộ cookie (kể cả `HttpOnly`), kèm nút **"Nhập Cookie dự phòng"** nếu hệ thống thiếu thư viện WebView.
  - `AuthStorage.desktop.kt`: Mã hóa AES-256-GCM lưu trong `~/.ytm-kmp/`.

---

## Yêu cầu môi trường trên Fedora Linux

Máy cần có **JDK 21** (hoặc JDK 17 — bản đầy đủ có `javac`, không dùng bản JRE thuần) và **Gradle 8.11+** (hoặc Android SDK nếu build `.apk` local):

```bash
# 1. Cài JDK 21 (bao gồm javac) & Gradle trên Fedora
sudo dnf install -y java-21-openjdk-devel gradle

# (Tùy chọn) Kiểm tra lại
java -version
javac -version
gradle -version
```

### Chạy thử bản Desktop trên Fedora

```bash
cd ytm-kmp
gradle :composeApp:run
```

*(Hoặc nếu đã tạo Gradle wrapper `gradle wrapper --gradle-version 8.11.1`, dùng `./gradlew :composeApp:run`.)*

### Chạy Unit Tests

```bash
cd ytm-kmp
gradle :composeApp:desktopTest
```

### Đóng gói cài đặt

- **Android `.apk`** (cần cài Android SDK & đặt `ANDROID_HOME`):
  ```bash
  gradle :composeApp:assembleDebug
  gradle :composeApp:assembleRelease
  ```
- **Desktop Linux (`.AppImage` / `.deb`)**:
  ```bash
  gradle :composeApp:packageAppImage :composeApp:packageDeb
  ```
- **Desktop Windows (`.exe` / `.msi` — chạy trên Windows hoặc GitHub Actions `windows-latest`)**:
  ```bash
  gradle :composeApp:packageExe :composeApp:packageMsi
  ```

---

## Tự động hóa CI/CD (GitHub Actions) & Chứng chỉ ký APK cố định

- Repo sử dụng cấu hình ký APK cố định trong `composeApp/build.gradle.kts` (`signingConfigs.release`), đọc từ GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) và tự động fallback về `keystore/ycube-release.jks` + `keystore/keystore.properties` để mọi bản APK mới luôn cài cập nhật đè trực tiếp lên bản cũ mà không mất dữ liệu SQLite.
- Để tự tạo keystore riêng và đưa lên GitHub Secrets:
  ```bash
  chmod +x keystore/generate_keystore.sh
  ./keystore/generate_keystore.sh keystore/my-release.jks
  ```
  Sau đó khai báo 4 Secrets trong `Settings → Secrets and variables → Actions` trên GitHub: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
- File [`.github/workflows/build.yml`](.github/workflows/build.yml) tự động chạy test, ký & kiểm tra chữ ký APK (`apksigner verify` + `keytool -printcert`), build `.apk`, `.exe`/`.msi`, `.AppImage`/`.deb` và đính kèm toàn bộ vào **GitHub Releases** khi push tag `v*`.
