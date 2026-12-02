<div align="center">
  <img src="docs/logo.svg" alt="Biểu tượng ứng dụng PrismKit" width="128" />
  <h1>PrismKit</h1>
  <p><b>Bộ công cụ hệ thống Android dạng module: Chẩn đoán thiết bị, Integrity Fix (TrickyStore & PIF), LSPosed Spoofing, OTA Payload Dumper và FPS/CPU Overlay</b></p>
  <p>
    <a href="https://github.com/Hong-Duc-Dev-Labs/prismkit/releases/latest"><img src="https://img.shields.io/github/v/release/Hong-Duc-Dev-Labs/prismkit?style=for-the-badge&color=6750A4&label=Phi%C3%AAn%20b%E1%BA%A3n" alt="Phiên bản mới nhất" /></a>
    <a href="https://github.com/Hong-Duc-Dev-Labs/prismkit/releases"><img src="https://img.shields.io/github/downloads/Hong-Duc-Dev-Labs/prismkit/total?style=for-the-badge&color=4F378B&label=L%C6%B0%E1%BB%A3t%20t%E1%BA%A3i" alt="Tổng số lượt tải" /></a>
    <img src="https://img.shields.io/badge/Android-12%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 12 trở lên" />
    <img src="https://img.shields.io/badge/Root%20%2F%20LSPosed%20%2F%20Shizuku-Modular-0F766E?style=for-the-badge" alt="Hỗ trợ Root, LSPosed và Shizuku" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-7C3AED?style=for-the-badge" alt="Giấy phép Apache 2.0" /></a>
  </p>
</div>

---

**PrismKit** là ứng dụng Android viết thuần **Kotlin** (Jetpack Compose & Material 3 Expressive) theo kiến trúc đa module. Ứng dụng gom các công cụ hệ thống thiết yếu cho người dùng máy đã unlock / root (Magisk, KernelSU, APatch), LSPosed và Shizuku vào một giao diện thống nhất: **kiểm tra Keystore2 Attestation**, quản lý **TrickyStore / PlayIntegrityFix / Keybox**, **spoof thiết bị theo từng app bằng LSPosed**, **giải nén OTA `payload.bin` cục bộ hoặc qua HTTP Range**, và **theo dõi FPS / CPU / nhiệt độ theo thời gian thực**.

## ✨ Tính năng nổi bật

### 🏠 Chẩn đoán hệ thống & Attestation cục bộ (Home)

- **Local Keystore2 Attestation:** Kiểm tra chuỗi chứng chỉ phần cứng ngay trên thiết bị (`StrongBox`, `TEE`, `Software` hoặc `Broken / Unavailable`), phiên bản Keymaster, Security Patch và độ dài certificate chain *(chứng thực cục bộ trên máy, tách biệt với Google Play Integrity)*.
- **Trạng thái bảo mật & hệ thống:** Đọc trực tiếp trạng thái **Bootloader & Verified Boot** (`Verified`, `Self-Signed`, `Unverified`, `Failed` kèm Verified Boot Hash), **SELinux Mode** (`Enforcing` / `Permissive` / `Disabled`), **Developer Options & USB Debugging (ADB)**, trạng thái module **TrickyStore / PIF** và cầu nối **Xposed Hook**.
- **Thao tác nhanh & Khởi động lại:** Hỗ trợ khởi động lại vào **System**, **Recovery** hoặc **Bootloader** qua Root, cùng tùy chọn đổi ảnh đại diện thiết bị (Hero Avatar).

### 🛡️ Integrity Fix (TrickyStore, Keybox & PlayIntegrityFix)

