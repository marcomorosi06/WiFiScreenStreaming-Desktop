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
 * wfss_screens (Windows only): the screens of this PC and the new screens
 * of the Virtual Display Driver (VirtualDrivers, MIT, installed apart by
 * the person; nothing of it is in this program).
 *
 *  - list:   every display output with a monitor, its place, size, whether
 *            it is on, the main one, and whether it is a screen of the
 *            Virtual Display Driver (monitor MTT1337 or adapter MttVDD);
 *  - apply:  turns outputs on or off, moves them, chooses the main one
 *            (ChangeDisplaySettingsEx, in device pixels; the main screen
 *            is always at 0,0 as Windows wants it);
 *  - vdd:    one command to the driver through its named pipe (only PING
 *            and SETDISPLAYCOUNT are sent by the program);
 *  - signer: who signed a file, only when Windows says its Authenticode
 *            signature is valid (WinVerifyTrust, no download for
 *            revocation): the app of the driver is opened only when signed
 *            by the expected signer (VddSetup.kt);
 *  - device: the device of the driver (hardware id Root\MttVDD): its
 *            instance id and whether it is turned on (SetupAPI, read only);
 *            the adapters of the PC by name (to tell a virtual machine);
 *  - elevate: one program of the system run with the permission of
 *            Windows (ShellExecuteEx "runas": the person says yes or no),
 *            waited for; used only with pnputil and schtasks (VddPower.kt);
 *  - guard:  WfssGuard, run by rundll32 in a process of its own: it waits
 *            for a line from this program at least every few seconds and,
 *            when the program dies or stops answering, puts the screens
 *            back as they were (the same "apply" as above). "done" lets it
 *            go without touching anything.
 *
 * The text exchanged with the Kotlin side (WinScreens.kt), one output per
 * line, fields separated by tabs:
 *   list:  name on x y width height main virtual monitor-name
 *   apply: name on x y width height main      (width 0: keep the size)
 * Names are those of Windows without "\\.\" (DISPLAY3).
 */

#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shellapi.h>
#include <setupapi.h>
#include <cfgmgr32.h>
#include <initguid.h>
#include <devguid.h>
#include <wincrypt.h>
#include <softpub.h>
#include <wintrust.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>

#define WFSS_EXPORT __declspec(dllexport)

#define MAX_OUTPUTS 32
#define LINE_MAX_CHARS 512
#define GUARD_SILENCE_MS 6000
#define VDD_PIPE L"\\\\.\\pipe\\MTTVirtualDisplayPipe"

typedef struct {
    wchar_t name[32];      /* \\.\DISPLAY3 */
    int on;
    int x, y, w, h;
    int main;
    int virt;
    wchar_t monitor[128];
} output_t;

/* ------------------------------------------------------------------ list */

static int contains_ci(const wchar_t *hay, const wchar_t *needle)
{
    size_t n = wcslen(needle);
    for (; *hay; hay++) {
        if (_wcsnicmp(hay, needle, n) == 0) return 1;
    }
    return 0;
}

static int read_outputs(output_t *out, int max)
{
    int count = 0;
    for (DWORD i = 0; count < max; i++) {
        DISPLAY_DEVICEW adapter;
        ZeroMemory(&adapter, sizeof(adapter));
        adapter.cb = sizeof(adapter);
        if (!EnumDisplayDevicesW(NULL, i, &adapter, 0)) break;
        if (adapter.StateFlags & DISPLAY_DEVICE_MIRRORING_DRIVER) continue;

        DISPLAY_DEVICEW monitor;
        ZeroMemory(&monitor, sizeof(monitor));
        monitor.cb = sizeof(monitor);
        int has_monitor = EnumDisplayDevicesW(adapter.DeviceName, 0, &monitor, 0) ? 1 : 0;
        int on = (adapter.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) ? 1 : 0;
        /* An output with no monitor and not on the desktop is an empty port. */
        if (!has_monitor && !on) continue;

        output_t *o = &out[count];
        ZeroMemory(o, sizeof(*o));
        wcsncpy(o->name, adapter.DeviceName, 31);
        o->on = on;
        o->main = (adapter.StateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) ? 1 : 0;
        o->virt = (has_monitor && contains_ci(monitor.DeviceID, L"MTT1337")) ||
                  contains_ci(adapter.DeviceID, L"MttVDD");
        if (has_monitor) wcsncpy(o->monitor, monitor.DeviceString, 127);

        DEVMODEW dm;
        ZeroMemory(&dm, sizeof(dm));
        dm.dmSize = sizeof(dm);
        if (on && EnumDisplaySettingsExW(adapter.DeviceName, ENUM_CURRENT_SETTINGS, &dm, 0)) {
            o->x = dm.dmPosition.x;
            o->y = dm.dmPosition.y;
            o->w = (int)dm.dmPelsWidth;
            o->h = (int)dm.dmPelsHeight;
        }
        count++;
    }
    return count;
}

