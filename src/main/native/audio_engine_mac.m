/*
 * Copyright (c) 2026 Marco Morosi
 *
 * Licensed under the EUPL, Version 1.2 or - as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */

/*
 * Module: native/audio_engine (macOS)
 *
 * What this Mac plays, through ScreenCaptureKit (macOS 12.3 and later): no
 * virtual driver. The sound of this program itself is excluded, so the
 * receiver's own sound never loops back.
 *
 *   SCStream -> one serial queue -> ring buffer -> mac_engine_read()
 *
 * The ring is a static buffer: a callback still running while the capture
 * stops can never write into freed memory. It is wiped when the capture
 * stops, and so is every temporary buffer. Nothing is printed unless
 * debugging was asked for (ae_debug_on in audio_engine.c).
 */

#import <Foundation/Foundation.h>
#import <ScreenCaptureKit/ScreenCaptureKit.h>
#import <AVFoundation/AVFoundation.h>
#import <CoreAudio/CoreAudio.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <time.h>

extern int ae_debug_on(void);

/* ------------------------------------------------------------------------
 * Ring buffer: one writer (the serial queue), one reader (mac_engine_read)
 * --------------------------------------------------------------------- */

#define RING_SHORTS (1u << 19)  /* about 5 s of 48 kHz stereo */
#define RING_MASK (RING_SHORTS - 1u)

static int16_t g_ring[RING_SHORTS];
static uint64_t g_write_pos = 0;
static uint64_t g_read_pos = 0;
static int g_accepting = 0;  /* atomic: the callback drops everything while 0 */

static void wipe(void *p, size_t n) {
    if (p == NULL || n == 0) return;
    volatile unsigned char *b = (volatile unsigned char *) p;
    while (n--) *b++ = 0;
}

static void ring_write(const int16_t *src, size_t n) {
    uint64_t wp = __atomic_load_n(&g_write_pos, __ATOMIC_RELAXED);
    for (size_t i = 0; i < n; i++) g_ring[(wp + i) & RING_MASK] = src[i];
    __atomic_store_n(&g_write_pos, wp + n, __ATOMIC_RELEASE);
}

/* Copies n samples when that many are there. Far behind, it jumps close to live. */
static int ring_read(int16_t *dst, size_t n) {
    uint64_t rp = __atomic_load_n(&g_read_pos, __ATOMIC_RELAXED);
    uint64_t wp = __atomic_load_n(&g_write_pos, __ATOMIC_ACQUIRE);
    uint64_t available = wp - rp;
    if (available < n) return 0;
    if (available > (uint64_t) n * 10u || available > RING_SHORTS) rp = wp - (uint64_t) n * 2u;
    for (size_t i = 0; i < n; i++) dst[i] = g_ring[(rp + i) & RING_MASK];
    __atomic_store_n(&g_read_pos, rp + n, __ATOMIC_RELEASE);
    return 1;
}

static void ring_clear(void) {
    wipe(g_ring, sizeof(g_ring));
    __atomic_store_n(&g_read_pos, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&g_write_pos, 0, __ATOMIC_RELEASE);
}

/* ------------------------------------------------------------------------
 * State
 * --------------------------------------------------------------------- */

static char g_mac_error[512] = {0};
static int g_mac_initialized = 0;
static __strong id g_stream = nil;
static __strong id g_delegate = nil;
static dispatch_queue_t g_queue = NULL;
static int g_generation = 0;  /* atomic: a start that was given up on never starts later */

static void mac_set_error(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_mac_error, sizeof(g_mac_error), fmt, ap);
    va_end(ap);
    if (ae_debug_on()) fprintf(stderr, "[AudioEngine] %s\n", g_mac_error);
}

static int16_t to_s16(float f) {
    int32_t v = (int32_t) (f * 32768.0f);
    if (v > 32767) v = 32767;
    if (v < -32768) v = -32768;
    return (int16_t) v;
}

/* ------------------------------------------------------------------------
 * The stream's output
 * --------------------------------------------------------------------- */

API_AVAILABLE(macos(12.3))
@interface WfssSoundOutput : NSObject <SCStreamOutput, SCStreamDelegate>
@end

@implementation WfssSoundOutput

