package com.desmond.cloudcore;

/** Host benchmark adapter using the same PCM processing code as Android. */
final class AudioTransform {
    public static void main(String[] args) throws Exception {
        byte[] input = System.in.readNBytes(PcmClip.MAX_BYTES + 1);
        try (var source = new PcmClip(input, input.length);
             var prepared = args[0].equals("PAD_EDGES") ? PcmPreparation.padEdges(source)
                     : PcmPreparation.apply(source, PcmPreparation.Profile.valueOf(args[0]))) {
            prepared.writeChunk(System.out, 0, prepared.length);
        }
    }
}