- **Quản lý `/data/adb/tricky_store` & `pif.json`:** Tự động phát hiện module TrickyStore và PlayIntegrityFix / Fork đang hoạt động, hỗ trợ bật/tắt nhanh các cờ (`Spoof GMS`, `Spoof Vending`, `Keybox Bridge`, `Keybox for All Apps`, `Force Broken TEE Fallback`).
- **Trình chỉnh sửa PIF, Keybox XML & Security Patch:**
  - Chỉnh sửa `pif.json` theo từng trường (`MANUFACTURER`, `MODEL`, `PRODUCT`, `DEVICE`, `FINGERPRINT`, `SECURITY_PATCH`, `DEVICE_INITIAL_SDK_INT`) hoặc Raw JSON.
  - Nhập và kiểm tra hợp lệ `keybox.xml` (mặc định che private key để tránh lộ khóa; chỉ cho sửa raw XML khi bật **Reveal**).
  - Cấu hình `security_patch.txt` (chung hoặc tách riêng `system`, `boot`, `vendor`, hỗ trợ điền nhanh ngày hôm nay hoặc lấy từ PIF).
  - Quản lý `target.txt` theo từng ứng dụng với 3 chế độ: **Auto**, **Leaf (`?`)** và **Gen (`!`)**, hỗ trợ thêm package thủ công.
- **An toàn & Đồng bộ từ xa:** Tự động tạo snapshot `.bak` trước mỗi lần ghi để khôi phục nhanh, hỗ trợ **Export / Import Integrity Bundle (JSON)** (tùy chọn kèm hoặc loại trừ Keybox private keys) và **Remote Data Auto-Sync** từ URL `Toolbox-data` (`date-update.txt`, `Pif-props.json`, `Keybox.xml`).

### 🎭 Spoofing & Tinh chỉnh hệ thống (LSPosed / YukiHookAPI)

PrismKit tích hợp sẵn module Xposed (`YukiHookAPI` + `KavaRef`) nên không cần cài module Xposed tách rời:

- **Media & Google Apps:**
  - **Google Photos:** Spoof `Pixel XL (marlin)` và cờ `NEXUS_PRELOAD` (ẩn các cờ Pixel 2017–2024).
  - **Pixel-Style Apps:** Spoof `Pixel 9 Pro XL (komodo)` và tính năng `PIXEL_EXPERIENCE` cho Google Search, ASI, Dialer, Pixel Launcher, Camera, Recorder, Weather, Messaging.
  - **Streaming & OEM:** Spoof `Xiaomi 14 Ultra` cho **Netflix**, `Samsung Galaxy S24 Ultra` cho **Disney+ / Hotstar**, `Meizu 21 Pro` cho **Meizu / Flyme Music**, và `Pixel 5 (redfin)` cho **Messenger Chat Heads**.
- **Gaming & Display:**
  - **Unlock FPS TFT Mobile & Game Props:** Spoof `ASUS ROG Phone 8 Pro (ASUS_AI2401)` cho TFT Mobile (`teamfighttactics*`) và nhiều tựa game phổ biến (PUBG Mobile, CODM, Genshin Impact, Honkai: Star Rail, MLBB, Free Fire, Wild Rift, Fortnite).
  - **Disable Secure Flag:** Gỡ `FLAG_SECURE` để cho phép chụp ảnh và quay màn hình — hỗ trợ móc toàn cục trong `system_server` (`WindowState.isSecureLocked`, `DevicePolicyCacheImpl`, `WindowManagerService.notAllowCaptureDisplay`) khi tick **System Framework (`android`)**, kết hợp `Window.setFlags`, `Window.addFlags` và `SurfaceView.setSecure` trong từng app mục tiêu *(luôn loại trừ chính PrismKit)*.
- **Per-App Spoofing Manager:** Tùy biến `Build` fields và `SystemProperties` cho từng ứng dụng đã cài bằng preset thiết bị mẫu, trình sửa Key/Value, Raw JSON hoặc **Auto-Import `app-props.json`**.
- **System Tweaks:** Bật/tắt nút gợi ý xoay màn hình (`show_rotation_suggestions`), hiện điểm chạm (`show_touches`) và chạy lệnh `setprop` có kiểm tra hợp lệ key/value qua Root.

### 📦 OTA Payload Dumper

