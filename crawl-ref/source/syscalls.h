/**
 * @file
 * @brief Wrappers for sys/libc calls, mostly for charset purposes.
**/

#pragma once

#include <sys/types.h>

#include "config.h"

bool lock_file(int fd, bool write, bool wait = false);
bool unlock_file(int fd);

bool read_urandom(char *buf, int len);

#ifdef TARGET_OS_WINDOWS
# ifndef UNIX
void alarm(unsigned int seconds);
#  ifndef CRAWL_HAVE_MKSTEMP
int mkstemp(char *dummy);
#  endif
# endif
#endif

#ifdef __ANDROID__
int jni_ref_display_size();
bool jni_keyboard_control(int toggle);
void jni_more_prompt(bool waiting, bool forced);

// Touch UI: button choice popup (touch-mapping/03-prompts.txt part D, 1).
// Each button sends its text to the game as if typed; "\x1b" sends Esc and
// "\r" sends Enter. cancel_label empty = no Cancel button. The back gesture
// sends cancel_send (empty = back does nothing). docked = no dimming, buttons in a strip at the
// bottom of the screen so the game screen stays visible. The popup stays
// until jni_choice_popup_hide().
#include <string>
#include <vector>
void jni_choice_popup_show(const std::string &title,
                           const std::vector<std::string> &labels,
                           const std::vector<std::string> &sends,
                           const std::string &cancel_label = "",
                           const std::string &cancel_send = "",
                           bool docked = false);
void jni_choice_popup_hide();

// Touch UI (01-design-decisions section 17): the launcher's "Text size"
// (jni_menu_size_percent, 100 = normal) and "Row spacing" settings.
// jni_menu_row_px: minimum menu row height in DEVICE pixels (48 dp).
// jni_row_pad_px: room added to a row's text, DEVICE pixels.
// (Use tiles.touch_row_height(), which combines them.)
int jni_menu_row_px();
int jni_row_pad_px();
int jni_menu_size_percent();

// Touch UI (06-menus.txt N7): the SCREEN BAR. Under every game menu /
// popup Android shows a bar with Close and one button per "[key] label"
// hint the screen prints (the game's own small text). A screen hands its
// hint text (crawl markup, e.g. "[<w>!</w>] <w>buy</w>|examine items")
// with touch_screen_keys_set; the newest screen still open wins, so a menu
// opened from a menu shows its own buttons and the old ones come back when
// it closes. Keys that make no sense on touch (Esc - Close does that -,
// page up/down, arrow selection, letter ranges) give no button.
std::vector<std::pair<std::string, std::string>>
    touch_parse_key_hints(const std::string &markup);
void touch_screen_keys_set(const void *owner, const std::string &markup);
void touch_screen_keys_clear(const void *owner);
// Scoped: the hints of a popup that is open while this lives.
struct touch_screen_keys
{
    explicit touch_screen_keys(const std::string &markup)
    {
        touch_screen_keys_set(this, markup);
    }
    void set(const std::string &markup) { touch_screen_keys_set(this, markup); }
    ~touch_screen_keys() { touch_screen_keys_clear(this); }
    touch_screen_keys(const touch_screen_keys&) = delete;
    touch_screen_keys &operator=(const touch_screen_keys&) = delete;
};

// Shows the popup while in scope, hides it however the scope is left.
struct touch_choice_popup
{
    touch_choice_popup(const std::string &title,
                       const std::vector<std::string> &labels,
                       const std::vector<std::string> &sends,
                       const std::string &cancel_label = "",
                       const std::string &cancel_send = "",
                       bool docked = false)
    {
        jni_choice_popup_show(title, labels, sends, cancel_label, cancel_send,
                              docked);
    }
    ~touch_choice_popup() { jni_choice_popup_hide(); }
    touch_choice_popup(const touch_choice_popup&) = delete;
    touch_choice_popup &operator=(const touch_choice_popup&) = delete;
};