/* Keeps only plain printable characters of a name for the text exchanged. */
static void clean(const wchar_t *in, char *out, size_t size)
{
    size_t j = 0;
    for (size_t i = 0; in[i] && j + 1 < size; i++) {
        wchar_t c = in[i];
        out[j++] = (c >= 0x20 && c < 0x7f && c != '\t') ? (char)c : '?';
    }
    out[j] = 0;
}

static const wchar_t *short_name(const wchar_t *name)
{
    return wcsncmp(name, L"\\\\.\\", 4) == 0 ? name + 4 : name;
}

/* ----------------------------------------------------------------- apply */

typedef struct {
    wchar_t name[32];
    int on, x, y, w, h, main;
} wish_t;

/* Only DISPLAY followed by digits. */
static int valid_name(const char *s)
{
    if (strncmp(s, "DISPLAY", 7) != 0) return 0;
    s += 7;
    if (!*s) return 0;
    for (; *s; s++) {
        if (*s < '0' || *s > '9') return 0;
    }
    return 1;
}

static int parse_wishes(const char *text, wish_t *w, int max)
{
    int n = 0;
    const char *p = text;
    while (*p && n < max) {
        char line[LINE_MAX_CHARS];
        size_t len = 0;
        while (p[len] && p[len] != '\n' && p[len] != ';') len++;
        if (len >= sizeof(line)) return -1;
        memcpy(line, p, len);
        line[len] = 0;
        p += len;
        if (*p) p++;
        if (len == 0) continue;
        char name[32];
        int on, x, y, ww, hh, mn;
        /* Tabs from Kotlin, commas on the command line of the guard. */
        for (size_t i = 0; i < len; i++) {
            if (line[i] == ',') line[i] = '\t';
        }
        if (sscanf(line, "%31[^\t]\t%d\t%d\t%d\t%d\t%d\t%d", name, &on, &x, &y, &ww, &hh, &mn) != 7) return -1;
        if (!valid_name(name)) return -1;
        if (ww < 0 || hh < 0 || ww > 16384 || hh > 16384) return -1;
        swprintf(w[n].name, 32, L"\\\\.\\%hs", name);
        w[n].on = on ? 1 : 0;
        w[n].x = x;
        w[n].y = y;
        w[n].w = ww;
        w[n].h = hh;
        w[n].main = mn ? 1 : 0;
        n++;
    }
    return n;
}

/* The mode of the output closest to w x h, not larger when one fits. */
static int pick_mode(const wchar_t *name, int w, int h, DEVMODEW *best)
{
    DEVMODEW dm;
    long long best_score = -1;
    int found = 0;
    for (DWORD i = 0;; i++) {
        ZeroMemory(&dm, sizeof(dm));
        dm.dmSize = sizeof(dm);
        if (!EnumDisplaySettingsW(name, i, &dm)) break;
        long long mw = dm.dmPelsWidth, mh = dm.dmPelsHeight;
        if (mw <= 0 || mh <= 0) continue;
        long long score;
        if (w <= 0 || h <= 0) {
            score = mw * mh; /* no wish: the largest */
        } else if (mw <= w && mh <= h) {
            score = 1000000000LL + mw * mh; /* fits: the largest of those */
        } else {
            score = 1000000000LL - (mw * mh - (long long)w * h); /* else the least too large */
            if (score < 0) score = 0;
        }
        /* Same size: the higher refresh rate. */
        if (score > best_score || (score == best_score && dm.dmDisplayFrequency > best->dmDisplayFrequency)) {
            best_score = score;
            *best = dm;
            found = 1;
        }
    }
    return found;
}

