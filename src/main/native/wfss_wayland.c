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
 * The screen of a Wayland desktop, and its mouse and keyboard, through the
 * xdg-desktop-portal: ScreenCast (and RemoteDesktop when control is asked
 * for) over D-Bus, the picture over PipeWire. This is the only way this
 * program captures a Linux screen: it never talks to an X server.
 *
 * Nothing here touches the disk. Frame buffers are wiped before they are
 * freed, and the restore token the portal hands out stays in memory.
 */

#define _GNU_SOURCE

#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <gio/gio.h>
#include <gio/gunixfdlist.h>

#include <pipewire/pipewire.h>
#include <spa/param/video/format-utils.h>
#include <spa/param/video/type-info.h>
#include <spa/param/buffers.h>
#include <spa/utils/result.h>

#define PORTAL_NAME "org.freedesktop.portal.Desktop"
#define PORTAL_PATH "/org/freedesktop/portal/desktop"
#define SCREENCAST "org.freedesktop.portal.ScreenCast"
#define REMOTEDESKTOP "org.freedesktop.portal.RemoteDesktop"
#define REQUEST "org.freedesktop.portal.Request"
#define SESSION "org.freedesktop.portal.Session"

#define MAX_SIDE 16384
#define FRAME_PADDING 64
#define SHORT_WAIT_MS 30000
#define DIALOG_WAIT_MS 300000

#define FORMAT_BGRX 1
#define FORMAT_RGBX 2
#define FORMAT_BGRA 3
#define FORMAT_RGBA 4

/* ------------------------------------------------------------------------- */
/* errors and cancel                                                         */
/* ------------------------------------------------------------------------- */

static pthread_mutex_t g_error_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_error[512];
static volatile int g_cancel_generation = 0;

static void set_error(const char *format, ...) {
    va_list args;
    pthread_mutex_lock(&g_error_lock);
    va_start(args, format);
    vsnprintf(g_error, sizeof(g_error), format, args);
    va_end(args);
    pthread_mutex_unlock(&g_error_lock);
}

static int cancelled(int generation) {
    return __atomic_load_n(&g_cancel_generation, __ATOMIC_SEQ_CST) != generation;
}

static void wipe_and_free(uint8_t **buffer, size_t *capacity) {
    if (*buffer != NULL) {
        explicit_bzero(*buffer, *capacity);
        free(*buffer);
    }
    *buffer = NULL;
    *capacity = 0;
}

/* ------------------------------------------------------------------------- */
/* one portal session                                                        */
/* ------------------------------------------------------------------------- */

typedef struct {
    GDBusConnection *bus;
    GMainContext *context;
    pthread_mutex_t context_lock;
    char *sender;
    char *session_path;
    guint closed_subscription;
    volatile int closed;

    int remote;            /* the session lives on RemoteDesktop: input is possible */
    guint32 devices;       /* granted devices: 1 keyboard, 2 pointer */
    guint32 node;
    int logical_width;
    int logical_height;
    char *restore_token;
    int pipewire_fd;

    /* PipeWire */
    struct pw_thread_loop *loop;
    struct pw_context *pw_context;
    struct pw_core *core;
    struct spa_hook core_listener;
    struct pw_stream *stream;
    struct spa_hook stream_listener;

    pthread_mutex_t lock;
    pthread_cond_t ready;
    int width;
    int height;
    int stride;
    int format;
    volatile int stream_failed;

    uint8_t *latest;       /* written by the PipeWire thread only */
    size_t latest_cap;
    size_t latest_size;
    int latest_width;
    int latest_height;
    int latest_stride;
    int fresh;

    uint8_t *reader;       /* handed to Java; changed only by nativeFrame and stream_stop */
    size_t reader_cap;
} Portal;

typedef struct {
    int done;
    guint32 response;
    GVariant *results;
} Reply;

static void on_response(GDBusConnection *bus, const gchar *sender, const gchar *path, const gchar *iface,
                        const gchar *signal, GVariant *parameters, gpointer data) {
    (void) bus; (void) sender; (void) path; (void) iface; (void) signal;
    Reply *reply = data;
    if (reply->done) return;
    guint32 response = 2;
    GVariant *results = NULL;
    g_variant_get(parameters, "(u@a{sv})", &response, &results);
    reply->response = response;
    reply->results = results;
    reply->done = 1;
}

static void on_closed(GDBusConnection *bus, const gchar *sender, const gchar *path, const gchar *iface,
                      const gchar *signal, GVariant *parameters, gpointer data) {
    (void) bus; (void) sender; (void) path; (void) iface; (void) signal; (void) parameters;
    Portal *p = data;
    p->closed = 1;
    pthread_mutex_lock(&p->lock);
    p->stream_failed = 1;
    pthread_cond_broadcast(&p->ready);
    pthread_mutex_unlock(&p->lock);
}

static guint32 portal_version(Portal *p, const char *iface) {
    GError *error = NULL;
    GVariant *value = g_dbus_connection_call_sync(
        p->bus, PORTAL_NAME, PORTAL_PATH, "org.freedesktop.DBus.Properties", "Get",
        g_variant_new("(ss)", iface, "version"), G_VARIANT_TYPE("(v)"),
        G_DBUS_CALL_FLAGS_NONE, 5000, NULL, &error);
    if (value == NULL) {
        g_clear_error(&error);
        return 0;
    }
    GVariant *inner = NULL;
    g_variant_get(value, "(v)", &inner);
    guint32 version = g_variant_is_of_type(inner, G_VARIANT_TYPE_UINT32) ? g_variant_get_uint32(inner) : 0;
    g_variant_unref(inner);
    g_variant_unref(value);
    return version;
}

static guint32 cursor_modes(Portal *p) {
    GError *error = NULL;
    GVariant *value = g_dbus_connection_call_sync(
        p->bus, PORTAL_NAME, PORTAL_PATH, "org.freedesktop.DBus.Properties", "Get",
        g_variant_new("(ss)", SCREENCAST, "AvailableCursorModes"), G_VARIANT_TYPE("(v)"),
        G_DBUS_CALL_FLAGS_NONE, 5000, NULL, &error);
    if (value == NULL) {
        g_clear_error(&error);
        return 0;
    }
    GVariant *inner = NULL;
    g_variant_get(value, "(v)", &inner);
    guint32 modes = g_variant_is_of_type(inner, G_VARIANT_TYPE_UINT32) ? g_variant_get_uint32(inner) : 0;
    g_variant_unref(inner);
    g_variant_unref(value);
    return modes;
}