// Touch UI part 3: the play screen (01-design-decisions sections 1, 2, 8,
// 18). Android draws a top bar and a bottom bar over the game picture and
// handles swipes on the map; the game leaves room for the bars.
//   jni_touch_bar_px: height of the top (true) / bottom (false) bar in
//     DEVICE pixels, 0 when there are no bars.
//   touch_report_layout: where the game put the map and message lines,
//     in device pixels, so Android knows where swipes and log taps go.
//   touch_update_play_screen: show the bars and swipe area only while the
//     game shows the plain map screen (in a game, no menu / popup open).
//   touch_push_stats: send the top bar numbers (only when they changed).
int jni_touch_bar_px(bool top);
// The direction pad (burger menu > Movement settings): what 0 = width,
// 1 = height in DEVICE pixels (0 = no pad), 2 = 1 if it is on the left.
// The log is made at least as tall as the pad and leaves its width free.
int jni_touch_pad(int what);
// True once after Android asked for a new play screen layout (the pad
// was turned on / off or moved); tilesdl.cc checks it on each expose.
bool touch_take_relayout();
// How much of the bottom of the screen Android's bars cover right now
// (Close bar, item action bar, number pad), in device pixels. Game menus
// and popups are laid out above it, so nothing is ever hidden under a bar.
int touch_bottom_reserve_px();
// The same for the top: Android's words bar over a text box.
int touch_top_reserve_px();
// Is a finger on the screen; how many times one was lifted (the help
// reader's flick: a page keeps gliding after the finger leaves it).
bool touch_finger_down();
unsigned touch_finger_lifts();

// Touch UI: taps and long presses on the map (01-design-decisions 1).
// Android hands them over with nativeMapTouch; the game picks them up when
// it is waiting for a command (getch_ck returns CK_TOUCH_MAP).
//   kind 0 = tap (select the tile, info strip)
//   kind 1 = long press (action menu)
//   kind 2 = tap on the info strip (examine the selected tile, or your
//            own tile when it is the Here strip)
//   kinds 3-6 = long presses on bottom bar buttons (main.cc _touch_map)
//   kind 7 = the action button (pick up / stairs... where you stand)
//   kind 8 = stats panel: describe inventory item x (equipment)
//   kind 9 = stats panel: the god box (religion screen)
//   kind 10 = stats panel quick equip: equip item x (y = 1: quiver it)
//   kind 11 = burger menu Save & exit (CMD_SAVE_GAME_NOW)
// x, y are in device pixels. Old requests (> 1.5 s) are dropped.
bool touch_map_pending();
// Touch UI: the aiming screen is for a spell (the aiming bar says CAST)
extern bool touch_aim_is_spell;
bool touch_map_take(int &kind, int &x, int &y);
// Touch UI look mode (01-design-decisions 1, 13): pan and zoom the map
// without moving. Android hands over finger movement with nativeLook;
// the game applies it while it waits for a command (TilesFramework::
// touch_look_apply). pan_x / pan_y are device pixels to move the PICTURE
// by, zoom is a scale factor (1 = no change), recentre snaps back to you.
bool touch_look_pending();
// Touch UI aiming bar (04-targeting.txt C): the game's aiming screen is on
// top (directn.cc), so Android shows the aiming bar instead of the bottom
// bar (screen mode 3). touch_aim_handle applies pending map touches /
// look pans to it; ui::pump_events calls it.
bool touch_aim_on_top();
void touch_aim_handle();
// Touch UI map screen (05-map-screen.txt): the level map is on top
// (screen mode 4, map bar); touch_levelmap_handle applies map touches.
bool touch_levelmap_on_top();
void touch_levelmap_handle();
// What the aiming bar may offer, bits: 1 just looking, 2 may target
// yourself, 4 aiming the quiver, 8 aims at objects, 16 may fire in a
// direction.
void jni_aim_info(int flags);
void touch_look_take(float &pan_x, float &pan_y, float &zoom, bool &recentre);
// Text for the info strip over the map; "" hides it.
void jni_tile_info(const std::string &text);
// The action button over the map (main.cc _touch_here_action): icon code
// (0 = hidden) and its label.
void jni_here_action(int icon, const std::string &label);
void touch_report_layout(int map_top, int map_bottom, int msg_top,
                         int msg_bottom);
