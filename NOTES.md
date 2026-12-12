# NOTES — v2.0.3-beta (handoff)

## สถานะล่าสุด (2026-12-12) — RELEASED
- **Branch:** `v2-vehicle-overlay` และ `beta` (merge ปกติ ไม่ force)
- **Version:** `versionCode 20` / `versionName 2.0.3-beta` (channel: beta)
- **ตรวจสอบ:** `testDebugUnitTest` + `assembleDebug` ผ่าน, เซ็นด้วย `beta-debug.keystore` (SHA-256 `6820f423…a8372`)

## สิ่งที่แก้ไขใน v2.0.3-beta
1. `OverlayService.kt`:
   - แก้ `applyUserFieldPreferences()` ไม่ให้ใส่ `FLAG_NOT_TOUCHABLE` กลับเข้าไปในโหมด stock bar
   - แยกคีย์พิกัด `stock_overlay_x` / `stock_overlay_y` ออกจากการ์ดลอย, แปลงพิกัดจาก `CENTER_HORIZONTAL` เป็น `START` ตอนเริ่มลากเพื่อไม่ให้แถบกระโดด, แก้ `clampOverlayToScreenBounds()` และ `resetPosition()`
   - ล้าง `OverlayAccessibilityService.foregroundListener = null` ใน `onDestroy()`
2. `OverlayAccessibilityService.kt`:
   - ข้าม `com.android.systemui`, `android` และ package ของแอปเองใน `onAccessibilityEvent()` เพื่อไม่ให้ overlay ซ่อนเองขณะอยู่หน้า HOME
3. `app/build.gradle` & `version.json`:
   - bump เป็น `versionCode 20` / `versionName 2.0.3-beta`

## วิธี build บน macOS (ปฏิทิน พ.ศ.)
```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
cd "/Volumes/WD BLUE 2 T/Projects/byd-maps-battery-overlay"
./gradlew testDebugUnitTest assembleDebug --offline --no-daemon -Duser.language=en -Duser.region=US
```

## ข้อจำกัด/หมายเหตุ
- ห้าม force push, ห้ามแตะ main/alpha
- หาก Java ใช้ locale พ.ศ. (ปี 2569) `mergeDebugJavaResource` จะติด `MsDosDateTimeUtils.packDate` ให้ใส่ `-Duser.language=en -Duser.region=US`
