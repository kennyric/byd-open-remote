package com.bydwatch.companion.ui;

import android.media.MediaCodec;
import android.media.MediaFormat;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
public class TimelapseExporterTimingTest {

    private static final int FPS = TimelapseExporter.FPS;
    private static final int FIFTEEN_SECONDS_FRAMES = 15 * FPS;

    @Test
    public void framePtsUsMatchesFloorIndexOverFpsForAll450FramesAndEos() {
        long previous = -1L;
        for (int index = 0; index < FIFTEEN_SECONDS_FRAMES; index++) {
            long expected = (long) Math.floor(index * 1_000_000d / FPS);
            long actual = TimelapseExporter.framePtsUs(index, FPS);
            assertEquals("PTS mismatch at frame " + index, expected, actual);
            assertTrue("PTS must strictly increase at frame " + index, actual > previous);
            if (index > 0) {
                long delta = actual - previous;
                assertTrue("Unexpected frame delta " + delta + " at frame " + index,
                        delta == 33_333L || delta == 33_334L);
            }
            previous = actual;
        }
        assertEquals(0L, TimelapseExporter.framePtsUs(0, FPS));
        assertEquals(33_333L, TimelapseExporter.framePtsUs(1, FPS));
        assertEquals(66_666L, TimelapseExporter.framePtsUs(2, FPS));
        assertEquals(100_000L, TimelapseExporter.framePtsUs(3, FPS));
        assertEquals(14_966_666L, TimelapseExporter.framePtsUs(449, FPS));
        assertEquals(15_000_000L, TimelapseExporter.framePtsUs(450, FPS));
    }

