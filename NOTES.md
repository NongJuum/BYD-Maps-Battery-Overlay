# NOTES — v2.1.0-beta (handoff)

## สถานะล่าสุด (2026-12-12) — RELEASED
- **Branch:** `v2-vehicle-overlay`, `beta`, และ `main` (sync ครบ 3 branch, merge ปกติ ไม่ force)
- **Version:** `versionCode 22` / `versionName 2.1.0-beta` (channel: beta)
- **ตรวจสอบ:** `testDebugUnitTest` + `assembleDebug` ผ่าน, เซ็นด้วย `beta-debug.keystore` (SHA-256 `6820f423…a8372`)

## สิ่งที่แก้ไขใน v2.1.0-beta
1. **แสดงผลทั้งหน้า HOME และตอนถอยหลัง (Reverse Gear `R`):**
   - `OverlayService.kt`: อัปเดต `applyHomeVisibility()` ให้แสดง Stock Bar / Overlay ตลอดเวลาที่อยู่หน้า Launcher HOME **หรือ** ขณะเข้าเกียร์ `R` และเรียกอัปเดตทันทีเมื่อเกียร์เปลี่ยน เพื่อให้ Radar Alert + telemetry ยังเห็นชัดแม้กล้อง 360° (`com.byd.avc`) ขึ้นมาเต็มจอ
2. **3 One-Tap Presets + ตัดปุ่มบันทึกซ้ำซ้อน:**
   - `VehicleOverlayConfig.kt` & `MainActivity.kt`: เพิ่มปุ่มชุดแสดงผลด่วน 3 แบบ (*Clean OEM*, *Daily EV*, *BMS Pro*) ด้านบนแท็บเลือกข้อมูล และซ่อนปุ่ม `"บันทึกการตั้งค่า"` (`btnSaveConfig`) เนื่องจากทุกสวิตช์/สไลเดอร์บันทึกอัตโนมัติทันที
3. **สวิตช์ล็อกตำแหน่งแถบ + แก้ข้อความรีเซ็ต Stock Bar:**
   - `VehicleOverlayConfig.kt`, `OverlayService.kt`, `MainActivity.kt`: เพิ่ม `KEY_POSITION_LOCKED` (`🔒 ล็อกตำแหน่งแถบ`) เพื่อป้องกันเผลอลากแถบขณะขับ และแก้ Toast ปุ่มรีเซ็ตตำแหน่งให้แสดงข้อความตรงโหมด Stock Bar (ด้านบนกึ่งกลาง) vs การ์ดลอย (กลางจอ)
4. **เปิดหน้า GitHub Releases + ตัวเลือกรุ่นรถ BYD + ปรับ Live Preview:**
   - `MainActivity.kt`: เพิ่มตัวเลือกรุ่นรถ BYD (`VehicleProfileManager`) แตะได้ทั้งจากป้ายรุ่นรถด้านบนและในแท็บระบบ, เพิ่มปุ่มเปิดหน้า GitHub Releases ในเบราว์เซอร์เพื่อโหลดเวอร์ชันล่าสุด และแก้ `updateLivePreviewBar()` ให้แสดงค่าจริงจาก `bydBridge` พร้อมความโปร่งแสงตาม `seekOpacity`

## วิธี build บน macOS (ปฏิทิน พ.ศ.)
```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
cd "/Volumes/WD BLUE 2 T/Projects/byd-maps-battery-overlay"
./gradlew testDebugUnitTest assembleDebug --offline --no-daemon -Duser.language=en -Duser.region=US
```

## ข้อจำกัด/หมายเหตุ
- ห้าม force push, ห้ามแตะ `alpha`
- คง signing key `beta-debug.keystore` เดิมไว้เพื่ออัปเดตทับได้โดยไม่ต้องลบแอป
