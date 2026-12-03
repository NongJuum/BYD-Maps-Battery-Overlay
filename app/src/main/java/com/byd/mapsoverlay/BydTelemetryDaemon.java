package com.byd.mapsoverlay;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.SystemClock;
import android.hardware.bydauto.ac.AbsBYDAutoAcListener;
import android.hardware.bydauto.adas.AbsBYDAutoADASListener;
import android.hardware.bydauto.radar.AbsBYDAutoRadarListener;
import android.hardware.bydauto.statistic.AbsBYDAutoStatisticListener;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs through app_process as ADB shell (UID 2000) for native DiLink 3 telemetry.
 * Publishes read-only BYD telemetry and fast ADAS/Light/Cluster BSD events over loopback HTTP.
 */
public final class BydTelemetryDaemon {
    private static final String TAG = "BydTelemetryDaemon";
    private static final int PORT = 19890;
    private static volatile JSONObject snapshot = unavailable("Starting");

    private static volatile double callbackSoc = -1.0;
    private static volatile long callbackSocTs = 0L;
    private static volatile int callbackRangeKm = -1;
    private static volatile long callbackRangeTs = 0L;
    private static volatile float callbackRemainKwh = -1.0f;
    private static volatile long callbackRemainTs = 0L;

    // Fast ADAS / Turn Light / Cluster Buzzle states
    private static volatile int fastBsdState = 0;
    private static volatile int fastBsdHalState = -1; // 0x41800018 ADAS_BSD_STATE_HAL (diagnostic only)
    private static volatile int fastLcaLeft = 0;      // 0x41800010 ADAS_LCA_WARN_LEFT
    private static volatile int fastLcaRight = 0;     // 0x41800012 ADAS_LCA_WARN_RIGHT
    private static volatile int fastDowWarnLeft = 0;  // 0x41800020 ADAS_DOW_WARN_LEFT
    private static volatile int fastDowWarnRight = 0; // 0x41800022 ADAS_DOW_WARN_RIGHT
    private static volatile int fastRctaLeft = 0;
    private static volatile int fastRctaRight = 0;
    private static volatile int fastRadarSoundLr = 0; // AUDIO_RADAR_SOUND_LR_STATE
    private static volatile int fastRadarSoundRr = 0; // AUDIO_RADAR_SOUND_RR_STATE
    private static volatile int fastLeftMirrorStatus = 0;
    private static volatile int fastRightMirrorStatus = 0;
    private static volatile boolean fastLeftTurn = false;
    private static volatile boolean fastRightTurn = false;
    private static volatile boolean fastLeftDanger = false;
    private static volatile boolean fastRightDanger = false;
    private static volatile int fastTurnFlashState = 0;
    private static volatile int fastTurnLightState = 0;
    private static volatile int fastHeadLightState = 0;
    private static volatile int fastAutoLightState = 0;
    private static volatile int fastDoubleFlashState = 0;
    private static volatile int fastClusterBuzzleState = 0;
    private static volatile int fastClusterDashboardAlarm = 0;
    private static volatile int fastClusterSoundFreq = 0;
    private static volatile int fastClusterSoundType = 0;
    private static volatile boolean fastBsdAlertActive = false;

    private static volatile Object registeredStatisticDevice;
    private static volatile Object registeredAdasDevice;
    private static volatile Object registeredAcDevice;
    private static volatile int callbackAcSetpointTemp = -1;
    private static volatile long callbackAcSetpointTs = 0L;
    private static volatile int callbackAcCabinTemp = -1;
    private static volatile long callbackAcCabinTs = 0L;
    private static volatile long lastClientHeartbeatMs = 0L;
    private static volatile long lastAutostartAttemptMs = 0L;
    private static volatile long lastBindingCheckMs = 0L;
    private static final java.util.concurrent.atomic.AtomicBoolean wakeRecoveryBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile int callbackBsdState = 0;
    private static volatile long callbackBsdTimestampMs = 0L;

    // Fast 200ms 12V Start-Dip & 9-Zone Radar states
    private static volatile double fastAux12v = -1.0;
    private static volatile double fastAux12vMinDip = -1.0;
    private static volatile double preStartMin12v = -1.0;
    private static volatile boolean wasDcDcActive = false;
    private static volatile long dcDcOffSinceMs = 0L;
    private static volatile boolean seededDipFromLog = false;
    private static volatile JSONObject fastRadarSnapshot = new JSONObject();
    private static final int[] cbRadarDist = new int[16];
    private static final int[] cbRadarProbe = new int[16];

    private static final AbsBYDAutoRadarListener RADAR_LISTENER =
            new AbsBYDAutoRadarListener() {
        @Override public void onRadarObstacleDistanceChanged(int area, int value) {
            if (area >= 0 && area < cbRadarDist.length && value > 0 && value < 255) {
                cbRadarDist[area] = value;
            }
        }
        @Override public void onRadarProbeStateChanged(int area, int state) {
            if (area >= 0 && area < cbRadarProbe.length && state >= 0) {
                cbRadarProbe[area] = state;
            }
        }
    };

    private static final AbsBYDAutoAcListener AC_LISTENER =
            new AbsBYDAutoAcListener() {
        @Override public void onTemperatureChanged(int area, int temp) {
            if (temp >= 14 && temp <= 40) {
                if (area == 1 || area == 2) {
                    callbackAcSetpointTemp = temp;
                    callbackAcSetpointTs = SystemClock.elapsedRealtime();
                } else if (area == 3) {
                    callbackAcCabinTemp = temp;
                    callbackAcCabinTs = SystemClock.elapsedRealtime();
                }
            }
        }
    };