- (void)stream:(SCStream *)stream didOutputSampleBuffer:(CMSampleBufferRef)sampleBuffer ofType:(SCStreamOutputType)type {
    (void) stream;
    if (type != SCStreamOutputTypeAudio) return;
    if (!__atomic_load_n(&g_accepting, __ATOMIC_ACQUIRE)) return;
    if (!CMSampleBufferIsValid(sampleBuffer)) return;

    CMFormatDescriptionRef desc = CMSampleBufferGetFormatDescription(sampleBuffer);
    const AudioStreamBasicDescription *asbd = CMAudioFormatDescriptionGetStreamBasicDescription(desc);
    if (asbd == NULL || asbd->mBytesPerFrame == 0) return;

    int src_ch = (int) asbd->mChannelsPerFrame;
    if (src_ch <= 0) return;
    int is_float = (asbd->mFormatFlags & kAudioFormatFlagIsFloat) != 0;
    int is_packed = (asbd->mFormatFlags & kAudioFormatFlagIsPacked) != 0;
    int non_interleaved = (asbd->mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0;

    CMItemCount frames = CMSampleBufferGetNumSamples(sampleBuffer);
    if (frames <= 0 || frames > 192000) return;
    size_t n_frames = (size_t) frames;
    size_t tmp_bytes = n_frames * 2 * sizeof(int16_t);
    int16_t *tmp = (int16_t *) calloc(n_frames * 2, sizeof(int16_t));
    if (tmp == NULL) return;

    if (non_interleaved && is_float) {
        /* One buffer per channel. */
        size_t list_size = 0;
        CMBlockBufferRef retained = NULL;
        OSStatus st = CMSampleBufferGetAudioBufferListWithRetainedBlockBuffer(
            sampleBuffer, &list_size, NULL, 0, kCFAllocatorDefault, kCFAllocatorDefault,
            kCMSampleBufferFlag_AudioBufferList_Assure16ByteAlignment, NULL);
        AudioBufferList *list = (st == noErr && list_size > 0) ? (AudioBufferList *) calloc(1, list_size) : NULL;
        if (list != NULL) {
            st = CMSampleBufferGetAudioBufferListWithRetainedBlockBuffer(
                sampleBuffer, &list_size, list, list_size, kCFAllocatorDefault, kCFAllocatorDefault,
                kCMSampleBufferFlag_AudioBufferList_Assure16ByteAlignment, &retained);
        }
        if (list != NULL && st == noErr && list->mNumberBuffers >= 1 && list->mBuffers[0].mData != NULL) {
            const float *ch0 = (const float *) list->mBuffers[0].mData;
            const float *ch1 = (list->mNumberBuffers >= 2 && list->mBuffers[1].mData != NULL)
                ? (const float *) list->mBuffers[1].mData : ch0;
            size_t have0 = list->mBuffers[0].mDataByteSize / sizeof(float);
            size_t have1 = (ch1 == ch0) ? have0 : list->mBuffers[1].mDataByteSize / sizeof(float);
            size_t have = have0 < have1 ? have0 : have1;
            if (have < n_frames) n_frames = have;
            for (size_t f = 0; f < n_frames; f++) {
                tmp[f * 2] = to_s16(ch0[f]);
                tmp[f * 2 + 1] = to_s16(ch1[f]);
            }
        } else {
            n_frames = 0;
        }
        if (list != NULL) free(list);
        if (retained != NULL) CFRelease(retained);
    } else {
        /* Interleaved: one block of bytes. */
        CMBlockBufferRef block = CMSampleBufferGetDataBuffer(sampleBuffer);
        size_t total = 0;
        char *data = NULL;
        if (block == NULL || CMBlockBufferGetDataPointer(block, 0, NULL, &total, &data) != kCMBlockBufferNoErr || data == NULL) {
            n_frames = 0;
        } else {
            size_t have = total / asbd->mBytesPerFrame;
            if (have < n_frames) n_frames = have;
            if (is_float) {
                const float *fp = (const float *) data;
                for (size_t f = 0; f < n_frames; f++) {
                    float l = fp[f * src_ch];
                    tmp[f * 2] = to_s16(l);
                    tmp[f * 2 + 1] = to_s16(src_ch >= 2 ? fp[f * src_ch + 1] : l);
                }
            } else if (is_packed && asbd->mBitsPerChannel == 16) {
                const int16_t *sp = (const int16_t *) data;
                for (size_t f = 0; f < n_frames; f++) {
                    tmp[f * 2] = sp[f * src_ch];
                    tmp[f * 2 + 1] = src_ch >= 2 ? sp[f * src_ch + 1] : sp[f * src_ch];
                }
            } else {
                n_frames = 0;  /* a format ScreenCaptureKit does not use: dropped */
            }
        }
    }

    if (n_frames > 0 && __atomic_load_n(&g_accepting, __ATOMIC_ACQUIRE)) ring_write(tmp, n_frames * 2);
    wipe(tmp, tmp_bytes);
    free(tmp);
}

- (void)stream:(SCStream *)stream didStopWithError:(NSError *)error {
    (void) stream;
    if (error != nil) mac_set_error("the sound capture stopped: %s", [[error localizedDescription] UTF8String]);
}

@end

/* ------------------------------------------------------------------------
 * Called from audio_engine.c
 * --------------------------------------------------------------------- */

void mac_engine_stop(void);

/* Stops the stream, waiting for it so no callback is left running. */
static void stop_stream(void) {
    __atomic_add_fetch(&g_generation, 1, __ATOMIC_ACQ_REL);
    __atomic_store_n(&g_accepting, 0, __ATOMIC_RELEASE);
    id stream = g_stream;
    g_stream = nil;
    if (stream != nil) {
        if (@available(macOS 12.3, *)) {
            dispatch_semaphore_t done = dispatch_semaphore_create(0);
            [(SCStream *) stream stopCaptureWithCompletionHandler:^(NSError *e) {
                (void) e;
                dispatch_semaphore_signal(done);
            }];
            dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, (int64_t) (2 * NSEC_PER_SEC)));
        }
    }
    /* Whatever the queue still had to run, it runs now: then nothing writes any more. */
    if (g_queue != NULL) dispatch_sync(g_queue, ^{});
    g_delegate = nil;
    ring_clear();
}

