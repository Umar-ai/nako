package com.umar.nako.voice;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.umar.nako.util.LiveDebugLogger;

import java.util.List;

/**
 * Configures Android's full-duplex voice-communication audio routing for live conversations.
 *
 * <p>Setting {@link AudioManager#MODE_IN_COMMUNICATION} and matching {@code AudioTrack}
 * ({@link AudioAttributes#USAGE_VOICE_COMMUNICATION}) with {@code AudioRecord}
 * ({@code VOICE_COMMUNICATION}) gives the platform's hardware {@code AcousticEchoCanceler}
 * the proper far-end speaker reference signal. When no wired, USB, or Bluetooth headset is
 * connected, output is explicitly routed to the built-in speakerphone instead of the earpiece.
 */
public final class VoiceAudioSessionManager {

    private static final String TAG = "VoiceAudioSessionMgr";

    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private boolean active = false;
    private int savedMode = AudioManager.MODE_NORMAL;
    private boolean savedSpeakerphone = false;
    @Nullable
    private AudioFocusRequest focusRequest;
    @Nullable
    private AudioDeviceCallback deviceCallback;

    public VoiceAudioSessionManager(@NonNull Context context) {
        this.audioManager = (AudioManager) context.getApplicationContext()
                .getSystemService(Context.AUDIO_SERVICE);
    }

    /**
     * Activates full-duplex voice communication mode, audio focus, and speaker/headset routing.
     */
    public synchronized void activate() {
        if (audioManager == null || active) {
            return;
        }
        active = true;

        try {
            savedMode = audioManager.getMode();
            savedSpeakerphone = isSpeakerphoneOnCompat();
        } catch (Exception e) {
            Log.w(TAG, "Could not snapshot prior AudioManager state", e);
        }

        requestVoiceAudioFocus();

        try {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        } catch (Exception e) {
            Log.w(TAG, "AudioManager.setMode(MODE_IN_COMMUNICATION) failed", e);
            LiveDebugLogger.w("AudioManager.setMode(MODE_IN_COMMUNICATION) failed", e);
        }

        registerDeviceCallback();
        updateCommunicationRoute();
    }