- **Nguồn cục bộ & URL từ xa:** Hỗ trợ chọn trực tiếp tệp OTA `.zip` hoặc `payload.bin` qua **SAF**, hoặc nhập liên kết **HTTP(S)** để đọc header và trích xuất từng phân vùng qua **HTTP Range** mà không cần tải toàn bộ gói OTA (hỗ trợ tùy chỉnh `User-Agent`).
- **Trích xuất & Xác thực SHA-256:** Hỗ trợ các phép nén/ghi đầy đủ (`REPLACE`, `ZERO`, `ZSTD`, `XZ`, `BZ2`), cảnh báo rõ với OTA incremental thiếu ảnh nguồn, chạy nền qua **Foreground Service** kèm thông báo tiến trình, tự động đối chiếu mã băm **SHA-256** sau khi trích xuất, lưu vào `Download/PrismKit/Payloads/` (hoặc thư mục SAF tùy chọn) và chia sẻ nhanh tệp `.img`.

### 📊 FPS & CPU Floating Overlay

- **Theo dõi hiệu năng nổi:** Hiển thị viên thuốc nổi (floating pill) với **FPS** (lấy mẫu độ trễ khung hình SurfaceFlinger), **CPU Usage (%)** từ `/proc/stat`, **CPU Frequency (MHz)** và **Nhiệt độ SoC (°C)** qua Root hoặc Shizuku (có chế độ Standard fallback cho các cảm biến không cần đặc quyền).
- **Tương tác linh hoạt:** Chạm để thu gọn/mở rộng, nhấn giữ để ẩn tạm thời, kéo thả hít cạnh màn hình, điều khiển trực tiếp từ thông báo thường trực và tùy chỉnh chu kỳ làm mới, độ mờ nền, tỷ lệ kích thước.

### 🎨 Material 3 Expressive, Song ngữ & Đặc quyền linh hoạt

- Giao diện tối ưu cho màn hình OLED với **Pitch-black dark theme (`#000000`)**, **Dynamic Color** (hoặc bảng màu nhấn tùy chỉnh), font **Google Sans Flex** và phản hồi rung **Haptics** (`Normal` / `Stronger`).
- Hỗ trợ chuyển đổi ngôn ngữ **Theo hệ thống / English / Tiếng Việt** ngay trong Cài đặt.
- Chọn chế độ thực thi linh hoạt: **Auto** (ưu tiên Root rồi đến Shizuku), **Root (`libsu`)**, **Shizuku** hoặc **Standard**, kèm **Root Fallback Mode** để cấp `WRITE_SETTINGS` và `WRITE_SECURE_SETTINGS` khi cần.

## 📥 Tải xuống & Cài đặt