/* Returns 0 on success, else the first error of Windows (DISP_CHANGE_...). */
static int apply_wishes(wish_t *wishes, int n)
{
    output_t now[MAX_OUTPUTS];
    int count = read_outputs(now, MAX_OUTPUTS);

    /* The main one after the change: the one asked, else the current one if it stays on. */
    const wchar_t *main_name = NULL;
    for (int i = 0; i < n; i++) {
        if (wishes[i].on && wishes[i].main) main_name = wishes[i].name;
    }
    if (!main_name) {
        for (int i = 0; i < count; i++) {
            if (!now[i].main || !now[i].on) continue;
            int off = 0;
            for (int j = 0; j < n; j++) {
                if (_wcsicmp(wishes[j].name, now[i].name) == 0 && !wishes[j].on) off = 1;
            }
            if (!off) main_name = now[i].name;
        }
    }

    /* Where everything ends up, to put the main one at 0,0. */
    int final_x[MAX_OUTPUTS], final_y[MAX_OUTPUTS], final_on[MAX_OUTPUTS];
    for (int i = 0; i < count; i++) {
        final_x[i] = now[i].x;
        final_y[i] = now[i].y;
        final_on[i] = now[i].on;
        for (int j = 0; j < n; j++) {
            if (_wcsicmp(wishes[j].name, now[i].name) == 0) {
                final_on[i] = wishes[j].on;
                if (wishes[j].on) {
                    final_x[i] = wishes[j].x;
                    final_y[i] = wishes[j].y;
                }
            }
        }
    }
    /* The main one going off (the screens of this PC turned off): another one
     * that stays on becomes the main one, or Windows refuses the change. */
    int main_stays = 0;
    for (int i = 0; i < count; i++) {
        if (main_name && _wcsicmp(now[i].name, main_name) == 0 && final_on[i]) main_stays = 1;
    }
    if (!main_stays) {
        main_name = NULL;
        for (int i = 0; i < count && !main_name; i++) {
            if (final_on[i]) main_name = now[i].name;
        }
    }
    int dx = 0, dy = 0;
    for (int i = 0; i < count; i++) {
        if (main_name && _wcsicmp(now[i].name, main_name) == 0 && final_on[i]) {
            dx = -final_x[i];
            dy = -final_y[i];
        }
    }

    int first_error = 0;
    for (int i = 0; i < count; i++) {
        const wish_t *wish = NULL;
        for (int j = 0; j < n; j++) {
            if (_wcsicmp(wishes[j].name, now[i].name) == 0) wish = &wishes[j];
        }
        /* Outputs not named keep their size; they only move with the main one. */
        int becomes_main = main_name && _wcsicmp(now[i].name, main_name) == 0 && final_on[i] && !now[i].main;
        if (!wish && !becomes_main && !(final_on[i] && (dx != 0 || dy != 0))) continue;

        DEVMODEW dm;
        ZeroMemory(&dm, sizeof(dm));
        dm.dmSize = sizeof(dm);
        DWORD flags = CDS_UPDATEREGISTRY | CDS_NORESET;
        if (!final_on[i]) {
            /* Width and height 0 with a position: taken off the desktop. */
            dm.dmFields = DM_POSITION | DM_PELSWIDTH | DM_PELSHEIGHT;
        } else {
            int want_size = !now[i].on || (wish && wish->w > 0 && wish->h > 0 &&
                                           (wish->w != now[i].w || wish->h != now[i].h));
            if (want_size) {
                DEVMODEW mode;
                ZeroMemory(&mode, sizeof(mode));
                mode.dmSize = sizeof(mode);
                if (!pick_mode(now[i].name, wish ? wish->w : 0, wish ? wish->h : 0, &mode)) {
                    if (!first_error) first_error = DISP_CHANGE_BADMODE;
                    continue;
                }
                dm = mode;
                dm.dmFields = DM_PELSWIDTH | DM_PELSHEIGHT | DM_DISPLAYFREQUENCY | DM_BITSPERPEL;
            }
            dm.dmFields |= DM_POSITION;
            dm.dmPosition.x = final_x[i] + dx;
            dm.dmPosition.y = final_y[i] + dy;
            if (main_name && _wcsicmp(now[i].name, main_name) == 0) flags |= CDS_SET_PRIMARY;
        }
        LONG r = ChangeDisplaySettingsExW(now[i].name, &dm, NULL, flags, NULL);
        if (r != DISP_CHANGE_SUCCESSFUL && !first_error) first_error = (int)r;
    }
    /* Everything at once. */
    LONG r = ChangeDisplaySettingsExW(NULL, NULL, NULL, 0, NULL);
    if (r != DISP_CHANGE_SUCCESSFUL && !first_error) first_error = (int)r;
    return first_error;
}