static char *new_token(void) {
    static volatile int counter = 0;
    int n = __atomic_add_fetch(&counter, 1, __ATOMIC_SEQ_CST);
    return g_strdup_printf("wfss%d_%u", n, g_random_int());
}

static char *request_path(Portal *p, const char *token) {
    return g_strdup_printf("/org/freedesktop/portal/desktop/request/%s/%s", p->sender, token);
}

static void close_request(Portal *p, const char *path) {
    g_dbus_connection_call(p->bus, PORTAL_NAME, path, REQUEST, "Close", NULL, NULL,
                           G_DBUS_CALL_FLAGS_NONE, -1, NULL, NULL, NULL);
}

/*
 * Calls a portal method that answers with a Request, and waits for its
 * Response. The subscription is made before the call, so the answer cannot
 * be missed. Returns the results (owned by the caller) or NULL.
 */
static GVariant *portal_request(Portal *p, const char *iface, const char *method, GVariant *parameters,
                                const char *token, int wait_ms, int generation) {
    Reply reply = {0, 2, NULL};
    char *expected = request_path(p, token);
    /* Subscribed before the call: the match rule reaches the bus ahead of
       the call on the same connection, so the answer cannot be missed. */
    guint subscription = g_dbus_connection_signal_subscribe(
        p->bus, PORTAL_NAME, REQUEST, "Response", expected, NULL,
        G_DBUS_SIGNAL_FLAGS_NONE, on_response, &reply, NULL);

    GError *error = NULL;
    GVariant *handle = g_dbus_connection_call_sync(p->bus, PORTAL_NAME, PORTAL_PATH, iface, method, parameters,
                                                   G_VARIANT_TYPE("(o)"), G_DBUS_CALL_FLAGS_NONE, 10000, NULL, &error);
    guint second = 0;
    char *second_rule = NULL;
    if (handle == NULL) {
        set_error("%s.%s failed: %s", iface, method, error != NULL ? error->message : "no answer");
        g_clear_error(&error);
    } else {
        const char *path = NULL;
        g_variant_get(handle, "(&o)", &path);
        /* Very old portals answer on a path of their own choosing. */
        if (path != NULL && strcmp(path, expected) != 0) {
            second = g_dbus_connection_signal_subscribe(p->bus, PORTAL_NAME, REQUEST, "Response", path, NULL,
                                                        G_DBUS_SIGNAL_FLAGS_NONE, on_response, &reply, NULL);
            second_rule = g_strdup(path);
        }
        gint64 deadline = g_get_monotonic_time() + (gint64) wait_ms * 1000;
        while (!reply.done) {
            if (cancelled(generation)) {
                set_error("cancelled");
                break;
            }
            if (g_get_monotonic_time() > deadline) {
                set_error("the desktop did not answer in time");
                break;
            }
            pthread_mutex_lock(&p->context_lock);
            while (g_main_context_pending(p->context)) g_main_context_iteration(p->context, FALSE);
            pthread_mutex_unlock(&p->context_lock);
            if (!reply.done) g_usleep(20000);
        }
        if (!reply.done) close_request(p, second_rule != NULL ? second_rule : expected);
        g_variant_unref(handle);
    }

    g_dbus_connection_signal_unsubscribe(p->bus, subscription);
    if (second != 0) g_dbus_connection_signal_unsubscribe(p->bus, second);
    g_free(second_rule);
    g_free(expected);

    if (!reply.done) return NULL;
    if (reply.response != 0) {
        set_error(reply.response == 1 ? "the person declined the screen sharing" : "the desktop refused the screen sharing");
        if (reply.results != NULL) g_variant_unref(reply.results);
        return NULL;
    }
    return reply.results;
}

static void portal_close_session(Portal *p) {
    if (p->bus == NULL || p->session_path == NULL) return;
    GVariant *done = g_dbus_connection_call_sync(p->bus, PORTAL_NAME, p->session_path, SESSION, "Close", NULL,
                                                 NULL, G_DBUS_CALL_FLAGS_NONE, 3000, NULL, NULL);
    if (done != NULL) g_variant_unref(done);
}

static void stream_stop(Portal *p);

static void portal_free(Portal *p) {
    if (p == NULL) return;
    stream_stop(p);
    if (p->core != NULL) {
        pw_thread_loop_lock(p->loop);
        spa_hook_remove(&p->core_listener);
        pw_core_disconnect(p->core);
        p->core = NULL;
        pw_thread_loop_unlock(p->loop);
    }
    if (p->loop != NULL) pw_thread_loop_stop(p->loop);
    if (p->pw_context != NULL) pw_context_destroy(p->pw_context);
    if (p->loop != NULL) pw_thread_loop_destroy(p->loop);
    if (p->pipewire_fd >= 0) close(p->pipewire_fd);

    if (p->bus != NULL) {
        if (p->closed_subscription != 0) g_dbus_connection_signal_unsubscribe(p->bus, p->closed_subscription);
        portal_close_session(p);
        g_dbus_connection_close_sync(p->bus, NULL, NULL);
        g_object_unref(p->bus);
    }
    if (p->context != NULL) g_main_context_unref(p->context);
    if (p->restore_token != NULL) {
        explicit_bzero(p->restore_token, strlen(p->restore_token));
        g_free(p->restore_token);
    }
    g_free(p->sender);
    g_free(p->session_path);
    wipe_and_free(&p->latest, &p->latest_cap);
    wipe_and_free(&p->reader, &p->reader_cap);
    pthread_mutex_destroy(&p->lock);
    pthread_cond_destroy(&p->ready);
    pthread_mutex_destroy(&p->context_lock);
    explicit_bzero(p, sizeof(*p));
    free(p);
}

static void add_token_options(GVariantBuilder *options, const char *token) {
    g_variant_builder_add(options, "{sv}", "handle_token", g_variant_new_string(token));
}

/*
 * The address of the session bus, from the environment or the standard
 * socket of the user's runtime folder. Never GLib's own lookup: without an
 * address it would try to autolaunch a bus through the X11 display, and
 * this program never talks to X11.
 */
