/**
 * @file
 * @brief Wrappers for sys/libc calls, mostly for charset purposes.
**/

#include "AppHdr.h"

#include "syscalls.h"

#ifdef TARGET_OS_WINDOWS
# ifdef TARGET_COMPILER_VC
#  include <direct.h>
# endif
# define WIN32_LEAN_AND_MEAN
# include <windows.h>
# include <wincrypt.h>
# include <io.h>
#else
# include <dirent.h>
# include <unistd.h>
# include <fcntl.h>
# include <sys/types.h>
# include <sys/stat.h>
#endif

#include "files.h"
#include "random.h"
#include "unicode.h"

#ifdef __ANDROID__
#define HAVE_STAT
#include "areas.h"
#include "delay.h"
#include "item-name.h"
#include "options.h"
#include "output.h"
#include "quiver.h"
#include "player.h"
#include "skills.h"
#include "state.h"
#include "status.h"
#include "stringutil.h"
#include "tilesdl.h"
#include "ui.h"
#include <errno.h>
#include <android/asset_manager.h>
#include <android/log.h>
#include <android/asset_manager_jni.h>
#include <jni.h>
#include <SDL.h>
#include <atomic>
#include <mutex>

extern "C"
{
    extern JNIEnv *Android_JNI_GetEnv(); // sigh
}

AAssetManager *_android_asset_manager = nullptr; // XXX

// Old hook: SDLActivity.onPause used to call this on Android's UI thread,
// at the same time as the game thread kept running (risky). Saving now
// happens on the game thread (touch_background_save). Kept so the Java
// native method still links.
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeSaveGame(
    JNIEnv* /*env*/, jclass /*thiz*/)
{
}

static bool _touch_dying = false;

void touch_set_dying(bool dying)
{
    _touch_dying = dying;
}

void touch_background_save()
{
    if (_touch_dying || !you.save || !crawl_state.need_save
        || crawl_state.saving_game || crawl_state.updating_scores
        || !you.on_current_level || you.entering_level
        || crawl_state.disables[DIS_SAVE_CHECKPOINTS])
    {
        return;
    }
    save_game(false);
}

// Quiet autosave every TOUCH_AUTOSAVE_TURNS player turns, skipped while
// resting / exploring / travelling (it catches up when that stops).
static const int TOUCH_AUTOSAVE_TURNS = 50;

void touch_turn_autosave()
{
    static int last_turn = -1;
    if (last_turn < 0 || you.num_turns < last_turn)
        last_turn = you.num_turns; // new or loaded game
    if (you.num_turns - last_turn < TOUCH_AUTOSAVE_TURNS
        || you_are_delayed())
    {
        return;
    }
    last_turn = you.num_turns;
    touch_background_save();
}

int jni_ref_display_size()
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");

    if (!sdlClass)
        return 0;

    jmethodID mid =
        env->GetStaticMethodID(sdlClass, "jniRefDisplaySize", "()I");
    jint size = env->CallStaticIntMethod(sdlClass, mid);

    return size;
}

bool jni_keyboard_control(int action)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");

    if (!sdlClass)
        return false;

    jmethodID mid =
        env->GetStaticMethodID(sdlClass, "jniKeyboardControl", "(I)Z");
    jboolean shown = env->CallStaticBooleanMethod(sdlClass, mid, action);

    return shown;
}

// Touch UI: Android sends text to the game as if it was typed (used by the
// popup buttons). SDL_PushEvent is safe to call from the Android UI thread.
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeSendText(
    JNIEnv* env, jclass /*thiz*/, jstring text)
{
    const char *utf = env->GetStringUTFChars(text, nullptr);
    if (!utf)
        return;
    SDL_Event ev;
    SDL_zero(ev);
    ev.type = SDL_TEXTINPUT;
    strncpy(ev.text.text, utf, sizeof(ev.text.text) - 1);
    env->ReleaseStringUTFChars(text, utf);
    SDL_PushEvent(&ev);
}

// JNI's NewStringUTF aborts the whole app on bytes that are not valid
// (modified) UTF-8: replace them with '?' (and log it, to find the cause).
static std::string _jni_safe_utf8(const std::string &s)
{
    std::string out;
    bool bad = false;
    const size_t n = s.size();
    for (size_t i = 0; i < n; )
    {
        const unsigned char c = s[i];
        int len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : 0;
        if (c == 0)
            len = 0;
        bool ok = len > 0 && i + len <= n;
        for (int k = 1; ok && k < len; k++)
            ok = (static_cast<unsigned char>(s[i + k]) >> 6) == 0x2;
        if (ok)
        {
            out.append(s, i, len);
            i += len;
        }
        else
        {
            out += '?';
            bad = true;
            i++;
        }
    }
    if (bad)
        __android_log_print(ANDROID_LOG_WARN, "Crawl", "bad UTF-8 for JNI: %s", out.c_str());
    return out;
}

static jstring _jni_str(JNIEnv *env, const std::string &s)
{
    return env->NewStringUTF(_jni_safe_utf8(s).c_str());
}

