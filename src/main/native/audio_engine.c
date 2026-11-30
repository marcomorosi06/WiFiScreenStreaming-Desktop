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
 * Module: native/audio_engine
 *
 * The loopback of the sound card: what this PC plays, as interleaved signed
 * 16-bit samples, for the WFAS transmitter. Nothing else: no microphone, no
 * virtual device, the volume is never touched.
 *  - Windows: WASAPI loopback of the default render device (a real device
 *    is preferred over a virtual cable).
 *  - Linux: the monitor of the default sink ("@DEFAULT_MONITOR@") through
 *    PulseAudio's simple API, which PipeWire answers too. The library is
 *    loaded at run time, so the program has no link-time dependency on it.
 *  - macOS: ScreenCaptureKit, in audio_engine_mac.m.
 *
 * The virtual cable mode (platform/AudioCable.kt) reads one output device
 * the person chose from a list, instead of what this PC plays by default:
 *  - Linux: the monitor of one PulseAudio / PipeWire sink (a null sink the
 *    person sends chosen programs to). The cable is created, if asked,
 *    through the same client API (module-null-sink, until the sound server
 *    restarts): no program is started for it either.
 *  - Windows: the loopback of one render endpoint, found by its name (the
 *    "CABLE Input" of VB-Audio Virtual Cable, say), never muted.
 *  - macOS reads its cable with ffmpeg, in Kotlin.
 * Only output devices are ever listed or opened here: never a microphone.
 *
 * With "mute this PC" (opt-in) the default output is muted while the
 * capture runs and restored afterwards, through the system's own audio API:
 * no other program is ever started, no shell is ever involved.
 *
 * Privacy: the samples live in a few buffers of this file, which are wiped
 * when the capture stops, and are copied into the Java array without any
 * copy made by the JVM. Nothing is written anywhere. Errors are kept for
 * nativeGetError(); they reach stderr only when debugging was asked for,
 * because a desktop session may keep the stderr of its programs in a log.
 *
 * JNI (class AudioEngine, no package):
 *   boolean nativeStart(int sampleRate, int channels, int bufferFrames, boolean muteRender, String device)
 *           device: null for what this PC plays; Linux: a source name (a sink's monitor);
 *           Windows: the name of a render endpoint, captured by loopback
 *   String  nativeListOutputs()  "name<TAB>description" lines of the output devices; null when they cannot be listed
 *   int     nativeSourceExists(String name)  Linux: 1 yes, 0 no; -1 cannot tell (no sound server, other systems)
 *   boolean nativeCreateCable(String sinkName)  Linux: a null sink of that name, unless one exists
 *   String  nativeLastError()                   the error of the last static call
 *   int     nativeRead(short[] out, int numSamples)  shorts written, 0 none yet, -1 error
 *   void    nativeStop()
 *   String  nativeGetError()
 *   void    nativeSetDebug(boolean on)
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdarg.h>

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  include <windows.h>
#else
#  include <pthread.h>
#  include <unistd.h>
#endif

/* ------------------------------------------------------------------------
 * Shared state
 * --------------------------------------------------------------------- */

static char g_last_error[512] = {0};
static volatile int g_debug = 0;
static int g_mute_render = 0;
static int g_channels_req = 2;

#define AE_LOG(...) do { if (g_debug) fprintf(stderr, __VA_ARGS__); } while (0)

/* Also used by audio_engine_mac.m; not exported from the library. */
#if defined(__GNUC__) && !defined(_WIN32)
__attribute__((visibility("hidden")))
#endif
int ae_debug_on(void) { return g_debug; }

static void set_error(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_last_error, sizeof(g_last_error), fmt, ap);
    va_end(ap);
    AE_LOG("[AudioEngine] %s\n", g_last_error);
}

/* Overwrites memory in a way the compiler may not drop. */
static void ae_wipe(void *p, size_t n) {
    if (p == NULL || n == 0) return;
#if defined(_WIN32)
    SecureZeroMemory(p, n);
#else
    volatile unsigned char *b = (volatile unsigned char *) p;
    while (n--) *b++ = 0;
#endif
}

/*
 * The buffer nativeRead fills before copying into the Java array. Owned by
 * this file, so it can be wiped: an array obtained with
 * GetShortArrayElements may be a copy made by the JVM, which nobody wipes.
 */
#define AE_MAX_READ_SHORTS (1 << 20)
static int16_t *g_read_buffer = NULL;
static int g_read_capacity = 0;  /* in shorts */

static int16_t *read_buffer(int shorts) {
    if (shorts <= g_read_capacity) return g_read_buffer;
    int16_t *made = (int16_t *) calloc((size_t) shorts, sizeof(int16_t));
    if (made == NULL) return NULL;
    if (g_read_buffer != NULL) {
        ae_wipe(g_read_buffer, (size_t) g_read_capacity * sizeof(int16_t));
        free(g_read_buffer);
    }
    g_read_buffer = made;
    g_read_capacity = shorts;
    return made;
}

static void release_read_buffer(void) {
    if (g_read_buffer != NULL) {
        ae_wipe(g_read_buffer, (size_t) g_read_capacity * sizeof(int16_t));
        free(g_read_buffer);
    }
    g_read_buffer = NULL;
    g_read_capacity = 0;
}


/* ========================================================================
 * Windows: WASAPI loopback
 * ===================================================================== */
#if defined(_WIN32)

#define COBJMACROS
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <endpointvolume.h>
#include <mmreg.h>
#include <ksmedia.h>
#include <propidl.h>
#include <functiondiscoverykeys_devpkey.h>

static const CLSID CLSID_MMDeviceEnumerator_local =
    {0xBCDE0395, 0xE52F, 0x467C, {0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E}};
static const IID IID_IMMDeviceEnumerator_local =
    {0xA95664D2, 0x9614, 0x4F35, {0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6}};
static const IID IID_IAudioClient_local =
    {0x1CB9AD4C, 0xDBFA, 0x4c32, {0xB1, 0x78, 0xC2, 0xF5, 0x68, 0xA7, 0x03, 0xB2}};
static const IID IID_IAudioCaptureClient_local =
    {0xC8ADBD64, 0xE71E, 0x48a0, {0xA4, 0xDE, 0x18, 0x5C, 0x39, 0x5C, 0xD3, 0x17}};
static const IID IID_IAudioEndpointVolume_local =
    {0x5CDF2C82, 0x841E, 0x4546, {0x97, 0x22, 0x0C, 0xF7, 0x40, 0x78, 0x22, 0x9A}};
/* PKEY_Device_FriendlyName, defined here so no import library has to provide it. */
static const PROPERTYKEY PKEY_Device_FriendlyName_local =
    {{0xA45C254E, 0xDF1C, 0x4EFD, {0x80, 0x20, 0x67, 0xD1, 0x46, 0xA8, 0x50, 0xE0}}, 14};

static IMMDeviceEnumerator *g_enumerator = NULL;
static IMMDevice *g_device = NULL;
static IAudioClient *g_audio_client = NULL;
static IAudioCaptureClient *g_capture_client = NULL;
static WAVEFORMATEX *g_mix_format = NULL;

static int g_initialized = 0;
static int g_com_ready = 0;  /* CoInitializeEx succeeded on this thread and must be balanced */
static int g_rate_req = 48000;
static int g_src_is_float = 0;
static int g_src_channels = 2;
static int g_src_rate = 48000;
static int g_src_bps = 16;

static volatile LONG g_stopping = 0;
static volatile LONG g_reading = 0;

/* Stereo frames waiting for the resampler, and frames read but not yet delivered. */
static double g_resample_pos = 0.0;
static int16_t *g_src_accum = NULL;
static int g_src_accum_cap = 0;
static int g_src_accum_len = 0;
static int16_t *g_pending = NULL;
static int g_pending_cap = 0;
static int g_pending_len = 0;