static char *session_bus_address(void) {
    const char *from_env = getenv("DBUS_SESSION_BUS_ADDRESS");
    if (from_env != NULL && from_env[0] != '\0') {
        /* autolaunch: would go through X11 as well. */
        if (strncmp(from_env, "autolaunch:", 11) == 0) return NULL;
        return g_strdup(from_env);
    }
    const char *runtime = getenv("XDG_RUNTIME_DIR");
    if (runtime == NULL || runtime[0] != '/') return NULL;
    char *path = g_build_filename(runtime, "bus", NULL);
    if (!g_file_test(path, G_FILE_TEST_EXISTS)) {
        g_free(path);
        return NULL;
    }
    char *escaped = g_dbus_address_escape_value(path);
    char *address = g_strdup_printf("unix:path=%s", escaped);
    g_free(escaped);
    g_free(path);
    return address;
}

static Portal *portal_open(int with_input, const char *restore, int generation) {
    if (cancelled(generation)) {
        set_error("cancelled");
        return NULL;
    }

    Portal *p = calloc(1, sizeof(Portal));
    if (p == NULL) {
        set_error("out of memory");
        return NULL;
    }
    p->pipewire_fd = -1;
    pthread_mutex_init(&p->lock, NULL);
    pthread_mutex_init(&p->context_lock, NULL);
    pthread_condattr_t attributes;
    pthread_condattr_init(&attributes);
    pthread_condattr_setclock(&attributes, CLOCK_MONOTONIC);
    pthread_cond_init(&p->ready, &attributes);
    pthread_condattr_destroy(&attributes);

    p->context = g_main_context_new();
    g_main_context_push_thread_default(p->context);

    GError *error = NULL;
    char *address = session_bus_address();
    if (address == NULL) {
        set_error("no D-Bus session bus (DBUS_SESSION_BUS_ADDRESS is not set and $XDG_RUNTIME_DIR/bus does not exist)");
        goto fail;
    }
    /* A connection of our own: closing it never disturbs anybody else in the process. */
    p->bus = g_dbus_connection_new_for_address_sync(
        address, G_DBUS_CONNECTION_FLAGS_AUTHENTICATION_CLIENT | G_DBUS_CONNECTION_FLAGS_MESSAGE_BUS_CONNECTION,
        NULL, NULL, &error);
    g_free(address);
    if (p->bus == NULL) {
        set_error("cannot reach the D-Bus session: %s", error != NULL ? error->message : "unknown");
        g_clear_error(&error);
        goto fail;
    }
    g_dbus_connection_set_exit_on_close(p->bus, FALSE);

    const char *unique = g_dbus_connection_get_unique_name(p->bus);
    if (unique == NULL || unique[0] != ':') {
        set_error("the D-Bus session gave no name");
        goto fail;
    }
    p->sender = g_strdup(unique + 1);
    for (char *c = p->sender; *c != '\0'; c++) if (*c == '.') *c = '_';

    guint32 cast_version = portal_version(p, SCREENCAST);
    guint32 remote_version = with_input ? portal_version(p, REMOTEDESKTOP) : 0;
    if (cast_version == 0) {
        set_error("this desktop has no ScreenCast portal: install xdg-desktop-portal and the backend of your desktop");
        goto fail;
    }
    if (with_input && remote_version == 0) {
        set_error("this desktop has no RemoteDesktop portal: mouse and keyboard cannot be given");
        goto fail;
    }
    p->remote = with_input;

    /* CreateSession */
    {
        char *token = new_token();
        char *session_token = new_token();
        GVariantBuilder options;
        g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
        add_token_options(&options, token);
        g_variant_builder_add(&options, "{sv}", "session_handle_token", g_variant_new_string(session_token));
        GVariant *results = portal_request(p, with_input ? REMOTEDESKTOP : SCREENCAST, "CreateSession",
                                           g_variant_new("(a{sv})", &options), token, SHORT_WAIT_MS, generation);
        g_free(token);
        g_free(session_token);
        if (results == NULL) goto fail;
        /* A string in the specification; some portals send an object path. */
        GVariant *value = g_variant_lookup_value(results, "session_handle", NULL);
        const char *handle = NULL;
        if (value != NULL && (g_variant_is_of_type(value, G_VARIANT_TYPE_STRING) ||
                              g_variant_is_of_type(value, G_VARIANT_TYPE_OBJECT_PATH))) {
            handle = g_variant_get_string(value, NULL);
        }
        if (handle == NULL || !g_variant_is_object_path(handle)) {
            if (value != NULL) g_variant_unref(value);
            g_variant_unref(results);
            set_error("the portal opened no session");
            goto fail;
        }
        p->session_path = g_strdup(handle);
        g_variant_unref(value);
        g_variant_unref(results);
        p->closed_subscription = g_dbus_connection_signal_subscribe(
            p->bus, PORTAL_NAME, SESSION, "Closed", p->session_path, NULL, G_DBUS_SIGNAL_FLAGS_NONE,
            on_closed, p, NULL);
    }

    /* SelectDevices, on a RemoteDesktop session only and before the sources */
    if (with_input) {
        char *token = new_token();
        GVariantBuilder options;
        g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
        add_token_options(&options, token);
        g_variant_builder_add(&options, "{sv}", "types", g_variant_new_uint32(3));
        if (remote_version >= 2) {
            g_variant_builder_add(&options, "{sv}", "persist_mode", g_variant_new_uint32(1));
            if (restore != NULL && restore[0] != '\0') {
                g_variant_builder_add(&options, "{sv}", "restore_token", g_variant_new_string(restore));
            }
        }
        GVariant *results = portal_request(p, REMOTEDESKTOP, "SelectDevices",
                                           g_variant_new("(oa{sv})", p->session_path, &options), token,
                                           SHORT_WAIT_MS, generation);
        g_free(token);
        if (results == NULL) goto fail;
        g_variant_unref(results);
    }

    /* SelectSources: one monitor, the pointer drawn into the picture when the desktop can */
    {
        char *token = new_token();
        GVariantBuilder options;
        g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
        add_token_options(&options, token);
        g_variant_builder_add(&options, "{sv}", "types", g_variant_new_uint32(1));
        g_variant_builder_add(&options, "{sv}", "multiple", g_variant_new_boolean(FALSE));
        if (cast_version >= 2 && (cursor_modes(p) & 2) != 0) {
            g_variant_builder_add(&options, "{sv}", "cursor_mode", g_variant_new_uint32(2));
        }
        if (!with_input && cast_version >= 4) {
            g_variant_builder_add(&options, "{sv}", "persist_mode", g_variant_new_uint32(1));
            if (restore != NULL && restore[0] != '\0') {
                g_variant_builder_add(&options, "{sv}", "restore_token", g_variant_new_string(restore));
            }
        }
        GVariant *results = portal_request(p, SCREENCAST, "SelectSources",
                                           g_variant_new("(oa{sv})", p->session_path, &options), token,
                                           SHORT_WAIT_MS, generation);
        g_free(token);
        if (results == NULL) goto fail;
        g_variant_unref(results);
    }

    /* Start: here the desktop shows its dialog */
    {
        char *token = new_token();
        GVariantBuilder options;
        g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
        add_token_options(&options, token);
        GVariant *results = portal_request(p, with_input ? REMOTEDESKTOP : SCREENCAST, "Start",
                                           g_variant_new("(osa{sv})", p->session_path, "", &options), token,
                                           DIALOG_WAIT_MS, generation);
        g_free(token);
        if (results == NULL) goto fail;

        GVariant *streams = g_variant_lookup_value(results, "streams", G_VARIANT_TYPE("a(ua{sv})"));
        if (streams == NULL || g_variant_n_children(streams) == 0) {
            if (streams != NULL) g_variant_unref(streams);
            g_variant_unref(results);
            set_error("the desktop shared no screen");
            goto fail;
        }
        guint32 node = 0;
        GVariant *properties = NULL;
        g_variant_get_child(streams, 0, "(u@a{sv})", &node, &properties);
        p->node = node;
        gint32 w = 0, h = 0;
        if (properties != NULL) {
            if (g_variant_lookup(properties, "size", "(ii)", &w, &h)) {
                if (w > 0 && h > 0 && w <= MAX_SIDE && h <= MAX_SIDE) {
                    p->logical_width = w;
                    p->logical_height = h;
                }
            }
            g_variant_unref(properties);
        }
        g_variant_unref(streams);

        guint32 devices = 0;
        if (with_input && g_variant_lookup(results, "devices", "u", &devices)) p->devices = devices;
        const char *token_out = NULL;
        if (g_variant_lookup(results, "restore_token", "&s", &token_out) && token_out != NULL) {
            p->restore_token = g_strdup(token_out);
        }
        g_variant_unref(results);
    }

    /* OpenPipeWireRemote: the descriptor the picture comes through */
    {
        GVariantBuilder options;
        g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
        GUnixFDList *fds = NULL;
        GVariant *answer = g_dbus_connection_call_with_unix_fd_list_sync(
            p->bus, PORTAL_NAME, PORTAL_PATH, SCREENCAST, "OpenPipeWireRemote",
            g_variant_new("(oa{sv})", p->session_path, &options), G_VARIANT_TYPE("(h)"),
            G_DBUS_CALL_FLAGS_NONE, 10000, NULL, &fds, NULL, &error);
        if (answer == NULL) {
            set_error("the desktop gave no PipeWire connection: %s", error != NULL ? error->message : "unknown");
            g_clear_error(&error);
            if (fds != NULL) g_object_unref(fds);
            goto fail;
        }
        gint32 index = -1;
        g_variant_get(answer, "(h)", &index);
        g_variant_unref(answer);
        int fd = -1;
        if (fds != NULL) {
            fd = g_unix_fd_list_get(fds, index, &error);
            g_object_unref(fds);
        }
        if (fd < 0) {
            set_error("the PipeWire descriptor was not usable");
            g_clear_error(&error);
            goto fail;
        }
        p->pipewire_fd = fd;
    }

    g_main_context_pop_thread_default(p->context);
    return p;

fail:
    g_main_context_pop_thread_default(p->context);
    portal_free(p);
    return NULL;
}

