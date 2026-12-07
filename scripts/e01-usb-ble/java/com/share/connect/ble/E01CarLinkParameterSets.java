package com.share.connect.ble;

import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.LinkedHashMap;

final class E01CarLinkParameterSets {
    static final int MAX_NAL_BYTES = 16 * 1024;
    private static final int MAX_CACHE_BYTES = 128 * 1024;
    private static final int VPS = 0;
    private static final int SPS = 1;
    private static final int PPS = 2;

    private final LinkedHashMap<Integer, Parameter> cached = new LinkedHashMap<>(8, 0.75f, true);
    private int cacheBytes;

    void clear() {
        cached.clear();
        cacheBytes = 0;
    }

    void remember(ByteBuffer frame, int start, int nal, int end, boolean hevc, int type, long unit) {
        int slot = hevc ? type - 32 : type - 6;
        if (slot < VPS || slot > PPS || (!hevc && slot == VPS)) return;
        try {
            Bits data = new Bits(frame, nal + (hevc ? 2 : 1), end);
            int id;
            int parent = -1;
            if (slot == VPS) {
                id = data.read(4);
            } else if (slot == PPS) {
                id = data.ue(hevc ? 63 : 255);
                parent = data.ue(hevc ? 15 : 31);
            } else if (hevc) {
                parent = data.read(4);
                skipProfileTierLevel(data);
                id = data.ue(15);
            } else {
                data.read(24);
                id = data.ue(31);
            }

            int key = cacheKey(slot, id);
            Parameter previous = cached.remove(key);
            if (previous != null) cacheBytes -= previous.bytes.length;
            int size = end - start;
            if (size > MAX_NAL_BYTES) return;
            while (cacheBytes + size > MAX_CACHE_BYTES) {
                Iterator<Parameter> oldest = cached.values().iterator();
                cacheBytes -= oldest.next().bytes.length;
                oldest.remove();
            }
            byte[] bytes = new byte[size];
            ByteBuffer source = frame.duplicate();
            source.position(start);
            source.get(bytes);
            cached.put(key, new Parameter(bytes, parent, unit));
            cacheBytes += size;
        } catch (IllegalArgumentException malformed) {
            // A truncated header cannot replace the last valid version of a parameter set.
        }
    }

    ByteBuffer completeKeyFrame(ByteBuffer frame, int nal, int insertAt, boolean hevc,
                                long unit, int maxFrameBytes) {
        try {
            Bits slice = new Bits(frame, nal + (hevc ? 2 : 1), frame.limit());
            if (hevc) {
                slice.read(2); // HEVC IRAP slice flags precede its PPS ID.
            } else {
                slice.ue(Integer.MAX_VALUE);
                slice.ue(9);
            }
            Parameter pps = cached.get(cacheKey(PPS, slice.ue(hevc ? 63 : 255)));
            if (pps == null) return null;
            Parameter sps = cached.get(cacheKey(SPS, pps.parent));
            if (sps == null) return null;
            Parameter vps = hevc ? cached.get(cacheKey(VPS, sps.parent)) : null;
            if (hevc && vps == null) return null;
            if (pps.unit == unit && sps.unit == unit && (vps == null || vps.unit == unit)) return frame;

            int total = frame.remaining() + pps.bytes.length + sps.bytes.length
                    + (vps == null ? 0 : vps.bytes.length);
            if (total > maxFrameBytes) return null;
            ByteBuffer complete = ByteBuffer.allocate(total);
            ByteBuffer source = frame.duplicate();
            source.limit(insertAt);
            complete.put(source);
            if (vps != null) complete.put(vps.bytes);
            complete.put(sps.bytes);
            complete.put(pps.bytes);
            source.limit(frame.limit());
            complete.put(source);
            complete.flip();
            return complete;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static int cacheKey(int slot, int id) {
        return (slot << 8) | id;
    }

    private static void skipProfileTierLevel(Bits data) {
        int subLayers = data.read(3);
        if (subLayers > 6) throw new IllegalArgumentException("Invalid HEVC sub-layer count");
        data.read(1);
        data.skip(96);
        int flags = data.read(2 * subLayers);
        if (subLayers > 0) data.skip(2 * (8 - subLayers));
        for (int i = subLayers - 1; i >= 0; i--) {
            int layer = (flags >>> (2 * i)) & 3;
            if ((layer & 2) != 0) data.skip(88);
            if ((layer & 1) != 0) data.skip(8);
        }
    }

    private static final class Parameter {
        final byte[] bytes;
        final int parent;
        final long unit;

        Parameter(byte[] bytes, int parent, long unit) {
            this.bytes = bytes;
            this.parent = parent;
            this.unit = unit;
        }
    }

    private static final class Bits {
        private final ByteBuffer data;
        private final int end;
        private int offset;
        private int zeroBytes;
        private int next;
        private int remaining;

        Bits(ByteBuffer data, int offset, int end) {
            this.data = data;
            this.offset = offset;
            this.end = end;
        }

        int read(int count) {
            int value = 0;
            for (int i = 0; i < count; i++) {
                if (remaining == 0) {
                    next = nextByte();
                    remaining = 8;
                }
                value = (value << 1) | ((next >>> --remaining) & 1);
            }
            return value;
        }

        void skip(int count) {
            while (count > 0) {
                int step = Math.min(24, count);
                read(step);
                count -= step;
            }
        }

        int ue(int limit) {
            int zeros = 0;
            while (read(1) == 0) {
                if (++zeros > 31) throw new IllegalArgumentException("Invalid Exp-Golomb value");
            }
            long value = (1L << zeros) - 1 + read(zeros);
            if (value > limit) throw new IllegalArgumentException("Exp-Golomb value outside range");
            return (int) value;
        }

        private int nextByte() {
            if (offset >= end) throw new IllegalArgumentException("Truncated NAL");
            int value = data.get(offset++) & 0xff;
            if (zeroBytes == 2 && value == 3) {
                if (offset >= end) throw new IllegalArgumentException("Truncated NAL escape");
                zeroBytes = 0;
                value = data.get(offset++) & 0xff;
            }
            zeroBytes = value == 0 ? Math.min(2, zeroBytes + 1) : 0;
            return value;
        }
    }
}
