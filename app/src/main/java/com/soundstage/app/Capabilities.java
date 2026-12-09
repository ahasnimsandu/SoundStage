package com.soundstage.app;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.text.TextUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * What this phone can actually do with spatial sound.
 *
 * <p>Everything here is read-only. The Spatializer API exists from Android 12L
 * (API 32) and reports whether the phone, the current headphones and the user
 * settings allow immersive playback. It is called through reflection so this
 * class still loads on Android 8 and 11, where the API does not exist.
 *
 * <p>A phone without spatial support can still use this app's own renderer; the
 * two are independent, and the screen says so.
 */
final class Capabilities {

    final String route;
    final String buffer;
    final String spatial;
    final String head;

    private Capabilities(String route, String buffer, String spatial, String head) {
        this.route = route;
        this.buffer = buffer;
        this.spatial = spatial;
        this.head = head;
    }

    static Capabilities read(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);

        String route = "Not reported";
        String buffer = "Not reported";
        if (am != null) {
            route = routeOf(am);
            String rate = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
            String frames = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
            buffer = (rate == null ? "?" : rate + " Hz")
                    + " \u00b7 " + (frames == null ? "?" : frames + " frames");
        }

        return new Capabilities(route, buffer, spatialOf(am), headOf(am));
    }

    // ------------------------------------------------------------ route

    private static String routeOf(AudioManager am) {
        if (Build.VERSION.SDK_INT < 23) return "Not reported";
        List<String> names = new ArrayList<String>();
        try {
            AudioDeviceInfo[] outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : outs) {
                String n = typeName(d.getType());
                if (n != null && !names.contains(n)) names.add(n);
            }
        } catch (Throwable t) {
            return "Not reported";
        }
        if (names.isEmpty()) return "No output reported";
        return TextUtils.join(", ", names);
    }

    private static String typeName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "earpiece";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "wired headphones";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "wired headset";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB headset";
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB audio";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "Bluetooth A2DP";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "Bluetooth SCO";
            case AudioDeviceInfo.TYPE_HEARING_AID: return "hearing aid";
            default: return null;
        }
    }

    // ------------------------------------------------------------ spatializer

    private static Object spatializer(AudioManager am) {
        if (am == null || Build.VERSION.SDK_INT < 32) return null;
        try {
            Method m = AudioManager.class.getMethod("getSpatializer");
            return m.invoke(am);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String spatialOf(AudioManager am) {
        if (Build.VERSION.SDK_INT < 32) {
            return "Not in this Android version (needs 12L or newer)";
        }
        Object sp = spatializer(am);
        if (sp == null) return "Not reported by this phone";

        int level = intOf(sp, "getImmersiveAudioLevel", -1);
        if (level == 0) return "No support (immersive level none)";

        boolean available = boolOf(sp, "isAvailable");
        boolean enabled = boolOf(sp, "isEnabled");
        StringBuilder sb = new StringBuilder();
        sb.append("Level ").append(level < 0 ? "unknown" : String.valueOf(level));
        sb.append(available ? " \u00b7 available on this output" : " \u00b7 not available on this output");
        sb.append(enabled ? " \u00b7 on" : " \u00b7 off");
        return sb.toString();
    }

    private static String headOf(AudioManager am) {
        if (Build.VERSION.SDK_INT < 33) {
            return "Head tracking: needs Android 13 or newer";
        }
        Object sp = spatializer(am);
        if (sp == null) return "Head tracking: not reported";
        return boolOf(sp, "isHeadTrackerAvailable")
                ? "Head tracking: a tracker is available"
                : "Head tracking: no tracker on this output";
    }

    private static int intOf(Object target, String method, int fallback) {
        try {
            Method m = target.getClass().getMethod(method);
            Object v = m.invoke(target);
            return v instanceof Integer ? (Integer) v : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static boolean boolOf(Object target, String method) {
        try {
            Method m = target.getClass().getMethod(method);
            Object v = m.invoke(target);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return false;
        }
    }
}