/* ------------------------------------------------------------------------- */
/* PipeWire                                                                  */
/* ------------------------------------------------------------------------- */

static void on_core_error(void *data, uint32_t id, int seq, int res, const char *message) {
    (void) id; (void) seq; (void) res;
    Portal *p = data;
    set_error("PipeWire: %s", message != NULL ? message : "error");
    pthread_mutex_lock(&p->lock);
    p->stream_failed = 1;
    pthread_cond_broadcast(&p->ready);
    pthread_mutex_unlock(&p->lock);
}

static const struct pw_core_events core_events = {
    PW_VERSION_CORE_EVENTS,
    .error = on_core_error,
};

static int format_code(uint32_t format) {
    switch (format) {
        case SPA_VIDEO_FORMAT_BGRx: return FORMAT_BGRX;
        case SPA_VIDEO_FORMAT_RGBx: return FORMAT_RGBX;
        case SPA_VIDEO_FORMAT_BGRA: return FORMAT_BGRA;
        case SPA_VIDEO_FORMAT_RGBA: return FORMAT_RGBA;
        default: return 0;
    }
}

static void on_param_changed(void *data, uint32_t id, const struct spa_pod *param) {
    Portal *p = data;
    if (param == NULL || id != SPA_PARAM_Format) return;

    struct spa_video_info_raw info;
    memset(&info, 0, sizeof(info));
    if (spa_format_video_raw_parse(param, &info) < 0) return;

    pthread_mutex_lock(&p->lock);
    p->width = (int) info.size.width;
    p->height = (int) info.size.height;
    p->format = format_code(info.format);
    pthread_mutex_unlock(&p->lock);

    /* Memory buffers only: no DMA-BUF, which would need the GPU to read back. */
    uint8_t buffer[1024];
    struct spa_pod_builder builder = SPA_POD_BUILDER_INIT(buffer, sizeof(buffer));
    const struct spa_pod *params[1];
    params[0] = spa_pod_builder_add_object(
        &builder, SPA_TYPE_OBJECT_ParamBuffers, SPA_PARAM_Buffers,
        SPA_PARAM_BUFFERS_buffers, SPA_POD_CHOICE_RANGE_Int(4, 2, 8),
        SPA_PARAM_BUFFERS_dataType, SPA_POD_Int((1 << SPA_DATA_MemPtr) | (1 << SPA_DATA_MemFd)));
    pw_stream_update_params(p->stream, params, 1);
}