/* "Mute this PC": the endpoint, its state before, and whether this program changed it. */
static IAudioEndpointVolume *g_endpoint_volume = NULL;
static BOOL g_prev_mute_state = FALSE;
static int g_had_prev_mute_state = 0;
static int g_did_mute_endpoint = 0;
static volatile LONG g_atexit_registered = 0;
static volatile LONG g_safety_net_ran = 0;

/* Wipes and frees a heap buffer of samples. */
static void ae_free_samples(int16_t **buffer, int *capacity_frames, int channels) {
    if (*buffer != NULL) {
        ae_wipe(*buffer, (size_t) (*capacity_frames) * (size_t) channels * sizeof(int16_t));
        free(*buffer);
    }
    *buffer = NULL;
    *capacity_frames = 0;
}

static int grow_stereo(int16_t **buffer, int *capacity, int frames) {
    if (frames <= *capacity) return 1;
    int cap = (*capacity > 0) ? *capacity : 4096;
    while (cap < frames) {
        if (cap > (1 << 22)) return 0;
        cap *= 2;
    }
    int16_t *made = (int16_t *) calloc((size_t) cap * 2, sizeof(int16_t));
    if (made == NULL) return 0;
    if (*buffer != NULL) {
        memcpy(made, *buffer, (size_t) (*capacity) * 2 * sizeof(int16_t));
        ae_wipe(*buffer, (size_t) (*capacity) * 2 * sizeof(int16_t));
        free(*buffer);
    }
    *buffer = made;
    *capacity = cap;
    return 1;
}

/* At most one second waits: older frames are dropped, the stream stays live. */
static void pending_trim(int max_frames) {
    if (g_pending_len <= max_frames) return;
    int excess = g_pending_len - max_frames;
    memmove(g_pending, g_pending + (size_t) excess * 2, (size_t) (g_pending_len - excess) * 2 * sizeof(int16_t));
    g_pending_len -= excess;
    ae_wipe(g_pending + (size_t) g_pending_len * 2, (size_t) excess * 2 * sizeof(int16_t));
}

static int16_t float_to_s16(float f) {
    int32_t v = (int32_t) (f * 32768.0f);
    if (v > 32767) v = 32767;
    if (v < -32768) v = -32768;
    return (int16_t) v;
}

static void wasapi_stop(void);

static int is_virtual_device(const wchar_t *name) {
    static const wchar_t *keywords[] = {
        L"CABLE", L"VB-Audio", L"VB-CABLE", L"Voicemeeter",
        L"BlackHole", L"Virtual", L"Null", NULL
    };
    if (name == NULL) return 0;
    for (int i = 0; keywords[i] != NULL; i++) {
        if (wcsstr(name, keywords[i]) != NULL) return 1;
    }
    return 0;
}

/* The output device the person chose (virtual cable mode), by its name; empty for the default. */
static wchar_t g_wanted[128] = {0};

/* The friendly name of a device into out (empty when it has none). */
static void device_name(IMMDevice *dev, wchar_t *out, size_t size) {
    out[0] = L'\0';
    IPropertyStore *props = NULL;
    PROPVARIANT pv;
    PropVariantInit(&pv);
    if (SUCCEEDED(IMMDevice_OpenPropertyStore(dev, STGM_READ, &props)) && props != NULL) {
        if (SUCCEEDED(IPropertyStore_GetValue(props, &PKEY_Device_FriendlyName_local, &pv)) && pv.vt == VT_LPWSTR && pv.pwszVal != NULL) {
            wcsncpy(out, pv.pwszVal, size - 1);
            out[size - 1] = L'\0';
        }
    }
    PropVariantClear(&pv);
    if (props != NULL) IUnknown_Release((IUnknown *) props);
}

/* The active render endpoint with exactly that name, or NULL: never another one in its place. */
static IMMDevice *find_render_device(IMMDeviceEnumerator *enumerator, const wchar_t *wanted) {
    IMMDeviceCollection *collection = NULL;
    if (FAILED(IMMDeviceEnumerator_EnumAudioEndpoints(enumerator, eRender, DEVICE_STATE_ACTIVE, &collection)) || collection == NULL) {
        return NULL;
    }
    IMMDevice *found = NULL;
    UINT count = 0;
    IMMDeviceCollection_GetCount(collection, &count);
    for (UINT i = 0; i < count && found == NULL; i++) {
        IMMDevice *dev = NULL;
        if (FAILED(IMMDeviceCollection_Item(collection, i, &dev)) || dev == NULL) continue;
        wchar_t name[128];
        device_name(dev, name, 128);
        if (name[0] != L'\0' && wcscmp(name, wanted) == 0) {
            found = dev;
        } else {
            IUnknown_Release((IUnknown *) dev);
        }
    }
    IUnknown_Release((IUnknown *) collection);
    return found;
}

/* The names of the active render endpoints, as "name<TAB>name" lines; 0 when they cannot be listed. */
static int win_list_outputs(wchar_t *out, size_t size) {
    out[0] = L'\0';
    HRESULT hr = CoInitializeEx(NULL, COINIT_MULTITHREADED);
    int balance = SUCCEEDED(hr);
    if (FAILED(hr) && hr != RPC_E_CHANGED_MODE) return 0;
    IMMDeviceEnumerator *enumerator = NULL;
    int listed = 0;
    if (SUCCEEDED(CoCreateInstance(&CLSID_MMDeviceEnumerator_local, NULL, CLSCTX_ALL, &IID_IMMDeviceEnumerator_local, (void **) &enumerator))) {
        IMMDeviceCollection *collection = NULL;
        if (SUCCEEDED(IMMDeviceEnumerator_EnumAudioEndpoints(enumerator, eRender, DEVICE_STATE_ACTIVE, &collection)) && collection != NULL) {
            size_t used = 0;
            UINT count = 0;
            IMMDeviceCollection_GetCount(collection, &count);
            for (UINT i = 0; i < count; i++) {
                IMMDevice *dev = NULL;
                if (FAILED(IMMDeviceCollection_Item(collection, i, &dev)) || dev == NULL) continue;
                wchar_t name[128];
                device_name(dev, name, 128);
                IUnknown_Release((IUnknown *) dev);
                size_t n = wcslen(name);
                if (n == 0 || used + 2 * n + 3 >= size) continue;
                for (int copy = 0; copy < 2; copy++) {
                    for (size_t k = 0; k < n; k++) out[used++] = (name[k] == L'\t' || name[k] == L'\n') ? L' ' : name[k];
                    out[used++] = copy == 0 ? L'\t' : L'\n';
                }
                out[used] = L'\0';
            }
            IUnknown_Release((IUnknown *) collection);
            listed = 1;
        }
        IUnknown_Release((IUnknown *) enumerator);
    }
    if (balance) CoUninitialize();
    return listed;
}