static jobjectArray _jni_string_array(JNIEnv *env,
                                      const std::vector<std::string> &strs)
{
    jclass strClass = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(strs.size(), strClass, nullptr);
    for (size_t i = 0; i < strs.size(); ++i)
    {
        jstring js = _jni_str(env, strs[i]);
        env->SetObjectArrayElement(arr, i, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(strClass);
    return arr;
}

void jni_choice_popup_show(const std::string &title,
                           const std::vector<std::string> &labels,
                           const std::vector<std::string> &sends,
                           const std::string &cancel_label,
                           const std::string &cancel_send,
                           bool docked)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");
    if (!sdlClass)
        return;
    jmethodID mid = env->GetStaticMethodID(sdlClass, "jniChoicePopupShow",
        "(Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;"
        "Ljava/lang/String;Ljava/lang/String;Z)V");
    if (mid)
    {
        jstring jtitle = _jni_str(env, title);
        jobjectArray jlabels = _jni_string_array(env, labels);
        jobjectArray jsends = _jni_string_array(env, sends);
        jstring jcancel = _jni_str(env, cancel_label);
        jstring jcancel_send = _jni_str(env, cancel_send);
        env->CallStaticVoidMethod(sdlClass, mid, jtitle, jlabels, jsends,
                                  jcancel, jcancel_send, (jboolean) docked);
        env->DeleteLocalRef(jtitle);
        env->DeleteLocalRef(jlabels);
        env->DeleteLocalRef(jsends);
        env->DeleteLocalRef(jcancel);
        env->DeleteLocalRef(jcancel_send);
    }
    env->DeleteLocalRef(sdlClass);
}

static int _jni_static_int(const char *method)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");
    if (!sdlClass)
        return 0;
    jint result = 0;
    jmethodID mid = env->GetStaticMethodID(sdlClass, method, "()I");
    if (mid)
        result = env->CallStaticIntMethod(sdlClass, mid);
    env->DeleteLocalRef(sdlClass);
    return result;
}

int jni_menu_row_px()
{
    return _jni_static_int("jniMenuRowPx");
}

int jni_row_pad_px()
{
    return _jni_static_int("jniRowPadPx");
}

int jni_menu_size_percent()
{
    const int pct = _jni_static_int("jniMenuSizePercent");
    return pct > 0 ? pct : 100;
}

void jni_choice_popup_hide()
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");
    if (!sdlClass)
        return;
    jmethodID mid = env->GetStaticMethodID(sdlClass, "jniChoicePopupHide",
                                           "()V");
    if (mid)
        env->CallStaticVoidMethod(sdlClass, mid);
    env->DeleteLocalRef(sdlClass);
}

// Touch UI: the screen bar (see syscalls.h).
//
// The hint text is crawl markup: "<w>", "<white>", "<yellow>" ... tags,
// "<<" for a literal '<'. Bright text (the current choice of a switch such
// as "<w>buy</w>|examine") is kept as <u>..</u> for Android to underline.
static void _strip_markup(const std::string &m, std::string &plain,
                          std::vector<bool> &bright)
{
    std::vector<std::string> tags;
    for (size_t i = 0; i < m.size(); ++i)
    {
        if (m[i] == '<')
        {
            if (i + 1 < m.size() && m[i + 1] == '<')
            {
                plain += '<';
                bright.push_back(!tags.empty());
                ++i;
                continue;
            }
            const size_t end = m.find('>', i);
            if (end == std::string::npos)
                break;
            std::string tag = m.substr(i + 1, end - i - 1);
            if (!tag.empty() && tag[0] == '/')
            {
                if (!tags.empty())
                    tags.pop_back();
            }
            else if (tag == "w" || tag == "white" || tag == "yellow"
                     || tag == "lightcyan")
            {
                tags.push_back(tag);
            }
            else
                tags.clear(); // a plain colour: not highlighted
            i = end;
            continue;
        }
        plain += m[i];
        bright.push_back(!tags.empty());
    }
}

// What to send for one key name in "[...]", or "" for no button.
static std::string _touch_key_send(const std::string &k)
{
    const std::string l = lowercase_string(k);
    if (k.size() == 1 && k[0] != ' ')
        return k;
    if (l == "tab")
        return "\x02tab";
    if (l == "left")
        return "\x02left";
    if (l == "right")
        return "\x02right";
    if (l == "home")
        return "\x02home";
    if (l == "up")
        return "\x02up";
    if (l == "down")
        return "\x02" "down"; // (not "\x02down": \x02d would be one char)
    if (l == "enter" || l == "ret" || l == "return")
        return "\r";
    if ((l.rfind("ctrl-", 0) == 0 && l.size() == 6)
        || (l[0] == '^' && l.size() == 2))
    {
        return std::string(1, char(toupper(l.back()) & 31));
    }
    return ""; // esc, page up/down, up/down, bksp, space, ranges, XXX...
}