    @Test
    public void framePtsUsSupportsOtherDurationsAndRejectsInvalidArguments() {
        assertEquals(5_000_000L, TimelapseExporter.framePtsUs(5 * FPS, FPS));
        assertEquals(10_000_000L, TimelapseExporter.framePtsUs(10 * FPS, FPS));
        assertEquals(30_000_000L, TimelapseExporter.framePtsUs(30 * FPS, FPS));
        assertEquals(60_000_000L, TimelapseExporter.framePtsUs(60 * FPS, FPS));
        assertEquals(120_000_000L, TimelapseExporter.framePtsUs(120 * FPS, FPS));
        assertEquals(41_666L, TimelapseExporter.framePtsUs(1, 24));
        assertEquals(16_666L, TimelapseExporter.framePtsUs(1, 60));

        try {
            TimelapseExporter.framePtsUs(-1, FPS);
            fail("expected IllegalArgumentException for negative index");
        } catch (IllegalArgumentException expected) {
        }
        try {
            TimelapseExporter.framePtsUs(0, 0);
            fail("expected IllegalArgumentException for zero fps");
        } catch (IllegalArgumentException expected) {
        }
        try {
            TimelapseExporter.framePtsUs(0, -30);
            fail("expected IllegalArgumentException for negative fps");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void driftedWallClockPtsStillProducesExactFifteenSecondTimeline() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(FIFTEEN_SECONDS_FRAMES, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(1_000_000_000L, new byte[]{0x01}, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);

        // Simulate ~51 ms/frame (~23 s wall-clock duration) with jitter.
        long codecPtsUs = 500_000L;
        int trackIndex = -1;
        for (int i = 0; i < FIFTEEN_SECONDS_FRAMES; i++) {
            codecPtsUs += (i % 7 == 0) ? 120_000L : 40_000L;
            int flags = (i % 30 == 0) ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            encoder.enqueueFrame(codecPtsUs, new byte[]{(byte) i}, 0, flags);
            trackIndex = TimelapseExporter.drain(encoder, muxer, trackIndex, timeline, scratch, 0L);
        }
        // Final wall-clock time is well past 20 s.
        assertTrue("fixture must simulate >20s wall clock, was " + codecPtsUs,
                codecPtsUs > 20_000_000L);

        // Encoder emits a separate empty EOS with a bogus 25s timestamp.
        encoder.enqueueFrame(25_000_000L, new byte[0], 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        trackIndex = TimelapseExporter.drainUntilEos(
                encoder, muxer, trackIndex, timeline, scratch, 10_000L, 1_000_000_000L);
        timeline.finish(muxer, trackIndex);

        assertEquals(FIFTEEN_SECONDS_FRAMES, timeline.writtenFrames());
        assertEquals(FIFTEEN_SECONDS_FRAMES + 1, muxer.samples.size());
        for (int i = 0; i < FIFTEEN_SECONDS_FRAMES; i++) {
            RecordedSample sample = muxer.samples.get(i);
            assertEquals("sample " + i + " PTS",
                    TimelapseExporter.framePtsUs(i, FPS), sample.ptsUs);
            assertEquals("sample " + i + " size", 1, sample.size);
        }
        RecordedSample eos = muxer.samples.get(FIFTEEN_SECONDS_FRAMES);
        assertEquals(0, eos.size);
        assertEquals(0, eos.offset);
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, eos.flags);
        assertEquals(15_000_000L, eos.ptsUs);
        assertEquals(encoder.queuedBuffers, encoder.releasedBuffers);
    }

    @Test
    public void holdRemainsInsideTheFifteenSecondTimeline() {
        int hold = TimelapseExporter.holdFrames(FIFTEEN_SECONDS_FRAMES, FPS);
        int animation = TimelapseExporter.animationFrames(FIFTEEN_SECONDS_FRAMES, FPS);
        assertEquals(60, hold);
        assertEquals(390, animation);
        assertEquals(FIFTEEN_SECONDS_FRAMES, animation + hold);

        assertTrue(TimelapseExporter.travelProgress(animation - 2, FIFTEEN_SECONDS_FRAMES, FPS) < 1f);
        assertEquals(1f,
                TimelapseExporter.travelProgress(animation - 1, FIFTEEN_SECONDS_FRAMES, FPS), 0f);
        assertEquals(1f,
                TimelapseExporter.travelProgress(animation, FIFTEEN_SECONDS_FRAMES, FPS), 0f);
        assertEquals(1f,
                TimelapseExporter.travelProgress(FIFTEEN_SECONDS_FRAMES - 1,
                        FIFTEEN_SECONDS_FRAMES, FPS), 0f);

        assertEquals(12_966_666L, TimelapseExporter.framePtsUs(animation - 1, FPS));
        assertEquals(13_000_000L, TimelapseExporter.framePtsUs(animation, FPS));
        assertEquals(14_966_666L, TimelapseExporter.framePtsUs(FIFTEEN_SECONDS_FRAMES - 1, FPS));
        assertEquals(15_000_000L, TimelapseExporter.framePtsUs(FIFTEEN_SECONDS_FRAMES, FPS));
    }

    @Test
    public void frameIndexDoesNotResetAcrossMultipleDrainCalls() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(FIFTEEN_SECONDS_FRAMES, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        encoder.enqueueFormatChanged();
        int trackIndex = TimelapseExporter.drain(encoder, muxer, -1, timeline, scratch, 0L);
        assertTrue(trackIndex >= 0);

        // Interleave empty drains, single-frame drains, and batched drains.
        int enqueued = 0;
        long pts = 0L;
        int[] batchSizes = {0, 1, 0, 5, 17, 0, 12, 40, 100, 275};
        for (int batch : batchSizes) {
            for (int i = 0; i < batch; i++) {
                pts += 70_000L;
                encoder.enqueueFrame(pts, new byte[]{(byte) enqueued}, 0, 0);
                enqueued++;
            }
            trackIndex = TimelapseExporter.drain(encoder, muxer, trackIndex, timeline, scratch, 0L);
            assertEquals(enqueued, timeline.writtenFrames());
        }
        assertEquals(FIFTEEN_SECONDS_FRAMES, enqueued);

        encoder.enqueueFrame(pts + 50_000L, new byte[0], 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        trackIndex = TimelapseExporter.drain(encoder, muxer, trackIndex, timeline, scratch, 0L);
        timeline.finish(muxer, trackIndex);

        for (int i = 0; i < FIFTEEN_SECONDS_FRAMES; i++) {
            assertEquals(TimelapseExporter.framePtsUs(i, FPS), muxer.samples.get(i).ptsUs);
        }
        assertEquals(15_000_000L, muxer.samples.get(FIFTEEN_SECONDS_FRAMES).ptsUs);
    }

    @Test
    public void codecConfigAndEmptyBuffersAreSkippedWithoutAffectingOrderOrCount() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(3, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        encoder.enqueueFormatChanged();
        // Config and empty buffers carry huge bogus PTS values; must not poison reorder check.
        encoder.enqueueFrame(999_000_000L, new byte[]{0x7f, 0x7e}, 0,
                MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
        encoder.enqueueFrame(888_000_000L, new byte[0], 0, 0);
        encoder.enqueueFrame(1_000L, new byte[]{1}, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME);
        encoder.enqueueFrame(777_000_000L, new byte[0], 0, 0);
        encoder.enqueueFrame(2_000L, new byte[]{2}, 0, 0);
        encoder.enqueueFrame(666_000_000L, new byte[]{0x55}, 0,
                MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
        encoder.enqueueFrame(3_000L, new byte[]{3}, 0, 0);
        encoder.enqueueFrame(555_000_000L, new byte[0], 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);

        int trackIndex = TimelapseExporter.drain(encoder, muxer, -1, timeline, scratch, 0L);
        timeline.finish(muxer, trackIndex);

        assertTrue(timeline.eosSeen());
        assertEquals(3, timeline.writtenFrames());
        assertEquals(4, muxer.samples.size());
        assertEquals(0L, muxer.samples.get(0).ptsUs);
        assertEquals(33_333L, muxer.samples.get(1).ptsUs);
        assertEquals(66_666L, muxer.samples.get(2).ptsUs);
        assertEquals(100_000L, muxer.samples.get(3).ptsUs);
        assertEquals(0, muxer.samples.get(3).size);
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, muxer.samples.get(3).flags);
        assertArrayEquals(new byte[]{1}, muxer.samples.get(0).bytes);
        assertArrayEquals(new byte[]{2}, muxer.samples.get(1).bytes);
        assertArrayEquals(new byte[]{3}, muxer.samples.get(2).bytes);
        assertEquals(encoder.queuedBuffers, encoder.releasedBuffers);
    }

    @Test
    public void preservesOffsetsSizesPayloadAndFlagsAndHandlesDataBearingEos() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(2, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        byte[] raw0 = {9, 8, 7, 10, 20, 30, 40, 6, 5};
        byte[] raw1 = {1, 2, 50, 60, 70, 3};

        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(10_000L, raw0, 3, 4, MediaCodec.BUFFER_FLAG_KEY_FRAME);
        encoder.enqueueFrame(90_000L, raw1, 2, 3,
                MediaCodec.BUFFER_FLAG_KEY_FRAME | MediaCodec.BUFFER_FLAG_END_OF_STREAM);

        int trackIndex = TimelapseExporter.drain(encoder, muxer, -1, timeline, scratch, 0L);
        timeline.finish(muxer, trackIndex);

        assertEquals(2, timeline.writtenFrames());
        assertTrue(timeline.eosSeen());
        assertEquals(3, muxer.samples.size());

        RecordedSample s0 = muxer.samples.get(0);
        assertEquals(3, s0.offset);
        assertEquals(4, s0.size);
        assertEquals(0L, s0.ptsUs);
        assertEquals(MediaCodec.BUFFER_FLAG_KEY_FRAME, s0.flags);
        assertArrayEquals(new byte[]{10, 20, 30, 40}, s0.bytes);

        RecordedSample s1 = muxer.samples.get(1);
        assertEquals(2, s1.offset);
        assertEquals(3, s1.size);
        assertEquals(33_333L, s1.ptsUs);
        assertEquals(MediaCodec.BUFFER_FLAG_KEY_FRAME, s1.flags);
        assertArrayEquals(new byte[]{50, 60, 70}, s1.bytes);

        RecordedSample eos = muxer.samples.get(2);
        assertEquals(0, eos.offset);
        assertEquals(0, eos.size);
        assertEquals(66_666L, eos.ptsUs);
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, eos.flags);
    }

    @Test
    public void rejectsReorderedEncodedFrameAndReleasesBuffer() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(3, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(100_000L, new byte[]{1}, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME);
        encoder.enqueueFrame(200_000L, new byte[]{2}, 0, 0);
        encoder.enqueueFrame(150_000L, new byte[]{3}, 0, 0);

        try {
            TimelapseExporter.drain(encoder, muxer, -1, timeline, scratch, 0L);
            fail("expected IllegalStateException for out-of-order PTS");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("out-of-order"));
        }
        assertEquals(encoder.queuedBuffers, encoder.releasedBuffers);
    }

    @Test
    public void acceptsNonDecreasingEqualCodecPtsWithMonotonicFramePts() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(2, FPS);
        MediaCodec.BufferInfo scratch = new MediaCodec.BufferInfo();

        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(50_000L, new byte[]{1}, 0, 0);
        encoder.enqueueFrame(50_000L, new byte[]{2}, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);

        int trackIndex = TimelapseExporter.drain(encoder, muxer, -1, timeline, scratch, 0L);
        timeline.finish(muxer, trackIndex);

        assertEquals(0L, muxer.samples.get(0).ptsUs);
        assertEquals(33_333L, muxer.samples.get(1).ptsUs);
        assertEquals(66_666L, muxer.samples.get(2).ptsUs);
    }

    @Test
    public void rejectsZeroFramesTooFewFramesAndTooManyFrames() {
        // Zero frames, no track.
        RecordingMuxer noTrackMuxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline noTrack =
                new TimelapseExporter.FixedFrameTimeline(10, FPS);
        noTrack.markEosSeen();
        try {
            noTrack.finish(noTrackMuxer, -1);
            fail("expected failure when no track was added");
        } catch (IllegalStateException expected) {
        }

        // Zero frames, track added, EOS received.
        FakeEncoder zeroEncoder = new FakeEncoder();
        RecordingMuxer zeroMuxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline zeroTimeline =
                new TimelapseExporter.FixedFrameTimeline(10, FPS);
        zeroEncoder.enqueueFormatChanged();
        zeroEncoder.enqueueFrame(0L, new byte[0], 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        int zeroTrack = TimelapseExporter.drain(zeroEncoder, zeroMuxer, -1, zeroTimeline,
                new MediaCodec.BufferInfo(), 0L);
        try {
            zeroTimeline.finish(zeroMuxer, zeroTrack);
            fail("expected failure for zero written frames");
        } catch (IllegalStateException expected) {
        }
        assertTrue(zeroMuxer.samples.isEmpty());

        // Too few frames (2 of 3).
        FakeEncoder shortEncoder = new FakeEncoder();
        RecordingMuxer shortMuxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline shortTimeline =
                new TimelapseExporter.FixedFrameTimeline(3, FPS);
        shortEncoder.enqueueFormatChanged();
        shortEncoder.enqueueFrame(1_000L, new byte[]{1}, 0, 0);
        shortEncoder.enqueueFrame(2_000L, new byte[]{2}, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        int shortTrack = TimelapseExporter.drain(shortEncoder, shortMuxer, -1, shortTimeline,
                new MediaCodec.BufferInfo(), 0L);
        try {
            shortTimeline.finish(shortMuxer, shortTrack);
            fail("expected failure for short frame count");
        } catch (IllegalStateException expected) {
        }

        // Too many frames (3 when only 2 expected).
        FakeEncoder extraEncoder = new FakeEncoder();
        RecordingMuxer extraMuxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline extraTimeline =
                new TimelapseExporter.FixedFrameTimeline(2, FPS);
        extraEncoder.enqueueFormatChanged();
        extraEncoder.enqueueFrame(1_000L, new byte[]{1}, 0, 0);
        extraEncoder.enqueueFrame(2_000L, new byte[]{2}, 0, 0);
        extraEncoder.enqueueFrame(3_000L, new byte[]{3}, 0, 0);
        try {
            TimelapseExporter.drain(extraEncoder, extraMuxer, -1, extraTimeline,
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for extra frame");
        } catch (IllegalStateException expected) {
        }
        assertEquals(extraEncoder.queuedBuffers, extraEncoder.releasedBuffers);
    }

    @Test
    public void rejectsSampleBeforeFormatChangeDuplicateFormatPartialNullAndNegativeSize() {
        // Sample before format change.
        FakeEncoder earlySample = new FakeEncoder();
        earlySample.enqueueFrame(1_000L, new byte[]{1}, 0, 0);
        try {
            TimelapseExporter.drain(earlySample, new RecordingMuxer(), -1,
                    new TimelapseExporter.FixedFrameTimeline(1, FPS),
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for sample before format change");
        } catch (IllegalStateException expected) {
        }
        assertEquals(earlySample.queuedBuffers, earlySample.releasedBuffers);

        // Duplicate format change.
        FakeEncoder dupFormat = new FakeEncoder();
        dupFormat.enqueueFormatChanged();
        dupFormat.enqueueFormatChanged();
        try {
            TimelapseExporter.drain(dupFormat, new RecordingMuxer(), -1,
                    new TimelapseExporter.FixedFrameTimeline(1, FPS),
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for duplicate format change");
        } catch (IllegalStateException expected) {
        }

        // Partial frame.
        FakeEncoder partial = new FakeEncoder();
        partial.enqueueFormatChanged();
        partial.enqueueFrame(1_000L, new byte[]{1}, 0, MediaCodec.BUFFER_FLAG_PARTIAL_FRAME);
        try {
            TimelapseExporter.drain(partial, new RecordingMuxer(), -1,
                    new TimelapseExporter.FixedFrameTimeline(1, FPS),
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for partial frame");
        } catch (IllegalStateException expected) {
        }
        assertEquals(partial.queuedBuffers, partial.releasedBuffers);

        // Null output buffer with non-zero size.
        FakeEncoder nullBuf = new FakeEncoder();
        nullBuf.enqueueFormatChanged();
        nullBuf.enqueueNullBuffer(1_000L, 4, 0);
        try {
            TimelapseExporter.drain(nullBuf, new RecordingMuxer(), -1,
                    new TimelapseExporter.FixedFrameTimeline(1, FPS),
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for null output buffer");
        } catch (IllegalStateException expected) {
        }
        assertEquals(nullBuf.queuedBuffers, nullBuf.releasedBuffers);

        // Negative buffer size.
        FakeEncoder negSize = new FakeEncoder();
        negSize.enqueueFormatChanged();
        negSize.enqueueNullBuffer(1_000L, -1, 0);
        try {
            TimelapseExporter.drain(negSize, new RecordingMuxer(), -1,
                    new TimelapseExporter.FixedFrameTimeline(1, FPS),
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected failure for negative buffer size");
        } catch (IllegalStateException expected) {
        }
        assertEquals(negSize.queuedBuffers, negSize.releasedBuffers);
    }

    @Test
    public void configBufferWithEosFlagSkipsWritingAndMarksEos() {
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(1, FPS);

        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(1_000L, new byte[]{42}, 0, 0);
        encoder.enqueueFrame(9_000L, new byte[]{1, 2}, 0,
                MediaCodec.BUFFER_FLAG_CODEC_CONFIG | MediaCodec.BUFFER_FLAG_END_OF_STREAM);

        int track = TimelapseExporter.drain(encoder, muxer, -1, timeline,
                new MediaCodec.BufferInfo(), 0L);
        timeline.finish(muxer, track);

        assertTrue(timeline.eosSeen());
        assertEquals(2, muxer.samples.size());
        assertArrayEquals(new byte[]{42}, muxer.samples.get(0).bytes);
        assertEquals(0, muxer.samples.get(1).size);
        assertEquals(33_333L, muxer.samples.get(1).ptsUs);
        assertEquals(encoder.queuedBuffers, encoder.releasedBuffers);
    }

    @Test
    public void drainUntilEosStopsImmediatelyAndTimesOutWithoutTruncating() {
        FakeEncoder immediate = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(1, FPS);
        immediate.enqueueFormatChanged();
        immediate.enqueueFrame(1_000L, new byte[]{7}, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);

        long start = System.nanoTime();
        int track = TimelapseExporter.drainUntilEos(
                immediate, muxer, -1, timeline, new MediaCodec.BufferInfo(),
                10_000L, 5_000_000_000L);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(timeline.eosSeen());
        assertTrue("drainUntilEos must not wait for a fixed sleep, took " + elapsedMs + "ms",
                elapsedMs < 200L);
        assertEquals(2, immediate.dequeueCalls);
        timeline.finish(muxer, track);

        // Missing EOS must fail instead of returning a truncated file.
        FakeEncoder stalled = new FakeEncoder();
        TimelapseExporter.FixedFrameTimeline stalledTimeline =
                new TimelapseExporter.FixedFrameTimeline(1, FPS);
        stalled.enqueueFormatChanged();
        stalled.enqueueFrame(1_000L, new byte[]{7}, 0, 0);
        try {
            TimelapseExporter.drainUntilEos(
                    stalled, new RecordingMuxer(), -1, stalledTimeline,
                    new MediaCodec.BufferInfo(), 0L, 1_000_000L);
            fail("expected timeout failure when EOS never arrives");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Timed out"));
        }
    }

    @Test
    public void finishRequiresEosSeen() {
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(1, FPS);
        FakeEncoder encoder = new FakeEncoder();
        RecordingMuxer muxer = new RecordingMuxer();
        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(1_000L, new byte[]{1}, 0, 0);
        int track = TimelapseExporter.drain(encoder, muxer, -1, timeline,
                new MediaCodec.BufferInfo(), 0L);

        try {
            timeline.finish(muxer, track);
            fail("expected failure when EOS was not seen");
        } catch (IllegalStateException expected) {
        }
    }

    @Test
    public void drainReleasesOutputBufferWhenMuxerWriteThrows() {
        FakeEncoder encoder = new FakeEncoder();
        TimelapseExporter.FixedFrameTimeline timeline =
                new TimelapseExporter.FixedFrameTimeline(1, FPS);
        encoder.enqueueFormatChanged();
        encoder.enqueueFrame(1_000L, new byte[]{1}, 0, 0);

        TimelapseExporter.MuxerSink failingMuxer = new TimelapseExporter.MuxerSink() {
            @Override
            public int addTrack(MediaFormat format) {
                return 0;
            }

            @Override
            public void start() {
            }

            @Override
            public void writeSampleData(int trackIndex, ByteBuffer byteBuf,
                                        MediaCodec.BufferInfo info) {
                throw new RuntimeException("disk full");
            }
        };

        try {
            TimelapseExporter.drain(encoder, failingMuxer, -1, timeline,
                    new MediaCodec.BufferInfo(), 0L);
            fail("expected RuntimeException from muxer");
        } catch (RuntimeException expected) {
            assertEquals("disk full", expected.getMessage());
        }
        assertEquals(encoder.queuedBuffers, encoder.releasedBuffers);
    }

    @Test
    public void cleanupIncompleteOutputDeletesOnlyFailedMuxerOutputs() throws Exception {
        File incomplete = File.createTempFile("timelapse-incomplete-", ".mp4");
        try {
            TimelapseExporter.cleanupIncompleteOutput(incomplete, false, true);
            assertFalse("incomplete file must be deleted on failure", incomplete.exists());
        } finally {
            incomplete.delete();
        }

        File preExisting = File.createTempFile("timelapse-preexisting-", ".mp4");
        try {
            TimelapseExporter.cleanupIncompleteOutput(preExisting, false, false);
            assertTrue("file must not be deleted when muxer was never created",
                    preExisting.exists());
        } finally {
            preExisting.delete();
        }

        File finished = File.createTempFile("timelapse-finished-", ".mp4");
        try {
            TimelapseExporter.cleanupIncompleteOutput(finished, true, true);
            assertTrue("completed file must be kept", finished.exists());
        } finally {
            finished.delete();
        }
    }

    private static final class RecordedSample {
        final int trackIndex;
        final int offset;
        final int size;
        final long ptsUs;
        final int flags;
        final byte[] bytes;

        RecordedSample(int trackIndex, int offset, int size, long ptsUs, int flags, byte[] bytes) {
            this.trackIndex = trackIndex;
            this.offset = offset;
            this.size = size;
            this.ptsUs = ptsUs;
            this.flags = flags;
            this.bytes = bytes;
        }
    }

    private static final class RecordingMuxer implements TimelapseExporter.MuxerSink {
        int trackCount;
        int startCalls;
        final List<RecordedSample> samples = new ArrayList<>();

        @Override
        public int addTrack(MediaFormat format) {
            return trackCount++;
        }

        @Override
        public void start() {
            startCalls++;
        }

        @Override
        public void writeSampleData(int trackIndex, ByteBuffer byteBuf,
                                    MediaCodec.BufferInfo info) {
            byte[] copy = new byte[info.size];
            if (info.size > 0) {
                ByteBuffer dup = byteBuf.duplicate();
                dup.position(info.offset);
                dup.limit(info.offset + info.size);
                dup.get(copy);
            }
            samples.add(new RecordedSample(trackIndex, info.offset, info.size,
                    info.presentationTimeUs, info.flags, copy));
        }
    }

    private static final class FakeOutput {
        final int status;
        final long ptsUs;
        final int offset;
        final int size;
        final int flags;
        final ByteBuffer buffer;

        FakeOutput(int status, long ptsUs, int offset, int size, int flags, ByteBuffer buffer) {
            this.status = status;
            this.ptsUs = ptsUs;
            this.offset = offset;
            this.size = size;
            this.flags = flags;
            this.buffer = buffer;
        }
    }

    private static final class FakeEncoder implements TimelapseExporter.EncoderSource {
        private final Deque<FakeOutput> queue = new ArrayDeque<>();
        private final List<ByteBuffer> activeBuffers = new ArrayList<>();
        int queuedBuffers;
        int releasedBuffers;
        int dequeueCalls;

        void enqueueFormatChanged() {
            queue.add(new FakeOutput(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED, 0L, 0, 0, 0, null));
        }

        void enqueueFrame(long ptsUs, byte[] data, int offset, int flags) {
            enqueueFrame(ptsUs, data, offset, data.length - offset, flags);
        }

        void enqueueFrame(long ptsUs, byte[] data, int offset, int size, int flags) {
            ByteBuffer buf = ByteBuffer.wrap(Arrays.copyOf(data, data.length));
            int index = activeBuffers.size();
            activeBuffers.add(buf);
            queuedBuffers++;
            queue.add(new FakeOutput(index, ptsUs, offset, size, flags, buf));
        }

        void enqueueNullBuffer(long ptsUs, int size, int flags) {
            int index = activeBuffers.size();
            activeBuffers.add(null);
            queuedBuffers++;
            queue.add(new FakeOutput(index, ptsUs, 0, size, flags, null));
        }

        @Override
        public int dequeueOutputBuffer(MediaCodec.BufferInfo info, long timeoutUs) {
            dequeueCalls++;
            FakeOutput next = queue.poll();
            if (next == null) {
                return MediaCodec.INFO_TRY_AGAIN_LATER;
            }
            if (next.status >= 0) {
                info.set(next.offset, next.size, next.ptsUs, next.flags);
            }
            return next.status;
        }

        @Override
        public MediaFormat getOutputFormat() {
            return MediaFormat.createVideoFormat("video/avc",
                    TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);
        }

        @Override
        public ByteBuffer getOutputBuffer(int index) {
            return activeBuffers.get(index);
        }

        @Override
        public void releaseOutputBuffer(int index, boolean render) {
            releasedBuffers++;
        }
    }
}