    private static final AbsBYDAutoADASListener ADAS_LISTENER =
            new AbsBYDAutoADASListener() {
        @Override public void onBSDStateChanged(int state) {
            callbackBsdState = state;
            if (state >= 2) {
                callbackBsdTimestampMs = SystemClock.elapsedRealtime();
            }
            try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                w.write(System.currentTimeMillis() + " CALLBACK.onBSDStateChanged -> " + state + "\n");
            } catch (Throwable ignored) {}
        }
    };

    private static final Pattern BMS_LOG_PATTERN = Pattern.compile(
            "SOC=([0-9.]+)%\\s+12V=([0-9.]+)V\\s+Temp=([0-9.]+)/([0-9.]+)/([0-9.]+).*?CellV=([0-9.]+)/([0-9.]+)V"
    );
    private static final Pattern CAM_12V_PATTERN = Pattern.compile(
            "Battery updated:\\s*([0-9.]+)V"
    );

    private static final AbsBYDAutoStatisticListener STATISTIC_LISTENER =
            new AbsBYDAutoStatisticListener() {
        @Override public void onElecPercentageChanged(double percentage) {
            if (percentage >= 0.0 && percentage <= 100.0) {
                callbackSoc = percentage;
                callbackSocTs = SystemClock.elapsedRealtime();
            }
        }
        @Override public void onElecDrivingRangeChanged(int rangeKm) {
            if (rangeKm >= 0 && rangeKm <= 1500) {
                callbackRangeKm = rangeKm;
                callbackRangeTs = SystemClock.elapsedRealtime();
            }
        }
        @Override public void onEVRemainingBatteryPowerChanged(float remainingKwh) {
            acceptRemainingEnergy(remainingKwh);
        }
        public void onRemainingBatteryPowerChanged(float remainingKwh) {
            acceptRemainingEnergy(remainingKwh);
        }
        public void onRemainingBatteryPowerChanged(double remainingKwh) {
            acceptRemainingEnergy((float) remainingKwh);
        }
        private void acceptRemainingEnergy(float remainingKwh) {
            if (remainingKwh >= 0.0f && remainingKwh <= 200.0f) {
                callbackRemainKwh = remainingKwh;
                callbackRemainTs = SystemClock.elapsedRealtime();
            }
        }
    };

    private BydTelemetryDaemon() {}

    private static volatile long lastDaemonCpuTotal = 0L;
    private static volatile long lastDaemonCpuIdle = 0L;
    private static volatile ServerSocket activeServerSocket;
    private static volatile String startupClasspath;
    private static volatile String startupTargetPkg = "com.byd.mapsoverlay.beta";
    private static final java.util.concurrent.atomic.AtomicBoolean reloadInProgress = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile long lastApkCheckMs = 0L;

    public static void main(String[] args) {
        log("Starting; uid=" + android.os.Process.myUid());
        try {
            String targetPkg = (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty())
                    ? args[0] : "com.byd.mapsoverlay.beta";
            startupTargetPkg = targetPkg;
            startupClasspath = System.getProperty("java.class.path");
            Context context = createBydContext(targetPkg);
            if (context == null) throw new IllegalStateException("Could not create BYD package context");

            Thread fastWatcher = new Thread(() -> fastRadarAnd12vLoop(context), "BydFastRadar12vWatcher");
            fastWatcher.setDaemon(true);
            fastWatcher.start();

            Thread lightWatcher = new Thread(() -> lightPollLoop(context), "BydLightWatcher");
            lightWatcher.setDaemon(true);
            lightWatcher.start();

            Thread poller = new Thread(() -> pollLoop(context, targetPkg), "BydTelemetryPoller");
            poller.setDaemon(true);
            poller.start();

            serveLoop();
        } catch (Throwable t) {
            log("FATAL: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static Context createBydContext(String pkgName) throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = null;

        try {
            thread = at.getMethod("currentActivityThread").invoke(null);
        } catch (Throwable ignored) {}

        if (thread == null) {
            final Object[] result = new Object[1];
            Thread bootstrap = new Thread(() -> {
                try {
                    result[0] = at.getMethod("systemMain").invoke(null);
                } catch (Throwable t) {
                    log("ActivityThread.systemMain failed: " + t);
                }
            }, "BydActivityThreadBootstrap");
            bootstrap.setDaemon(true);
            bootstrap.start();
            bootstrap.join(10_000L);
            if (bootstrap.isAlive()) {
                bootstrap.interrupt();
                log("ActivityThread.systemMain timed out");
            } else {
                thread = result[0];
            }
        }

        if (thread == null) {
            try {
                try { android.os.Looper.prepareMainLooper(); } catch (Throwable ignored) {}
                java.lang.reflect.Constructor<?> ctor = at.getDeclaredConstructor();
                ctor.setAccessible(true);
                thread = ctor.newInstance();
                try {
                    java.lang.reflect.Field current = at.getDeclaredField("sCurrentActivityThread");
                    current.setAccessible(true);
                    current.set(null, thread);
                } catch (Throwable ignored) {}
            } catch (Throwable t) {
                log("Manual ActivityThread fallback failed: " + t);
            }
        }

        if (thread == null) throw new IllegalStateException("ActivityThread unavailable");
        Context system = (Context) at.getMethod("getSystemContext").invoke(thread);
        if (system == null) throw new IllegalStateException("system context is null");

        Context app;
        try {
            app = system.createPackageContext(
                    pkgName,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable t) {
            try {
                app = system.createPackageContext(
                        "com.byd.mapsoverlay.beta",
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable t2) {
                app = system.createPackageContext(
                        "com.byd.mapsoverlay",
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            }
        }
        return new PermissionBypassContext(app);
    }

    private static final class PermissionBypassContext extends ContextWrapper {
        PermissionBypassContext(Context base) { super(base); }
        @Override public void enforceCallingOrSelfPermission(String permission, String message) {}
        @Override public void enforcePermission(String permission, int pid, int uid, String message) {}
        @Override public void enforceCallingPermission(String permission, String message) {}
        @Override public int checkCallingOrSelfPermission(String permission) { return android.content.pm.PackageManager.PERMISSION_GRANTED; }
        @Override public int checkPermission(String permission, int pid, int uid) { return android.content.pm.PackageManager.PERMISSION_GRANTED; }
        @Override public int checkSelfPermission(String permission) { return android.content.pm.PackageManager.PERMISSION_GRANTED; }
        @Override public Context getApplicationContext() {
            Context app = super.getApplicationContext();
            return app != null ? app : this;
        }
    }

    /**
     * Lightweight watcher for Turn Signals, Hazard, Headlight, and AUTO light state.
     * Caches reflection Method handles and only updates snapshot on state change.
     */
    private static void lightPollLoop(Context context) {
        Object light = null;
        Method mTurnFlash = null, mTurnLight = null, mDoubleFlash = null, mLightStatus = null, mLightAuto = null;
        int prevSig = Integer.MIN_VALUE;
        while (!Thread.currentThread().isInterrupted()) {
            long sleepMs = 450L;
            try {
                android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) {
                    sleepMs = 2500L;
                } else {
                    if (light == null) {
                        light = getDevice("android.hardware.bydauto.light.BYDAutoLightDevice", context);
                        if (light != null) {
                            Class<?> c = light.getClass();
                            try { mTurnFlash = c.getMethod("getTurnLightFlashState"); } catch (Throwable ignored) {}
                            try { mTurnLight = c.getMethod("getTurnLightState"); } catch (Throwable ignored) {}
                            try { mDoubleFlash = c.getMethod("getDoubleFlashLightState"); } catch (Throwable ignored) {}
                            try { mLightStatus = c.getMethod("getLightStatus", int.class); } catch (Throwable ignored) {}
                            try { mLightAuto = c.getMethod("getLightAutoStatus"); } catch (Throwable ignored) {}
                        }
                    }
                    if (light != null) {
                        if (mTurnFlash != null) {
                            Object v = mTurnFlash.invoke(light);
                            if (v instanceof Number) fastTurnFlashState = ((Number) v).intValue();
                        }
                        if (mTurnLight != null) {
                            Object v = mTurnLight.invoke(light);
                            if (v instanceof Number) fastTurnLightState = ((Number) v).intValue();
                        }
                        if (mDoubleFlash != null) {
                            Object v = mDoubleFlash.invoke(light);
                            if (v instanceof Number) fastDoubleFlashState = ((Number) v).intValue();
                        }
                        int sideSt = 0, lowSt = 0, highSt = 0, leftSig = 0, rightSig = 0;
                        if (mLightStatus != null) {
                            Object s1 = mLightStatus.invoke(light, 1); if (s1 instanceof Number) sideSt = ((Number) s1).intValue();
                            Object s2 = mLightStatus.invoke(light, 2); if (s2 instanceof Number) lowSt = ((Number) s2).intValue();
                            Object s3 = mLightStatus.invoke(light, 3); if (s3 instanceof Number) highSt = ((Number) s3).intValue();
                            Object s4 = mLightStatus.invoke(light, 4); if (s4 instanceof Number) leftSig = ((Number) s4).intValue();
                            Object s5 = mLightStatus.invoke(light, 5); if (s5 instanceof Number) rightSig = ((Number) s5).intValue();
                        }
                        fastHeadLightState = (highSt == 1) ? 3 : ((lowSt == 1) ? 2 : ((sideSt == 1) ? 1 : 0));

                        if (mLightAuto != null) {
                            Object av = mLightAuto.invoke(light);
                            int autoSt = (av instanceof Number) ? ((Number) av).intValue() : 0;
                            fastAutoLightState = (autoSt == 1 || autoSt == 2) ? autoSt : 0;
                        }

                        boolean hazard = (fastDoubleFlashState == 1) || (fastTurnFlashState >= 6);
                        fastLeftTurn = hazard || (leftSig == 1)
                                || fastTurnFlashState == 2 || fastTurnFlashState == 3
                                || fastTurnLightState == 2 || fastTurnLightState == 3;
                        fastRightTurn = hazard || (rightSig == 1)
                                || fastTurnFlashState == 4 || fastTurnFlashState == 5
                                || fastTurnLightState == 4 || fastTurnLightState == 5;

                        if (fastLeftTurn || fastRightTurn || fastTurnLightState > 1 || fastTurnFlashState > 1) {
                            sleepMs = 220L;
                        }

                        int sig = (fastTurnFlashState << 20) ^ (fastTurnLightState << 16)
                                ^ (fastDoubleFlashState << 12) ^ (fastHeadLightState << 8)
                                ^ (fastAutoLightState << 4) ^ (fastLeftTurn ? 2 : 0) ^ (fastRightTurn ? 1 : 0);
                        if (sig != prevSig) {
                            prevSig = sig;
                            JSONObject cur = snapshot;
                            if (cur != null && !"UNAVAILABLE".equals(cur.optString("status"))) {
                                synchronized (BydTelemetryDaemon.class) {
                                    cur.put("turnFlashState", fastTurnFlashState);
                                    cur.put("turnLightState", fastTurnLightState);
                                    cur.put("doubleFlashState", fastDoubleFlashState);
                                    cur.put("leftTurn", fastLeftTurn);
                                    cur.put("rightTurn", fastRightTurn);
                                    cur.put("isLeftTurn", fastLeftTurn);
                                    cur.put("isRightTurn", fastRightTurn);
                                    cur.put("headLightState", fastHeadLightState);
                                    cur.put("autoLightState", fastAutoLightState);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Fast 250ms watcher for ADAS BSD/LCA/DOW/RCTA, Radar Sound States, Turn Signals, and Cluster Alarms.
     * Runs as UID 2000 so BYD hardware permissions are never blocked.
     */
    private static void safetyPollLoop(Context context) {
        Object adas = null;
        Object light = null;
        Object instrument = null;
        Object settingDev = null;
        Object audioDev = null;
        java.util.Map<String, Integer> adasFeatureIds = null;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                if (adas == null) {
                    adas = getDevice("android.hardware.bydauto.adas.BYDAutoADASDevice", context);
                    if (adas != null) registerAdasListener(adas);
                }
                if (light == null) light = getDevice("android.hardware.bydauto.light.BYDAutoLightDevice", context);
                if (instrument == null) instrument = getDevice("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice", context);
                if (settingDev == null) settingDev = getDevice("android.hardware.bydauto.setting.BYDAutoSettingDevice", context);
                if (audioDev == null) audioDev = getDevice("android.hardware.bydauto.audio.BYDAutoAudioDevice", context);
                if (adasFeatureIds == null) adasFeatureIds = discoverSafetyFeatureIds();

                Integer bsd = integer(adas, "getBSDState");
                long sinceCb = SystemClock.elapsedRealtime() - callbackBsdTimestampMs;
                if (callbackBsdState >= 2 && sinceCb < 1500) {
                    fastBsdState = callbackBsdState;
                } else if (bsd != null) {
                    fastBsdState = bsd;
                }
                Integer bsdHal = getFeature(adas, 0x41800018);
                if (bsdHal != null) fastBsdHalState = bsdHal;

                Integer turnFlash = integer(light, "getTurnLightFlashState");
                if (turnFlash != null) fastTurnFlashState = turnFlash;

                Integer turnLight = integer(light, "getTurnLightState");
                if (turnLight != null) fastTurnLightState = turnLight;
                Integer headLight = integer(light, "getHeadLightState");
                if (headLight != null) fastHeadLightState = headLight;
                Integer autoLight = integer(light, "getAutoLightState");
                if (autoLight != null) fastAutoLightState = autoLight;

                Integer doubleFlash = integer(light, "getDoubleFlashLightState");
                if (doubleFlash != null) fastDoubleFlashState = doubleFlash;

                Integer buzzle = integer(instrument, "getAlarmBuzzleState");
                if (buzzle != null) fastClusterBuzzleState = buzzle;

                Integer dashAlarm = integer(instrument, "getDashboardAlarmState");
                if (dashAlarm != null) fastClusterDashboardAlarm = dashAlarm;

                Integer soundFreq = integer(instrument, "getSoundFreq");
                if (soundFreq != null) fastClusterSoundFreq = soundFreq;

                Integer soundType = integer(instrument, "getSoundType");
                if (soundType != null) fastClusterSoundType = soundType;

                // Directional BSD / LCA (0x41800010 Left, 0x41800012 Right)
                Integer lcaL = getFeatureValid(adas, resolveFid(adasFeatureIds, "ADAS_LCA_WARN_LEFT", 0x41800010));
                if (lcaL != null) fastLcaLeft = lcaL;
                Integer lcaR = getFeatureValid(adas, resolveFid(adasFeatureIds, "ADAS_LCA_WARN_RIGHT", 0x41800012));
                if (lcaR != null) fastLcaRight = lcaR;

                // Directional DOW (0x41800020 Left, 0x41800022 Right)
                Integer dowLeft = getFeatureValid(adas, resolveFid(adasFeatureIds, "ADAS_DOW_WARN_LEFT", 0x41800020));
                if (dowLeft != null) fastDowWarnLeft = dowLeft;
                Integer dowRight = getFeatureValid(adas, resolveFid(adasFeatureIds, "ADAS_DOW_WARN_RIGHT", 0x41800022));
                if (dowRight != null) fastDowWarnRight = dowRight;

                // Directional RCTA (Rear Cross Traffic Alert - same rear corner radar)
                int rctaLId = resolveFid(adasFeatureIds, "ADAS_RCTA_WARN_LEFT", 0x41800030);
                Integer rctaL = getFeatureValid(adas, rctaLId);
                if (rctaL != null) fastRctaLeft = rctaL;
                int rctaRId = resolveFid(adasFeatureIds, "ADAS_RCTA_WARN_RIGHT", 0x41800032);
                Integer rctaR = getFeatureValid(adas, rctaRId);
                if (rctaR != null) fastRctaRight = rctaR;

                // Rear corner radar sound state (AUDIO_RADAR_SOUND_LR_STATE / RR_STATE)
                int radLrId = resolveFid(adasFeatureIds, "AUDIO_RADAR_SOUND_LR_STATE", 0);
                if (radLrId != 0) {
                    Integer rLr = getFeatureValid(audioDev, radLrId);
                    if (rLr != null) fastRadarSoundLr = rLr;
                }
                int radRrId = resolveFid(adasFeatureIds, "AUDIO_RADAR_SOUND_RR_STATE", 0);
                if (radRrId != 0) {
                    Integer rRr = getFeatureValid(audioDev, radRrId);
                    if (rRr != null) fastRadarSoundRr = rRr;
                }

                // 0x49400014: SETTING_LEFT_OUT_MIRROR_SYSTEM_WORKING_STATUS
                // 0x41C00018: SETTING_RIGHT_OUT_MIRROR_SYSTEM_WORKING_STATUS
                Integer mirrorLeft = getFeatureValid(settingDev, 0x49400014);
                if (mirrorLeft != null) fastLeftMirrorStatus = mirrorLeft;

                Integer mirrorRight = getFeatureValid(settingDev, 0x41C00018);
                if (mirrorRight != null) fastRightMirrorStatus = mirrorRight;

                // Turn signal directions: 2, 3 = Left; 4, 5 = Right
                fastLeftTurn = (fastTurnFlashState == 2 || fastTurnFlashState == 3 || fastTurnLightState == 2 || fastTurnLightState == 3);
                fastRightTurn = (fastTurnFlashState == 4 || fastTurnFlashState == 5 || fastTurnLightState == 4 || fastTurnLightState == 5);

                // Danger on respective sides:
                // - fastBsdState: 2=Left, 3=Right, 4=Both (or >=2 when turn signal on that side is active)
                // - fastLcaLeft / fastLcaRight > 0 (0x41800010 / 0x41800012)
                // - fastDowWarnLeft / fastDowWarnRight > 0 (0x41800020 / 0x41800022)
                // - fastRctaLeft / fastRctaRight > 0
                boolean bsdLeft = (fastBsdState == 2 || fastBsdState == 4 || (fastBsdState >= 2 && fastLeftTurn));
                boolean bsdRight = (fastBsdState == 3 || fastBsdState == 4 || (fastBsdState >= 2 && fastRightTurn));

                fastLeftDanger = bsdLeft || (fastLcaLeft > 0) || (fastDowWarnLeft > 0) || (fastRctaLeft > 0);
                fastRightDanger = bsdRight || (fastLcaRight > 0) || (fastDowWarnRight > 0) || (fastRctaRight > 0);

                // Strict Match Gate: Left signal with Left danger, or Right signal with Right danger
                fastBsdAlertActive = (fastLeftTurn && fastLeftDanger) || (fastRightTurn && fastRightDanger);

                recordBsmEvent();

                JSONObject cur = snapshot;
                if (cur != null) {
                    synchronized (BydTelemetryDaemon.class) {
                        cur.put("bsdState", fastBsdState);
                        cur.put("lcaLeft", fastLcaLeft);
                        cur.put("lcaRight", fastLcaRight);
                        cur.put("rctaLeft", fastRctaLeft);
                        cur.put("rctaRight", fastRctaRight);
                        cur.put("turnFlashState", fastTurnFlashState);
                        cur.put("turnLightState", fastTurnLightState);
                        cur.put("doubleFlashState", fastDoubleFlashState);
                        cur.put("clusterBuzzleState", fastClusterBuzzleState);
                        cur.put("clusterDashboardAlarm", fastClusterDashboardAlarm);
                        cur.put("clusterSoundFreq", fastClusterSoundFreq);
                        cur.put("clusterSoundType", fastClusterSoundType);
                        cur.put("dowWarnLeft", fastDowWarnLeft);
                        cur.put("dowWarnRight", fastDowWarnRight);
                        cur.put("leftMirrorStatus", fastLeftMirrorStatus);
                        cur.put("rightMirrorStatus", fastRightMirrorStatus);
                        cur.put("isLeftTurn", fastLeftTurn);
                        cur.put("isRightTurn", fastRightTurn);
                        cur.put("isLeftDanger", fastLeftDanger);
                        cur.put("isRightDanger", fastRightDanger);
                        cur.put("bsdAlertActive", fastBsdAlertActive);
                    }
                }
            } catch (Throwable ignored) {}
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Double readFreshLog12v() {
        long now = System.currentTimeMillis();
        try {
            File camLog = new File("/data/local/tmp/cameradaemon.log");
            if (camLog.exists() && (now - camLog.lastModified() <= 75_000L)) {
                String tail = readTail(camLog.getAbsolutePath(), 2048);
                if (tail != null && !tail.isEmpty()) {
                    Matcher m = CAM_12V_PATTERN.matcher(tail);
                    double last = -1.0;
                    while (m.find()) {
                        last = Double.parseDouble(m.group(1));
                    }
                    if (last > 5.0 && last < 20.0) return last;
                }
            }
        } catch (Throwable ignored) {}
        try {
            File bmsLog = new File("/data/local/tmp/byddatacollector.log");
            if (bmsLog.exists() && (now - bmsLog.lastModified() <= 150_000L)) {
                String tail = readTail(bmsLog.getAbsolutePath(), 4096);
                if (tail != null && !tail.isEmpty()) {
                    Matcher m = BMS_LOG_PATTERN.matcher(tail);
                    double last = -1.0;
                    while (m.find()) {
                        last = Double.parseDouble(m.group(2));
                    }
                    if (last > 5.0 && last < 20.0) return last;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static synchronized void update12vDipStateMachine(double raw12v) {
        if (raw12v <= 5.0 || raw12v >= 20.0) return;
        double rounded = Math.round(raw12v * 10.0) / 10.0;
        fastAux12v = rounded;

        if (!seededDipFromLog) {
            seededDipFromLog = true;
            try {
                String tail = readTail("/data/local/tmp/byddatacollector.log", 131072);
                if (tail != null && !tail.isEmpty()) {
                    Matcher m = BMS_LOG_PATTERN.matcher(tail);
                    double lastLowBeforeDcDc = -1.0;
                    double runningMinLow = -1.0;
                    while (m.find()) {
                        double lv = Math.round(Double.parseDouble(m.group(2)) * 10.0) / 10.0;
                        if (lv > 5.0 && lv <= 13.05) {
                            if (runningMinLow <= 0.0 || lv < runningMinLow) runningMinLow = lv;
                            lastLowBeforeDcDc = runningMinLow;
                        } else if (lv >= 13.4) {
                            runningMinLow = -1.0;
                        }
                    }
                    if (lastLowBeforeDcDc > 5.0 && lastLowBeforeDcDc <= 13.05) {
                        preStartMin12v = lastLowBeforeDcDc;
                        fastAux12vMinDip = lastLowBeforeDcDc;
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (rounded <= 13.05) {
            if (wasDcDcActive) {
                if (fastAux12vMinDip > 0.0 && rounded < fastAux12vMinDip) {
                    fastAux12vMinDip = rounded;
                }
                long now = SystemClock.elapsedRealtime();
                if (dcDcOffSinceMs == 0L) {
                    dcDcOffSinceMs = now;
                } else if (now - dcDcOffSinceMs >= 8_000L) {
                    wasDcDcActive = false;
                    preStartMin12v = rounded;
                    fastAux12vMinDip = rounded;
                }
            } else {
                if (preStartMin12v <= 0.0 || rounded < preStartMin12v) {
                    preStartMin12v = rounded;
                }
                fastAux12vMinDip = preStartMin12v;
            }
        } else if (rounded >= 13.4) {
            dcDcOffSinceMs = 0L;
            if (!wasDcDcActive) {
                wasDcDcActive = true;
                if (preStartMin12v > 0.0 && preStartMin12v <= 13.05) {
                    fastAux12vMinDip = preStartMin12v;
                }
            }
        }
    }

    private static int minValidDist(Integer... vals) {
        int best = 0;
        for (Integer v : vals) {
            if (v != null && v > 0 && v < 255) {
                if (best == 0 || v < best) best = v;
            }
        }
        return best;
    }

    private static int maxValidProbe(Integer... vals) {
        int best = 0;
        for (Integer v : vals) {
            if (v != null && v > 0 && v < 20) {
                if (v > best) best = v;
            }
        }
        return best;
    }

    private static int reflectIntConstant(Class<?> cls, String name, int fallback) {
        if (cls == null) return fallback;
        try {
            return cls.getField(name).getInt(null);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static int[] intArrayNoArg(Object target, String methodName) {
        if (target == null) return null;
        try {
            Object v = target.getClass().getMethod(methodName).invoke(target);
            return (v instanceof int[]) ? (int[]) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void registerRadarListener(Object radarDev) {
        if (radarDev == null) return;
        try {
            for (Method m : radarDev.getClass().getMethods()) {
                if (m.getName().equals("registerListener") && m.getParameterTypes().length == 1) {
                    m.invoke(radarDev, RADAR_LISTENER);
                    log("Registered AbsBYDAutoRadarListener");
                    return;
                }
            }
        } catch (Throwable t) {
            log("registerRadarListener warn: " + t.getMessage());
        }
    }

    /**
     * READ-ONLY fast watcher (v7). NEVER writes anything to the car.
     * Adaptive polling to keep Binder/HAL load and 12V drain minimal:
     *   P (parked)              -> 1500ms, 12V + gear/speed only, radar NOT polled
     *   D/S/N driving > 15km/h  -> 1000ms, radar NOT polled
     *   R, or D <= 15 km/h      -> 250ms, radar polled with 2 bulk IPC calls
     */
    private static void fastRadarAnd12vLoop(Context context) {
        Object ota = null;
        Object radarDev = null;
        Object speedDev = null;
        Object gearbox = null;
        int stateRed = 4;
        int stateYellow = 3;
        long sleepMs = 1500L;

        while (!Thread.currentThread().isInterrupted()) {
            try {
                android.os.PowerManager pmSleep = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pmSleep != null && !pmSleep.isInteractive()) {
                    try { Thread.sleep(5000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    continue;
                }
                if (ota == null) ota = getDevice("android.hardware.bydauto.ota.BYDAutoOtaDevice", context);
                if (radarDev == null) {
                    radarDev = getDevice("android.hardware.bydauto.radar.BYDAutoRadarDevice", context);
                    if (radarDev != null) {
                        registerRadarListener(radarDev);
                        stateRed = reflectIntConstant(radarDev.getClass(), "RADAR_PROBE_STATE_RED", 4);
                        stateYellow = reflectIntConstant(radarDev.getClass(), "RADAR_PROBE_STATE_YELLOW", 3);
                    }
                }
                if (speedDev == null) speedDev = getDevice("android.hardware.bydauto.speed.BYDAutoSpeedDevice", context);
                if (gearbox == null) gearbox = getDevice("android.hardware.bydauto.gearbox.BYDAutoGearboxDevice", context);

                Double spd = number(speedDev, "getCurrentSpeed");
                Integer gear = integer(gearbox, "getGearboxAutoModeType");
                if (gear == null) gear = integer(gearbox, "getCurrentGear");
                double curSpd = (spd != null && spd >= 0 && spd <= 300) ? spd : 0.0;

                boolean parked = (gear != null && gear == 1);
                boolean reversing = (gear != null && gear == 2);
                boolean forward = (gear != null && (gear == 4 || gear == 5));
                boolean radarActive = reversing || (forward && curSpd <= 15.0);
                sleepMs = radarActive ? 250L : (parked ? 1500L : 1000L);

                // 1. Live 12V (never the frozen ota.getBatteryVoltage())
                Double otaPwrV = number(ota, "getBatteryPowerVoltage");
                Double log12v = readFreshLog12v();
                Double live12v = null;
                if (otaPwrV != null && otaPwrV > 5.0 && otaPwrV < 20.0 && (log12v == null || Math.abs(otaPwrV - log12v) <= 0.4)) {
                    live12v = otaPwrV;
                } else if (log12v != null) {
                    live12v = log12v;
                } else if (otaPwrV != null && otaPwrV > 5.0 && otaPwrV < 20.0) {
                    live12v = otaPwrV;
                }
                if (live12v != null) update12vDipStateMachine(live12v);

                // 2. Radar: only while reversing or creeping forward; 2 bulk reads + listener cache
                if (radarDev != null && radarActive) {
                    int[] allDist = intArrayNoArg(radarDev, "getAllRadarDistance");
                    int[] allProbe = intArrayNoArg(radarDev, "getAllRadarProbeStates");
                    int flCm = minValidDist(cbRadarDist[1], cbRadarDist[7], arrAt(allDist, 0), arrAt(allDist, 6));
                    int frCm = minValidDist(cbRadarDist[2], cbRadarDist[8], arrAt(allDist, 1), arrAt(allDist, 7));
                    int rlCm = minValidDist(cbRadarDist[3], cbRadarDist[5], cbRadarDist[9],
                            arrAt(allDist, 2), arrAt(allDist, 4), arrAt(allDist, 8));
                    int rrCm = minValidDist(cbRadarDist[4], cbRadarDist[6], cbRadarDist[9],
                            arrAt(allDist, 3), arrAt(allDist, 5), arrAt(allDist, 8));
                    int pFl = maxValidProbe(cbRadarProbe[1], cbRadarProbe[7], arrAt(allProbe, 0), arrAt(allProbe, 6));
                    int pFr = maxValidProbe(cbRadarProbe[2], cbRadarProbe[8], arrAt(allProbe, 1), arrAt(allProbe, 7));
                    int pRl = maxValidProbe(cbRadarProbe[3], cbRadarProbe[5], arrAt(allProbe, 2), arrAt(allProbe, 4), arrAt(allProbe, 8));
                    int pRr = maxValidProbe(cbRadarProbe[4], cbRadarProbe[6], arrAt(allProbe, 3), arrAt(allProbe, 5), arrAt(allProbe, 8));

                    boolean flRed = (flCm >= 1 && flCm <= 35) || (pFl >= stateRed);
                    boolean frRed = (frCm >= 1 && frCm <= 35) || (pFr >= stateRed);
                    boolean rlRed = (rlCm >= 1 && rlCm <= 35) || (pRl >= stateRed);
                    boolean rrRed = (rrCm >= 1 && rrCm <= 35) || (pRr >= stateRed);
                    if (flRed && (flCm <= 0 || flCm >= 150)) flCm = 28;
                    else if (pFl == stateYellow && (flCm <= 0 || flCm >= 150)) flCm = 45;
                    if (frRed && (frCm <= 0 || frCm >= 150)) frCm = 28;
                    else if (pFr == stateYellow && (frCm <= 0 || frCm >= 150)) frCm = 45;
                    if (rlRed && (rlCm <= 0 || rlCm >= 150)) rlCm = 28;
                    else if (pRl == stateYellow && (rlCm <= 0 || rlCm >= 150)) rlCm = 45;
                    if (rrRed && (rrCm <= 0 || rrCm >= 150)) rrCm = 28;
                    else if (pRr == stateYellow && (rrCm <= 0 || rrCm >= 150)) rrCm = 45;

                    JSONObject rObj = new JSONObject();
                    if (flCm > 0) rObj.put("fl", flCm);
                    if (frCm > 0) rObj.put("fr", frCm);
                    if (rlCm > 0) rObj.put("rl", rlCm);
                    if (rrCm > 0) rObj.put("rr", rrCm);
                    rObj.put("flRed", flRed);
                    rObj.put("frRed", frRed);
                    rObj.put("rlRed", rlRed);
                    rObj.put("rrRed", rrRed);
                    rObj.put("pFl", pFl);
                    rObj.put("pFr", pFr);
                    rObj.put("pRl", pRl);
                    rObj.put("pRr", pRr);
                    fastRadarSnapshot = rObj;
                } else if (!radarActive) {
                    fastRadarSnapshot = new JSONObject();
                }

                JSONObject cur = snapshot;
                if (cur != null && !"UNAVAILABLE".equals(cur.optString("status"))) {
                    synchronized (BydTelemetryDaemon.class) {
                        cur.put("updatedAtMs", SystemClock.elapsedRealtime());
                        if (fastAux12v > 0.0) cur.put("aux12v", fastAux12v);
                        if (fastAux12vMinDip > 0.0 && fastAux12vMinDip < 13.4) cur.put("aux12vMinDip", fastAux12vMinDip);
                        if (fastRadarSnapshot != null && fastRadarSnapshot.length() > 0) cur.put("radar", fastRadarSnapshot);
                        else cur.remove("radar");
                        if (spd != null && spd >= 0 && spd <= 300) cur.put("speedKmh", spd.intValue());
                        if (gear != null) cur.put("gearCode", gear);
                    }
                }
            } catch (Throwable ignored) {}
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Integer arrAt(int[] arr, int idx) {
        return (arr != null && idx >= 0 && idx < arr.length) ? arr[idx] : null;
    }

    private static void pollLoop(Context context, String targetPkg) {
        Object statistic = null;
        Object power = null;
        Object instrument = null;
        Object ac = null;
        Object speedDev = null;
        Object gearbox = null;
        Object tyre = null;
        Object ota = null;
        Object sensor = null;
        Object chargingDev = null;
        Object radarDev = null;
        long lastLog = 0;

        while (!Thread.currentThread().isInterrupted()) {
            try {
                android.os.PowerManager pmSleep = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pmSleep != null && !pmSleep.isInteractive()) {
                    try { Thread.sleep(5000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    continue;
                }
                if (statistic == null) {
                    statistic = getDevice("android.hardware.bydauto.statistic.BYDAutoStatisticDevice", context);
                    if (statistic != null) registerStatisticListener(statistic);
                }
                if (power == null) power = getDevice("android.hardware.bydauto.power.BYDAutoPowerDevice", context);
                if (instrument == null) instrument = getDevice("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice", context);
                if (ac == null) {
                    ac = getDevice("android.hardware.bydauto.ac.BYDAutoAcDevice", context);
                    if (ac != null) registerAcListener(ac);
                }
                if (speedDev == null) speedDev = getDevice("android.hardware.bydauto.speed.BYDAutoSpeedDevice", context);
                if (gearbox == null) gearbox = getDevice("android.hardware.bydauto.gearbox.BYDAutoGearboxDevice", context);
                if (tyre == null) tyre = getDevice("android.hardware.bydauto.tyre.BYDAutoTyreDevice", context);
                if (ota == null) ota = getDevice("android.hardware.bydauto.ota.BYDAutoOtaDevice", context);
                if (sensor == null) sensor = getDevice("android.hardware.bydauto.sensor.BYDAutoSensorDevice", context);
                if (chargingDev == null) chargingDev = getDevice("android.hardware.bydauto.charging.BYDAutoChargingDevice", context);
                if (radarDev == null) radarDev = getDevice("android.hardware.bydauto.radar.BYDAutoRadarDevice", context);

                JSONObject data = new JSONObject();
                data.put("daemonVersion", 16);
                data.put("uid", android.os.Process.myUid());
                data.put("source", "BYD SDK + BMS Collector via app_process");
                data.put("updatedAtMs", SystemClock.elapsedRealtime());

                long pollNowMs = SystemClock.elapsedRealtime();
                Double polledSoc = number(statistic, "getElecPercentageValue");
                if (polledSoc != null && polledSoc > 100.0 && polledSoc <= 1000.0) polledSoc /= 10.0;
                boolean freshCbSoc = callbackSoc >= 0.0 && (pollNowMs - callbackSocTs <= 15_000L);
                Double soc = freshCbSoc ? callbackSoc : (polledSoc != null ? polledSoc : (callbackSoc >= 0.0 ? callbackSoc : null));

                Double statisticRemaining = number(statistic, "getStatisticRemainingBatteryPower");
                Double lastConsumption = number(statistic, "getLastElecConPHMValue");
                Double totalElecCon = number(statistic, "getTotalElecConValue");
                Double instantElecCon = number(statistic, "getInstantElecConValue");
                Double totalMileage = number(statistic, "getTotalMileageValue");
                Double waterTemp = number(statistic, "getWaterTemperature");

                Integer polledRange = integer(statistic, "getElecDrivingRangeValue");
                boolean freshCbRange = callbackRangeKm >= 0 && (pollNowMs - callbackRangeTs <= 15_000L);
                Integer range = freshCbRange ? callbackRangeKm : (polledRange != null ? polledRange : (callbackRangeKm >= 0 ? callbackRangeKm : null));

                Double polledRemain = numberAny(power, "getBatteryRemainPowerEV", "getRemainingBatteryPower", "getEVRemainingBatteryPower");
                boolean freshCbRemain = callbackRemainKwh >= 0.0f && (pollNowMs - callbackRemainTs <= 15_000L);
                Double remain = freshCbRemain ? (double) callbackRemainKwh : (polledRemain != null ? polledRemain : (callbackRemainKwh >= 0.0f ? (double) callbackRemainKwh : null));

                Double consumption = number(instrument, "getLast50KmPowerConsume");
                if (consumption == null || consumption <= 0.0) consumption = lastConsumption;

                // Parse BMS log (/data/local/tmp/byddatacollector.log) only when fresh (updated within 30s)
                double hvTempMax = -100.0;
                double hvTempMin = -100.0;
                double hvTempAvg = -100.0;
                double cellVoltMax = -1.0;
                double cellVoltMin = -1.0;
                double aux12v = -1.0;

                File bmsLogFile = new File("/data/local/tmp/byddatacollector.log");
                boolean isBmsLogFresh = bmsLogFile.exists()
                        && (System.currentTimeMillis() - bmsLogFile.lastModified() <= 180_000L);
                if (isBmsLogFresh) {
                    String tailLog = readTail(bmsLogFile.getAbsolutePath(), 4096);
                    if (tailLog != null && !tailLog.isEmpty()) {
                        Matcher m = BMS_LOG_PATTERN.matcher(tailLog);
                        while (m.find()) {
                            try {
                                double logSoc = Double.parseDouble(m.group(1));
                                if ((soc == null || soc <= 0.0) && logSoc >= 0.0 && logSoc <= 100.0) {
                                    soc = logSoc;
                                }
                                aux12v = Double.parseDouble(m.group(2));
                                hvTempMax = Double.parseDouble(m.group(3));
                                hvTempMin = Double.parseDouble(m.group(4));
                                hvTempAvg = Double.parseDouble(m.group(5));
                                cellVoltMax = Double.parseDouble(m.group(6));
                                cellVoltMin = Double.parseDouble(m.group(7));
                            } catch (Throwable ignored) {}
                        }
                    }
                }

                // Live 12V priority: fresh collector/camera log or live getBatteryPowerVoltage; ota.getBatteryVoltage() is last-resort boot snapshot
                Double fresh12v = readFreshLog12v();
                Double otaPwr12v = number(ota, "getBatteryPowerVoltage");
                Double otaBoot12v = number(ota, "getBatteryVoltage");
                if (fresh12v != null) {
                    aux12v = fresh12v;
                } else if (otaPwr12v != null && otaPwr12v > 5.0 && otaPwr12v < 20.0) {
                    aux12v = otaPwr12v;
                } else if (aux12v <= 0.0 && otaBoot12v != null && otaBoot12v > 5.0 && otaBoot12v < 20.0) {
                    aux12v = otaBoot12v;
                }
                JSONObject hwDiag = new JSONObject();
                if (otaPwr12v != null) hwDiag.put("otaPowerVolt", otaPwr12v);
                if (otaBoot12v != null) hwDiag.put("otaBootVolt", otaBoot12v);
                if (fresh12v != null) hwDiag.put("freshLog12v", fresh12v);
                if (radarDev != null) {
                    Integer revSw = integer(radarDev, "getReverseRadarSwitchState");
                    if (revSw != null) hwDiag.put("radarSwitchState", revSw);
                }
                data.put("hwDiag", hwDiag);

                // Fallback HV temp from AC sub battery temp or water temp
                if (hvTempAvg <= -50.0) {
                    Double subTemp = number(ac, "getAcSubBatteryTemperature");
                    if (subTemp != null && subTemp > -40.0 && subTemp < 100.0) {
                        hvTempAvg = subTemp;
                        hvTempMax = subTemp;
                        hvTempMin = subTemp;
                    } else if (waterTemp != null && waterTemp > -40.0 && waterTemp < 100.0) {
                        hvTempAvg = waterTemp;
                        hvTempMax = waterTemp;
                        hvTempMin = waterTemp;
                    }
                }

                // Real Cabin Indoor Sensor Temp + AC Setpoint + Humidity + Outside Temp
                Integer polledAcCabin = integerWithIntArg(ac, "getTemprature", 3);
                Integer acCabinTemp = (callbackAcCabinTemp > 0 && (pollNowMs - callbackAcCabinTs <= 15_000L))
                        ? callbackAcCabinTemp : (polledAcCabin != null ? polledAcCabin : (callbackAcCabinTemp > 0 ? callbackAcCabinTemp : null));
                Integer polledAcSet = integerWithIntArg(ac, "getTemprature", 1);
                Integer acSetpointTemp = (callbackAcSetpointTemp > 0 && (pollNowMs - callbackAcSetpointTs <= 15_000L))
                        ? callbackAcSetpointTemp : (polledAcSet != null ? polledAcSet : (callbackAcSetpointTemp > 0 ? callbackAcSetpointTemp : null));
                Double realCabinSensorTemp = number(sensor, "getTemperatureSensorValue");
                Double cabinHumidity = number(sensor, "getHumiditySensorValue");
                Integer outsideTemp = integer(instrument, "getOutCarTemperature");
                if (outsideTemp == null) outsideTemp = integerWithIntArg(ac, "getTemprature", 4);

                // Priority for cabin temperature:
                // 1. AC Interior Sensor (getTemprature area 3: AC_TEMP_IN_CAR)
                // 2. Physical cabin thermistor (getTemperatureSensorValue)
                // 3. AC Setpoint Temperature (getTemprature area 1: AC_TEMP_LEFT)
                // NEVER fall back to HV battery temperature for cabin temperature!
                Integer cabinTemp = null;
                if (acCabinTemp != null && acCabinTemp >= 10 && acCabinTemp <= 55) {
                    cabinTemp = acCabinTemp;
                } else if (realCabinSensorTemp != null && realCabinSensorTemp >= 10.0 && realCabinSensorTemp <= 55.0) {
                    cabinTemp = (int) Math.round(realCabinSensorTemp);
                } else if (acSetpointTemp != null && acSetpointTemp >= 14 && acSetpointTemp <= 35) {
                    cabinTemp = acSetpointTemp;
                }
                boolean hasValidRealCabinSensor = (realCabinSensorTemp != null && realCabinSensorTemp >= 10.0 && realCabinSensorTemp <= 55.0);

                // Speed & Gear
                Double currentSpeed = number(speedDev, "getCurrentSpeed");
                Integer gearCode = integer(gearbox, "getGearboxAutoModeType");
                if (gearCode == null) gearCode = integer(gearbox, "getCurrentGear");

                // TPMS Tire Pressure (1=FL, 2=FR, 3=RL, 4=RR on BYD SDK)
                Integer tpmsFl = integerWithIntArg(tyre, "getTyrePressureValue", 1);
                if (tpmsFl == null || tpmsFl <= 0 || tpmsFl > 600) tpmsFl = integerWithIntArg(tyre, "getTyrePressureValue", 0);
                Integer tpmsFr = integerWithIntArg(tyre, "getTyrePressureValue", 2);
                Integer tpmsRl = integerWithIntArg(tyre, "getTyrePressureValue", 3);
                Integer tpmsRr = integerWithIntArg(tyre, "getTyrePressureValue", 4);

                if (soc != null && soc >= 0 && soc <= 100) {
                    JSONObject socObject = new JSONObject();
                    socObject.put("percent", soc);
                    data.put("soc", socObject);
                }
                if (range != null && range > 0 && range < 1500) {
                    JSONObject rangeObject = new JSONObject();
                    rangeObject.put("elecRangeKm", range);
                    data.put("range", rangeObject);
                }
                if (remain != null && remain > 0 && remain < 200) data.put("remainEnergyKwh", remain);
                if (statisticRemaining != null) data.put("statisticRemainingBatteryPowerRaw", statisticRemaining);
                if (lastConsumption != null) data.put("lastElecConPHMRaw", lastConsumption);
                if (consumption != null && consumption > 0 && consumption < 100) {
                    JSONObject consumptionObject = new JSONObject();
                    consumptionObject.put("kwhPer100km", consumption);
                    data.put("consumption", consumptionObject);
                }
                if (totalElecCon != null && totalElecCon >= 0) data.put("totalElecConKwh", totalElecCon);
                if (instantElecCon != null) data.put("instantElecConKw", instantElecCon);
                if (totalMileage != null && totalMileage >= 0) data.put("totalMileageKm", totalMileage);

                try {
                    long mobBytes = 0L, wifiBytes = 0L;
                    boolean foundNet = false;
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader("/proc/net/dev"))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            int colon = line.indexOf(':');
                            if (colon > 0) {
                                String iface = line.substring(0, colon).trim();
                                String[] parts = line.substring(colon + 1).trim().split("\\s+");
                                if (parts.length >= 9) {
                                    long rx = 0L, tx = 0L;
                                    try { rx = Long.parseLong(parts[0]); tx = Long.parseLong(parts[8]); } catch (Throwable ignored) {}
                                    if ("wlan0".equals(iface)) {
                                        wifiBytes += rx + tx;
                                        foundNet = true;
                                    } else if (iface.startsWith("rmnet_data")) {
                                        mobBytes += rx + tx;
                                        foundNet = true;
                                    }
                                }
                            }
                        }
                    }
                    if (foundNet) {
                        data.put("mobBytes", mobBytes);
                        data.put("wifiBytes", wifiBytes);
                    }
                } catch (Throwable ignored) {}

                try {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader("/proc/stat"))) {
                        String line = br.readLine();
                        if (line != null && line.startsWith("cpu ")) {
                            String[] toks = line.trim().split("\\s+");
                            if (toks.length >= 5) {
                                long user = Long.parseLong(toks[1]);
                                long nice = Long.parseLong(toks[2]);
                                long sys = Long.parseLong(toks[3]);
                                long idle = Long.parseLong(toks[4]);
                                long iowait = toks.length > 5 ? Long.parseLong(toks[5]) : 0L;
                                long irq = toks.length > 6 ? Long.parseLong(toks[6]) : 0L;
                                long softirq = toks.length > 7 ? Long.parseLong(toks[7]) : 0L;
                                long total = user + nice + sys + idle + iowait + irq + softirq;
                                long totalIdle = idle + iowait;
                                if (lastDaemonCpuTotal > 0L && total > lastDaemonCpuTotal) {
                                    long dTotal = total - lastDaemonCpuTotal;
                                    long dIdle = totalIdle - lastDaemonCpuIdle;
                                    int pct = (int) Math.max(0, Math.min(100, ((dTotal - dIdle) * 100L) / dTotal));
                                    data.put("cpuPct", pct);
                                }
                                lastDaemonCpuTotal = total;
                                lastDaemonCpuIdle = totalIdle;
                            }
                        }
                    }
                } catch (Throwable ignored) {}

                if (hvTempAvg > -50.0) {
                    data.put("hvBattTempAvgC", hvTempAvg);
                    data.put("hvBattTempMaxC", hvTempMax);
                    data.put("hvBattTempMinC", hvTempMin);
                }
                if (cellVoltMax > 0.0) {
                    data.put("cellVoltMaxV", cellVoltMax);
                    data.put("cellVoltMinV", cellVoltMin);
                }
                if (fastAux12v > 0.0) aux12v = fastAux12v;
                if (aux12v > 0.0) {
                    data.put("aux12v", aux12v);
                    update12vDipStateMachine(aux12v);
                }
                if (fastAux12vMinDip > 0.0 && fastAux12vMinDip < 13.4) {
                    data.put("aux12vMinDip", fastAux12vMinDip);
                }
                if (cabinTemp != null && cabinTemp >= 1.0 && cabinTemp <= 70) data.put("cabinTempC", cabinTemp);
                if (hasValidRealCabinSensor) {
                    data.put("realCabinSensorTempC", realCabinSensorTemp);
                }
                if (acSetpointTemp != null && acSetpointTemp >= 14 && acSetpointTemp <= 40) {
                    data.put("acSetpointTempC", acSetpointTemp);
                }
                if (cabinHumidity != null && cabinHumidity >= 0.0 && cabinHumidity <= 100.0) {
                    data.put("cabinHumidityPercent", cabinHumidity);
                }
                if (outsideTemp != null && outsideTemp >= -40 && outsideTemp <= 70) data.put("outsideTempC", outsideTemp);
                if (currentSpeed != null && currentSpeed >= 0 && currentSpeed <= 300) data.put("speedKmh", currentSpeed.intValue());
                if (gearCode != null) data.put("gearCode", gearCode);

                if (tpmsFl != null || tpmsFr != null || tpmsRl != null || tpmsRr != null) {
                    JSONObject tpmsObj = new JSONObject();
                    if (tpmsFl != null && tpmsFl > 0 && tpmsFl < 600) tpmsObj.put("fl", tpmsFl);
                    if (tpmsFr != null && tpmsFr > 0 && tpmsFr < 600) tpmsObj.put("fr", tpmsFr);
                    if (tpmsRl != null && tpmsRl > 0 && tpmsRl < 600) tpmsObj.put("rl", tpmsRl);
                    if (tpmsRr != null && tpmsRr > 0 && tpmsRr < 600) tpmsObj.put("rr", tpmsRr);
                    data.put("tpms", tpmsObj);
                }

                // Charging state & power (BYDAutoChargingDevice; note: instantElecCon == -1 is BYD sentinel, chgGun==1 is unplugged)
                Integer chgGun = integer(chargingDev, "getChargingGunState");
                Integer chgState = integer(chargingDev, "getChargingState");
                Double chgPower = number(chargingDev, "getChargingPower");
                Integer chgRestMin = integer(chargingDev, "getChargingRestTime");
                boolean gunPlugged = (chgGun != null && chgGun >= 2);
                boolean isCharging = gunPlugged && (
                        (chgState != null && (chgState == 1 || chgState == 2))
                        || (chgPower != null && chgPower > 0.3 && chgPower < 250.0)
                        || ((currentSpeed == null || currentSpeed < 1.0) && instantElecCon != null && instantElecCon < -1.5)
                );
                double liveChgKw = 0.0;
                if (isCharging) {
                    if (chgPower != null && chgPower > 0.1 && chgPower < 250.0) {
                        liveChgKw = chgPower;
                    } else if (instantElecCon != null && instantElecCon < -1.5) {
                        liveChgKw = Math.abs(instantElecCon);
                    }
                }
                data.put("isCharging", isCharging);
                if (liveChgKw > 0.0) data.put("chargingPowerKw", liveChgKw);
                if (chgRestMin != null && chgRestMin > 0 && chgRestMin < 2000) data.put("chargingRestMin", chgRestMin);
                if (chgGun != null) data.put("chargingGunState", chgGun);

                // Parking / Proximity Radar distances & probe states (9-zone fast snapshot)
                JSONObject rSnap = fastRadarSnapshot;
                if (rSnap != null && rSnap.length() > 0) {
                    data.put("radar", rSnap);
                }

                // Include fast safety states
                data.put("bsdState", fastBsdState);
                data.put("turnFlashState", fastTurnFlashState);
                data.put("turnLightState", fastTurnLightState);
                data.put("leftTurn", fastLeftTurn);
                data.put("rightTurn", fastRightTurn);
                data.put("headLightState", fastHeadLightState);
                data.put("autoLightState", fastAutoLightState);
                data.put("clusterBuzzleState", fastClusterBuzzleState);
                data.put("clusterDashboardAlarm", fastClusterDashboardAlarm);
                data.put("clusterSoundFreq", fastClusterSoundFreq);
                data.put("clusterSoundType", fastClusterSoundType);
                data.put("dowWarnLeft", fastDowWarnLeft);
                data.put("dowWarnRight", fastDowWarnRight);
                data.put("leftMirrorStatus", fastLeftMirrorStatus);
                data.put("rightMirrorStatus", fastRightMirrorStatus);
                data.put("isLeftTurn", fastLeftTurn);
                data.put("isRightTurn", fastRightTurn);
                data.put("isLeftDanger", fastLeftDanger);
                data.put("isRightDanger", fastRightDanger);
                data.put("bsdAlertActive", fastBsdAlertActive);

                // Check Overdrive and Dashcam recording state (Read-only observation, with freshness check)
                boolean isDashcamRecording = false;
                try {
                    File recLogFile = new File("/data/local/tmp/recordingmodemanager.log");
                    if (recLogFile.exists() && (System.currentTimeMillis() - recLogFile.lastModified() <= 120_000L)) {
                        String recLog = readTail(recLogFile.getAbsolutePath(), 2048);
                        if (recLog != null) {
                            int idx = recLog.lastIndexOf("Camera profile:");
                            if (idx >= 0) {
                                String profileLine = recLog.substring(idx);
                                int eol = profileLine.indexOf('\n');
                                if (eol > 0) profileLine = profileLine.substring(0, eol);
                                if (profileLine.contains("recording:")) {
                                    isDashcamRecording = true;
                                }
                            }
                        }
                    }
                    if (!isDashcamRecording) {
                        File lockFile = new File("/data/local/tmp/camera_daemon.lock");
                        File camLogFile = new File("/data/local/tmp/cameradaemon.log");
                        if (lockFile.exists() && camLogFile.exists()
                                && (System.currentTimeMillis() - camLogFile.lastModified() <= 120_000L)) {
                            String camLog = readTail(camLogFile.getAbsolutePath(), 2048);
                            if (camLog != null) {
                                int lastTrue = Math.max(camLog.lastIndexOf("recordingDesired=true"), camLog.lastIndexOf("panoRecording=true"));
                                int lastFalse = Math.max(camLog.lastIndexOf("recordingDesired=false"), camLog.lastIndexOf("panoRecording=false"));
                                if (lastTrue >= 0 && lastTrue > lastFalse) {
                                    isDashcamRecording = true;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                data.put("isDashcamRecording", isDashcamRecording);

                boolean validSoc = soc != null && soc >= 0.0 && soc <= 100.0;
                data.put("status", validSoc ? "OK" : "WAITING_FOR_SOC");

                synchronized (BydTelemetryDaemon.class) {
                    snapshot = data;
                }

                // Auto-reload if APK was updated on disk while daemon is running
                long nowWatchdog = SystemClock.elapsedRealtime();
                if (nowWatchdog - lastApkCheckMs >= 15_000L) {
                    lastApkCheckMs = nowWatchdog;
                    if (startupClasspath != null && !startupClasspath.isEmpty() && !new File(startupClasspath).exists()) {
                        log("APK updated on disk; triggering self-reload");
                        triggerSelfReload(targetPkg);
                    }
                }

                // Autostart & S3 Wake Recovery Watchdog (runs ONLY when screen is ON; never touches 12V during sleep, never touches Kinex)
                android.os.PowerManager pm = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
                boolean isScreenOn = (pm == null || pm.isInteractive());
                if (isScreenOn && validSoc) {
                    boolean clientSilent = (nowWatchdog - lastClientHeartbeatMs > 10_000L);
                    boolean timeForAccCheck = (nowWatchdog - lastBindingCheckMs >= 15_000L);
                    if ((clientSilent || timeForAccCheck) && (nowWatchdog - lastAutostartAttemptMs >= 15_000L)) {
                        lastBindingCheckMs = nowWatchdog;
                        triggerWakeOrUnstickIfNeeded(targetPkg, clientSilent, nowWatchdog);
                    }
                }

                long now = SystemClock.elapsedRealtime();
                if (now - lastLog > 30000) {
                    log("Telemetry status=" + data.optString("status")
                            + ", soc=" + soc + ", remainKwh=" + remain
                            + ", hvTemp=" + hvTempMax + "/" + hvTempMin
                            + ", cellV=" + cellVoltMax + "/" + cellVoltMin);
                    lastLog = now;
                }
            } catch (Throwable t) {
                snapshot = unavailable(t.getClass().getSimpleName() + ": " + t.getMessage());
                log("Poll failed: " + t);
            }
            try { Thread.sleep(1500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void triggerWakeOrUnstickIfNeeded(String targetPkg, boolean clientSilent, long nowMs) {
        if (!wakeRecoveryBusy.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                String svc = targetPkg + "/com.byd.mapsoverlay.OverlayAccessibilityService";
                boolean stuckInBinding = false;
                boolean boundOk = false;
                try {
                    Process dp = new ProcessBuilder("dumpsys", "accessibility").redirectErrorStream(true).start();
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(dp.getInputStream()))) {
                        String line;
                        int n = 0;
                        while ((line = r.readLine()) != null && n++ < 40) sb.append(line).append('\n');
                    }
                    if (!dp.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) dp.destroyForcibly();
                    String dump = sb.toString();
                    int bIdx = dump.indexOf("Binding services:");
                    int eIdx = dump.indexOf("Enabled services:");
                    String boundPart = eIdx > 0 ? dump.substring(0, eIdx) : dump;
                    String bindingPart = bIdx >= 0 ? dump.substring(bIdx) : "";
                    stuckInBinding = bindingPart.contains(svc);
                    boundOk = boundPart.contains("BYD Overlay");
                } catch (Throwable ignored) {}

                if (!clientSilent && !stuckInBinding && boundOk) {
                    return;
                }
                lastAutostartAttemptMs = SystemClock.elapsedRealtime();
                log("Wake/Acc recovery triggered: clientSilent=" + clientSilent + ", stuckInBinding=" + stuckInBinding + ", boundOk=" + boundOk);

                StringBuilder sh = new StringBuilder();
                sh.append("PKG=").append(targetPkg).append("; ");
                sh.append("SVC=\"$PKG/com.byd.mapsoverlay.OverlayAccessibilityService\"; ");
                sh.append("CUR=$(settings get secure enabled_accessibility_services); ");
                if (stuckInBinding) {
                    sh.append("am force-stop \"$PKG\"; sleep 0.5; ");
                }
                sh.append("am start -n \"$PKG/com.byd.mapsoverlay.AutostartActivity\" -f 0x10018020 >/dev/null 2>&1; ");
                if (stuckInBinding || !boundOk) {
                    sh.append("sleep 1.5; ");
                    sh.append("WITHOUT=$(echo \"$CUR\" | tr ':' '\\n' | grep -v \"^$SVC$\" | paste -sd ':' -); ");
                    sh.append("settings put secure enabled_accessibility_services \"$WITHOUT\"; ");
                    sh.append("sleep 0.4; ");
                    sh.append("if [ -n \"$WITHOUT\" ]; then NEXT=\"$WITHOUT:$SVC\"; else NEXT=\"$SVC\"; fi; ");
                    sh.append("settings put secure enabled_accessibility_services \"$NEXT\"; ");
                    sh.append("settings put secure accessibility_enabled 1; ");
                }
                Process rec = new ProcessBuilder("sh", "-c", sh.toString()).redirectErrorStream(true).start();
                if (!rec.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) rec.destroyForcibly();
            } catch (Throwable t) {
                log("Wake/Acc recovery error: " + t);
            } finally {
                wakeRecoveryBusy.set(false);
            }
        }, "BydWakeRecovery");
        worker.setDaemon(true);
        worker.start();
    }

    private static String readTail(String path, int maxBytes) {
        File f = new File(path);
        if (!f.exists() || !f.canRead()) return null;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            if (len <= 0) return null;
            long start = Math.max(0, len - maxBytes);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            return new String(buf, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static synchronized void registerStatisticListener(Object device) {
        if (registeredStatisticDevice == device) return;
        try {
            Class<?> listenerType = Class.forName(
                    "android.hardware.bydauto.statistic.AbsBYDAutoStatisticListener",
                    true,
                    device.getClass().getClassLoader());
            Method register = device.getClass().getMethod("registerListener", listenerType);
            register.invoke(device, STATISTIC_LISTENER);
            registeredStatisticDevice = device;
        } catch (NoSuchMethodException missingSingleArg) {
            try {
                Class<?> listenerType = Class.forName(
                        "android.hardware.bydauto.statistic.AbsBYDAutoStatisticListener",
                        true,
                        device.getClass().getClassLoader());
                Method register = device.getClass().getMethod(
                        "registerListener", listenerType, int[].class);
                register.invoke(device, STATISTIC_LISTENER, new int[0]);
                registeredStatisticDevice = device;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static synchronized void registerAdasListener(Object device) {
        if (registeredAdasDevice == device) return;
        try {
            Class<?> listenerType = Class.forName(
                    "android.hardware.bydauto.adas.AbsBYDAutoADASListener",
                    true,
                    device.getClass().getClassLoader());
            Method register = device.getClass().getMethod("registerListener", listenerType);
            register.invoke(device, ADAS_LISTENER);
            registeredAdasDevice = device;
        } catch (NoSuchMethodException missingSingleArg) {
            try {
                Class<?> listenerType = Class.forName(
                        "android.hardware.bydauto.adas.AbsBYDAutoADASListener",
                        true,
                        device.getClass().getClassLoader());
                Method register = device.getClass().getMethod(
                        "registerListener", listenerType, int[].class);
                register.invoke(device, ADAS_LISTENER, new int[0]);
                registeredAdasDevice = device;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static synchronized void registerAcListener(Object device) {
        if (registeredAcDevice == device || device == null) return;
        try {
            Class<?> listenerType = Class.forName(
                    "android.hardware.bydauto.ac.AbsBYDAutoAcListener",
                    true,
                    device.getClass().getClassLoader());
            Method register = device.getClass().getMethod("registerListener", listenerType);
            register.invoke(device, AC_LISTENER);
            registeredAcDevice = device;
            log("Registered AbsBYDAutoAcListener successfully");
        } catch (NoSuchMethodException missingSingleArg) {
            try {
                Class<?> listenerType = Class.forName(
                        "android.hardware.bydauto.ac.AbsBYDAutoAcListener",
                        true,
                        device.getClass().getClassLoader());
                Method register = device.getClass().getMethod(
                        "registerListener", listenerType, int[].class);
                register.invoke(device, AC_LISTENER, new int[0]);
                registeredAcDevice = device;
                log("Registered AbsBYDAutoAcListener (int[] overload) successfully");
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            log("Failed to register AC listener: " + t);
        }
    }

    private static Object getDevice(String className, Context context) {
        try {
            Class<?> cls = Class.forName(className);
            try {
                Method self = cls.getMethod("self");
                if (java.lang.reflect.Modifier.isStatic(self.getModifiers())) {
                    Object value = self.invoke(null);
                    if (value != null) return value;
                }
            } catch (Throwable ignored) {}

            try {
                Method factory = cls.getMethod("getInstance", Context.class);
                Object value = factory.invoke(null, context);
                if (value != null) return value;
            } catch (Throwable ignored) {}

            try {
                Method factory = cls.getMethod("getInstance");
                Object value = factory.invoke(null);
                if (value != null) return value;
            } catch (Throwable ignored) {}
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Double number(Object target, String methodName) {
        if (target == null) return null;
        try {
            Object value = target.getClass().getMethod(methodName).invoke(target);
            return value instanceof Number ? ((Number) value).doubleValue() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Double numberAny(Object target, String... methodNames) {
        for (String methodName : methodNames) {
            Double value = number(target, methodName);
            if (value != null && value > 0.0) return value;
        }
        return null;
    }

    private static Integer integer(Object target, String methodName) {
        Double value = number(target, methodName);
        return value == null ? null : value.intValue();
    }

    private static Integer integerWithIntArg(Object target, String methodName, int arg) {
        if (target == null) return null;
        try {
            Object value = target.getClass().getMethod(methodName, int.class).invoke(target, arg);
            return value instanceof Number ? ((Number) value).intValue() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Integer getFeature(Object device, int featureId) {
        if (device == null) return null;
        try {
            Method mGet = null;
            Class<?> cur = device.getClass();
            while (cur != null) {
                try {
                    mGet = cur.getDeclaredMethod("get", int.class, int.class);
                    break;
                } catch (Throwable t) {
                    cur = cur.getSuperclass();
                }
            }
            if (mGet == null) return null;
            mGet.setAccessible(true);
            int devType = (Integer) device.getClass().getMethod("getType").invoke(device);
            Object res = mGet.invoke(device, devType, featureId);
            return res instanceof Number ? ((Number) res).intValue() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Integer getFeatureValid(Object device, int featureId) {
        if (featureId == 0) return null;
        Integer v = getFeature(device, featureId);
        if (v != null && v >= 0 && v != 65535) return v;
        return null;
    }

    private static int resolveFid(java.util.Map<String, Integer> map, String name, int fallback) {
        if (map != null && map.containsKey(name)) {
            Integer v = map.get(name);
            if (v != null) return v;
        }
        return fallback;
    }

    private static java.util.Map<String, Integer> discoverSafetyFeatureIds() {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        try {
            Class<?> fidCls = Class.forName("android.hardware.bydauto.BYDAutoFeatureIds");
            StringBuilder dump = new StringBuilder();
            for (java.lang.reflect.Field f : fidCls.getFields()) {
                if (f.getType() != int.class) continue;
                String n = f.getName();
                int v = f.getInt(null);
                if (n.contains("BSD") || n.contains("DOW") || n.contains("RCTA") || n.contains("RTCA")
                        || n.contains("LCA") || n.contains("RCW") || n.contains("RADAR")
                        || n.contains("MIRROR") || n.contains("TURN") || n.contains("BLIND")
                        || n.contains("ALARM") || n.contains("SOUND")) {
                    map.put(n, v);
                    dump.append(n).append("=0x").append(Integer.toHexString(v)).append("\n");
                }
            }
            try (java.io.FileWriter w = new java.io.FileWriter("/data/local/tmp/bsm_fids.txt", false)) {
                w.write(dump.toString());
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private static JSONObject unavailable(String reason) {
        JSONObject data = new JSONObject();
        try {
            data.put("daemonVersion", 16);
            data.put("status", "UNAVAILABLE");
            data.put("error", reason == null ? "" : reason);
            data.put("uid", android.os.Process.myUid());
            data.put("source", "BYD SDK via app_process");
        } catch (Exception ignored) {}
        return data;
    }

    private static void serveLoop() throws Exception {
        ServerSocket server = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
        activeServerSocket = server;
        server.setSoTimeout(1000);
        java.util.concurrent.ExecutorService httpPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "BydHttpPool");
            t.setDaemon(true);
            return t;
        });
        log("HTTP telemetry endpoint listening on 127.0.0.1:" + PORT);
        while (true) {
            try {
                final Socket client = server.accept();
                httpPool.execute(() -> handleClient(client));
            } catch (java.net.SocketTimeoutException ignored) {
            } catch (Throwable t) {
                log("HTTP accept error: " + t);
            }
        }
    }

    private static void triggerSelfReload(String pkg) {
        if (!reloadInProgress.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(150L);
                ServerSocket s = activeServerSocket;
                if (s != null) {
                    try { s.close(); } catch (Throwable ignored) {}
                }
                String safePkg = (pkg == null || pkg.isEmpty()) ? "com.byd.mapsoverlay.beta" : pkg;
                String cmd = "sleep 0.4; APK=$(pm path " + safePkg + " | sed -n 's/^package://p' | head -n 1); "
                        + "if [ -n \"$APK\" ]; then CLASSPATH=\"$APK\" app_process /system/bin --nice-name=bydtelemetry "
                        + "com.byd.mapsoverlay.BydTelemetryDaemon " + safePkg + " </dev/null >/data/local/tmp/bydtelemetry.log 2>&1 & fi";
                new ProcessBuilder("sh", "-c", cmd).start();
                Thread.sleep(100L);
            } catch (Throwable ignored) {
            } finally {
                System.exit(0);
            }
        }, "BydDaemonSelfReload");
        t.setDaemon(false);
        t.start();
    }

    private static void handleClient(Socket client) {
        lastClientHeartbeatMs = SystemClock.elapsedRealtime();
        try (Socket c = client) {
            c.setSoTimeout(1500);
            BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream()));
            String reqLine = reader.readLine();
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {}

            if (reqLine != null && reqLine.startsWith("GET /reload")) {
                byte[] body = "{\"status\":\"RELOADING\",\"daemonVersion\":16}".getBytes(StandardCharsets.UTF_8);
                OutputStream out = c.getOutputStream();
                String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                        + "Cache-Control: no-store\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
                triggerSelfReload(startupTargetPkg);
                return;
            }

            String jsonStr;
            synchronized (BydTelemetryDaemon.class) {
                jsonStr = snapshot.toString();
            }
            byte[] body = jsonStr.getBytes("UTF-8");
            OutputStream out = c.getOutputStream();
            String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                    + "Cache-Control: no-store\r\nContent-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n";
            out.write(headers.getBytes("UTF-8"));
            out.write(body);
            out.flush();
        } catch (Throwable t) {
            log("HTTP client error: " + t);
        }
    }

    private static String lastBsmSignature = "";
    private static final File BSM_EVENT_LOG = new File("/data/local/tmp/bsm_events.log");

    /**
     * Passive recorder: appends one line whenever any ADAS/light/cluster register
     * changes, so a real drive shows which value moves when the mirror BSM light flashes.
     * Never affects chime behaviour. Log is capped at ~512 KB.
     */
    private static void recordBsmEvent() {
        try {
            // buzzle toggles 0/1 constantly while idle (noise) so it is logged but does not trigger a new line
            String sig = "bsd=" + fastBsdState + " bsdHal=" + fastBsdHalState
                    + " lcaL=" + fastLcaLeft + " lcaR=" + fastLcaRight
                    + " dowL=" + fastDowWarnLeft + " dowR=" + fastDowWarnRight
                    + " rctaL=" + fastRctaLeft + " rctaR=" + fastRctaRight
                    + " radLr=" + fastRadarSoundLr + " radRr=" + fastRadarSoundRr
                    + " turnFlash=" + fastTurnFlashState
                    + " turnLight=" + fastTurnLightState
                    + " dashAlarm=" + fastClusterDashboardAlarm
                    + " soundFreq=" + fastClusterSoundFreq
                    + " soundType=" + fastClusterSoundType
                    + " mirL=" + fastLeftMirrorStatus + " mirR=" + fastRightMirrorStatus;
            if (sig.equals(lastBsmSignature)) return;
            lastBsmSignature = sig;
            if (BSM_EVENT_LOG.length() > 512 * 1024) BSM_EVENT_LOG.delete();
            try (java.io.FileWriter w = new java.io.FileWriter(BSM_EVENT_LOG, true)) {
                w.write(System.currentTimeMillis() + " " + sig + " buzzle=" + fastClusterBuzzleState + "\n");
            }
        } catch (Throwable ignored) {}
    }

    private static final File SWEEP_LOG = new File("/data/local/tmp/bsm_sweep.log");

    /**
     * Read-only discovery: polls every zero-arg getter named get... or is... (int/boolean/double/int[])
     * AND every safety Feature ID in BYDAutoFeatureIds once per second, logging only values that CHANGE.
     * Used to find which register moves when the mirror BSM light flashes. Never writes to the car.
     */
    private static void discoverySweepLoop(Context context) {
        String[] classes = {
            "android.hardware.bydauto.adas.BYDAutoADASDevice",
            "android.hardware.bydauto.light.BYDAutoLightDevice",
            "android.hardware.bydauto.instrument.BYDAutoInstrumentDevice",
            "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice",
            "android.hardware.bydauto.sensor.BYDAutoSensorDevice",
            "android.hardware.bydauto.radar.BYDAutoRadarDevice",
            "android.hardware.bydauto.doormirror.BYDAutoRearViewMirrorDevice",
            "android.hardware.bydauto.funcnotice.BYDAutoFuncNoticeDevice",
            "android.hardware.bydauto.audio.BYDAutoAudioDevice",
            "android.hardware.bydauto.reminder.BYDAutoReminderDevice",
            "android.hardware.bydauto.signal.BYDAutoSignalDevice",
            "android.hardware.bydauto.collision.BYDAutoCollisionDevice",
            "android.hardware.bydauto.panorama.BYDAutoPanoramaDevice"
        };
        java.util.Map<String, String> last = new java.util.HashMap<>();
        java.util.Map<String, Object> devices = new java.util.HashMap<>();
        java.util.Map<String, java.util.List<Method>> getters = new java.util.HashMap<>();
        java.util.Map<String, Integer> fids = discoverSafetyFeatureIds();
        while (!Thread.currentThread().isInterrupted()) {
            try {
                for (String c : classes) {
                    Object dev = devices.get(c);
                    if (dev == null) {
                        dev = getDevice(c, context);
                        if (dev == null) continue;
                        devices.put(c, dev);
                        java.util.List<Method> list = new java.util.ArrayList<>();
                        for (Method m : dev.getClass().getMethods()) {
                            String n = m.getName();
                            Class<?> r = m.getReturnType();
                            if (m.getParameterTypes().length != 0) continue;
                            if (!(n.startsWith("get") || n.startsWith("is"))) continue;
                            if (n.equals("getClass") || n.equals("getInstance") || n.equals("getAlarmBuzzleState")) continue;
                            if (r == int.class || r == boolean.class || r == double.class || r == int[].class) list.add(m);
                        }
                        getters.put(c, list);
                    }
                    String shortName = c.substring(c.lastIndexOf('.') + 1);
                    for (Method m : getters.get(c)) {
                        String key = shortName + "." + m.getName();
                        String val;
                        try {
                            Object raw = m.invoke(dev);
                            if (raw instanceof int[]) {
                                val = java.util.Arrays.toString((int[]) raw);
                            } else {
                                val = String.valueOf(raw);
                            }
                        } catch (Throwable t) { continue; }
                        String prev = last.put(key, val);
                        if (prev != null && !prev.equals(val)) {
                            if (SWEEP_LOG.length() > 1024 * 1024) SWEEP_LOG.delete();
                            try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                                w.write(System.currentTimeMillis() + " " + key + " " + prev + " -> " + val + "\n");
                            }
                        }
                    }
                    // Also poll 1-arg int methods on RadarDevice (area 1..6)
                    if (shortName.equals("BYDAutoRadarDevice")) {
                        for (int area = 1; area <= 6; area++) {
                            Integer p = integerWithIntArg(dev, "getRadarProbeState", area);
                            if (p != null) {
                                String k = "Radar.probe[" + area + "]";
                                String v = String.valueOf(p);
                                String prev = last.put(k, v);
                                if (prev != null && !prev.equals(v)) {
                                    try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                                        w.write(System.currentTimeMillis() + " " + k + " " + prev + " -> " + v + "\n");
                                    }
                                }
                            }
                            Integer d = integerWithIntArg(dev, "getRadarObstacleDistance", area);
                            if (d != null) {
                                String k = "Radar.dist[" + area + "]";
                                String v = String.valueOf(d);
                                String prev = last.put(k, v);
                                if (prev != null && !prev.equals(v)) {
                                    try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                                        w.write(System.currentTimeMillis() + " " + k + " " + prev + " -> " + v + "\n");
                                    }
                                }
                            }
                        }
                    }
                }
                // Sweep ADAS raw feature range 0x41800000 .. 0x41800060 on ADASDevice
                Object adasDev = devices.get("android.hardware.bydauto.adas.BYDAutoADASDevice");
                if (adasDev != null) {
                    for (int fid = 0x41800000; fid <= 0x41800060; fid += 2) {
                        Integer fv = getFeature(adasDev, fid);
                        if (fv != null && fv != -10011 && fv != 65535) {
                            String k = "ADAS_FID[0x" + Integer.toHexString(fid) + "]";
                            String v = String.valueOf(fv);
                            String prev = last.put(k, v);
                            if (prev != null && !prev.equals(v)) {
                                try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                                    w.write(System.currentTimeMillis() + " " + k + " " + prev + " -> " + v + "\n");
                                }
                            }
                        }
                    }
                    if (fids != null) {
                        for (java.util.Map.Entry<String, Integer> e : fids.entrySet()) {
                            Integer fv = getFeature(adasDev, e.getValue());
                            if (fv != null && fv != -10011 && fv != 65535) {
                                String k = "FID." + e.getKey();
                                String v = String.valueOf(fv);
                                String prev = last.put(k, v);
                                if (prev != null && !prev.equals(v)) {
                                    try (java.io.FileWriter w = new java.io.FileWriter(SWEEP_LOG, true)) {
                                        w.write(System.currentTimeMillis() + " " + k + " " + prev + " -> " + v + "\n");
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private static void log(String message) {
        System.out.println(TAG + ": " + message);
        android.util.Log.i(TAG, message);
    }
}
