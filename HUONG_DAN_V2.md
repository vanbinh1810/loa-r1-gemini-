# Bình Ơi V2 — Firmware Cá Nhân Hoá Đầy Đủ Tính Năng Như VietBot (Phicomm R1)

Tính năng mới trong bản **V2.0**:
- **Nghe nhạc YouTube** (tìm & phát nhạc trực tiếp trên web `8088` hoặc ra lệnh giọng nói *"Mở nhạc..."*, *"Tạm dừng"*, *"Phát tiếp"*, *"Tắt nhạc"*).
- **Chỉnh âm lượng loa** bằng thanh trượt web hoặc giọng nói (*"Tăng âm lượng"*, *"Chỉnh âm lượng 60%"*).
- **Báo thức & Hẹn giờ** trực tiếp trên loa (giọng nói hoặc tab Báo thức trên web `8088`).
- **Xem giờ Việt Nam & Thời tiết thực tế** (Open-Meteo miễn phí, không cần API key).
- **Google Gemini** (mặc định `gemini-3.5-flash-lite`) + **8 công tắc SmartLife của Tiệm**.

## Cách nâng cấp lên V2.0
1. Giải nén gói này và đẩy lên GitHub (hoặc tạo repo mới `BinhOi-R1-V2` để tránh lẫn file cũ).
2. Chờ tab **Actions** build xong **tích xanh** → tải **`BinhOi-R1-v2.0.apk`** copy vào `Downloads\platform-tools`.
3. Chạy lệnh cài trong `cmd`:
   ```cmd
   cd /d "%USERPROFILE%\Downloads\platform-tools" && adb connect 192.168.1.111:5555 && adb -s 192.168.1.111:5555 push BinhOi-R1-v2.0.apk /data/local/tmp/BinhOi-R1-v2.0.apk && adb -s 192.168.1.111:5555 shell /system/bin/pm uninstall com.binhoi.r1 && adb -s 192.168.1.111:5555 shell /system/bin/pm install /data/local/tmp/BinhOi-R1-v2.0.apk && adb -s 192.168.1.111:5555 shell am start -n com.binhoi.r1/vn.binhoi.r1.MainActivity
   ```
4. Mở **`http://192.168.1.111:8088`** để trải nghiệm giao diện 4 tab đầy đủ!