static void on_state_changed(void *data, enum pw_stream_state old, enum pw_stream_state state, const char *error) {
    (void) old;
    Portal *p = data;
    if (state == PW_STREAM_STATE_ERROR || state == PW_STREAM_STATE_UNCONNECTED) {
        if (state == PW_STREAM_STATE_ERROR) set_error("PipeWire stream: %s", error != NULL ? error : "error");
        pthread_mutex_lock(&p->lock);
        p->stream_failed = 1;
        pthread_cond_broadcast(&p->ready);
        pthread_mutex_unlock(&p->lock);
    }
}

static void on_process(void *data) {
    Portal *p = data;
    struct pw_buffer *newest = NULL;
    struct pw_buffer *b;
    /* Only the latest picture counts: older ones are given back at once. */
    while ((b = pw_stream_dequeue_buffer(p->stream)) != NULL) {
        if (newest != NULL) pw_stream_queue_buffer(p->stream, newest);
        newest = b;
    }
    if (newest == NULL) return;

    struct spa_buffer *buffer = newest->buffer;
    if (buffer == NULL || buffer->n_datas < 1) goto done;
    struct spa_data *d = &buffer->datas[0];
    if (d->data == NULL || d->chunk == NULL) goto done;
    if (d->type != SPA_DATA_MemPtr && d->type != SPA_DATA_MemFd) goto done;
    if ((d->chunk->flags & SPA_CHUNK_FLAG_CORRUPTED) != 0) goto done;

    pthread_mutex_lock(&p->lock);
    int w = p->width;
    int h = p->height;
    int code = p->format;
    pthread_mutex_unlock(&p->lock);
    if (code == 0 || w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) goto done;

    int32_t stride = d->chunk->stride;
    if (stride < 0) goto done;
    if (stride == 0) stride = w * 4;
    if (stride < w * 4) goto done;

    uint32_t offset = d->chunk->offset;
    uint32_t size = d->chunk->size;
    size_t needed = (size_t) stride * (size_t) h;
    size_t least = (size_t) stride * (size_t) (h - 1) + (size_t) w * 4;
    if (needed > (size_t) INT32_MAX) goto done;
    if ((size_t) offset > d->maxsize || needed > d->maxsize - offset) goto done;
    if (size != 0 && size < least) goto done;

    pthread_mutex_lock(&p->lock);
    if (p->latest_cap < needed + FRAME_PADDING) {
        wipe_and_free(&p->latest, &p->latest_cap);
        p->latest = calloc(1, needed + FRAME_PADDING);
        p->latest_cap = p->latest != NULL ? needed + FRAME_PADDING : 0;
    }
    if (p->latest != NULL) {
        memcpy(p->latest, (uint8_t *) d->data + offset, needed);
        p->latest_size = needed;
        p->latest_width = w;
        p->latest_height = h;
        p->latest_stride = stride;
        p->fresh = 1;
        pthread_cond_broadcast(&p->ready);
    }
    pthread_mutex_unlock(&p->lock);

done:
    pw_stream_queue_buffer(p->stream, newest);
}

static const struct pw_stream_events stream_events = {
    PW_VERSION_STREAM_EVENTS,
    .state_changed = on_state_changed,
    .param_changed = on_param_changed,
    .process = on_process,
};

static void stream_stop(Portal *p) {
    if (p->loop == NULL || p->stream == NULL) {
        pthread_mutex_lock(&p->lock);
        wipe_and_free(&p->latest, &p->latest_cap);
        wipe_and_free(&p->reader, &p->reader_cap);
        p->fresh = 0;
        pthread_mutex_unlock(&p->lock);
        return;
    }
    pw_thread_loop_lock(p->loop);
    spa_hook_remove(&p->stream_listener);
    pw_stream_disconnect(p->stream);
    pw_stream_destroy(p->stream);
    p->stream = NULL;
    pw_thread_loop_unlock(p->loop);

    pthread_mutex_lock(&p->lock);
    wipe_and_free(&p->latest, &p->latest_cap);
    wipe_and_free(&p->reader, &p->reader_cap);
    p->fresh = 0;
    p->stream_failed = 0;
    pthread_cond_broadcast(&p->ready);
    pthread_mutex_unlock(&p->lock);
}

