package com.desmond.cloudcore;

import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

final class LocalZipformer implements DualAsr.Session {
    private static final String ROOT = "ru-zipformer/";
    private final OfflineRecognizer recognizer;

    LocalZipformer(AssetManager assets) {
        var features = new FeatureConfig(PcmClip.RATE, 80, 0f);
        var transducer = new OfflineTransducerModelConfig();
        transducer.setEncoder(ROOT + "encoder.int8.onnx");
        transducer.setDecoder(ROOT + "decoder.onnx");
        transducer.setJoiner(ROOT + "joiner.int8.onnx");
        var model = new OfflineModelConfig();
        model.setTransducer(transducer);
        model.setTokens(ROOT + "tokens.txt");
        model.setProvider("cpu");
        model.setNumThreads(1);
        model.setDebug(false);
        var config = new OfflineRecognizerConfig();
        config.setFeatConfig(features);
        config.setModelConfig(model);
        config.setDecodingMethod("greedy_search");
        recognizer = new OfflineRecognizer(assets, config);
    }

    @Override public String decode(PcmClip clip, BooleanSupplier stopped) throws IOException {
        if (stopped.getAsBoolean()) throw new IOException("Stopped");
        float[] samples = new float[clip.sampleCount()];
        try {
            for (int i = 0; i < samples.length; i++) samples[i] = clip.sample(i) / 32768f;
            var stream = recognizer.createStream();
            try {
                stream.acceptWaveform(samples, PcmClip.RATE);
                if (stopped.getAsBoolean()) throw new IOException("Stopped");
                recognizer.decode(stream);
                if (stopped.getAsBoolean()) throw new IOException("Stopped");
                return recognizer.getResult(stream).getText();
            } finally {
                stream.release();
            }
        } finally {
            Arrays.fill(samples, 0f);
        }
    }

    @Override public void close() { recognizer.release(); }
}
