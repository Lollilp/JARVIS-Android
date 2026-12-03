package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;

/** Only fixed, allowlisted device operations. Never opens a camera or takes a picture. */
final class DeviceActions {
    private DeviceActions() {}
    static boolean locked(Context c) {
        KeyguardManager kg = c.getSystemService(KeyguardManager.class);
        return kg == null || kg.isKeyguardLocked() || kg.isDeviceLocked();
    }
    static boolean torch(Context c, boolean on) {
        if(on && locked(c)) return false;
        try {
            CameraManager cm = c.getSystemService(CameraManager.class);
            if(cm==null) return false;
            for(String id:cm.getCameraIdList()) {
                CameraCharacteristics ch=cm.getCameraCharacteristics(id);
                if(Boolean.TRUE.equals(ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))
                   && Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(ch.get(CameraCharacteristics.LENS_FACING))) {
                    cm.setTorchMode(id,on);
                    return true;
                }
            }
        } catch(Exception e) { L.e("DEVICE_TORCH_FAIL",e); }
        return false;
    }
    static boolean volume(Context c, boolean louder) {
        try {
            AudioManager am=c.getSystemService(AudioManager.class);
            if(am==null || am.isVolumeFixed())return false;
            int stream=AudioManager.STREAM_MUSIC;
            int before=am.getStreamVolume(stream);
            int target=Math.max(am.getStreamMinVolume(stream),Math.min(am.getStreamMaxVolume(stream),before+(louder?1:-1)));
            if(target==before) return true;
            am.setStreamVolume(stream,target,0);
            return am.getStreamVolume(stream)==target;
        } catch(Exception e) { L.e("DEVICE_VOLUME_FAIL",e); return false; }
    }
}