/* ------------------------------------------------------------------- vdd */

/*
 * One command to the driver, one answer back (or none). The pipe is the
 * driver's; SECURITY_IDENTIFICATION: whoever is at the other end cannot act
 * as this user.
 */
static int vdd_command(const wchar_t *cmd, wchar_t *answer, DWORD answer_chars, DWORD wait_ms)
{
    if (answer && answer_chars) answer[0] = 0;
    if (!WaitNamedPipeW(VDD_PIPE, 2000)) return -1;
    HANDLE h = CreateFileW(VDD_PIPE, GENERIC_READ | GENERIC_WRITE, 0, NULL, OPEN_EXISTING,
                           SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION, NULL);
    if (h == INVALID_HANDLE_VALUE) return -1;
    DWORD mode = PIPE_READMODE_MESSAGE;
    SetNamedPipeHandleState(h, &mode, NULL, NULL);
    DWORD written = 0;
    DWORD bytes = (DWORD)((wcslen(cmd) + 1) * sizeof(wchar_t));
    if (!WriteFile(h, cmd, bytes, &written, NULL) || written != bytes) {
        CloseHandle(h);
        return -1;
    }
    if (answer && answer_chars > 1) {
        /* The driver may also send log lines: read for a short while, keep the last. */
        DWORD until = GetTickCount() + wait_ms;
        char buf[512];
        while (GetTickCount() < until) {
            DWORD avail = 0;
            if (!PeekNamedPipe(h, NULL, 0, NULL, &avail, NULL)) break;
            if (avail == 0) {
                Sleep(20);
                continue;
            }
            DWORD got = 0;
            if (!ReadFile(h, buf, sizeof(buf) - 1, &got, NULL) && GetLastError() != ERROR_MORE_DATA) break;
            buf[got] = 0;
            /* The driver answers in UTF-8. */
            MultiByteToWideChar(CP_UTF8, 0, buf, -1, answer, (int)answer_chars);
            answer[answer_chars - 1] = 0;
            if (wcsstr(answer, L"PONG")) break;
        }
    }
    CloseHandle(h);
    return 0;
}

/* ------------------------------------------------------------------- JNI */

JNIEXPORT jstring JNICALL Java_WinScreens_nativeList(JNIEnv *env, jclass cls)
{
    (void)cls;
    output_t outs[MAX_OUTPUTS];
    int n = read_outputs(outs, MAX_OUTPUTS);
    static char text[MAX_OUTPUTS * 256];
    size_t used = 0;
    text[0] = 0;
    for (int i = 0; i < n; i++) {
        char name[40], monitor[130];
        clean(short_name(outs[i].name), name, sizeof(name));
        clean(outs[i].monitor, monitor, sizeof(monitor));
        int k = snprintf(text + used, sizeof(text) - used, "%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%s\n",
                         name, outs[i].on, outs[i].x, outs[i].y, outs[i].w, outs[i].h,
                         outs[i].main, outs[i].virt, monitor);
        if (k < 0 || (size_t)k >= sizeof(text) - used) break;
        used += (size_t)k;
    }
    return (*env)->NewStringUTF(env, text);
}

