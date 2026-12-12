# NOTES — v2.0.2-beta (handoff)

## สถานะล่าสุด (2026-12-12) — RELEASED
- **Branch:** `v2-vehicle-overlay` (commit `f40dc8b`) และ `beta` (merge `77debae`) push ขึ้น origin แล้ว
- **Version:** `versionCode 19` / `versionName 2.0.2-beta` (channel: beta) — ปล่อยขึ้น OTA แล้ว
- **ตรวจสอบ:** `assembleDebug` ผ่าน, APK versionCode 19, เซ็นด้วย beta-debug.keystore (SHA-256 `6820f423…a8372`), raw.githubusercontent beta ตอบ versionCode 19 + APK 7,232,884 bytes
- **งานนี้:** งานใหญ่ (release) — `start_new_chat` ยังไม่ได้รับสิทธิ์ ต้องทำต่อในเธรดเดิมจนกว่าจะเปิดสิทธิ์

## สิ่งที่ทำแล้ว (commit แล้วใน `f40dc8b`)
1. `OverlayService.kt` — overlay แสดงเฉพาะหน้า HOME:
   - เพิ่ม `applyHomeVisibility()` (ซ่อนเมื่อ foreground ไม่ใช่ launcher/HOME; fail-open ถ้า accessibility ยังไม่พร้อม)
   - ผูก `OverlayAccessibilityService.foregroundListener` แล้วเรียก `applyHomeVisibility()` ตอนสร้าง/คืนชีพ overlay
   - ลบ `FLAG_NOT_TOUCHABLE` ออกจาก stock bar เพื่อให้ลากย้ายได้
   - อนุญาต drag เมื่อโหมด stock bar (`!dormant` แทนการบล็อก stock bar)
2. `OverlayAccessibilityService.kt` — ติดตาม foreground package:
   - subscribe `TYPE_WINDOW_STATE_CHANGED` แล้วอัปเดต `foregroundPackage` + เรียก listener
   - helper `isHomePackage()` (เทียบกับ launcher ที่ resolve ได้ + known launchers)
3. `app/build.gradle` — bump `versionCode 19` / `versionName 2.0.2-beta`
4. `version.json` — bump เป็น 2.0.2-beta + changelog TH/EN ใหม่
5. `BYD-Maps-Battery-Overlay-Beta.apk` (root) — APK ที่ build ไว้ก่อนหน้า (ต้อง build ใหม่เพื่อยืนยัน)

## สิ่งที่เหลือ
- ไม่มีงานค้างของ v2.0.2-beta งานโค้ดและ release ปิดแล้ว

## ขั้นตอนที่ทำแล้ว (ทำซ้ำได้เมื่อจะปล่อยรุ่นถัดไป)
1. Build ใหม่: `./gradlew assembleDebug` (task จริง; `copyApkToRoot` จะคัดลอกไป root เป็น Beta APK อัตโนมัติ)
2. ตรวจ APK: versionCode/Name = 19/2.0.2-beta, เซ็นด้วย `beta-debug.keystore`, มีฟีเจอร์ HOME-only + stock bar draggable จริง
3. Commit บน `v2-vehicle-overlay` (chore(release): publish v2.0.2-beta ...)
4. Merge `v2-vehicle-overlay` -> `beta` (merge ปกติ ไม่ force), copy APK + version.json ลง beta แล้ว commit `[skip ci]`, push ทั้งสอง branch

## วิธี build / ปล่อย
```bash
cd "/Volumes/WD BLUE 2 T/Projects/byd-maps-battery-overlay"
./gradlew assembleDebug          # สร้าง debug APK (signed ด้วย beta-debug.keystore) + copy ไป root อัตโนมัติ
# ตรวจ APK
ls -lh BYD-Maps-Battery-Overlay-Beta.apk
# ตรวจ version ใน manifest (ถ้ามี aapt2/apkanalyzer ในเครื่อง)
# ปล่อย: commit บน v2-vehicle-overlay -> merge เข้า beta -> push origin v2-vehicle-overlay beta
```

## ข้อจำกัด/หมายเหตุ
- ห้าม force push, ห้ามแตะ main/alpha, ห้ามเปลี่ยน versionCode
- ถ้า build ไม่ผ่านหรือ APK ไม่ตรง spec: หยุดและรายงาน ไม่ push