static int stream_start(Portal *p, int fps) {
    if (p->closed) {
        set_error("the desktop ended the screen sharing");
        return 0;
    }
    if (p->loop == NULL) {
        pw_init(NULL, NULL);
        p->loop = pw_thread_loop_new("wfss-pipewire", NULL);
        if (p->loop == NULL) {
            set_error("cannot start the PipeWire thread");
            return 0;
        }
        p->pw_context = pw_context_new(pw_thread_loop_get_loop(p->loop), NULL, 0);
        if (p->pw_context == NULL || pw_thread_loop_start(p->loop) < 0) {
            set_error("cannot start PipeWire");
            return 0;
        }
        int fd = fcntl(p->pipewire_fd, F_DUPFD_CLOEXEC, 3);
        if (fd < 0) {
            set_error("cannot use the PipeWire descriptor");
            return 0;
        }
        pw_thread_loop_lock(p->loop);
        p->core = pw_context_connect_fd(p->pw_context, fd, NULL, 0);
        if (p->core == NULL) {
            pw_thread_loop_unlock(p->loop);
            set_error("cannot connect to PipeWire");
            return 0;
        }
        pw_core_add_listener(p->core, &p->core_listener, &core_events, p);
        pw_thread_loop_unlock(p->loop);
    }

    stream_stop(p);
    if (fps < 1) fps = 1;
    if (fps > 240) fps = 240;

    pw_thread_loop_lock(p->loop);
    p->stream = pw_stream_new(p->core, "wfss-capture",
                              pw_properties_new(PW_KEY_MEDIA_TYPE, "Video", PW_KEY_MEDIA_CATEGORY, "Capture",
                                                PW_KEY_MEDIA_ROLE, "Screen", NULL));
    if (p->stream == NULL) {
        pw_thread_loop_unlock(p->loop);
        set_error("cannot create the PipeWire stream");
        return 0;
    }
    pw_stream_add_listener(p->stream, &p->stream_listener, &stream_events, p);

    uint8_t buffer[1024];
    struct spa_pod_builder builder = SPA_POD_BUILDER_INIT(buffer, sizeof(buffer));
    const struct spa_pod *params[1];
    struct spa_rectangle least = SPA_RECTANGLE(16, 16);
    struct spa_rectangle start = SPA_RECTANGLE(1920, 1080);
    struct spa_rectangle most = SPA_RECTANGLE(MAX_SIDE, MAX_SIDE);
    struct spa_fraction none = SPA_FRACTION(0, 1);
    struct spa_fraction wanted = SPA_FRACTION((uint32_t) fps, 1);
    struct spa_fraction top = SPA_FRACTION(240, 1);
    params[0] = spa_pod_builder_add_object(
        &builder, SPA_TYPE_OBJECT_Format, SPA_PARAM_EnumFormat,
        SPA_FORMAT_mediaType, SPA_POD_Id(SPA_MEDIA_TYPE_video),
        SPA_FORMAT_mediaSubtype, SPA_POD_Id(SPA_MEDIA_SUBTYPE_raw),
        SPA_FORMAT_VIDEO_format, SPA_POD_CHOICE_ENUM_Id(5, SPA_VIDEO_FORMAT_BGRx, SPA_VIDEO_FORMAT_BGRx,
                                                        SPA_VIDEO_FORMAT_RGBx, SPA_VIDEO_FORMAT_BGRA,
                                                        SPA_VIDEO_FORMAT_RGBA),
        SPA_FORMAT_VIDEO_size, SPA_POD_CHOICE_RANGE_Rectangle(&start, &least, &most),
        SPA_FORMAT_VIDEO_framerate, SPA_POD_Fraction(&none),
        SPA_FORMAT_VIDEO_maxFramerate, SPA_POD_CHOICE_RANGE_Fraction(&wanted, &none, &top));

    int code = pw_stream_connect(p->stream, PW_DIRECTION_INPUT, p->node,
                                 PW_STREAM_FLAG_AUTOCONNECT | PW_STREAM_FLAG_MAP_BUFFERS, params, 1);
    pw_thread_loop_unlock(p->loop);
    if (code < 0) {
        set_error("cannot connect the PipeWire stream: %s", spa_strerror(code));
        stream_stop(p);
        return 0;
    }
    return 1;
}

static void dispatch(Portal *p) {
    if (pthread_mutex_trylock(&p->context_lock) != 0) return;
    while (g_main_context_pending(p->context)) g_main_context_iteration(p->context, FALSE);
    pthread_mutex_unlock(&p->context_lock);
}

/* ------------------------------------------------------------------------- */
/* D-Bus input                                                               */
/* ------------------------------------------------------------------------- */

static void notify(Portal *p, const char *method, GVariant *parameters) {
    if (!p->remote || p->closed || p->session_path == NULL) {
        g_variant_unref(g_variant_ref_sink(parameters));
        return;
    }
    /* No callback: sent without waiting for a reply, in order. */
    g_dbus_connection_call(p->bus, PORTAL_NAME, PORTAL_PATH, REMOTEDESKTOP, method, parameters, NULL,
                           G_DBUS_CALL_FLAGS_NONE, -1, NULL, NULL, NULL);
}

static GVariant *empty_options(void) {
    GVariantBuilder options;
    g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
    return g_variant_builder_end(&options);
}

/* ------------------------------------------------------------------------- */
/* JNI                                                                       */
/* ------------------------------------------------------------------------- */

static Portal *portal_of(jlong handle) {
    return (Portal *) (intptr_t) handle;
}

JNIEXPORT jint JNICALL Java_WaylandNative_nativeCancelGeneration(JNIEnv *env, jclass type) {
    (void) env; (void) type;
    return __atomic_load_n(&g_cancel_generation, __ATOMIC_SEQ_CST);
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeCancel(JNIEnv *env, jclass type) {
    (void) env; (void) type;
    __atomic_add_fetch(&g_cancel_generation, 1, __ATOMIC_SEQ_CST);
}

JNIEXPORT jlong JNICALL Java_WaylandNative_nativeOpen(JNIEnv *env, jclass type, jboolean with_input,
                                                      jstring restore, jint generation) {
    (void) type;
    const char *token = NULL;
    char *copy = NULL;
    if (restore != NULL) {
        token = (*env)->GetStringUTFChars(env, restore, NULL);
        if (token == NULL) return 0;
        copy = strdup(token);
        (*env)->ReleaseStringUTFChars(env, restore, token);
    }
    set_error("");
    Portal *p = portal_open(with_input == JNI_TRUE, copy, generation);
    if (copy != NULL) {
        explicit_bzero(copy, strlen(copy));
        free(copy);
    }
    return (jlong) (intptr_t) p;
}

JNIEXPORT jstring JNICALL Java_WaylandNative_nativeLastError(JNIEnv *env, jclass type) {
    (void) type;
    char copy[sizeof(g_error)];
    pthread_mutex_lock(&g_error_lock);
    memcpy(copy, g_error, sizeof(copy));
    pthread_mutex_unlock(&g_error_lock);
    copy[sizeof(copy) - 1] = '\0';
    return (*env)->NewStringUTF(env, copy);
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeInfo(JNIEnv *env, jclass type, jlong handle, jintArray info) {
    (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL || info == NULL || (*env)->GetArrayLength(env, info) < 5) return;
    jint values[5];
    values[0] = (jint) p->node;
    values[1] = p->logical_width;
    values[2] = p->logical_height;
    values[3] = (jint) p->devices;
    values[4] = p->remote;
    (*env)->SetIntArrayRegion(env, info, 0, 5, values);
}

JNIEXPORT jstring JNICALL Java_WaylandNative_nativeRestoreToken(JNIEnv *env, jclass type, jlong handle) {
    (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL || p->restore_token == NULL) return NULL;
    return (*env)->NewStringUTF(env, p->restore_token);
}

JNIEXPORT jboolean JNICALL Java_WaylandNative_nativeAlive(JNIEnv *env, jclass type, jlong handle) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return JNI_FALSE;
    dispatch(p);
    return p->closed ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_WaylandNative_nativeStreamStart(JNIEnv *env, jclass type, jlong handle, jint fps) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return JNI_FALSE;
    return stream_start(p, fps) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeStreamStop(JNIEnv *env, jclass type, jlong handle) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p != NULL) stream_stop(p);
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeStreamActive(JNIEnv *env, jclass type, jlong handle, jboolean active) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL || p->loop == NULL || p->stream == NULL) return;
    pw_thread_loop_lock(p->loop);
    if (p->stream != NULL) pw_stream_set_active(p->stream, active == JNI_TRUE);
    pw_thread_loop_unlock(p->loop);
}