JNIEXPORT jint JNICALL Java_WinScreens_nativeApply(JNIEnv *env, jclass cls, jstring spec)
{
    (void)cls;
    if (!spec) return -1;
    const char *text = (*env)->GetStringUTFChars(env, spec, NULL);
    if (!text) return -1;
    wish_t wishes[MAX_OUTPUTS];
    int n = parse_wishes(text, wishes, MAX_OUTPUTS);
    (*env)->ReleaseStringUTFChars(env, spec, text);
    if (n <= 0) return -1;
    return apply_wishes(wishes, n);
}

/* 0 PONG, 1 the pipe is there but did not answer PONG, -1 no driver. */
JNIEXPORT jint JNICALL Java_WinScreens_nativeVddPing(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    wchar_t answer[256];
    if (vdd_command(L"PING", answer, 256, 1500) != 0) return -1;
    return wcsstr(answer, L"PONG") ? 0 : 1;
}

/* Asks for count screens of the driver (1 to 8): the driver starts again with them. */
JNIEXPORT jint JNICALL Java_WinScreens_nativeVddCount(JNIEnv *env, jclass cls, jint count)
{
    (void)env;
    (void)cls;
    if (count < 1 || count > 8) return -1;
    wchar_t cmd[32];
    swprintf(cmd, 32, L"SETDISPLAYCOUNT %d", (int)count);
    return vdd_command(cmd, NULL, 0, 0);
}

/*
 * The short (8.3) form of a path, without spaces when the volume keeps
 * short names: rundll32 reads its first argument up to the first comma and
 * does not like spaces there. Null when there is none.
 */
JNIEXPORT jstring JNICALL Java_WinScreens_nativeShortPath(JNIEnv *env, jclass cls, jstring path)
{
    (void)cls;
    if (!path) return NULL;
    const jchar *chars = (*env)->GetStringChars(env, path, NULL);
    if (!chars) return NULL;
    jsize len = (*env)->GetStringLength(env, path);
    wchar_t in[MAX_PATH + 1];
    wchar_t out[MAX_PATH + 1];
    if (len <= 0 || len > MAX_PATH) {
        (*env)->ReleaseStringChars(env, path, chars);
        return NULL;
    }
    memcpy(in, chars, (size_t)len * sizeof(wchar_t));
    in[len] = 0;
    (*env)->ReleaseStringChars(env, path, chars);
    DWORD n = GetShortPathNameW(in, out, MAX_PATH + 1);
    if (n == 0 || n > MAX_PATH) return NULL;
    return (*env)->NewString(env, (const jchar *)out, (jsize)n);
}

/*
 * The device of the Virtual Display Driver: "instance-id<TAB>1<TAB>oemNN.inf"
 * when it is turned on, 0 instead of 1 when it is turned off (disabled),
 * the third field empty when its package is not known, then 1 when Windows
 * waits for a restart of the PC to change it (else 0); NULL when it is not
 * installed. Read only (SetupAPI, no permission needed).
 */