std::vector<std::pair<std::string, std::string>>
    touch_parse_key_hints(const std::string &markup)
{
    std::string p;
    std::vector<bool> bright;
    _strip_markup(markup, p, bright);

    std::vector<std::pair<std::string, std::string>> out;
    size_t i = 0;
    while ((i = p.find('[', i)) != std::string::npos)
    {
        const size_t close = p.find(']', i + 1);
        if (close == std::string::npos)
            break;
        const std::string keys = p.substr(i + 1, close - i - 1);
        // the label: up to the next hint, line or wide gap
        size_t a = close + 1, b = a;
        while (b < p.size() && p[b] != '[' && p[b] != '\n'
               && p.compare(b, 3, "   ") != 0)
        {
            ++b;
        }
        i = close + 1;
        // "[!]/[I] toggle": the first key is an alternative, skip it
        std::string raw = trimmed_string(p.substr(a, b - a));
        if (raw == "/" || raw == "," || raw == "or")
            continue;
        // label with the bright parts underlined (only for switches)
        const bool sw = raw.find('|') != std::string::npos;
        std::string label;
        bool in_u = false;
        for (size_t j = a; j < b; ++j)
        {
            const bool u = sw && bright[j];
            if (u != in_u)
            {
                label += u ? "<u>" : "</u>";
                in_u = u;
            }
            label += p[j] == '<' ? std::string("&lt;")
                   : p[j] == '&' ? std::string("&amp;")
                                 : std::string(1, p[j]);
        }
        if (in_u)
            label += "</u>";
        label = trimmed_string(label);
        while (!label.empty() && (label[0] == ':' || label[0] == ' '))
            label.erase(0, 1);
        // what it does on touch already, or makes no sense
        if (raw.find("exit") == 0 || raw.find("page ") == 0
            || raw.find("select") == 0 || raw.find("toggle selected") == 0
            || raw.find("clear") == 0 && keys.size() > 1)
        {
            continue;
        }
        // keys: "!", "tab", "*/%", "Ctrl-F", "a-z" (a range: no button)
        if (keys.size() == 3 && keys[1] == '-')
            continue;
        std::string send;
        for (const std::string &k : split_string("|", keys))
        {
            send = _touch_key_send(k);
            if (send.empty() && k.size() > 1 && k.find('/') != std::string::npos)
                send = _touch_key_send(k.substr(0, k.find('/')));
            if (!send.empty())
                break;
        }
        if (send.empty())
            continue;
        if (label.empty())
            label = keys;
        if (strwidth(raw) > 26)
            label = raw.substr(0, 24) + "…";
        bool dup = false;
        for (const auto &o : out)
            dup |= o.second == send;
        if (!dup)
            out.emplace_back(label, send);
    }
    return out;
}

static std::vector<std::pair<const void *, std::string>> _touch_screen_keys;
static std::string _touch_screen_keys_sent = "\x01"; // nothing sent yet

static void _touch_screen_keys_send()
{
    const std::string top = _touch_screen_keys.empty()
                            ? std::string() : _touch_screen_keys.back().second;
    if (top == _touch_screen_keys_sent)
        return;
    _touch_screen_keys_sent = top;
    std::vector<std::string> labels, sends;
    for (const auto &h : touch_parse_key_hints(top))
    {
        labels.push_back(h.first);
        sends.push_back(h.second);
    }
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");
    if (!sdlClass)
        return;
    jmethodID mid = env->GetStaticMethodID(sdlClass, "jniScreenKeys",
                                   "([Ljava/lang/String;[Ljava/lang/String;)V");
    if (mid)
    {
        jobjectArray jlabels = _jni_string_array(env, labels);
        jobjectArray jsends = _jni_string_array(env, sends);
        env->CallStaticVoidMethod(sdlClass, mid, jlabels, jsends);
        env->DeleteLocalRef(jlabels);
        env->DeleteLocalRef(jsends);
    }
    env->DeleteLocalRef(sdlClass);
}

void touch_screen_keys_set(const void *owner, const std::string &markup)
{
    bool found = false;
    for (auto &e : _touch_screen_keys)
        if (e.first == owner)
        {
            e.second = markup;
            found = true;
        }
    if (!found)
        _touch_screen_keys.emplace_back(owner, markup);
    _touch_screen_keys_send();
}

void touch_screen_keys_clear(const void *owner)
{
    for (auto it = _touch_screen_keys.begin(); it != _touch_screen_keys.end();)
        it = it->first == owner ? _touch_screen_keys.erase(it) : it + 1;
    _touch_screen_keys_send();
}

// Touch UI part 3: the play screen (see syscalls.h).
static jclass _sdl_class(JNIEnv *env)
{
    return env->FindClass("org/libsdl/app/SDLActivity");
}

static std::atomic<int> _touch_bottom_reserve{0};

int touch_bottom_reserve_px()
{
    return _touch_bottom_reserve.load();
}