void touch_update_play_screen();
// While one lives, the screen bar has no Close button (the start menu,
// where Esc would quit the game).
struct touch_no_close_button
{
    touch_no_close_button();
    ~touch_no_close_button();
    touch_no_close_button(const touch_no_close_button&) = delete;
    touch_no_close_button &operator=(const touch_no_close_button&) = delete;
};
// While one lives, Close is back (a screen opened from the start menu:
// New game modes, Instructions, High scores; Esc only closes it there).
struct touch_close_button_back
{
    touch_close_button_back();
    ~touch_close_button_back();
    touch_close_button_back(const touch_close_button_back&) = delete;
    touch_close_button_back &operator=(const touch_close_button_back&) = delete;
private:
    int m_saved;
};
void touch_push_stats();
// The stats panel under the top bar (output.cc, 01-design-decisions 31):
// sent with jni_panel when it changes.
// jni_panel("\x01open") instead opens the panel again (after a screen
// opened from it is closed).
void touch_push_panel();
void jni_panel(const std::string &data);

// Touch UI saving (01-design-decisions section 7, must-do 1h).
// touch_background_save: save now, keep playing; called on the GAME thread
// when the app goes to the background. Does nothing when saving is not
// safe (no game, changing level, already saving, player dying).
void touch_background_save();
// The player is dying: from now on, never save in the background (a save
// made during the death messages could be loaded back alive).
void touch_set_dying(bool dying);
// Quiet autosave: called at the end of every turn.
void touch_turn_autosave();

// Touch UI (07-text-entry.txt, must-do 1g): while the game reads typed
// text, Android shows the phone keyboard (words) or our number pad
// (numbers), plus OK / Cancel. Text boxes can nest, so this is a stack
// keyed by an owner pointer; the top entry decides what is shown.
enum class touch_entry_mode { none = 0, text = 1, number = 2, decimal = 3 };
// The question a typed answer is for, shown above Cancel / Keyboard / OK
// ("" = none): for questions asked in the log, which the phone keyboard
// covers.
void touch_text_prompt(const std::string &text);
void touch_text_entry_begin(const void *owner);
void touch_text_entry_end(const void *owner);

// Scoped text box: the phone keyboard (or the number pad, see below) is
// shown while this lives.
struct touch_text_entry
{
    explicit touch_text_entry(bool active = true) : m_active(active)
    {
        if (m_active)
            touch_text_entry_begin(this);
    }
    ~touch_text_entry()
    {
        if (m_active)
            touch_text_entry_end(this);
    }
    touch_text_entry(const touch_text_entry&) = delete;
    touch_text_entry &operator=(const touch_text_entry&) = delete;
private:
    bool m_active;
};

// Scoped hint: text boxes that START while this lives only take numbers,
// so they get our number pad instead of the phone keyboard.
struct touch_number_input
{
    explicit touch_number_input(bool decimal = false);
    ~touch_number_input();
    touch_number_input(const touch_number_input&) = delete;
    touch_number_input &operator=(const touch_number_input&) = delete;
private:
    touch_entry_mode m_prev;
};
#endif

#ifndef CRAWL_HAVE_FDATASYNC
int fdatasync(int fd);
#endif

#ifndef CRAWL_HAVE_USLEEP
void usleep(unsigned long time);
#endif

int rename_u(const char *oldpath, const char *newpath);
int unlink_u(const char *pathname);
FILE *fopen_u(const char *path, const char *mode);
int mkdir_u(const char *pathname, mode_t mode);
int open_u(const char *pathname, int flags, mode_t mode);
