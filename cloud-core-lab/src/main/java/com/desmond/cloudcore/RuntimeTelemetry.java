package com.desmond.cloudcore;

import android.content.Context;
import android.os.BatteryManager;
import java.util.EnumMap;

final class RuntimeTelemetry {
    record Report(AdaptiveAsrRuntime.Snapshot lifecycle, RuntimeTelemetry requests, RuntimeTelemetry preloads) {}

    record Energy(long chargeUah, long energyNwh) {
        static Energy read(Context context) {
            try {
                var battery = context.getSystemService(BatteryManager.class);
                if (battery != null && !battery.isCharging()) {
                    return new Energy(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
                            battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER));
                }
            } catch (RuntimeException unavailable) { /* The counters are optional on Android. */ }
            return new Energy(-1, -1);
        }
    }

    final EnumMap<AdaptiveAsrRuntime.Outcome, Long> outcomes = new EnumMap<>(AdaptiveAsrRuntime.Outcome.class);
    final VoiceMetrics.Duration endToEnd = new VoiceMetrics.Duration();
    final VoiceMetrics.Duration workerQueue = new VoiceMetrics.Duration();
    final VoiceMetrics.Duration processCpu = new VoiceMetrics.Duration();
    long pssPeakKb = -1, pssSamples, chargeSamples, chargeDeltaUah, energySamples, energyDeltaNwh;
    int thermalPeak = -1;

    void addLoad(DualAsr.Load load, Energy before, Energy after) {
        processCpu.add(load.cpuMs());
        pssPeakKb = Math.max(pssPeakKb, load.pssPeakKb());
        pssSamples += load.samples();
        thermalPeak = Math.max(thermalPeak, load.thermalPeak());
        if (after.chargeUah() > 0 && before.chargeUah() >= after.chargeUah()) {
            chargeSamples++;
            chargeDeltaUah += before.chargeUah() - after.chargeUah();
        }
        if (after.energyNwh() > 0 && before.energyNwh() >= after.energyNwh()) {
            energySamples++;
            energyDeltaNwh += before.energyNwh() - after.energyNwh();
        }
    }
}