// Called by Android (UI thread) when its bottom bars change height. Wakes
// the game with an "exposed" window event so it lays its menus out again.
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeSetBottomReserve(
    JNIEnv* /*env*/, jclass /*thiz*/, jint px)
{
    if (_touch_bottom_reserve.exchange(max(0, (int) px)) == px)
        return;
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

static std::atomic<int> _touch_top_reserve{0};

int touch_top_reserve_px()
{
    return _touch_top_reserve.load();
}

// Called by Android (UI thread) when the words bar of a text box appears
// or goes: the game keeps its popups below it.
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeSetTopReserve(
    JNIEnv* /*env*/, jclass /*thiz*/, jint px)
{
    if (_touch_top_reserve.exchange(max(0, (int) px)) == px)
        return;
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

// Touch UI (01 section 39): Android says when a finger touches / leaves
// the screen; the help reader uses it to let a flicked page glide on
static std::atomic<int> _touch_finger_is_down{0};
static std::atomic<unsigned> _touch_finger_lift_count{0};

extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeTouchFinger(
    JNIEnv* /*env*/, jclass /*thiz*/, jint down)
{
    _touch_finger_is_down = down ? 1 : 0;
    if (down)
        return;
    ++_touch_finger_lift_count;
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

bool touch_finger_down()
{
    return _touch_finger_is_down;
}

unsigned touch_finger_lifts()
{
    return _touch_finger_lift_count;
}

static std::mutex _touch_map_lock;
static struct { bool set; int kind, x, y; Uint32 when; } _touch_map_req;

extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeMapTouch(
    JNIEnv* /*env*/, jclass /*thiz*/, jint kind, jint x, jint y)
{
    {
        std::lock_guard<std::mutex> l(_touch_map_lock);
        _touch_map_req = { true, (int) kind, (int) x, (int) y, SDL_GetTicks() };
    }
    // wake the game up
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

static std::mutex _touch_look_lock;
static struct { bool set; float px, py, zoom; bool recentre; } _touch_look_req
    = { false, 0, 0, 1, false };

// op 0 = pan by (a, b) pixels, 1 = zoom by factor a, 2 = recentre
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeLook(
    JNIEnv* /*env*/, jclass /*thiz*/, jint op, jfloat a, jfloat b)
{
    {
        std::lock_guard<std::mutex> l(_touch_look_lock);
        auto &r = _touch_look_req;
        if (op == 0)
        {
            r.px += a;
            r.py += b;
        }
        else if (op == 1 && a > 0)
            r.zoom *= a;
        else if (op == 2)
        {
            // recentring forgets the pan so far
            r.px = r.py = 0;
            r.recentre = true;
        }
        const bool was_set = r.set;
        r.set = true;
        if (was_set)
            return; // the game has not picked up the last one yet
    }
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

bool touch_look_pending()
{
    std::lock_guard<std::mutex> l(_touch_look_lock);
    return _touch_look_req.set;
}

void touch_look_take(float &pan_x, float &pan_y, float &zoom, bool &recentre)
{
    std::lock_guard<std::mutex> l(_touch_look_lock);
    auto &r = _touch_look_req;
    pan_x = r.px;
    pan_y = r.py;
    zoom = r.zoom;
    recentre = r.recentre;
    r = { false, 0, 0, 1, false };
}

bool touch_map_pending()
{
    std::lock_guard<std::mutex> l(_touch_map_lock);
    return _touch_map_req.set;
}

bool touch_map_take(int &kind, int &x, int &y)
{
    std::lock_guard<std::mutex> l(_touch_map_lock);
    if (!_touch_map_req.set)
        return false;
    _touch_map_req.set = false;
    if (SDL_GetTicks() - _touch_map_req.when > 1500)
        return false;
    kind = _touch_map_req.kind;
    x = _touch_map_req.x;
    y = _touch_map_req.y;
    return true;
}

void jni_tile_info(const std::string &text)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniTileInfo",
                                           "(Ljava/lang/String;)V");
    if (mid)
    {
        jstring js = _jni_str(env, text);
        env->CallStaticVoidMethod(cls, mid, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(cls);
}

void jni_panel(const std::string &data)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniPanel",
                                           "(Ljava/lang/String;)V");
    if (mid)
    {
        jstring js = _jni_str(env, data);
        env->CallStaticVoidMethod(cls, mid, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(cls);
}

void jni_here_action(int icon, const std::string &label)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniHereAction",
                                           "(ILjava/lang/String;)V");
    if (mid)
    {
        jstring js = _jni_str(env, label);
        env->CallStaticVoidMethod(cls, mid, (jint) icon, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(cls);
}

int jni_touch_bar_px(bool top)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return 0;
    jint px = 0;
    jmethodID mid = env->GetStaticMethodID(cls, "jniTouchBarPx", "(Z)I");
    if (mid)
        px = env->CallStaticIntMethod(cls, mid, (jboolean) top);
    env->DeleteLocalRef(cls);
    return max(0, (int) px);
}

int jni_touch_pad(int what)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return 0;
    jint v = 0;
    jmethodID mid = env->GetStaticMethodID(cls, "jniTouchPad", "(I)I");
    if (mid)
        v = env->CallStaticIntMethod(cls, mid, (jint) what);
    env->DeleteLocalRef(cls);
    return max(0, (int) v);
}

static std::atomic<bool> _touch_relayout(false);

bool touch_take_relayout()
{
    return _touch_relayout.exchange(false);
}

extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeTouchRelayout(
    JNIEnv* /*env*/, jclass /*thiz*/)
{
    _touch_relayout = true;
    SDL_Event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = SDL_WINDOWEVENT;
    ev.window.event = SDL_WINDOWEVENT_EXPOSED;
    SDL_PushEvent(&ev);
}

void touch_report_layout(int map_top, int map_bottom, int msg_top,
                         int msg_bottom)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniTouchLayout", "(IIII)V");
    if (mid)
        env->CallStaticVoidMethod(cls, mid, map_top, map_bottom, msg_top,
                                  msg_bottom);
    env->DeleteLocalRef(cls);
}

// Screen modes for Android: 0 = nothing of ours (main menu, character
// creation...), 1 = the play screen, 2 = a game menu / popup is open in a
// game or at its end: Android shows a Close bar (sends Esc), so no screen
// depends on the back gesture.
static int _touch_no_close = 0;

touch_no_close_button::touch_no_close_button()
{
    _touch_no_close++;
    touch_update_play_screen();
}

touch_no_close_button::~touch_no_close_button()
{
    _touch_no_close--;
    touch_update_play_screen();
}

touch_close_button_back::touch_close_button_back()
    : m_saved(_touch_no_close)
{
    _touch_no_close = 0;
    touch_update_play_screen();
}

touch_close_button_back::~touch_close_button_back()
{
    _touch_no_close = m_saved;
    touch_update_play_screen();
}

void touch_update_play_screen()
{
    static int shown = -1;
    const bool in_game = crawl_state.need_save || crawl_state.updating_scores;
    int mode = 0;
    if (in_game && ui::has_layout())
        mode = touch_aim_on_top() ? 3 : touch_levelmap_on_top() ? 4 : 2;
    // the start screens (start menu, species, background...): the screen
    // bar too, without Close on the start menu itself (5)
    else if (!in_game && ui::has_layout())
        mode = _touch_no_close > 0 ? 5 : 2;
    else if (crawl_state.need_save && !crawl_state.updating_scores
             && !crawl_state.saving_game && !tiles.get_map_display())
    {
        mode = 1;
    }
    if (mode == shown)
        return;
    shown = mode;

    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniScreenMode", "(I)V");
    if (mid)
        env->CallStaticVoidMethod(cls, mid, (jint) mode);
    env->DeleteLocalRef(cls);
}

bool touch_aim_is_spell = false;

void jni_aim_info(int flags)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniAimInfo", "(I)V");
    if (mid)
        env->CallStaticVoidMethod(cls, mid, (jint) flags);
    env->DeleteLocalRef(cls);
}

// Stats for the top bar, one field per line:
//   hp, hp max, mp, mp max (0 = no MP bar), XL, % to next XL (-1 = max),
//   AC, EV, SH, Str, Int, Dex, place, gold, then one line per status light:
//   "<colour 0-15> <text>".
void touch_push_stats()
{
    if (!crawl_state.need_save || !you.on_current_level)
        return;
    const bool no_mp = you.has_mutation(MUT_HP_CASTING);
    string s = make_stringf("%d\n%d\n%d\n%d\n%d\n%d\n%d\n%d\n%d\n%d\n%d\n%d\n",
        you.hp, you.hp_max,
        no_mp ? 0 : you.magic_points, no_mp ? 0 : you.max_magic_points,
        you.experience_level,
        you.experience_level >= you.get_max_xl() ? -1
            : min(get_exp_progress(), 100), // over 100 while a level-up is pending
        you.armour_class_scaled(1), you.evasion_scaled(1),
        player_displayed_shield_class(),
        you.stat(STAT_STR, false), you.stat(STAT_INT, false),
        you.stat(STAT_DEX, false));
    s += level_id::current().describe() + "\n";
    s += make_stringf("%d\n", you.gold);

    // the stats panel (01-design-decisions section 18): time, weapon,
    // quiver, noise (0-1000, -1 = silenced)
    s += Options.show_game_time
         ? make_stringf("Time %.1f\n", you.elapsed_time / 10.0)
         : make_stringf("Turns %d\n", you.num_turns);
    const item_def *weapon = you.weapon();
    const item_def *offhand = you.offhand_weapon();
    string wp;
    for (const item_def *w : { weapon, offhand })
    {
        if (!w)
            continue;
        if (!wp.empty())
            wp += "  /  ";
        wp += make_stringf("%c) %s", w->slot, w->name(DESC_PLAIN, true).c_str());
    }
    if (wp.empty())
        wp = "-) " + you.unarmed_attack_name();
    s += replace_all(wp, "\n", " ") + "\n";
    s += replace_all(quiver::get_secondary_action()->quiver_description()
                     .tostring(), "\n", " ") + "\n";
    s += make_stringf("%d",
                      silenced(you.pos()) ? -1 : you.get_noise_perception(true));
    for (status_iterator si; si; ++si)
    {
        status_info inf;
        if (fill_status_info(*si, inf) && !inf.light_text.empty())
            s += make_stringf("\n%d %s", (int) inf.light_colour,
                              inf.light_text.c_str());
    }

    static string last;
    if (s == last)
        return;
    last = s;

    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniStats",
                                           "(Ljava/lang/String;)V");
    if (mid)
    {
        jstring js = _jni_str(env, s);
        env->CallStaticVoidMethod(cls, mid, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(cls);
}

// Touch UI: text entry (see syscalls.h). Tells Android which input to show:
// jniTextEntry(mode) with a touch_entry_mode value (0 = hide).
static void _jni_text_entry(touch_entry_mode mode)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");
    if (!sdlClass)
        return;
    jmethodID mid = env->GetStaticMethodID(sdlClass, "jniTextEntry", "(I)V");
    if (mid)
        env->CallStaticVoidMethod(sdlClass, mid, (jint) mode);
    env->DeleteLocalRef(sdlClass);
}

static touch_entry_mode _touch_number_hint = touch_entry_mode::none;
static std::vector<std::pair<const void *, touch_entry_mode>> _touch_entries;

static void _touch_entry_update()
{
    static touch_entry_mode shown = touch_entry_mode::none;
    const touch_entry_mode want = _touch_entries.empty()
                                  ? touch_entry_mode::none
                                  : _touch_entries.back().second;
    if (want == shown)
        return;
    shown = want;
    _jni_text_entry(want);
}

void touch_text_prompt(const std::string &text)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass cls = _sdl_class(env);
    if (!cls)
        return;
    jmethodID mid = env->GetStaticMethodID(cls, "jniTextPrompt",
                                           "(Ljava/lang/String;)V");
    if (mid)
    {
        jstring js = _jni_str(env, text);
        env->CallStaticVoidMethod(cls, mid, js);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(cls);
}

void touch_text_entry_begin(const void *owner)
{
    touch_text_entry_end(owner); // never twice for one owner
    const touch_entry_mode mode = _touch_number_hint != touch_entry_mode::none
                                  ? _touch_number_hint
                                  : touch_entry_mode::text;
    _touch_entries.emplace_back(owner, mode);
    _touch_entry_update();
}

void touch_text_entry_end(const void *owner)
{
    for (auto it = _touch_entries.begin(); it != _touch_entries.end(); ++it)
    {
        if (it->first == owner)
        {
            _touch_entries.erase(it);
            _touch_entry_update();
            return;
        }
    }
}

touch_number_input::touch_number_input(bool decimal)
    : m_prev(_touch_number_hint)
{
    _touch_number_hint = decimal ? touch_entry_mode::decimal
                                 : touch_entry_mode::number;
}

touch_number_input::~touch_number_input()
{
    _touch_number_hint = m_prev;
}

// Touch UI: tell Android that a --more-- pause started (waiting = true) or
// ended, so it can show or hide the CONTINUE bar. forced = danger pause.
void jni_more_prompt(bool waiting, bool forced)
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");

    if (!sdlClass)
        return;

    jmethodID mid =
        env->GetStaticMethodID(sdlClass, "jniMorePrompt", "(ZZ)V");
    if (mid)
        env->CallStaticVoidMethod(sdlClass, mid, waiting, forced);
    env->DeleteLocalRef(sdlClass);
}
#endif