JNIEXPORT jstring JNICALL Java_WinScreens_nativeVddDevice(JNIEnv *env, jclass cls)
{
    (void)cls;
    HDEVINFO set = SetupDiGetClassDevsW(&GUID_DEVCLASS_DISPLAY, NULL, NULL, DIGCF_PRESENT);
    if (set == INVALID_HANDLE_VALUE) return NULL;
    wchar_t found[300];
    found[0] = 0;
    SP_DEVINFO_DATA dev;
    for (DWORD i = 0; found[0] == 0; i++) {
        ZeroMemory(&dev, sizeof(dev));
        dev.cbSize = sizeof(dev);
        if (!SetupDiEnumDeviceInfo(set, i, &dev)) break;
        wchar_t ids[1024];
        ZeroMemory(ids, sizeof(ids));
        if (!SetupDiGetDeviceRegistryPropertyW(set, &dev, SPDRP_HARDWAREID, NULL, (PBYTE)ids, sizeof(ids) - 2 * sizeof(wchar_t), NULL))
            continue;
        int match = 0;
        for (const wchar_t *id = ids; *id; id += wcslen(id) + 1)
            if (_wcsicmp(id, L"Root\\MttVDD") == 0) match = 1;
        if (!match) continue;
        wchar_t inst[256];
        if (!SetupDiGetDeviceInstanceIdW(set, &dev, inst, 256, NULL)) continue;
        ULONG status = 0, problem = 0;
        int on = 1;
        int restart = 0;
        if (CM_Get_DevNode_Status(&status, &problem, dev.DevInst, 0) == CR_SUCCESS) {
            if ((status & DN_HAS_PROBLEM) && problem == CM_PROB_DISABLED) on = 0;
            /* A change that Windows completes only at the next start of the PC. */
            if ((status & DN_NEED_RESTART) || ((status & DN_HAS_PROBLEM) && problem == CM_PROB_NEED_RESTART)) restart = 1;
        }
        /* The package of the driver in the store (oemNN.inf), from its key (readable by users). */
        wchar_t inf[64];
        inf[0] = 0;
        HKEY key = SetupDiOpenDevRegKey(set, &dev, DICS_FLAG_GLOBAL, 0, DIREG_DRV, KEY_READ);
        if (key != INVALID_HANDLE_VALUE) {
            DWORD type = 0, size = sizeof(inf) - sizeof(wchar_t);
            if (RegQueryValueExW(key, L"InfPath", NULL, &type, (LPBYTE)inf, &size) != ERROR_SUCCESS || type != REG_SZ) inf[0] = 0;
            inf[63] = 0;
            RegCloseKey(key);
        }
        _snwprintf(found, 299, L"%ls\t%d\t%ls\t%d", inst, on, inf, restart);
        found[299] = 0;
    }
    SetupDiDestroyDeviceInfoList(set);
    if (found[0] == 0) return NULL;
    return (*env)->NewString(env, (const jchar *)found, (jsize)wcslen(found));
}

/* The names of the display adapters of the PC, one per line (to tell a virtual machine). */
JNIEXPORT jstring JNICALL Java_WinScreens_nativeAdapters(JNIEnv *env, jclass cls)
{
    (void)cls;
    wchar_t out[2048];
    size_t used = 0;
    out[0] = 0;
    DISPLAY_DEVICEW a;
    for (DWORD i = 0; i < 32; i++) {
        ZeroMemory(&a, sizeof(a));
        a.cb = sizeof(a);
        if (!EnumDisplayDevicesW(NULL, i, &a, 0)) break;
        size_t n = wcslen(a.DeviceString);
        if (n == 0 || wcsstr(out, a.DeviceString)) continue;
        if (used + n + 2 >= 2048) break;
        memcpy(out + used, a.DeviceString, n * sizeof(wchar_t));
        used += n;
        out[used++] = L'\n';
        out[used] = 0;
    }
    return (*env)->NewString(env, (const jchar *)out, (jsize)used);
}

static wchar_t *jstring_to_w(JNIEnv *env, jstring s, jsize max)
{
    if (!s) return NULL;
    jsize len = (*env)->GetStringLength(env, s);
    if (len < 0 || len > max) return NULL;
    wchar_t *w = (wchar_t *)calloc((size_t)len + 1, sizeof(wchar_t));
    if (!w) return NULL;
    const jchar *c = (*env)->GetStringChars(env, s, NULL);
    if (!c) {
        free(w);
        return NULL;
    }
    memcpy(w, c, (size_t)len * sizeof(wchar_t));
    (*env)->ReleaseStringChars(env, s, c);
    return w;
}

/*
 * Runs [exe] with [params] with the permission of Windows (UAC: the person
 * says yes or no), hidden, and waits for it at most 120 s. The exit code;
 * -2 when the person said no, -3 when it did not end in time, -1 when it
 * could not start. Only absolute paths of the system are passed (Kotlin).
 */
