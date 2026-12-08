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
 * Types text sent by a paired device as keyboard events that carry the
 * character itself, whatever the keyboard layout of this PC. This is what
 * lets the program type any character without ever going through the
 * clipboard, which other programs and the system may read or keep.
 *
 * Windows: SendInput with KEYEVENTF_UNICODE.
 * macOS: a keyboard event with its Unicode string set.
 * Nothing is stored and nothing is printed.
 *
 * The same library keeps the identity key of the program encrypted at rest
 * with the system's own keystore (see the end of this file):
 * Windows: DPAPI, bound to this user.
 * macOS: a wrapping key in the login Keychain, this device only.
 */

#include <jni.h>

#if defined(_WIN32)

#define WIN32_LEAN_AND_MEAN
#include <windows.h>

static int type_units(const jchar *units, jsize count) {
    INPUT events[2];
    for (jsize i = 0; i < count; i++) {
        ZeroMemory(events, sizeof(events));
        events[0].type = INPUT_KEYBOARD;
        events[0].ki.wScan = (WORD) units[i];
        events[0].ki.dwFlags = KEYEVENTF_UNICODE;
        events[1] = events[0];
        events[1].ki.dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP;
        if (SendInput(2, events, (int) sizeof(INPUT)) != 2) return 0;
    }
    return 1;
}

#elif defined(__APPLE__)

#include <ApplicationServices/ApplicationServices.h>

static int type_units(const jchar *units, jsize count) {
    /* A whole surrogate pair travels in one event; anything else one unit at a time. */
    jsize i = 0;
    while (i < count) {
        UniChar chunk[2];
        UniCharCount length = 1;
        chunk[0] = (UniChar) units[i];
        if (units[i] >= 0xD800 && units[i] <= 0xDBFF && i + 1 < count &&
            units[i + 1] >= 0xDC00 && units[i + 1] <= 0xDFFF) {
            chunk[1] = (UniChar) units[i + 1];
            length = 2;
        }
        CGEventRef down = CGEventCreateKeyboardEvent(NULL, 0, true);
        CGEventRef up = CGEventCreateKeyboardEvent(NULL, 0, false);
        if (down == NULL || up == NULL) {
            if (down != NULL) CFRelease(down);
            if (up != NULL) CFRelease(up);
            return 0;
        }
        CGEventKeyboardSetUnicodeString(down, length, chunk);
        CGEventKeyboardSetUnicodeString(up, length, chunk);
        CGEventPost(kCGHIDEventTap, down);
        CGEventPost(kCGHIDEventTap, up);
        CFRelease(down);
        CFRelease(up);
        i += (jsize) length;
    }
    return 1;
}

#else

static int type_units(const jchar *units, jsize count) {
    (void) units;
    (void) count;
    return 0;
}

#endif

JNIEXPORT jboolean JNICALL Java_NativeInput_nativeType(JNIEnv *env, jclass type, jstring text) {
    (void) type;
    if (text == NULL) return JNI_FALSE;
    jsize count = (*env)->GetStringLength(env, text);
    if (count <= 0) return JNI_TRUE;
    if (count > 4096) return JNI_FALSE;
    jchar units[4096];
    (*env)->GetStringRegion(env, text, 0, count, units);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    int done = type_units(units, count);
    /* The text does not stay on the stack once it has been typed. */
    volatile jchar *wipe = units;
    for (jsize i = 0; i < count; i++) wipe[i] = 0;
    return done ? JNI_TRUE : JNI_FALSE;
}


/* ------------------------------------------------------------------------
 * The lock of the screen (condition 4 of section 31.1 of the specification):
 * 1 locked, 0 not locked, -1 not known. Polled by the program while control
 * may be granted; a grant ends as soon as the screen locks.
 *  - Windows: the input desktop is not "Default" (the secure desktop of the
 *    lock screen, or of a UAC prompt) or cannot be opened.
 *  - macOS: the session dictionary says the screen is locked, or the
 *    session is not on the console (fast user switching).
 * --------------------------------------------------------------------- */