bool lock_file(int fd, bool write, bool wait)
{
#ifdef TARGET_OS_WINDOWS
    OVERLAPPED pos;
    pos.hEvent     = 0;
    pos.Offset     = 0;
    pos.OffsetHigh = 0;
    return !!LockFileEx((HANDLE)_get_osfhandle(fd),
                        (write ? LOCKFILE_EXCLUSIVE_LOCK : 0) |
                        (wait ? 0 : LOCKFILE_FAIL_IMMEDIATELY),
                        0, -1, -1, &pos);
#else
    struct flock fl;
    fl.l_type = write ? F_WRLCK : F_RDLCK;
    fl.l_whence = SEEK_SET;
    fl.l_start = 0;
    fl.l_len = 0;

    return !fcntl(fd, wait ? F_SETLKW : F_SETLK, &fl);
#endif
}

bool unlock_file(int fd)
{
#ifdef TARGET_OS_WINDOWS
    return !!UnlockFile((HANDLE)_get_osfhandle(fd), 0, 0, -1, -1);
#else
    struct flock fl;
    fl.l_type = F_UNLCK;
    fl.l_whence = SEEK_SET;
    fl.l_start = 0;
    fl.l_len = 0;

    return !fcntl(fd, F_SETLK, &fl);
#endif
}