    /**
     * Restores the previous {@link AudioManager} mode, speaker/device routing, and abandons focus.
     */
    public synchronized void deactivate() {
        if (audioManager == null || !active) {
            return;
        }
        active = false;

        unregisterDeviceCallback();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audioManager.clearCommunicationDevice();
            } catch (Exception e) {
                Log.w(TAG, "clearCommunicationDevice failed", e);
            }
        } else {
            setSpeakerphoneOnLegacy(savedSpeakerphone);
        }

        try {
            audioManager.setMode(savedMode);
        } catch (Exception e) {
            Log.w(TAG, "AudioManager.setMode(savedMode) failed", e);
        }

        abandonVoiceAudioFocus();
        LiveDebugLogger.d("VoiceAudioSessionManager deactivated (restored mode=" + savedMode + ")");
    }

    private void requestVoiceAudioFocus() {
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(focusChange ->
                            LiveDebugLogger.d("AudioFocus changed: " + focusChange), mainHandler)
                    .build();
            int res = audioManager.requestAudioFocus(focusRequest);
            LiveDebugLogger.d("AudioFocus requested (USAGE_VOICE_COMMUNICATION): result=" + res);
        } catch (Exception e) {
            Log.w(TAG, "Failed requesting audio focus", e);
        }
    }

    private void abandonVoiceAudioFocus() {
        AudioFocusRequest req = this.focusRequest;
        this.focusRequest = null;
        if (req != null) {
            try {
                audioManager.abandonAudioFocusRequest(req);
            } catch (Exception ignored) {
            }
        }
    }

    private void registerDeviceCallback() {
        if (deviceCallback != null) {
            return;
        }
        deviceCallback = new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                synchronized (VoiceAudioSessionManager.this) {
                    if (active) {
                        updateCommunicationRoute();
                    }
                }
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                synchronized (VoiceAudioSessionManager.this) {
                    if (active) {
                        updateCommunicationRoute();
                    }
                }
            }
        };
        try {
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);
        } catch (Exception e) {
            Log.w(TAG, "Could not register AudioDeviceCallback", e);
        }
    }

    private void unregisterDeviceCallback() {
        AudioDeviceCallback cb = this.deviceCallback;
        this.deviceCallback = null;
        if (cb != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(cb);
            } catch (Exception ignored) {
            }
        }
    }

    private void updateCommunicationRoute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            updateRouteApi31();
        } else {
            updateRouteLegacy();
        }
    }

    private void updateRouteApi31() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        try {
            List<AudioDeviceInfo> devices = audioManager.getAvailableCommunicationDevices();
            AudioDeviceInfo preferred = pickBestCommunicationDevice(devices);
            if (preferred != null) {
                boolean ok = audioManager.setCommunicationDevice(preferred);
                LiveDebugLogger.d("Audio route (API 31+): mode=" + audioManager.getMode()
                        + ", selected=" + describeDeviceType(preferred.getType())
                        + ", setOk=" + ok);
            } else {
                LiveDebugLogger.w("Audio route (API 31+): no matching communication device in "
                        + devices.size() + " available devices");
            }
        } catch (Exception e) {
            Log.w(TAG, "updateRouteApi31 failed", e);
            LiveDebugLogger.w("updateRouteApi31 failed", e);
        }
    }

    @Nullable
    private static AudioDeviceInfo pickBestCommunicationDevice(@NonNull List<AudioDeviceInfo> devices) {
        AudioDeviceInfo wiredOrUsb = null;
        AudioDeviceInfo bluetooth = null;
        AudioDeviceInfo speaker = null;

        for (AudioDeviceInfo d : devices) {
            int type = d.getType();
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                if (wiredOrUsb == null) {
                    wiredOrUsb = d;
                }
            } else if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    && type == AudioDeviceInfo.TYPE_HEARING_AID)) {
                if (bluetooth == null) {
                    bluetooth = d;
                }
            } else if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                speaker = d;
            }
        }

        if (wiredOrUsb != null) {
            return wiredOrUsb;
        }
        if (bluetooth != null) {
            return bluetooth;
        }
        return speaker;
    }

    private void updateRouteLegacy() {
        boolean hasHeadset = hasExternalHeadsetLegacy();
        boolean useSpeaker = !hasHeadset;
        setSpeakerphoneOnLegacy(useSpeaker);
        LiveDebugLogger.d("Audio route (legacy): mode=" + audioManager.getMode()
                + ", externalHeadset=" + hasHeadset
                + ", speakerphoneOn=" + useSpeaker);
    }

    private boolean hasExternalHeadsetLegacy() {
        try {
            AudioDeviceInfo[] outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : outputs) {
                int type = d.getType();
                if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || type == AudioDeviceInfo.TYPE_USB_HEADSET
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private boolean isSpeakerphoneOnCompat() {
        return audioManager.isSpeakerphoneOn();
    }

    @SuppressWarnings("deprecation")
    private void setSpeakerphoneOnLegacy(boolean on) {
        try {
            audioManager.setSpeakerphoneOn(on);
        } catch (Exception e) {
            Log.w(TAG, "setSpeakerphoneOn(" + on + ") failed", e);
        }
    }

    @NonNull
    private static String describeDeviceType(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:
                return "BUILTIN_EARPIECE";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                return "BUILTIN_SPEAKER";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                return "WIRED_HEADSET";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                return "WIRED_HEADPHONES";
            case AudioDeviceInfo.TYPE_USB_HEADSET:
                return "USB_HEADSET";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                return "BLUETOOTH_SCO";
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                return "BLE_HEADSET";
            case AudioDeviceInfo.TYPE_HEARING_AID:
                return "HEARING_AID";
            default:
                return "TYPE_" + type;
        }
    }
}