#if defined(_WIN32)
JNIEXPORT jint JNICALL Java_NativeInput_nativeScreenLocked(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    HDESK desk = OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS);
    if (desk == NULL) return 1;
    WCHAR name[64];
    DWORD needed = 0;
    jint locked = -1;
    if (GetUserObjectInformationW(desk, UOI_NAME, name, (DWORD) sizeof(name), &needed)) {
        name[63] = 0;
        locked = lstrcmpiW(name, L"Default") == 0 ? 0 : 1;
    }
    CloseDesktop(desk);
    return locked;
}
#elif defined(__APPLE__)
JNIEXPORT jint JNICALL Java_NativeInput_nativeScreenLocked(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    CFDictionaryRef session = CGSessionCopyCurrentDictionary();
    if (session == NULL) return 1;
    jint locked = 0;
    CFTypeRef value = CFDictionaryGetValue(session, CFSTR("CGSSessionScreenIsLocked"));
    if (value != NULL && CFGetTypeID(value) == CFBooleanGetTypeID() && CFBooleanGetValue((CFBooleanRef) value)) locked = 1;
    CFTypeRef console = CFDictionaryGetValue(session, kCGSessionOnConsoleKey);
    if (console != NULL && CFGetTypeID(console) == CFBooleanGetTypeID() && !CFBooleanGetValue((CFBooleanRef) console)) locked = 1;
    CFRelease(session);
    return locked;
}
#else
JNIEXPORT jint JNICALL Java_NativeInput_nativeScreenLocked(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    return -1;
}
#endif


/* ------------------------------------------------------------------------
 * The last input of this computer (section 28.1 of the specification: the
 * device is in use while its last physical input is recent), in
 * milliseconds, or -1 when it cannot be told. The program takes away the
 * input it injected itself (platform/InputInjector.kt, LocalUse).
 *  - Windows: GetLastInputInfo, the last input of this session.
 *  - macOS: the HID system state, the last event of any kind.
 * --------------------------------------------------------------------- */

#if defined(_WIN32)
JNIEXPORT jlong JNICALL Java_NativeInput_nativeIdleMs(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    LASTINPUTINFO info;
    info.cbSize = (UINT) sizeof(info);
    if (!GetLastInputInfo(&info)) return -1;
    /* Unsigned: right across the wrap of the tick count after 49 days. */
    DWORD idle = GetTickCount() - info.dwTime;
    return (jlong) idle;
}
#elif defined(__APPLE__)
JNIEXPORT jlong JNICALL Java_NativeInput_nativeIdleMs(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    CFTimeInterval s = CGEventSourceSecondsSinceLastEventType(kCGEventSourceStateHIDSystemState, kCGAnyInputEventType);
    if (!(s >= 0.0) || s > 1.0e9) return -1;
    return (jlong) (s * 1000.0);
}
#else
JNIEXPORT jlong JNICALL Java_NativeInput_nativeIdleMs(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    return -1;
}
#endif


/* ------------------------------------------------------------------------
 * Keystore of the system, for the archive key of WFSS (Windows, macOS)
 * --------------------------------------------------------------------- */

#if defined(_WIN32)

#include <wincrypt.h>

static const char VAULT_ENTROPY[] = "WiFi Screen Streaming identity";