bool read_urandom(char *buf, int len)
{
#ifdef TARGET_OS_WINDOWS
    HCRYPTPROV hProvider = 0;

    if (!CryptAcquireContextW(&hProvider, 0, 0, PROV_RSA_FULL,
                              CRYPT_VERIFYCONTEXT | CRYPT_SILENT))
    {
        return false;
    }

    if (!CryptGenRandom(hProvider, len, (BYTE*)buf))
    {
        CryptReleaseContext(hProvider, 0);
        return false;
    }

    CryptReleaseContext(hProvider, 0);
    return true;
#else
    /* Try opening from various system provided (hopefully) CSPRNGs */
    FILE* seed_f = fopen("/dev/urandom", "rb");
    if (!seed_f)
        seed_f = fopen("/dev/random", "rb");
    if (!seed_f)
        seed_f = fopen("/dev/srandom", "rb");
    if (!seed_f)
        seed_f = fopen("/dev/arandom", "rb");
    if (seed_f)
    {
        int res = fread(buf, 1, len, seed_f);
        fclose(seed_f);
        return res == len;
    }

    return false;
#endif
}

#ifdef TARGET_OS_WINDOWS
# ifndef UNIX
// should check the presence of alarm() instead
static void CALLBACK _abortion(PVOID /*dummy*/, BOOLEAN /*timedout*/)
{
    TerminateProcess(GetCurrentProcess(), 0);
}

void alarm(unsigned int seconds)
{
    HANDLE dummy;
    CreateTimerQueueTimer(&dummy, 0, _abortion, 0, seconds * 1000, 0, 0);
}
# endif

# ifndef CRAWL_HAVE_FDATASYNC
// implementation by Richard W.M. Jones
// He claims this is the equivalent to fsync(), reading the MSDN doesn't seem
// to show that vital metadata is indeed flushed, others report that at least
// non-vital isn't.
int fdatasync(int fd)
{
    HANDLE h = (HANDLE)_get_osfhandle(fd);

    if (h == INVALID_HANDLE_VALUE)
    {
        errno = EBADF;
        return -1;
    }

    if (!FlushFileBuffers(h))
    {
        /* Translate some Windows errors into rough approximations of Unix
         * errors. MSDN is useless as usual - in this case it doesn't
         * document the full range of errors.
         */
        switch (GetLastError())
        {
        /* eg. Trying to fsync a tty. */
        case ERROR_INVALID_HANDLE:
            errno = EINVAL;
            break;

        default:
            errno = EIO;
        }
        return -1;
    }

    return 0;
}
# endif