/* The default render device, unless it is a virtual cable and a real one exists. */
static IMMDevice *pick_render_device(IMMDeviceEnumerator *enumerator) {
    IMMDevice *default_dev = NULL;
    IMMDevice *best_real = NULL;

    IMMDeviceEnumerator_GetDefaultAudioEndpoint(enumerator, eRender, eConsole, &default_dev);
    wchar_t *default_id = NULL;
    if (default_dev != NULL) IMMDevice_GetId(default_dev, &default_id);

    IMMDeviceCollection *collection = NULL;
    HRESULT hr = IMMDeviceEnumerator_EnumAudioEndpoints(enumerator, eRender, DEVICE_STATE_ACTIVE, &collection);
    if (FAILED(hr) || collection == NULL) {
        if (default_id != NULL) CoTaskMemFree(default_id);
        return default_dev;
    }

    UINT count = 0;
    IMMDeviceCollection_GetCount(collection, &count);
    for (UINT i = 0; i < count; i++) {
        IMMDevice *dev = NULL;
        if (FAILED(IMMDeviceCollection_Item(collection, i, &dev)) || dev == NULL) continue;

        IPropertyStore *props = NULL;
        PROPVARIANT pv;
        PropVariantInit(&pv);
        const wchar_t *name = NULL;
        if (SUCCEEDED(IMMDevice_OpenPropertyStore(dev, STGM_READ, &props)) && props != NULL) {
            if (SUCCEEDED(IPropertyStore_GetValue(props, &PKEY_Device_FriendlyName_local, &pv)) && pv.vt == VT_LPWSTR) {
                name = pv.pwszVal;
            }
        }
        int is_virtual = is_virtual_device(name);
        PropVariantClear(&pv);
        if (props != NULL) IUnknown_Release((IUnknown *) props);

        wchar_t *dev_id = NULL;
        IMMDevice_GetId(dev, &dev_id);
        int is_default = (default_id != NULL && dev_id != NULL && wcscmp(default_id, dev_id) == 0);
        if (dev_id != NULL) CoTaskMemFree(dev_id);

        if (!is_virtual && (is_default || best_real == NULL)) {
            if (best_real != NULL) IUnknown_Release((IUnknown *) best_real);
            best_real = dev;
        } else {
            IUnknown_Release((IUnknown *) dev);
        }
    }
    IUnknown_Release((IUnknown *) collection);
    if (default_id != NULL) CoTaskMemFree(default_id);

    if (best_real != NULL) {
        if (default_dev != NULL) IUnknown_Release((IUnknown *) default_dev);
        return best_real;
    }
    return default_dev;
}

/* Puts the mute back as it was, once, even when the program is closing. */
static void safety_net_restore_mute(void) {
    if (InterlockedCompareExchange(&g_safety_net_ran, 1, 0) != 0) return;
    IAudioEndpointVolume *volume = g_endpoint_volume;
    if (volume == NULL || !g_did_mute_endpoint) return;
    BOOL target = g_had_prev_mute_state ? g_prev_mute_state : FALSE;
    IAudioEndpointVolume_SetMute(volume, target, NULL);
}

static void atexit_safety_handler(void) {
    safety_net_restore_mute();
    if (g_endpoint_volume != NULL) {
        IUnknown_Release((IUnknown *) g_endpoint_volume);
        g_endpoint_volume = NULL;
    }
}

static void mute_render_endpoint(IMMDevice *device) {
    if (device == NULL) return;
    HRESULT hr = IMMDevice_Activate(device, &IID_IAudioEndpointVolume_local, CLSCTX_ALL, NULL, (void **) &g_endpoint_volume);
    if (FAILED(hr) || g_endpoint_volume == NULL) {
        g_endpoint_volume = NULL;
        AE_LOG("[AudioEngine] the output cannot be muted: 0x%08lX\n", (unsigned long) hr);
        return;
    }
    BOOL prev = FALSE;
    g_had_prev_mute_state = SUCCEEDED(IAudioEndpointVolume_GetMute(g_endpoint_volume, &prev)) ? 1 : 0;
    g_prev_mute_state = prev;
    if (g_had_prev_mute_state && prev) {
        g_did_mute_endpoint = 0;  /* already muted by the person: left alone */
        return;
    }
    if (SUCCEEDED(IAudioEndpointVolume_SetMute(g_endpoint_volume, TRUE, NULL))) {
        g_did_mute_endpoint = 1;
        g_safety_net_ran = 0;
        if (InterlockedCompareExchange(&g_atexit_registered, 1, 0) == 0) atexit(atexit_safety_handler);
    } else {
        g_did_mute_endpoint = 0;
    }
}

static void restore_render_endpoint_mute(void) {
    if (g_endpoint_volume == NULL) return;
    if (g_did_mute_endpoint && g_had_prev_mute_state) {
        IAudioEndpointVolume_SetMute(g_endpoint_volume, g_prev_mute_state, NULL);
    }
    InterlockedExchange(&g_safety_net_ran, 1);
    IUnknown_Release((IUnknown *) g_endpoint_volume);
    g_endpoint_volume = NULL;
    g_did_mute_endpoint = 0;
    g_had_prev_mute_state = 0;
}

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, LPVOID reserved) {
    (void) instance;
    (void) reserved;
    if (reason == DLL_PROCESS_DETACH) safety_net_restore_mute();
    return TRUE;
}

