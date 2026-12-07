#!/usr/bin/env python3
"""Test Sherpa's exact input, metadata-only adaptation and lossy control on Linux."""
import argparse
import json
import subprocess
import sys
import tempfile
from importlib.metadata import version
from pathlib import Path

from benchmark import PHRASES, PROFILE, RATE, limit_address_space, verified_config

METADATA = dict(model_type="vits", comment="piper", language="Russian", voice="ru",
                version="1", has_espeak="1", has_g2pw="0", n_speakers="1", sample_rate="22050")


def native_probe(model, tokens, batch):
    limit_address_space()
    import numpy as np
    import sherpa_onnx as sherpa
    from piper.voice import ESPEAK_DATA_DIR

    vits = sherpa.OfflineTtsVitsModelConfig(model=model, tokens=tokens, data_dir=str(ESPEAK_DATA_DIR),
                                          noise_scale=PROFILE["noise_scale"], length_scale=PROFILE["length_scale"],
                                          noise_scale_w=PROFILE["noise_w_scale"])
    tts = sherpa.OfflineTts(sherpa.OfflineTtsConfig(
        model=sherpa.OfflineTtsModelConfig(vits=vits, num_threads=1, provider="cpu"), max_num_sentences=1))

    def inspect(audio):
        samples = np.asarray(audio.samples)
        if audio.sample_rate != RATE or not 0 < len(samples) <= RATE * 15 or not np.isfinite(samples).all():
            raise ValueError("invalid native output")
        peak = np.max(np.abs(samples))
        if peak < 1e-8:
            raise ValueError("silent native output")
        pcm = (samples / peak * PROFILE["volume"] * 32767).astype(np.int16)
        pcm.fill(0)
        return len(pcm)

    counts = [inspect(tts.generate(phrase, sid=0, speed=1.0)) for phrase in (PHRASES if batch else PHRASES[1:2])]
    callbacks = {}
    if batch:
        for result in (0, 1):
            chunks = []

            def callback(pcm, progress):
                chunks.append(len(pcm))
                return result

            audio = tts.generate(PHRASES[0], sid=0, speed=1.0, callback=callback)
            callbacks[result] = {"chunks": len(chunks), "returned_frames": inspect(audio)}
    print(json.dumps({"validated": len(counts), "sample_rate": RATE, "callbacks": callbacks}))


def invoke(model, tokens, batch=False):
    result = subprocess.run([sys.executable, __file__, "--native", str(model), str(tokens), "batch" if batch else "one"],
                            capture_output=True, text=True, timeout=55, check=False)
    if result.returncode == 0:
        return {"exit": 0, **json.loads(result.stdout)}
    if "'sample_rate' does not exist in the metadata" in result.stderr:
        reason = "missing_sample_rate_metadata"
    elif "ReadTokens" in result.stderr and "Error when reading tokens" in result.stderr:
        reason = "unsupported_token"
    else:
        reason = "native_failure"
    return {"exit": result.returncode, "reason": reason}


def fixtures_using_omitted_symbols(data, omitted):
    from piper import PiperVoice
    from piper.config import PiperConfig

    # Piper's phonemizer does not need an inference session.
    voice = PiperVoice(session=None, config=PiperConfig.from_dict(data), use_tashkeel=False)
    return [index for index, phrase in enumerate(PHRASES, 1)
            if any(token in omitted for sentence in voice.phonemize(phrase) for token in sentence)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--config", type=Path, required=True)
    args = parser.parse_args()
    data = verified_config(args.model, args.config)
    if version("sherpa-onnx") != "1.13.4" or version("onnx") != "1.22.0" or version("piper-tts") != "1.8.0":
        parser.error("Use pinned probe dependencies")
    import onnx

    symbols = data["phoneme_id_map"]
    if any(len(ids) != 1 for ids in symbols.values()):
        parser.error("Target token table cannot represent multi-ID entries")
    omitted = {token for token in symbols if len(token) != 1}
    with tempfile.TemporaryDirectory(prefix="denis-sherpa-") as name:
        directory = Path(name)
        tokens = directory / "tokens.txt"
        tokens.write_text("".join(f"{token} {ids[0]}\n" for token, ids in symbols.items()), encoding="utf-8")
        original = invoke(args.model, tokens)

        model = onnx.load(args.model)
        graph = model.graph.SerializeToString()
        onnx.helper.set_model_props(model, METADATA)
        if model.graph.SerializeToString() != graph:
            raise ValueError("Unexpected graph modification")
        derived = directory / "metadata.onnx"
        onnx.save(model, derived)
        exact_tokens = invoke(derived, tokens)

        tokens.write_text("".join(f"{token} {ids[0]}\n" for token, ids in symbols.items() if len(token) == 1),
                          encoding="utf-8")
        lossy = invoke(derived, tokens, batch=True)
    report = {"environment": "Linux host", "pristine": original, "metadata_and_exact_tokens": exact_tokens,
              "lossy_control": {**lossy, "omitted_symbols": len(omitted),
                                "piper_fixtures_using_omitted_symbols": fixtures_using_omitted_symbols(data, omitted)}}
    print(json.dumps(report, indent=2))
    return 0 if (original.get("reason"), exact_tokens.get("reason"), lossy["exit"]) == (
        "missing_sample_rate_metadata", "unsupported_token", 0) else 1


if __name__ == "__main__":
    if len(sys.argv) == 5 and sys.argv[1] == "--native":
        native_probe(sys.argv[2], sys.argv[3], sys.argv[4] == "batch")
    else:
        sys.exit(main())