# ifndef CRAWL_HAVE_MKSTEMP
int mkstemp(char *dummy)
{
    HANDLE fh;

    for (int tries = 0; tries < 100; tries++)
    {
        wchar_t filename[MAX_PATH];
        int len = GetTempPathW(MAX_PATH - 8, filename);
        ASSERT(len);
        for (int i = 0; i < 6; i++)
            filename[len + i] = 'a' + random2(26);
        filename[len + 6] = 0;
        fh = CreateFileW(filename, GENERIC_READ | GENERIC_WRITE, 0, nullptr,
                         CREATE_NEW,
                         FILE_FLAG_DELETE_ON_CLOSE | FILE_ATTRIBUTE_TEMPORARY,
                         nullptr);
        if (fh != INVALID_HANDLE_VALUE)
            return _open_osfhandle((intptr_t)fh, 0);
    }

    die("can't create temporary file in %%TMPDIR%%");
}
# endif

#else
// non-Windows
# ifndef CRAWL_HAVE_FDATASYNC
// At least MacOS X 10.6 has it (as required by Posix) but present only
// as a symbol in the libraries without a proper header.
int fdatasync(int fd)
{
#  ifdef F_FULLFSYNC
    // On MacOS X, fsync() doesn't even try to actually do what it was asked.
    // Sane systems might have this problem only on disks that do write caching
    // but ignore flush requests. fsync() should never return before the disk
    // claims the flush completed, but this is not the case on OS X.
    //
    // Except, this is the case for internal drives only. For "external" ones,
    // F_FULLFSYNC is said to fail (at least on some versions of OS X), while
    // fsync() actually works. Thus, we need to try both.
    return fcntl(fd, F_FULLFSYNC, 0) && fsync(fd);
#  else
    return fsync(fd);
#  endif
}
# endif
#endif

// The old school way of doing short delays via low level I/O sync.
// Good for systems like old versions of Solaris that don't have usleep.
#ifndef CRAWL_HAVE_USLEEP

# ifdef TARGET_OS_WINDOWS
void usleep(unsigned long time)
{
    ASSERT(time > 0);
    ASSERT(!(time % 1000));
    Sleep(time/1000);
}
# else

#include <sys/time.h>
#include <sys/types.h>
#include <sys/unistd.h>

void usleep(unsigned long time)
{
    struct timeval timer;

    timer.tv_sec  = (time / 1000000L);
    timer.tv_usec = (time % 1000000L);

    select(0, nullptr, nullptr, nullptr, &timer);
}
# endif
#endif

#ifdef __ANDROID__
AAssetManager *_android_get_asset_manager()
{
    JNIEnv *env = Android_JNI_GetEnv();
    jclass sdlClass = env->FindClass("org/libsdl/app/SDLActivity");

    if (!sdlClass)
        return nullptr;

    jmethodID mid =
        env->GetStaticMethodID(sdlClass, "getContext",
                               "()Landroid/content/Context;");
    jobject context = env->CallStaticObjectMethod(sdlClass, mid);

    if (!context)
        return nullptr;

    mid = env->GetMethodID(env->GetObjectClass(context), "getAssets",
                           "()Landroid/content/res/AssetManager;");
    jobject assets = env->CallObjectMethod(context, mid);

    if (!assets)
        return nullptr;

    return AAssetManager_fromJava(env, assets);
}
#endif

bool file_exists(const string &name)
{
#ifdef TARGET_OS_WINDOWS
    DWORD lAttr = GetFileAttributesW(OUTW(name));
    return lAttr != INVALID_FILE_ATTRIBUTES
           && !(lAttr & FILE_ATTRIBUTE_DIRECTORY);
#else
#ifdef __ANDROID__
    if (name.find(ANDROID_ASSETS) == 0)
    {
        if (!_android_asset_manager)
            _android_asset_manager = _android_get_asset_manager();

        ASSERT(_android_asset_manager);

        AAsset* asset = AAssetManager_open(_android_asset_manager,
                                           name.substr(strlen(ANDROID_ASSETS)
                                                       + 1)
                                               .c_str(),
                                           AASSET_MODE_UNKNOWN);
        if (asset)
        {
            AAsset_close(asset);
            return true;
        }
        return false;
    }
#endif
    struct stat st;
    const int err = ::stat(OUTS(name), &st);
    return !err && S_ISREG(st.st_mode);
#endif
}

#ifdef __ANDROID__
/**
 * Remove an ANDROID_ASSETS prefix and strip any trailing slashes
 * from a directory name.
 */
static string _android_strip_dir_slash(const string &in)
{
    string out = in.substr(strlen(ANDROID_ASSETS) + 1);
    if (out.back() == '/')
        out = out.substr(0, out.length() - 1);

    return out;
}
#endif