jboolean mac_engine_start(int sample_rate, int channels, int buffer_frames) {
    if (@available(macOS 12.3, *)) {
        if (g_mac_initialized) mac_engine_stop();
        g_mac_error[0] = '\0';
        ring_clear();
        if (g_queue == NULL) {
            dispatch_queue_attr_t attr = dispatch_queue_attr_make_with_qos_class(DISPATCH_QUEUE_SERIAL, QOS_CLASS_USER_INTERACTIVE, 0);
            g_queue = dispatch_queue_create("wfss.sound", attr);
        }

        dispatch_semaphore_t ready = dispatch_semaphore_create(0);
        __block int started = 0;
        int generation = __atomic_add_fetch(&g_generation, 1, __ATOMIC_ACQ_REL);

        [SCShareableContent getShareableContentWithCompletionHandler:^(SCShareableContent *content, NSError *error) {
            if (__atomic_load_n(&g_generation, __ATOMIC_ACQUIRE) != generation) {
                dispatch_semaphore_signal(ready);
                return;
            }
            if (error != nil || content == nil) {
                mac_set_error("the sound cannot be captured (is Screen Recording allowed in System Settings?): %s",
                              error != nil ? [[error localizedDescription] UTF8String] : "no content");
                dispatch_semaphore_signal(ready);
                return;
            }
            SCDisplay *display = content.displays.firstObject;
            if (display == nil) {
                mac_set_error("no display found");
                dispatch_semaphore_signal(ready);
                return;
            }
            SCContentFilter *filter = [[SCContentFilter alloc] initWithDisplay:display excludingWindows:@[]];
            SCStreamConfiguration *cfg = [[SCStreamConfiguration alloc] init];
            cfg.capturesAudio = YES;
            cfg.excludesCurrentProcessAudio = YES;
            cfg.sampleRate = sample_rate;
            cfg.channelCount = channels;
            if (buffer_frames > 0) cfg.minimumFrameInterval = CMTimeMake(buffer_frames, sample_rate);
            /* Only the sound matters here: the smallest picture. */
            cfg.width = 2;
            cfg.height = 2;

            WfssSoundOutput *output = [[WfssSoundOutput alloc] init];
            SCStream *stream = [[SCStream alloc] initWithFilter:filter configuration:cfg delegate:output];
            NSError *addError = nil;
            if (![stream addStreamOutput:output type:SCStreamOutputTypeAudio sampleHandlerQueue:g_queue error:&addError]) {
                mac_set_error("the sound output could not be added: %s", [[addError localizedDescription] UTF8String]);
                dispatch_semaphore_signal(ready);
                return;
            }
            g_delegate = output;
            g_stream = stream;
            __atomic_store_n(&g_accepting, 1, __ATOMIC_RELEASE);
            [stream startCaptureWithCompletionHandler:^(NSError *startError) {
                if (startError != nil) {
                    mac_set_error("the sound capture did not start: %s", [[startError localizedDescription] UTF8String]);
                } else {
                    started = 1;
                }
                dispatch_semaphore_signal(ready);
            }];
        }];

        long timed_out = dispatch_semaphore_wait(ready, dispatch_time(DISPATCH_TIME_NOW, (int64_t) (5 * NSEC_PER_SEC)));
        if (timed_out != 0 || !started) {
            if (timed_out != 0) mac_set_error("the sound capture did not answer in time");
            stop_stream();
            return JNI_FALSE;
        }
        g_mac_initialized = 1;
        return JNI_TRUE;
    }
    mac_set_error("capturing the sound needs macOS 12.3 or later");
    return JNI_FALSE;
}

/* Fills out with `frames` stereo frames when they are there within about 50 ms. */
jint mac_engine_read(int16_t *out, int frames) {
    if (!g_mac_initialized || frames <= 0) return 0;
    size_t n = (size_t) frames * 2;
    if (n > RING_SHORTS / 2) n = RING_SHORTS / 2;
    for (int attempt = 0; attempt < 50; attempt++) {
        if (ring_read(out, n)) return (jint) (n / 2);
        struct timespec ts = {0, 1000000L};
        nanosleep(&ts, NULL);
    }
    return 0;
}

void mac_engine_stop(void) {
    if (!g_mac_initialized && g_stream == nil) return;
    g_mac_initialized = 0;
    stop_stream();
}

void mac_engine_get_error(char *buf, int size) {
    if (buf == NULL || size <= 0) return;
    snprintf(buf, (size_t) size, "%s", g_mac_error);
}