- **Tải trực tiếp:** Mở trang [Releases](https://github.com/Hong-Duc-Dev-Labs/prismkit/releases/latest), tải tệp APK mới nhất và cài đặt trên thiết bị chạy **Android 12 (API 31)** trở lên.
- **Obtainium:** Dán đường dẫn `https://github.com/Hong-Duc-Dev-Labs/prismkit` vào Obtainium để theo dõi và cập nhật bản phát hành mới tự động.

## ⚡ Hướng dẫn thiết lập nhanh

1. **Cấp quyền thực thi:** Mở **Cài đặt → Quyền & Đặc quyền** trong PrismKit để cấp **Root (`su`)** qua Magisk / KernelSU / APatch hoặc ủy quyền **Shizuku** (tùy tính năng bạn sử dụng).
2. **Kích hoạt module LSPosed (nếu dùng mục Features / Spoofing):**
   - Mở **LSPosed Manager → Modules** và bật **PrismKit**.
   - Trong **Scope**, tick `com.prismkit.toolbox` (cầu nối trạng thái), **System Framework (`android`)** nếu dùng *Disable Secure Flag* toàn cục, cùng các ứng dụng mục tiêu bạn muốn spoof.
   - Mở lại **PrismKit** và nhấn **Làm mới (Refresh)** để các cấu hình lưu nháp (`Private draft`) được chuyển sang vùng lưu trữ `World-readable`.
   - **Buộc dừng (Force Stop)** các app mục tiêu (và khởi động lại máy một lần nếu mới tick `System Framework`).
3. **Cấp quyền lớp phủ (nếu dùng FPS & CPU Overlay):** Bật **Hiển thị trên ứng dụng khác** (`SYSTEM_ALERT_WINDOW`) trực tiếp trong màn hình Overlay hoặc cấp nhanh qua Root / Shizuku.

## 🔐 Quyền ứng dụng yêu cầu

- **Hiển thị trên ứng dụng khác** (`SYSTEM_ALERT_WINDOW`): hiển thị viên thuốc theo dõi FPS, CPU và nhiệt độ nổi trên các ứng dụng khác.
- **Thông báo & Dịch vụ nền** (`POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_SPECIAL_USE`): hiển thị tiến trình giải nén OTA Payload và điều khiển lớp phủ FPS/CPU thường trực.
- **Shizuku** (`moe.shizuku.manager.permission.API_V23`): giao tiếp với Shizuku binder cho các thao tác ADB/hệ thống khi không dùng Root.
- **Danh sách ứng dụng** (`QUERY_ALL_PACKAGES`): liệt kê ứng dụng để cấu hình `target.txt` (TrickyStore) và **Per-App Spoofing**.
- **Internet** (`INTERNET`): đọc OTA từ URL qua HTTP Range và đồng bộ dữ liệu từ xa cho Integrity Fix / `app-props.json`.
- **Rung & Ghi cài đặt hệ thống** (`VIBRATE`, `WRITE_SETTINGS`, `WRITE_SECURE_SETTINGS`): phản hồi Haptics và áp dụng System Tweaks khi hoạt động ở chế độ dự phòng.

## 🏗️ Cấu trúc module

```text
PrismKit
├── app/              # Entrypoint ứng dụng, điều hướng chính & tab Tools
├── core/
│   ├── model/        # Data models, device presets & contract chung
│   ├── ui/           # Material 3 Expressive components, theme & font Google Sans Flex
│   ├── privilege/    # Lớp trừu tượng Root (libsu), Shizuku & Standard fallback
│   ├── backend/      # Integrity backend, Keybox/PIF/Patch validators, Payload & Remote Sync
│   └── ota-proto/    # Định nghĩa Protobuf cho Android OTA update_metadata
├── hook-xposed/      # Module LSPosed (YukiHookAPI + KavaRef) & các hookers
└── feature/
    ├── home/         # Chẩn đoán hệ thống, Keystore2 Attestation & Reboot
    ├── integrity/    # Trình quản lý TrickyStore, Keybox, PIF & target.txt
    ├── spoof/        # Feature toggles, Per-App Spoofing & System Tweaks
    ├── payload/      # OTA Payload Dumper (Local SAF & HTTP Range)
    ├── overlay/      # FPS & CPU Floating Overlay + Foreground Service
    └── settings/     # Giao diện, quyền, haptics, ngôn ngữ & thông tin giấy phép
```

## 🛠️ Xây dựng từ mã nguồn

Yêu cầu **JDK 21** và **Android SDK (`compileSdk 37` / `targetSdk 36`, `minSdk 31`)**:

```bash
# Chạy unit test toàn bộ module & build bản debug
./gradlew testDebugUnitTest :app:assembleDebug

# Build bản release (ProGuard / R8 + shrinkResources)
./gradlew :app:assembleRelease
```

## 📄 Giấy phép

Dự án được phát hành theo giấy phép **Apache License 2.0** — xem chi tiết tại tệp [LICENSE](LICENSE).

Các thư viện và thành phần bên thứ ba (Google Sans Flex OFL, YukiHookAPI, KavaRef, libsu, Shizuku, Protobuf, Apache Commons Compress, zstd-jni, OkHttp, Coil...) được liệt kê tại [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