/*
 * Waits up to timeout_ms for a new picture and hands it over as a direct
 * buffer. info: width, height, stride, format, state (1 flowing, 0 over).
 * The buffer stays valid until the next call or until the stream stops.
 */
JNIEXPORT jobject JNICALL Java_WaylandNative_nativeFrame(JNIEnv *env, jclass type, jlong handle, jintArray info,
                                                         jint timeout_ms) {
    (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL || info == NULL || (*env)->GetArrayLength(env, info) < 5) return NULL;
    dispatch(p);
    if (timeout_ms < 0) timeout_ms = 0;

    struct timespec deadline;
    clock_gettime(CLOCK_MONOTONIC, &deadline);
    deadline.tv_sec += timeout_ms / 1000;
    deadline.tv_nsec += (long) (timeout_ms % 1000) * 1000000L;
    if (deadline.tv_nsec >= 1000000000L) {
        deadline.tv_sec += 1;
        deadline.tv_nsec -= 1000000000L;
    }

    jint values[5] = {0, 0, 0, 0, 1};
    jobject result = NULL;

    pthread_mutex_lock(&p->lock);
    while (!p->fresh && !p->stream_failed && !p->closed) {
        if (pthread_cond_timedwait(&p->ready, &p->lock, &deadline) != 0) break;
    }
    if (p->stream_failed || p->closed || p->stream == NULL) {
        values[4] = 0;
    } else if (p->fresh && p->latest != NULL) {
        /* The buffer object is made before anything changes hands: if it
           cannot be made, the previous picture stays as it was. */
        jobject made = (*env)->NewDirectByteBuffer(env, p->latest, (jlong) p->latest_size);
        if (made != NULL && !(*env)->ExceptionCheck(env)) {
            uint8_t *old = p->reader;
            size_t old_cap = p->reader_cap;
            p->reader = p->latest;
            p->reader_cap = p->latest_cap;
            p->latest = old;
            p->latest_cap = old_cap;
            p->fresh = 0;
            values[0] = p->latest_width;
            values[1] = p->latest_height;
            values[2] = p->latest_stride;
            values[3] = p->format;
            result = made;
        }
    }
    pthread_mutex_unlock(&p->lock);

    if ((*env)->ExceptionCheck(env)) return NULL;
    (*env)->SetIntArrayRegion(env, info, 0, 5, values);
    return result;
}

JNIEXPORT void JNICALL Java_WaylandNative_nativePointerMotion(JNIEnv *env, jclass type, jlong handle, jdouble dx,
                                                              jdouble dy) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return;
    notify(p, "NotifyPointerMotion", g_variant_new("(o@a{sv}dd)", p->session_path, empty_options(), dx, dy));
}