static jbyteArray dpapi(JNIEnv *env, jbyteArray input, int protect) {
    if (input == NULL) return NULL;
    jsize count = (*env)->GetArrayLength(env, input);
    if (count <= 0 || count > 65536) return NULL;
    BYTE *copy = (BYTE *) LocalAlloc(LMEM_FIXED, (SIZE_T) count);
    if (copy == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, input, 0, count, (jbyte *) copy);
    DATA_BLOB in = { (DWORD) count, copy };
    DATA_BLOB entropy = { (DWORD) (sizeof(VAULT_ENTROPY) - 1), (BYTE *) VAULT_ENTROPY };
    DATA_BLOB out = { 0, NULL };
    BOOL ok = protect
        ? CryptProtectData(&in, L"WiFi Screen Streaming", &entropy, NULL, NULL, CRYPTPROTECT_UI_FORBIDDEN, &out)
        : CryptUnprotectData(&in, NULL, &entropy, NULL, NULL, CRYPTPROTECT_UI_FORBIDDEN, &out);
    SecureZeroMemory(copy, (SIZE_T) count);
    LocalFree(copy);
    if (!ok || out.pbData == NULL) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize) out.cbData);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) out.cbData, (const jbyte *) out.pbData);
    SecureZeroMemory(out.pbData, out.cbData);
    LocalFree(out.pbData);
    return result;
}

JNIEXPORT jbyteArray JNICALL Java_NativeVault_nativeProtect(JNIEnv *env, jclass type, jbyteArray plain) {
    (void) type;
    return dpapi(env, plain, 1);
}

JNIEXPORT jbyteArray JNICALL Java_NativeVault_nativeUnprotect(JNIEnv *env, jclass type, jbyteArray sealed) {
    (void) type;
    return dpapi(env, sealed, 0);
}

#elif defined(__APPLE__)

#include <Security/Security.h>

static CFMutableDictionaryRef keychain_query(void) {
    CFMutableDictionaryRef query = CFDictionaryCreateMutable(NULL, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    if (query == NULL) return NULL;
    CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword);
    CFDictionarySetValue(query, kSecAttrService, CFSTR("WiFi Screen Streaming"));
    CFDictionarySetValue(query, kSecAttrAccount, CFSTR("identity-wrap"));
    return query;
}

JNIEXPORT jbyteArray JNICALL Java_NativeVault_nativeKeychainLoad(JNIEnv *env, jclass type) {
    (void) type;
    CFMutableDictionaryRef query = keychain_query();
    if (query == NULL) return NULL;
    CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue);
    CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne);
    CFTypeRef found = NULL;
    OSStatus status = SecItemCopyMatching(query, &found);
    CFRelease(query);
    if (status != errSecSuccess || found == NULL) return NULL;
    CFDataRef data = (CFDataRef) found;
    CFIndex length = CFDataGetLength(data);
    jbyteArray result = NULL;
    if (length > 0 && length <= 4096) {
        result = (*env)->NewByteArray(env, (jsize) length);
        if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) length, (const jbyte *) CFDataGetBytePtr(data));
    }
    CFRelease(found);
    return result;
}

JNIEXPORT jboolean JNICALL Java_NativeVault_nativeKeychainStore(JNIEnv *env, jclass type, jbyteArray value) {
    (void) type;
    if (value == NULL) return JNI_FALSE;
    jsize count = (*env)->GetArrayLength(env, value);
    if (count <= 0 || count > 4096) return JNI_FALSE;
    jbyte buffer[4096];
    (*env)->GetByteArrayRegion(env, value, 0, count, buffer);
    CFDataRef data = CFDataCreate(NULL, (const UInt8 *) buffer, count);
    volatile jbyte *wipe = buffer;
    for (jsize i = 0; i < count; i++) wipe[i] = 0;
    if (data == NULL) return JNI_FALSE;
    CFMutableDictionaryRef query = keychain_query();
    if (query == NULL) {
        CFRelease(data);
        return JNI_FALSE;
    }
    SecItemDelete(query);
    CFDictionarySetValue(query, kSecValueData, data);
    /* Never synchronised to other devices, never in a backup restored elsewhere. */
    CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly);
    CFDictionarySetValue(query, kSecAttrLabel, CFSTR("WiFi Screen Streaming identity key"));
    OSStatus status = SecItemAdd(query, NULL);
    CFRelease(query);
    CFRelease(data);
    return status == errSecSuccess ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_NativeVault_nativeKeychainDelete(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
    CFMutableDictionaryRef query = keychain_query();
    if (query == NULL) return;
    SecItemDelete(query);
    CFRelease(query);
}

#endif