// Low-tech existence check.
bool dir_exists(const string &dir)
{
#ifdef TARGET_OS_WINDOWS
    DWORD lAttr = GetFileAttributesW(OUTW(dir));
    return lAttr != INVALID_FILE_ATTRIBUTES
           && (lAttr & FILE_ATTRIBUTE_DIRECTORY);
#else
#ifdef __ANDROID__
    if (dir.find(ANDROID_ASSETS) == 0)
    {
        if (!_android_asset_manager)
            _android_asset_manager = _android_get_asset_manager();

        ASSERT(_android_asset_manager);

        AAssetDir* adir = AAssetManager_openDir(_android_asset_manager,
                                                _android_strip_dir_slash(dir)
                                                    .c_str());
        if (adir)
        {
            AAssetDir_close(adir);
            return true;
        }
        return false;
    }
#endif
#ifdef HAVE_STAT
    struct stat st;
    const int err = ::stat(OUTS(dir), &st);
    return !err && S_ISDIR(st.st_mode);
#else
    DIR *d = opendir(OUTS(dir));
    const bool exists = !!d;
    if (d)
        closedir(d);

    return exists;
#endif
#endif
}

static inline bool _is_good_filename(const string &s)
{
    return s != "." && s != "..";
}

// Returns the names of all files in the given directory. Note that the
// filenames returned are relative to the directory.
vector<string> get_dir_files(const string &dirname)
{
    vector<string> files;

#ifdef TARGET_OS_WINDOWS
    WIN32_FIND_DATAW lData;
    string dir = dirname;
    if (!dir.empty() && dir[dir.length() - 1] != FILE_SEPARATOR)
        dir += FILE_SEPARATOR;
    dir += "*";
    HANDLE hFind = FindFirstFileW(OUTW(dir), &lData);
    if (hFind != INVALID_HANDLE_VALUE)
    {
        do
        {
            if (_is_good_filename(utf16_to_8(lData.cFileName)))
                files.push_back(utf16_to_8(lData.cFileName));
        } while (FindNextFileW(hFind, &lData));
        FindClose(hFind);
    }
#else
#ifdef __ANDROID__
    if (dirname.find(ANDROID_ASSETS) == 0)
    {
        if (!_android_asset_manager)
            _android_asset_manager = _android_get_asset_manager();

        ASSERT(_android_asset_manager);

        AAssetDir* adir =
            AAssetManager_openDir(_android_asset_manager,
                                  _android_strip_dir_slash(dirname).c_str());

        if (!adir)
            return files;

        const char *file;
        while ((file = AAssetDir_getNextFileName(adir)) != nullptr)
            files.emplace_back(file);

        AAssetDir_close(adir);
        return files;
    }
#endif
    DIR *dir = opendir(OUTS(dirname));
    if (!dir)
        return files;

    while (dirent *entry = readdir(dir))
    {
        string name = mb_to_utf8(entry->d_name);
        if (_is_good_filename(name))
            files.push_back(name);
    }
    closedir(dir);
#endif

    return files;
}

int rename_u(const char *oldpath, const char *newpath)
{
#ifdef TARGET_OS_WINDOWS
    return !MoveFileExW(OUTW(oldpath), OUTW(newpath),
                        MOVEFILE_REPLACE_EXISTING);
#else
    return rename(OUTS(oldpath), OUTS(newpath));
#endif
}

int unlink_u(const char *pathname)
{
#ifdef TARGET_OS_WINDOWS
    return _wunlink(OUTW(pathname));
#else
    return unlink(OUTS(pathname));
#endif
}

#ifdef __ANDROID__
/**
 * This implementation of handling Android fopens to Android assets
 * appears to originate from here:
 * http://www.50ply.com/blog/2013/01/19/
 *   loading-compressed-android-assets-with-file-pointer/
 */

static int _android_read(void* cookie, char* buf, int size)
{
    return AAsset_read((AAsset*)cookie, buf, size);
}

static int _android_write(void* cookie, const char* buf, int size)
{
    return EACCES; // can't provide write access to the apk
}

static fpos_t _android_seek(void* cookie, fpos_t offset, int whence)
{
    return AAsset_seek((AAsset*)cookie, offset, whence);
}

static int _android_close(void* cookie)
{
    AAsset_close((AAsset*)cookie);
    return 0;
}
#endif

FILE *fopen_u(const char *path, const char *mode)
{
#ifdef TARGET_OS_WINDOWS
    // Why it wants the mode string as double-byte is beyond me.
    return _wfopen(OUTW(path), OUTW(mode));
#else
#ifdef __ANDROID__
    if (strstr(path, ANDROID_ASSETS) == path)
    {
        if (!mode || mode[0] == 'w')
            return nullptr;

        if (!_android_asset_manager)
            _android_asset_manager = _android_get_asset_manager();

        ASSERT(_android_asset_manager);

        AAsset* asset = AAssetManager_open(_android_asset_manager,
                                           path + strlen(ANDROID_ASSETS) + 1,
                                           AASSET_MODE_RANDOM);
        if (!asset)
            return nullptr;

        return funopen(asset, _android_read, _android_write, _android_seek,
                       _android_close);
    }
#endif
    return fopen(OUTS(path), mode);
#endif
}

int mkdir_u(const char *pathname, mode_t mode)
{
#ifdef TARGET_OS_WINDOWS
    UNUSED(mode);
    return _wmkdir(OUTW(pathname));
#else
    return mkdir(OUTS(pathname), mode);
#endif
}

int open_u(const char *pathname, int flags, mode_t mode)
{
#ifdef TARGET_OS_WINDOWS
    return _wopen(OUTW(pathname), flags, mode);
#else
    return open(OUTS(pathname), flags, mode);
#endif
}