JNIEXPORT jint JNICALL Java_WinScreens_nativeElevate(JNIEnv *env, jclass cls, jstring exe, jstring params)
{
    (void)cls;
    wchar_t *file = jstring_to_w(env, exe, 1024);
    wchar_t *args = jstring_to_w(env, params, 4096);
    if (!file || !args) {
        free(file);
        free(args);
        return -1;
    }
    SHELLEXECUTEINFOW sei;
    ZeroMemory(&sei, sizeof(sei));
    sei.cbSize = sizeof(sei);
    sei.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_FLAG_NO_UI | SEE_MASK_NOASYNC;
    sei.lpVerb = L"runas";
    sei.lpFile = file;
    sei.lpParameters = args;
    sei.nShow = SW_HIDE;
    BOOL ok = ShellExecuteExW(&sei);
    DWORD err = ok ? 0 : GetLastError();
    free(file);
    free(args);
    if (!ok) return err == ERROR_CANCELLED ? -2 : -1;
    if (!sei.hProcess) return -1;
    DWORD w = WaitForSingleObject(sei.hProcess, 120000);
    DWORD code = (DWORD)-1;
    if (w == WAIT_OBJECT_0) GetExitCodeProcess(sei.hProcess, &code);
    CloseHandle(sei.hProcess);
    if (w != WAIT_OBJECT_0) return -3;
    return (jint)code;
}

/* WinVerifyTrust on a file; the simple name of the signer in [name] when valid. */
static LONG signer_of(const wchar_t *file, DWORD revoke, wchar_t *name, DWORD name_chars)
{
    name[0] = 0;
    WINTRUST_FILE_INFO fi;
    ZeroMemory(&fi, sizeof(fi));
    fi.cbStruct = sizeof(fi);
    fi.pcwszFilePath = file;

    WINTRUST_DATA wd;
    ZeroMemory(&wd, sizeof(wd));
    wd.cbStruct = sizeof(wd);
    wd.dwUIChoice = WTD_UI_NONE;
    wd.fdwRevocationChecks = revoke;
    wd.dwUnionChoice = WTD_CHOICE_FILE;
    wd.pFile = &fi;
    wd.dwStateAction = WTD_STATEACTION_VERIFY;
    wd.dwProvFlags = WTD_CACHE_ONLY_URL_RETRIEVAL;

    GUID action = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    LONG r = WinVerifyTrust((HWND)INVALID_HANDLE_VALUE, &action, &wd);
    if (r == ERROR_SUCCESS) {
        CRYPT_PROVIDER_DATA *pd = WTHelperProvDataFromStateData(wd.hWVTStateData);
        CRYPT_PROVIDER_SGNR *sg = pd ? WTHelperGetProvSignerFromChain(pd, 0, FALSE, 0) : NULL;
        CRYPT_PROVIDER_CERT *pc = sg ? WTHelperGetProvCertFromChain(sg, 0) : NULL;
        if (pc && pc->pCert)
            CertGetNameStringW(pc->pCert, CERT_NAME_SIMPLE_DISPLAY_TYPE, 0, NULL, name, name_chars);
    }
    wd.dwStateAction = WTD_STATEACTION_CLOSE;
    WinVerifyTrust((HWND)INVALID_HANDLE_VALUE, &action, &wd);
    return r;
}

/*
 * The signer of a file (its simple display name, as "SignPath Foundation"),
 * or NULL when Windows does not find a valid Authenticode signature in it:
 * hash, signature, chain to a trusted root, time stamp. Revocation lists
 * are used only from the cache (nothing is downloaded): without one in
 * the cache the check is made without them, but a certificate known as
 * revoked is refused. No window is shown.
 */
