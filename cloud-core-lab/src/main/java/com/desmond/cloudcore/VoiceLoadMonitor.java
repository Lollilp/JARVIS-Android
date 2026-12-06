package com.desmond.cloudcore;

import android.content.Context;
import android.os.Debug;
import android.os.PowerManager;
import android.os.Process;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class VoiceLoadMonitor implements DualAsr.Monitor {
    private final PowerManager power;
    private final ScheduledExecutorService timer;
    private volatile int thermal = -1;

    VoiceLoadMonitor(Context context, ScheduledExecutorService timer) {
        power = context.getSystemService(PowerManager.class);
        this.timer = timer;
        readThermal();
    }

    @Override public boolean tooHot() { return thermal >= PowerManager.THERMAL_STATUS_SEVERE; }

    @Override public DualAsr.Measurement start() { return new Sample(); }

    private int readThermal() {
        try {
            thermal = power == null ? -1 : power.getCurrentThermalStatus();
        } catch (RuntimeException unavailable) {
            thermal = -1;
        }
        return thermal;
    }

    private static long pssKb() {
        try {
            long pss = Debug.getPss();
            return pss > 0 ? pss : -1;
        } catch (RuntimeException unavailable) {
            return -1;
        }
    }

    private final class Sample implements DualAsr.Measurement {
        private final long cpuBefore;
        private final long pssBefore = pssKb();
        private final int thermalBefore = readThermal();
        private final ScheduledFuture<?> polling;
        private long peakPss = pssBefore;
        private int peakThermal = thermalBefore;
        private int samples = pssBefore > 0 ? 1 : 0;
        private boolean finished;

        private Sample() {
            cpuBefore = Process.getElapsedCpuTime();
            polling = timer.scheduleWithFixedDelay(this::sample, 200, 200, TimeUnit.MILLISECONDS);
        }

        @Override public synchronized void sample() {
            if (finished) return;
            long pss = pssKb();
            peakPss = Math.max(peakPss, pss);
            if (pss > 0) samples++;
            peakThermal = Math.max(peakThermal, readThermal());
        }

        @Override public synchronized DualAsr.Load finish() {
            long cpu = Process.getElapsedCpuTime() - cpuBefore;
            sample();
            finished = true;
            polling.cancel(false);
            return new DualAsr.Load(cpu, pssBefore, peakPss, thermalBefore, peakThermal, samples);
        }
    }
}