JNIEXPORT void JNICALL Java_WaylandNative_nativePointerAbsolute(JNIEnv *env, jclass type, jlong handle, jdouble x,
                                                                jdouble y) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return;
    notify(p, "NotifyPointerMotionAbsolute",
           g_variant_new("(o@a{sv}udd)", p->session_path, empty_options(), p->node, x, y));
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeButton(JNIEnv *env, jclass type, jlong handle, jint code,
                                                       jboolean down) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return;
    notify(p, "NotifyPointerButton",
           g_variant_new("(o@a{sv}iu)", p->session_path, empty_options(), code, down == JNI_TRUE ? 1u : 0u));
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeAxis(JNIEnv *env, jclass type, jlong handle, jint steps) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL || steps == 0) return;
    /* One discrete step per call: some desktops take any amount as a single click. */
    int count = steps > 0 ? steps : -steps;
    if (count > 16) count = 16;
    for (int i = 0; i < count; i++) {
        notify(p, "NotifyPointerAxisDiscrete",
               g_variant_new("(o@a{sv}ui)", p->session_path, empty_options(), 0u, steps > 0 ? 1 : -1));
    }
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeKeysym(JNIEnv *env, jclass type, jlong handle, jint keysym,
                                                       jboolean down) {
    (void) env; (void) type;
    Portal *p = portal_of(handle);
    if (p == NULL) return;
    notify(p, "NotifyKeyboardKeysym",
           g_variant_new("(o@a{sv}iu)", p->session_path, empty_options(), keysym, down == JNI_TRUE ? 1u : 0u));
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeClose(JNIEnv *env, jclass type, jlong handle) {
    (void) env; (void) type;
    portal_free(portal_of(handle));
}

/* ------------------------------------------------------------------------
 * Desktop notifications
 *
 * Who is watching or controlling this screen, shown by the desktop. Marked
 * transient: the notification server is asked not to keep it in its
 * history. Each call opens its own short connection to the session bus,
 * found the same way as for the portal (never through X11).
 * --------------------------------------------------------------------- */

static GDBusConnection *notify_bus(void) {
    char *address = session_bus_address();
    if (address == NULL) return NULL;
    GError *error = NULL;
    GDBusConnection *bus = g_dbus_connection_new_for_address_sync(
        address,
        G_DBUS_CONNECTION_FLAGS_AUTHENTICATION_CLIENT | G_DBUS_CONNECTION_FLAGS_MESSAGE_BUS_CONNECTION,
        NULL, NULL, &error);
    g_free(address);
    if (bus == NULL) g_clear_error(&error);
    return bus;
}

JNIEXPORT jint JNICALL Java_WaylandNative_nativeNotify(JNIEnv *env, jclass type, jstring jsummary, jstring jbody, jint replaces) {
    (void) type;
    if (jsummary == NULL || jbody == NULL) return 0;
    GDBusConnection *bus = notify_bus();
    if (bus == NULL) return 0;
    const char *summary = (*env)->GetStringUTFChars(env, jsummary, NULL);
    const char *body = (*env)->GetStringUTFChars(env, jbody, NULL);
    jint id = 0;
    if (summary != NULL && body != NULL) {
        GVariantBuilder actions;
        g_variant_builder_init(&actions, G_VARIANT_TYPE("as"));
        GVariantBuilder hints;
        g_variant_builder_init(&hints, G_VARIANT_TYPE("a{sv}"));
        g_variant_builder_add(&hints, "{sv}", "transient", g_variant_new_boolean(TRUE));
        g_variant_builder_add(&hints, "{sv}", "urgency", g_variant_new_byte(1));
        GError *error = NULL;
        GVariant *reply = g_dbus_connection_call_sync(
            bus, "org.freedesktop.Notifications", "/org/freedesktop/Notifications",
            "org.freedesktop.Notifications", "Notify",
            g_variant_new("(susssasa{sv}i)", "WiFi Screen Streaming", (guint32) (replaces > 0 ? replaces : 0), "",
                          summary, body, &actions, &hints, (gint32) 0),
            G_VARIANT_TYPE("(u)"), G_DBUS_CALL_FLAGS_NONE, 3000, NULL, &error);
        if (reply != NULL) {
            guint32 value = 0;
            g_variant_get(reply, "(u)", &value);
            g_variant_unref(reply);
            id = (jint) (value & 0x7FFFFFFF);
        } else {
            g_clear_error(&error);
        }
    }
    if (summary != NULL) (*env)->ReleaseStringUTFChars(env, jsummary, summary);
    if (body != NULL) (*env)->ReleaseStringUTFChars(env, jbody, body);
    g_dbus_connection_close_sync(bus, NULL, NULL);
    g_object_unref(bus);
    return id;
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeCloseNotification(JNIEnv *env, jclass type, jint id) {
    (void) env;
    (void) type;
    if (id <= 0) return;
    GDBusConnection *bus = notify_bus();
    if (bus == NULL) return;
    GVariant *reply = g_dbus_connection_call_sync(
        bus, "org.freedesktop.Notifications", "/org/freedesktop/Notifications",
        "org.freedesktop.Notifications", "CloseNotification",
        g_variant_new("(u)", (guint32) id), NULL, G_DBUS_CALL_FLAGS_NONE, 3000, NULL, NULL);
    if (reply != NULL) g_variant_unref(reply);
    g_dbus_connection_close_sync(bus, NULL, NULL);
    g_object_unref(bus);
}

/* ------------------------------------------------------------------------
 * Secret Service: a wrapping key for the identity key at rest
 *
 * The identity key of the program is sealed with a random key kept by the
 * desktop's keyring (GNOME Keyring, KWallet), which stores it encrypted
 * with the login password. libsecret finds the session bus on its own:
 * it is only used when the address is in the environment, so it can never
 * fall back to an X11 autolaunch.
 * --------------------------------------------------------------------- */

#ifdef WFSS_HAVE_LIBSECRET
#include <libsecret/secret.h>

static const SecretSchema *identity_schema(void) {
    static SecretSchema schema;
    static int ready = 0;
    if (!ready) {
        memset(&schema, 0, sizeof(schema));
        schema.name = "org.wifiscreenstreaming.Identity";
        schema.flags = SECRET_SCHEMA_NONE;
        schema.attributes[0].name = "purpose";
        schema.attributes[0].type = SECRET_SCHEMA_ATTRIBUTE_STRING;
        ready = 1;
    }
    return &schema;
}

static int secret_bus_ready(void) {
    const char *address = getenv("DBUS_SESSION_BUS_ADDRESS");
    return address != NULL && address[0] != '\0' && strncmp(address, "autolaunch:", 11) != 0;
}
#endif

JNIEXPORT jbyteArray JNICALL Java_WaylandNative_nativeSecretLoad(JNIEnv *env, jclass type) {
    (void) type;
#ifdef WFSS_HAVE_LIBSECRET
    if (!secret_bus_ready()) return NULL;
    GError *error = NULL;
    gchar *text = secret_password_lookup_sync(identity_schema(), NULL, &error, "purpose", "identity-wrap", NULL);
    if (text == NULL) {
        g_clear_error(&error);
        return NULL;
    }
    gsize length = 0;
    guchar *raw = g_base64_decode(text, &length);
    secret_password_free(text);
    jbyteArray result = NULL;
    if (raw != NULL && length > 0 && length <= 4096) {
        result = (*env)->NewByteArray(env, (jsize) length);
        if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) length, (const jbyte *) raw);
    }
    if (raw != NULL) {
        explicit_bzero(raw, length);
        g_free(raw);
    }
    return result;
#else
    (void) env;
    return NULL;
#endif
}

JNIEXPORT jboolean JNICALL Java_WaylandNative_nativeSecretStore(JNIEnv *env, jclass type, jbyteArray value) {
    (void) type;
#ifdef WFSS_HAVE_LIBSECRET
    if (!secret_bus_ready() || value == NULL) return JNI_FALSE;
    jsize count = (*env)->GetArrayLength(env, value);
    if (count <= 0 || count > 4096) return JNI_FALSE;
    guchar buffer[4096];
    (*env)->GetByteArrayRegion(env, value, 0, count, (jbyte *) buffer);
    gchar *text = g_base64_encode(buffer, (gsize) count);
    explicit_bzero(buffer, (size_t) count);
    GError *error = NULL;
    gboolean ok = secret_password_store_sync(identity_schema(), SECRET_COLLECTION_DEFAULT,
                                             "WiFi Screen Streaming identity key", text, NULL, &error,
                                             "purpose", "identity-wrap", NULL);
    explicit_bzero(text, strlen(text));
    g_free(text);
    g_clear_error(&error);
    return ok ? JNI_TRUE : JNI_FALSE;
#else
    (void) env;
    (void) value;
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL Java_WaylandNative_nativeSecretClear(JNIEnv *env, jclass type) {
    (void) env;
    (void) type;
#ifdef WFSS_HAVE_LIBSECRET
    if (!secret_bus_ready()) return;
    secret_password_clear_sync(identity_schema(), NULL, NULL, "purpose", "identity-wrap", NULL);
#endif
}