static jboolean wasapi_start(int sample_rate, int channels) {
    if (g_initialized) wasapi_stop();
    g_stopping = 0;

    HRESULT hr = CoInitializeEx(NULL, COINIT_MULTITHREADED);
    if (FAILED(hr) && hr != RPC_E_CHANGED_MODE) {
        set_error("COM could not start: 0x%08lX", (unsigned long) hr);
        return JNI_FALSE;
    }
    g_com_ready = SUCCEEDED(hr) ? 1 : 0;
    hr = CoCreateInstance(&CLSID_MMDeviceEnumerator_local, NULL, CLSCTX_ALL, &IID_IMMDeviceEnumerator_local, (void **) &g_enumerator);
    if (FAILED(hr)) { set_error("no audio device list: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    if (g_wanted[0] != L'\0') {
        g_device = find_render_device(g_enumerator, g_wanted);
        if (g_device == NULL) { set_error("the chosen output device is not there"); wasapi_stop(); return JNI_FALSE; }
    } else {
        g_device = pick_render_device(g_enumerator);
        if (g_device == NULL) { set_error("no output device found"); wasapi_stop(); return JNI_FALSE; }
    }

    /* A device the person chose is read as it is: it is never muted. */
    if (g_mute_render && g_wanted[0] == L'\0') mute_render_endpoint(g_device);

    hr = IMMDevice_Activate(g_device, &IID_IAudioClient_local, CLSCTX_ALL, NULL, (void **) &g_audio_client);
    if (FAILED(hr)) { set_error("the output device cannot be opened: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    hr = IAudioClient_GetMixFormat(g_audio_client, &g_mix_format);
    if (FAILED(hr)) { set_error("the output format is unknown: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    if (g_mix_format->wFormatTag == WAVE_FORMAT_EXTENSIBLE) {
        WAVEFORMATEXTENSIBLE *ext = (WAVEFORMATEXTENSIBLE *) g_mix_format;
        g_src_is_float = IsEqualGUID(&ext->SubFormat, &KSDATAFORMAT_SUBTYPE_IEEE_FLOAT);
    } else {
        g_src_is_float = (g_mix_format->wFormatTag == WAVE_FORMAT_IEEE_FLOAT);
    }
    g_src_channels = g_mix_format->nChannels > 0 ? g_mix_format->nChannels : 2;
    g_src_rate = (int) g_mix_format->nSamplesPerSec;
    g_src_bps = g_mix_format->wBitsPerSample;

    hr = IAudioClient_Initialize(g_audio_client, AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 2000000, 0, g_mix_format, NULL);
    if (FAILED(hr)) { set_error("the loopback cannot start: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    hr = IAudioClient_GetService(g_audio_client, &IID_IAudioCaptureClient_local, (void **) &g_capture_client);
    if (FAILED(hr)) { set_error("the loopback cannot be read: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    hr = IAudioClient_Start(g_audio_client);
    if (FAILED(hr)) { set_error("the loopback did not start: 0x%08lX", (unsigned long) hr); wasapi_stop(); return JNI_FALSE; }

    g_channels_req = channels;
    g_rate_req = sample_rate;
    g_resample_pos = 0.0;
    g_src_accum_len = 0;
    g_pending_len = 0;
    g_initialized = 1;
    return JNI_TRUE;
}

static int16_t fetch_sample(BYTE *data, UINT32 frame, int ch, DWORD flags) {
    if (data == NULL || (flags & AUDCLNT_BUFFERFLAGS_SILENT)) return 0;
    int src_ch = (ch < g_src_channels) ? ch : (g_src_channels - 1);
    if (g_src_is_float) {
        float *fp = (float *) data + (size_t) frame * g_src_channels;
        return float_to_s16(fp[src_ch]);
    }
    if (g_src_bps == 16) {
        int16_t *sp = (int16_t *) data + (size_t) frame * g_src_channels;
        return sp[src_ch];
    }
    if (g_src_bps == 32) {
        int32_t *sp = (int32_t *) data + (size_t) frame * g_src_channels;
        return (int16_t) (sp[src_ch] >> 16);
    }
    if (g_src_bps == 24) {
        BYTE *p = data + ((size_t) frame * g_src_channels + src_ch) * 3;
        int32_t v = (int32_t) (((uint32_t) p[0] << 8) | ((uint32_t) p[1] << 16) | ((uint32_t) p[2] << 24));
        return (int16_t) (v >> 16);
    }
    return 0;
}

/* Fills out with up to `frames` stereo frames. Returns the frames written. */
static int wasapi_read(int16_t *out, int frames) {
    InterlockedExchange(&g_reading, 1);
    if (!g_initialized || g_stopping || g_capture_client == NULL) {
        InterlockedExchange(&g_reading, 0);
        return 0;
    }

    int written = 0;
    int stereo = g_channels_req >= 2;
    int need_resample = (g_src_rate != g_rate_req) && g_rate_req > 0;
    double ratio = need_resample ? (double) g_src_rate / (double) g_rate_req : 1.0;
    int waited = 0;
    const int max_wait_ms = 2000;

    /* What was left over by the previous read goes first. */
    if (g_pending_len > 0 && frames > 0) {
        int take = (g_pending_len < frames) ? g_pending_len : frames;
        memcpy(out, g_pending, (size_t) take * 2 * sizeof(int16_t));
        written = take;
        int rest = g_pending_len - take;
        if (rest > 0) memmove(g_pending, g_pending + (size_t) take * 2, (size_t) rest * 2 * sizeof(int16_t));
        ae_wipe(g_pending + (size_t) rest * 2, (size_t) take * 2 * sizeof(int16_t));
        g_pending_len = rest;
    }

    while (written < frames && !g_stopping) {
        UINT32 packet = 0;
        if (FAILED(IAudioCaptureClient_GetNextPacketSize(g_capture_client, &packet))) break;
        if (packet == 0) {
            if (waited >= max_wait_ms) break;
            Sleep(1);
            waited++;
            continue;
        }
        waited = 0;

        BYTE *data = NULL;
        UINT32 available = 0;
        DWORD flags = 0;
        if (FAILED(IAudioCaptureClient_GetBuffer(g_capture_client, &data, &available, &flags, NULL, NULL))) break;

        if (!need_resample) {
            UINT32 f = 0;
            for (; f < available && written < frames; f++) {
                int16_t l = fetch_sample(data, f, 0, flags);
                int16_t r = stereo ? fetch_sample(data, f, 1, flags) : l;
                out[written * 2] = l;
                out[written * 2 + 1] = r;
                written++;
            }
            if (f < available) {
                int extra = (int) (available - f);
                if (grow_stereo(&g_pending, &g_pending_cap, g_pending_len + extra)) {
                    for (UINT32 k = f; k < available; k++) {
                        int16_t l = fetch_sample(data, k, 0, flags);
                        int16_t r = stereo ? fetch_sample(data, k, 1, flags) : l;
                        g_pending[(size_t) g_pending_len * 2] = l;
                        g_pending[(size_t) g_pending_len * 2 + 1] = r;
                        g_pending_len++;
                    }
                    pending_trim(g_rate_req > 0 ? g_rate_req : 48000);
                }
            }
        } else {
            if (!grow_stereo(&g_src_accum, &g_src_accum_cap, g_src_accum_len + (int) available)) {
                IAudioCaptureClient_ReleaseBuffer(g_capture_client, available);
                break;
            }
            for (UINT32 f = 0; f < available; f++) {
                int16_t l = fetch_sample(data, f, 0, flags);
                int16_t r = stereo ? fetch_sample(data, f, 1, flags) : l;
                g_src_accum[(size_t) (g_src_accum_len + (int) f) * 2] = l;
                g_src_accum[(size_t) (g_src_accum_len + (int) f) * 2 + 1] = r;
            }
            g_src_accum_len += (int) available;

            /* Linear interpolation to the rate asked for. */
            while (written < frames) {
                int idx = (int) g_resample_pos;
                if (idx + 1 >= g_src_accum_len) break;
                double frac = g_resample_pos - (double) idx;
                double lf = g_src_accum[idx * 2] * (1.0 - frac) + g_src_accum[(idx + 1) * 2] * frac;
                double rf = g_src_accum[idx * 2 + 1] * (1.0 - frac) + g_src_accum[(idx + 1) * 2 + 1] * frac;
                if (lf > 32767.0) lf = 32767.0;
                if (lf < -32768.0) lf = -32768.0;
                if (rf > 32767.0) rf = 32767.0;
                if (rf < -32768.0) rf = -32768.0;
                out[written * 2] = (int16_t) lf;
                out[written * 2 + 1] = (int16_t) rf;
                written++;
                g_resample_pos += ratio;
            }
            int consumed = (int) g_resample_pos;
            if (consumed > 0 && consumed <= g_src_accum_len) {
                int rest = g_src_accum_len - consumed;
                if (rest > 0) memmove(g_src_accum, g_src_accum + (size_t) consumed * 2, (size_t) rest * 2 * sizeof(int16_t));
                ae_wipe(g_src_accum + (size_t) rest * 2, (size_t) consumed * 2 * sizeof(int16_t));
                g_src_accum_len = rest;
                g_resample_pos -= (double) consumed;
                if (g_resample_pos < 0.0) g_resample_pos = 0.0;
            }
        }
        IAudioCaptureClient_ReleaseBuffer(g_capture_client, available);
    }

    InterlockedExchange(&g_reading, 0);
    return written;
}

static void wasapi_stop(void) {
    InterlockedExchange(&g_stopping, 1);
    while (g_reading) Sleep(1);
    g_initialized = 0;
    if (g_audio_client != NULL) IAudioClient_Stop(g_audio_client);
    while (g_reading) Sleep(1);

    ae_free_samples(&g_pending, &g_pending_cap, 2);
    g_pending_len = 0;
    ae_free_samples(&g_src_accum, &g_src_accum_cap, 2);
    g_src_accum_len = 0;

    if (g_capture_client != NULL) { IUnknown_Release((IUnknown *) g_capture_client); g_capture_client = NULL; }
    if (g_mix_format != NULL) { CoTaskMemFree(g_mix_format); g_mix_format = NULL; }
    if (g_audio_client != NULL) { IUnknown_Release((IUnknown *) g_audio_client); g_audio_client = NULL; }
    restore_render_endpoint_mute();
    if (g_device != NULL) { IUnknown_Release((IUnknown *) g_device); g_device = NULL; }
    if (g_enumerator != NULL) { IUnknown_Release((IUnknown *) g_enumerator); g_enumerator = NULL; }
    if (g_com_ready) {
        CoUninitialize();
        g_com_ready = 0;
    }
    InterlockedExchange(&g_stopping, 0);
}


/* ========================================================================
 * Linux: PulseAudio / PipeWire, loaded at run time
 * ===================================================================== */
#elif defined(__linux__)

#include <dlfcn.h>
#include <time.h>

/*
 * The few PulseAudio types this file needs, as the stable ABI defines them
 * (pulse/sample.h, channelmap.h, volume.h, introspect.h): no header and no
 * link-time dependency. Only the leading fields of pa_sink_info are
 * declared, and only read through a pointer the library gives.
 */
#define AE_PA_SAMPLE_S16LE 3
#define AE_PA_STREAM_RECORD 2
#define AE_PA_CHANNELS_MAX 32
#define AE_PA_CONTEXT_NOAUTOSPAWN 1
#define AE_PA_CONTEXT_READY 4
#define AE_PA_CONTEXT_FAILED 5
#define AE_PA_CONTEXT_TERMINATED 6
#define AE_PA_OPERATION_RUNNING 0

typedef struct { int format; uint32_t rate; uint8_t channels; } ae_pa_sample_spec;
typedef struct { uint32_t maxlength, tlength, prebuf, minreq, fragsize; } ae_pa_buffer_attr;
typedef struct { uint8_t channels; int map[AE_PA_CHANNELS_MAX]; } ae_pa_channel_map;
typedef struct { uint8_t channels; uint32_t values[AE_PA_CHANNELS_MAX]; } ae_pa_cvolume;
typedef struct {
    const char *name;
    uint32_t index;
    const char *description;
    ae_pa_sample_spec sample_spec;
    ae_pa_channel_map channel_map;
    uint32_t owner_module;
    ae_pa_cvolume volume;
    int mute;
} ae_pa_sink_info_head;

typedef void (*ae_pa_sink_info_cb)(void *context, const ae_pa_sink_info_head *info, int eol, void *user);
typedef void (*ae_pa_success_cb)(void *context, int success, void *user);

/* libpulse-simple: the capture itself. */
static void *g_libpulse_simple = NULL;
static void *(*fn_simple_new)(const char *, const char *, int, const char *, const char *,
                              const ae_pa_sample_spec *, const void *, const ae_pa_buffer_attr *, int *) = NULL;
static int (*fn_simple_read)(void *, void *, size_t, int *) = NULL;
static void (*fn_simple_free)(void *) = NULL;
static const char *(*fn_strerror)(int) = NULL;

/* libpulse: only to mute and unmute the output, when asked to. */
static void *g_libpulse = NULL;
static void *(*fn_mainloop_new)(void) = NULL;
static void *(*fn_mainloop_get_api)(void *) = NULL;
static int (*fn_mainloop_iterate)(void *, int, int *) = NULL;
static void (*fn_mainloop_free)(void *) = NULL;
static void *(*fn_context_new)(void *, const char *) = NULL;
static int (*fn_context_connect)(void *, const char *, int, const void *) = NULL;
static int (*fn_context_get_state)(void *) = NULL;
static void (*fn_context_disconnect)(void *) = NULL;
static void (*fn_context_unref)(void *) = NULL;
static void *(*fn_get_sink_info_by_name)(void *, const char *, ae_pa_sink_info_cb, void *) = NULL;
static void *(*fn_set_sink_mute_by_name)(void *, const char *, int, ae_pa_success_cb, void *) = NULL;
static void *(*fn_get_source_info_by_name)(void *, const char *, ae_pa_sink_info_cb, void *) = NULL;
static void *(*fn_load_module)(void *, const char *, const char *, void (*)(void *, uint32_t, void *), void *) = NULL;
static void *(*fn_get_sink_info_list)(void *, ae_pa_sink_info_cb, void *) = NULL;
static int (*fn_operation_get_state)(void *) = NULL;
static void (*fn_operation_unref)(void *) = NULL;

#define AE_LOAD(lib, fn, name) (*(void **) (&(fn)) = dlsym((lib), (name)))

static int load_libpulse_simple(void) {
    if (g_libpulse_simple != NULL) return 1;
    g_libpulse_simple = dlopen("libpulse-simple.so.0", RTLD_NOW | RTLD_LOCAL);
    if (g_libpulse_simple == NULL) {
        set_error("libpulse-simple.so.0 not found: install the PulseAudio client library "
                  "(Debian/Ubuntu: libpulse0, Fedora: pulseaudio-libs, Arch: libpulse), "
                  "which PipeWire answers as well");
        return 0;
    }
    AE_LOAD(g_libpulse_simple, fn_simple_new, "pa_simple_new");
    AE_LOAD(g_libpulse_simple, fn_simple_read, "pa_simple_read");
    AE_LOAD(g_libpulse_simple, fn_simple_free, "pa_simple_free");
    AE_LOAD(g_libpulse_simple, fn_strerror, "pa_strerror");
    if (fn_simple_new == NULL || fn_simple_read == NULL || fn_simple_free == NULL) {
        set_error("libpulse-simple.so.0 lacks the functions this program needs");
        dlclose(g_libpulse_simple);
        g_libpulse_simple = NULL;
        return 0;
    }
    return 1;
}

static int load_libpulse(void) {
    if (g_libpulse != NULL) return 1;
    g_libpulse = dlopen("libpulse.so.0", RTLD_NOW | RTLD_LOCAL);
    if (g_libpulse == NULL) return 0;
    AE_LOAD(g_libpulse, fn_mainloop_new, "pa_mainloop_new");
    AE_LOAD(g_libpulse, fn_mainloop_get_api, "pa_mainloop_get_api");
    AE_LOAD(g_libpulse, fn_mainloop_iterate, "pa_mainloop_iterate");
    AE_LOAD(g_libpulse, fn_mainloop_free, "pa_mainloop_free");
    AE_LOAD(g_libpulse, fn_context_new, "pa_context_new");
    AE_LOAD(g_libpulse, fn_context_connect, "pa_context_connect");
    AE_LOAD(g_libpulse, fn_context_get_state, "pa_context_get_state");
    AE_LOAD(g_libpulse, fn_context_disconnect, "pa_context_disconnect");
    AE_LOAD(g_libpulse, fn_context_unref, "pa_context_unref");
    AE_LOAD(g_libpulse, fn_get_sink_info_by_name, "pa_context_get_sink_info_by_name");
    /* For the virtual cable only; their absence does not stop the rest. */
    AE_LOAD(g_libpulse, fn_get_source_info_by_name, "pa_context_get_source_info_by_name");
    AE_LOAD(g_libpulse, fn_load_module, "pa_context_load_module");
    AE_LOAD(g_libpulse, fn_get_sink_info_list, "pa_context_get_sink_info_list");
    AE_LOAD(g_libpulse, fn_set_sink_mute_by_name, "pa_context_set_sink_mute_by_name");
    AE_LOAD(g_libpulse, fn_operation_get_state, "pa_operation_get_state");
    AE_LOAD(g_libpulse, fn_operation_unref, "pa_operation_unref");
    if (fn_mainloop_new == NULL || fn_mainloop_get_api == NULL || fn_mainloop_iterate == NULL ||
        fn_mainloop_free == NULL || fn_context_new == NULL || fn_context_connect == NULL ||
        fn_context_get_state == NULL || fn_context_disconnect == NULL || fn_context_unref == NULL ||
        fn_get_sink_info_by_name == NULL || fn_set_sink_mute_by_name == NULL ||
        fn_operation_get_state == NULL || fn_operation_unref == NULL) {
        dlclose(g_libpulse);
        g_libpulse = NULL;
        return 0;
    }
    return 1;
}

/* --- Muting the output: a short synchronous conversation with the sound server --- */

#define AE_PA_STEPS 2000  /* about two seconds at most */

typedef struct { void *loop; void *context; } ae_pa_session;

static void pa_session_step(ae_pa_session *s) {
    if (fn_mainloop_iterate(s->loop, 0, NULL) <= 0) usleep(1000);
}

static void pa_session_close(ae_pa_session *s) {
    if (s->context != NULL) {
        fn_context_disconnect(s->context);
        fn_context_unref(s->context);
        s->context = NULL;
    }
    if (s->loop != NULL) {
        fn_mainloop_free(s->loop);
        s->loop = NULL;
    }
}

/* Connects to the user's own sound server; never starts one. */
static int pa_session_open(ae_pa_session *s) {
    s->loop = NULL;
    s->context = NULL;
    if (!load_libpulse()) return 0;
    s->loop = fn_mainloop_new();
    if (s->loop == NULL) return 0;
    s->context = fn_context_new(fn_mainloop_get_api(s->loop), "WiFi Screen Streaming");
    if (s->context == NULL || fn_context_connect(s->context, NULL, AE_PA_CONTEXT_NOAUTOSPAWN, NULL) < 0) {
        pa_session_close(s);
        return 0;
    }
    for (int i = 0; i < AE_PA_STEPS; i++) {
        int state = fn_context_get_state(s->context);
        if (state == AE_PA_CONTEXT_READY) return 1;
        if (state == AE_PA_CONTEXT_FAILED || state == AE_PA_CONTEXT_TERMINATED) break;
        pa_session_step(s);
    }
    pa_session_close(s);
    return 0;
}

static void pa_session_wait(ae_pa_session *s, void *operation) {
    if (operation == NULL) return;
    for (int i = 0; i < AE_PA_STEPS && fn_operation_get_state(operation) == AE_PA_OPERATION_RUNNING; i++) {
        pa_session_step(s);
    }
    fn_operation_unref(operation);
}

typedef struct { int found; int mute; char name[256]; } ae_sink_state;

static void on_sink_info(void *context, const ae_pa_sink_info_head *info, int eol, void *user) {
    (void) context;
    ae_sink_state *state = (ae_sink_state *) user;
    if (eol != 0 || info == NULL || info->name == NULL) return;
    state->found = 1;
    state->mute = info->mute;
    snprintf(state->name, sizeof(state->name), "%s", info->name);
}

static void on_success(void *context, int success, void *user) {
    (void) context;
    *(int *) user = success ? 1 : -1;
}

/* The sink this program muted, by name: the one unmuted later, even if the default changed meanwhile. */
static char g_muted_sink[256] = {0};
static int g_linux_atexit_registered = 0;

static int set_sink_mute(ae_pa_session *s, const char *name, int mute) {
    int done = 0;
    pa_session_wait(s, fn_set_sink_mute_by_name(s->context, name, mute, on_success, &done));
    return done == 1;
}

static void linux_restore_sink_mute(void) {
    if (g_muted_sink[0] == '\0') return;
    char name[sizeof(g_muted_sink)];
    memcpy(name, g_muted_sink, sizeof(name));
    g_muted_sink[0] = '\0';
    ae_pa_session s;
    if (!pa_session_open(&s)) return;
    set_sink_mute(&s, name, 0);
    pa_session_close(&s);
}

static void linux_atexit_handler(void) { linux_restore_sink_mute(); }

static void linux_mute_default_sink(void) {
    ae_pa_session s;
    if (!pa_session_open(&s)) {
        AE_LOG("[AudioEngine] the output cannot be muted: no sound server answered\n");
        return;
    }
    ae_sink_state state;
    memset(&state, 0, sizeof(state));
    pa_session_wait(&s, fn_get_sink_info_by_name(s.context, "@DEFAULT_SINK@", on_sink_info, &state));
    /* A sink the person muted already is left alone, and left muted afterwards. */
    if (state.found && !state.mute && state.name[0] != '\0' && set_sink_mute(&s, state.name, 1)) {
        memcpy(g_muted_sink, state.name, sizeof(g_muted_sink));
        if (!g_linux_atexit_registered) {
            g_linux_atexit_registered = 1;
            atexit(linux_atexit_handler);
        }
    }
    pa_session_close(&s);
}

/* --- The virtual cable --- */

/*
 * A name the cable may have: letters, digits, '.', '_', '-', at most 64.
 * Nothing else, because the name goes into the arguments of a module, and
 * a space or an '=' there would add arguments nobody asked for.
 */
static int plain_name(const char *name) {
    if (name == NULL || name[0] == '\0') return 0;
    size_t n = strlen(name);
    /* A sink name of up to 64 characters, and ".monitor" after it. */
    if (n > 72) return 0;
    for (size_t i = 0; i < n; i++) {
        char c = name[i];
        int ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
                 c == '.' || c == '_' || c == '-';
        if (!ok) return 0;
    }
    return 1;
}

typedef struct { int found; } ae_found;

/* pa_source_info and pa_sink_info both begin with the name: only that is read. */
static void on_found(void *context, const ae_pa_sink_info_head *info, int eol, void *user) {
    (void) context;
    if (eol == 0 && info != NULL) ((ae_found *) user)->found = 1;
}

/* 1 when the sound server has a source of that name, 0 when not, -1 when it cannot be asked. */
static int linux_source_exists(const char *name) {
    if (!plain_name(name)) return 0;
    ae_pa_session s;
    if (!pa_session_open(&s)) return -1;
    if (fn_get_source_info_by_name == NULL) {
        pa_session_close(&s);
        return -1;
    }
    ae_found found = {0};
    pa_session_wait(&s, fn_get_source_info_by_name(s.context, name, on_found, &found));
    pa_session_close(&s);
    return found.found;
}

/* The output devices, as "name<TAB>description" lines, gathered by on_sink_line. */
typedef struct { char *text; size_t used; size_t size; } ae_lines;

/*
 * Appends a description: tabs, line ends and other control characters become
 * spaces, and four-byte UTF-8 sequences (which the JVM's modified UTF-8 does
 * not take) become '?'. PulseAudio hands out valid UTF-8 only.
 */
static void append_text(ae_lines *lines, const char *text) {
    int skip = 0;
    for (const unsigned char *c = (const unsigned char *) text; c != NULL && *c != '\0'; c++) {
        if (lines->used + 2 >= lines->size) return;
        if (skip > 0) { skip--; continue; }
        unsigned char ch = *c;
        if (ch >= 0xF0) { lines->text[lines->used++] = '?'; skip = 3; continue; }
        lines->text[lines->used++] = (ch < 0x20 || ch == 0x7F) ? ' ' : (char) ch;
    }
}

static void on_sink_line(void *context, const ae_pa_sink_info_head *info, int eol, void *user) {
    (void) context;
    ae_lines *lines = (ae_lines *) user;
    /* Only sinks this file can open again by name; the others are left out. */
    if (eol != 0 || info == NULL || !plain_name(info->name) || strlen(info->name) > 64) return;
    size_t need = strlen(info->name) + 3;
    if (lines->used + need >= lines->size) return;
    append_text(lines, info->name);
    lines->text[lines->used++] = '\t';
    append_text(lines, info->description != NULL ? info->description : info->name);
    if (lines->used + 1 < lines->size) lines->text[lines->used++] = '\n';
    lines->text[lines->used] = '\0';
}

/* The sinks of the sound server into out; 0 when it cannot be asked. */
static int linux_list_outputs(char *out, size_t size) {
    out[0] = '\0';
    ae_pa_session s;
    if (!pa_session_open(&s)) return 0;
    if (fn_get_sink_info_list == NULL) {
        pa_session_close(&s);
        return 0;
    }
    ae_lines lines = { out, 0, size };
    pa_session_wait(&s, fn_get_sink_info_list(s.context, on_sink_line, &lines));
    pa_session_close(&s);
    return 1;
}

static void on_module(void *context, uint32_t index, void *user) {
    (void) context;
    *(uint32_t *) user = index;
}

/*
 * Creates a null sink of that name, whose monitor is the cable to capture,
 * unless a sink of that name exists already. It lasts until the sound
 * server restarts (the end of the desktop session): nothing is changed
 * for good, and the default output is left alone.
 */
static int linux_create_cable(const char *sink_name) {
    if (!plain_name(sink_name)) {
        set_error("the name of the cable may only have letters, digits, '.', '_' and '-'");
        return 0;
    }
    ae_pa_session s;
    if (!pa_session_open(&s)) {
        set_error("no sound server answered (PulseAudio or PipeWire)");
        return 0;
    }
    ae_found found = {0};
    pa_session_wait(&s, fn_get_sink_info_by_name(s.context, sink_name, on_found, &found));
    if (found.found) {
        pa_session_close(&s);
        return 1;
    }
    if (fn_load_module == NULL) {
        pa_session_close(&s);
        set_error("this sound server cannot load modules");
        return 0;
    }
    char args[256];
    snprintf(args, sizeof(args), "sink_name=%s sink_properties=device.description=%s", sink_name, sink_name);
    uint32_t index = 0xFFFFFFFFu;
    pa_session_wait(&s, fn_load_module(s.context, "module-null-sink", args, on_module, &index));
    pa_session_close(&s);
    if (index == 0xFFFFFFFFu) {
        set_error("the sound server did not create the cable");
        return 0;
    }
    return 1;
}

/* --- The capture --- */

static const char *const MONITOR = "@DEFAULT_MONITOR@";

/* The source to read: the default monitor, or the virtual cable the person named. */
static char g_source[80] = {0};

static void *g_pa_stream = NULL;
static volatile int g_pa_initialized = 0;
static volatile int g_pa_stopping = 0;
static volatile int g_pa_reading = 0;
static int g_pa_rate = 48000;
static int g_pa_channels = 2;
static double g_drift_ms = 0.0;
static int g_drift_skips = 0;

static double elapsed_ms(const struct timespec *t0, const struct timespec *t1) {
    return (double) (t1->tv_sec - t0->tv_sec) * 1000.0 + (double) (t1->tv_nsec - t0->tv_nsec) / 1e6;
}

static void *open_stream(int *error) {
    ae_pa_sample_spec spec;
    spec.format = AE_PA_SAMPLE_S16LE;
    spec.rate = (uint32_t) g_pa_rate;
    spec.channels = (uint8_t) g_pa_channels;

    /* About 5 ms per fragment: low latency. */
    uint32_t fragment = (uint32_t) ((uint64_t) g_pa_rate * (uint64_t) g_pa_channels * 2u * 5u / 1000u);
    if (fragment < 256) fragment = 256;
    ae_pa_buffer_attr attr;
    attr.maxlength = fragment * 8;
    attr.tlength = (uint32_t) -1;
    attr.prebuf = (uint32_t) -1;
    attr.minreq = (uint32_t) -1;
    attr.fragsize = fragment;

    const char *source = g_source[0] != '\0' ? g_source : MONITOR;
    return fn_simple_new(NULL, "WiFi Screen Streaming", AE_PA_STREAM_RECORD, source, "Sound sent to the receiver",
                         &spec, NULL, &attr, error);
}

/* Reads and drops what piled up in the server until reads wait for real time. */
static void drain_stream(void) {
    if (g_pa_stream == NULL) return;
    uint32_t bytes = (uint32_t) ((uint64_t) g_pa_rate * (uint64_t) g_pa_channels * 2u * 10u / 1000u);
    if (bytes < 256) bytes = 256;
    double expected = (double) bytes / ((double) g_pa_rate * (double) g_pa_channels * 2.0) * 1000.0;
    int16_t *scratch = (int16_t *) malloc(bytes);
    if (scratch == NULL) return;
    for (int i = 0; i < 120 && !g_pa_stopping; i++) {
        struct timespec t0, t1;
        clock_gettime(CLOCK_MONOTONIC, &t0);
        int error = 0;
        if (fn_simple_read(g_pa_stream, scratch, bytes, &error) < 0) break;
        clock_gettime(CLOCK_MONOTONIC, &t1);
        if (i > 0 && elapsed_ms(&t0, &t1) >= expected * 0.7) break;
    }
    ae_wipe(scratch, bytes);
    free(scratch);
}

/* Opens the stream again: the latency piled up in the server goes back to zero. */
static void reopen_stream(void) {
    if (g_pa_stopping) return;
    void *old = g_pa_stream;
    g_pa_stream = NULL;
    if (old != NULL) fn_simple_free(old);
    if (g_pa_stopping) return;
    int error = 0;
    g_pa_stream = open_stream(&error);
    g_drift_ms = 0.0;
    g_drift_skips = 3;
    if (g_pa_stream != NULL) {
        drain_stream();
    } else {
        set_error("the sound capture could not be opened again: %s", fn_strerror ? fn_strerror(error) : "unknown error");
        g_pa_initialized = 0;
    }
}

static jboolean pulse_start(int sample_rate, int channels) {
    if (!load_libpulse_simple()) return JNI_FALSE;
    if (g_pa_stream != NULL) {
        fn_simple_free(g_pa_stream);
        g_pa_stream = NULL;
    }
    g_pa_rate = sample_rate;
    g_pa_channels = channels;
    int error = 0;
    g_pa_stream = open_stream(&error);
    if (g_pa_stream == NULL) {
        if (g_source[0] != '\0') {
            set_error("the virtual cable \"%s\" cannot be captured: %s", g_source, fn_strerror ? fn_strerror(error) : "unknown error");
        } else {
            set_error("the sound of this PC cannot be captured: %s", fn_strerror ? fn_strerror(error) : "unknown error");
        }
        return JNI_FALSE;
    }
    /* A cable is not played here: there is nothing of this PC to mute. */
    if (g_mute_render && g_source[0] == '\0') linux_mute_default_sink();
    g_drift_ms = 0.0;
    g_drift_skips = 3;
    g_pa_stopping = 0;
    g_pa_reading = 0;
    g_pa_initialized = 1;
    drain_stream();
    return JNI_TRUE;
}

/* Reads exactly `shorts` interleaved samples. */
static jboolean pulse_read(int16_t *buf, int shorts) {
    if (!g_pa_initialized || g_pa_stream == NULL || g_pa_stopping || shorts <= 0) return JNI_FALSE;
    g_pa_reading = 1;
    if (g_pa_stream == NULL || g_pa_stopping) {
        g_pa_reading = 0;
        return JNI_FALSE;
    }
    size_t bytes = (size_t) shorts * sizeof(int16_t);
    double expected = (double) bytes / ((double) g_pa_rate * (double) g_pa_channels * 2.0) * 1000.0;

    struct timespec t0, t1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    int error = 0;
    int rc = fn_simple_read(g_pa_stream, buf, bytes, &error);
    clock_gettime(CLOCK_MONOTONIC, &t1);

    if (rc < 0) {
        g_pa_reading = 0;
        if (!g_pa_stopping) set_error("the sound capture stopped: %s", fn_strerror ? fn_strerror(error) : "unknown error");
        return JNI_FALSE;
    }

    /*
     * A read that returns in much less than real time found data waiting:
     * the latency grows. Past 200 ms of it the stream is opened again.
     * g_pa_reading stays set meanwhile, so nativeStop waits for it.
     */
    if (!g_pa_stopping) {
        if (g_drift_skips > 0) {
            g_drift_skips--;
        } else {
            double took = elapsed_ms(&t0, &t1);
            if (took < expected * 0.5) {
                g_drift_ms += expected - took;
                if (g_drift_ms > 200.0) reopen_stream();
            } else {
                g_drift_ms = 0.0;
            }
        }
    }
    g_pa_reading = 0;
    return JNI_TRUE;
}

static void pulse_stop(void) {
    if (!g_pa_initialized && g_pa_stream == NULL) return;
    g_pa_stopping = 1;
    g_pa_initialized = 0;
    g_drift_ms = 0.0;
    for (int w = 0; g_pa_reading && w < 500; w++) usleep(1000);
    if (g_pa_stream != NULL) {
        fn_simple_free(g_pa_stream);
        g_pa_stream = NULL;
    }
    linux_restore_sink_mute();
    g_pa_stopping = 0;
}


/* ========================================================================
 * macOS: implemented in audio_engine_mac.m
 * ===================================================================== */
#elif defined(__APPLE__)

extern jboolean mac_engine_start(int sample_rate, int channels, int buffer_frames);
extern jint mac_engine_read(int16_t *out, int frames);
extern void mac_engine_stop(void);
extern void mac_engine_get_error(char *buf, int size);

#else
#  error "audio_engine: unsupported system"
#endif


/* ========================================================================
 * JNI
 * ===================================================================== */

#if defined(__linux__)
/* A short Java string as modified UTF-8 into buf; 0 when it is too long or missing. */
static int copy_jstring(JNIEnv *env, jstring text, char *buf, size_t size) {
    buf[0] = '\0';
    if (text == NULL) return 0;
    jsize bytes = (*env)->GetStringUTFLength(env, text);
    if (bytes <= 0 || (size_t) bytes >= size) return 0;
    (*env)->GetStringUTFRegion(env, text, 0, (*env)->GetStringLength(env, text), buf);
    if ((*env)->ExceptionCheck(env)) {
        buf[0] = '\0';
        return 0;
    }
    buf[bytes] = '\0';
    return 1;
}
#endif

JNIEXPORT jboolean JNICALL
Java_AudioEngine_nativeStart(JNIEnv *env, jobject thiz, jint sample_rate, jint channels, jint buffer_frames,
                             jboolean mute_render, jstring device) {
    (void) env;
    (void) thiz;
    g_last_error[0] = '\0';
    if (sample_rate < 8000 || sample_rate > 192000) {
        set_error("unsupported sample rate %d", (int) sample_rate);
        return JNI_FALSE;
    }
    g_mute_render = (mute_render == JNI_TRUE) ? 1 : 0;
    g_channels_req = (channels == 1) ? 1 : 2;
#if defined(_WIN32)
    (void) buffer_frames;
    g_wanted[0] = L'\0';
    if (device != NULL) {
        jsize length = (*env)->GetStringLength(env, device);
        if (length <= 0 || length >= (jsize) (sizeof(g_wanted) / sizeof(g_wanted[0]))) {
            set_error("the name of the output device is empty or too long");
            return JNI_FALSE;
        }
        (*env)->GetStringRegion(env, device, 0, length, (jchar *) g_wanted);
        if ((*env)->ExceptionCheck(env)) {
            g_wanted[0] = L'\0';
            return JNI_FALSE;
        }
        g_wanted[length] = L'\0';
    }
    return wasapi_start((int) sample_rate, g_channels_req);
#elif defined(__linux__)
    (void) buffer_frames;
    g_source[0] = '\0';
    if (device != NULL) {
        if (!copy_jstring(env, device, g_source, sizeof(g_source)) || !plain_name(g_source)) {
            g_source[0] = '\0';
            set_error("the name of the virtual cable may only have letters, digits, '.', '_' and '-'");
            return JNI_FALSE;
        }
    }
    return pulse_start((int) sample_rate, g_channels_req);
#else
    (void) device;
    return mac_engine_start((int) sample_rate, g_channels_req, (int) buffer_frames);
#endif
}

JNIEXPORT jint JNICALL
Java_AudioEngine_nativeSourceExists(JNIEnv *env, jclass type, jstring name) {
    (void) type;
#if defined(__linux__)
    char buf[80];
    if (!copy_jstring(env, name, buf, sizeof(buf))) return 0;
    return (jint) linux_source_exists(buf);
#else
    (void) env;
    (void) name;
    return -1;
#endif
}

JNIEXPORT jboolean JNICALL
Java_AudioEngine_nativeCreateCable(JNIEnv *env, jclass type, jstring sink_name) {
    (void) type;
    g_last_error[0] = '\0';
#if defined(__linux__)
    char buf[80];
    if (!copy_jstring(env, sink_name, buf, sizeof(buf))) {
        set_error("no name for the cable");
        return JNI_FALSE;
    }
    return linux_create_cable(buf) ? JNI_TRUE : JNI_FALSE;
#else
    (void) env;
    (void) sink_name;
    set_error("the program creates a virtual cable only on Linux: install one (VB-CABLE, BlackHole)");
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_AudioEngine_nativeListOutputs(JNIEnv *env, jclass type) {
    (void) type;
#if defined(_WIN32)
    wchar_t list[8192];
    if (!win_list_outputs(list, sizeof(list) / sizeof(list[0]))) return NULL;
    return (*env)->NewString(env, (const jchar *) list, (jsize) wcslen(list));
#elif defined(__linux__)
    char list[16384];
    if (!linux_list_outputs(list, sizeof(list))) return NULL;
    return (*env)->NewStringUTF(env, list);
#else
    (void) env;
    return NULL;
#endif
}

/*
 * Fills out with at most numSamples interleaved samples of the channel
 * count given to nativeStart. Returns the samples written: 0 when nothing
 * is there yet, -1 on error.
 */
JNIEXPORT jint JNICALL
Java_AudioEngine_nativeRead(JNIEnv *env, jobject thiz, jshortArray out, jint num_samples) {
    (void) thiz;
    if (out == NULL || num_samples <= 0) return 0;
    jsize length = (*env)->GetArrayLength(env, out);
    int shorts = (int) num_samples;
    if (shorts > (int) length) shorts = (int) length;
    if (shorts > AE_MAX_READ_SHORTS) shorts = AE_MAX_READ_SHORTS;
    shorts -= shorts % 2;
    if (shorts <= 0) return 0;

    int16_t *buf = read_buffer(shorts);
    if (buf == NULL) {
        set_error("out of memory for the sound");
        return -1;
    }

    jint result;
#if defined(__linux__)
    {
        int want = (shorts / 2) * g_channels_req;
        result = (pulse_read(buf, want) == JNI_TRUE) ? want : -1;
    }
#else
    {
        int frames = shorts / 2;
#  if defined(_WIN32)
        int got = wasapi_read(buf, frames);
#  else
        int got = (int) mac_engine_read(buf, frames);
#  endif
        result = (jint) got * 2;
        if (got > 0 && g_channels_req == 1) {
            for (int i = 0; i < got; i++) {
                int32_t l = buf[i * 2];
                int32_t r = buf[i * 2 + 1];
                buf[i] = (int16_t) ((l + r) / 2);
            }
            result = (jint) got;
        }
    }
#endif

    if (result > 0) {
        (*env)->SetShortArrayRegion(env, out, 0, result, (const jshort *) buf);
        ae_wipe(buf, (size_t) result * sizeof(int16_t));
    }
    return result;
}

JNIEXPORT void JNICALL
Java_AudioEngine_nativeStop(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
#if defined(_WIN32)
    wasapi_stop();
#elif defined(__linux__)
    pulse_stop();
#else
    mac_engine_stop();
#endif
    release_read_buffer();
}

/* The last error, for the static calls (cable creation) that have no engine object. */
JNIEXPORT jstring JNICALL
Java_AudioEngine_nativeLastError(JNIEnv *env, jclass type) {
    (void) type;
    return (*env)->NewStringUTF(env, g_last_error);
}

JNIEXPORT jstring JNICALL
Java_AudioEngine_nativeGetError(JNIEnv *env, jobject thiz) {
    (void) thiz;
#if defined(__APPLE__)
    if (g_last_error[0] == '\0') mac_engine_get_error(g_last_error, (int) sizeof(g_last_error));
#endif
    return (*env)->NewStringUTF(env, g_last_error);
}

JNIEXPORT void JNICALL
Java_AudioEngine_nativeSetDebug(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    g_debug = (enabled == JNI_TRUE) ? 1 : 0;
}