JNIEXPORT jstring JNICALL Java_WinScreens_nativeSigner(JNIEnv *env, jclass cls, jstring path)
{
    (void)cls;
    if (!path) return NULL;
    jsize len = (*env)->GetStringLength(env, path);
    if (len <= 0 || len > 32000) return NULL;
    wchar_t *file = (wchar_t *)calloc((size_t)len + 1, sizeof(wchar_t));
    if (!file) return NULL;
    const jchar *chars = (*env)->GetStringChars(env, path, NULL);
    if (!chars) {
        free(file);
        return NULL;
    }
    memcpy(file, chars, (size_t)len * sizeof(wchar_t));
    (*env)->ReleaseStringChars(env, path, chars);

    wchar_t name[256];
    LONG r = signer_of(file, WTD_REVOKE_WHOLECHAIN, name, 256);
    /* No revocation list in the cache (offline): checked without it; a revoked certificate is still refused. */
    if (r == CERT_E_REVOCATION_FAILURE) r = signer_of(file, WTD_REVOKE_NONE, name, 256);
    free(file);
    if (r != ERROR_SUCCESS || name[0] == 0) return NULL;
    return (*env)->NewString(env, (const jchar *)name, (jsize)wcslen(name));
}

/* ----------------------------------------------------------------- guard */

typedef struct {
    HANDLE in;
    HANDLE got_line;
    volatile LONG done;
    volatile LONG ended;
} guard_t;

static DWORD WINAPI guard_reader(LPVOID arg)
{
    guard_t *g = (guard_t *)arg;
    char line[64];
    size_t len = 0;
    for (;;) {
        char c;
        DWORD got = 0;
        if (!ReadFile(g->in, &c, 1, &got, NULL) || got == 0) break;
        if (c == '\n') {
            line[len] = 0;
            if (strcmp(line, "done") == 0) InterlockedExchange(&g->done, 1);
            len = 0;
            SetEvent(g->got_line);
            if (g->done) break;
        } else if (len + 1 < sizeof(line)) {
            line[len++] = c;
        }
    }
    InterlockedExchange(&g->ended, 1);
    SetEvent(g->got_line);
    return 0;
}

/*
 * rundll32.exe <this dll>,WfssGuard <spec>
 * spec: the outputs to put back, entries separated by ';', fields by ','.
 */
WFSS_EXPORT void CALLBACK WfssGuardW(HWND hwnd, HINSTANCE inst, LPWSTR cmdline, int show)
{
    (void)hwnd;
    (void)inst;
    (void)show;
    char spec[MAX_OUTPUTS * 96];
    if (!cmdline || WideCharToMultiByte(CP_UTF8, 0, cmdline, -1, spec, sizeof(spec), NULL, NULL) <= 0) return;
    wish_t wishes[MAX_OUTPUTS];
    int n = parse_wishes(spec, wishes, MAX_OUTPUTS);
    if (n <= 0) return;

    guard_t g;
    ZeroMemory(&g, sizeof(g));
    g.in = GetStdHandle(STD_INPUT_HANDLE);
    g.got_line = CreateEventW(NULL, FALSE, FALSE, NULL);
    if (!g.got_line) return;
    HANDLE t = (g.in && g.in != INVALID_HANDLE_VALUE) ? CreateThread(NULL, 0, guard_reader, &g, 0, NULL) : NULL;
    for (;;) {
        if (!t) break; /* no way to hear the program: put back at once */
        DWORD r = WaitForSingleObject(g.got_line, GUARD_SILENCE_MS);
        if (g.done) {
            CloseHandle(g.got_line);
            return;
        }
        if (r == WAIT_TIMEOUT || g.ended) break;
    }
    /* The program died or went silent: the screens go back, twice if needed. */
    if (apply_wishes(wishes, n) != 0) {
        Sleep(1000);
        apply_wishes(wishes, n);
    }
    CloseHandle(g.got_line);
}

/* rundll32 looks for the W name first; the plain one is there for completeness. */
WFSS_EXPORT void CALLBACK WfssGuard(HWND hwnd, HINSTANCE inst, LPSTR cmdline, int show)
{
    wchar_t wide[MAX_OUTPUTS * 96];
    if (!cmdline || MultiByteToWideChar(CP_ACP, 0, cmdline, -1, wide, MAX_OUTPUTS * 96) <= 0) return;
    WfssGuardW(hwnd, inst, wide, show);
}
